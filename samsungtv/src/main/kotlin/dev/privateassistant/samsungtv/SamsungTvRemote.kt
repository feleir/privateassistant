package dev.privateassistant.samsungtv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64

/** How the owner answered the TV's "Allow this device?" prompt. */
enum class PairResult { ALLOWED, DENIED, TIMED_OUT }

/**
 * The Samsung Smart TV remote channel (Tizen 2016 and later): a WebSocket on
 * `wss://<tv>:8002/api/v2/channels/samsung.remote.control?name=<base64 name>&token=<token>` that takes
 * `ms.remote.control` key clicks, the protocol of Samsung's SmartThings app and of the samsungtvws library.
 *
 * The first connection without a token makes the TV show an Allow prompt; Allow answers `ms.channel.connect` with a
 * token in its data, which [tokens] keeps; later connections with it are answered at once. A connection is opened
 * per burst of keys and closed after it, so there is no session to keep alive.
 *
 * @param clientName shown in the TV's prompt and its list of devices.
 */
class SamsungTvRemote(
    val host: String,
    private val tokens: TokenStore,
    private val clientName: String = "Home tablet",
    private val config: SamsungTvConfig = SamsungTvConfig(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /** A token is kept: the TV allowed this tablet once. */
    val isPaired: Boolean get() = tokens.load() != null

    internal fun path(token: String?): String =
        "/api/v2/channels/samsung.remote.control?name=" +
            Base64.getEncoder().encodeToString(clientName.toByteArray(Charsets.UTF_8)) +
            (token?.takeIf { it.isNotEmpty() }?.let { "&token=$it" } ?: "")

    /**
     * Connects and waits up to [waitMillis] for the owner to answer the TV's prompt. A token the TV still accepts is
     * answered at once, without a prompt.
     *
     * @throws SamsungUnreachableException if the TV does not answer.
     * @throws SamsungProtocolException if it closes the connection without an answer.
     */
    suspend fun pair(waitMillis: Long = 60_000): PairResult = mutex.withLock {
        val plain = Socket()
        blockingOn(plain, io) { open(plain, tokens.load()).use { ws -> awaitAnswer(plain, ws, waitMillis) } }
    }

    /** Blocking: the owner's answer to the prompt, or the TV's own answer to a token it still accepts. */
    private fun awaitAnswer(plain: Socket, ws: WebSocket, waitMillis: Long): PairResult {
        val deadline = System.currentTimeMillis() + waitMillis
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return PairResult.TIMED_OUT
            plain.soTimeout = left.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            val message = try {
                ws.receiveText()
            } catch (e: SocketTimeoutException) {
                return PairResult.TIMED_OUT
            } catch (e: IOException) {
                throw SamsungProtocolException("The TV dropped the connection while asking", e)
            } ?: throw SamsungProtocolException("The TV closed the connection without an answer")
            val event = parse(message) ?: continue
            when (event.event()) {
                CONNECT -> {
                    tokens.save(event.token() ?: tokens.load() ?: "")
                    return PairResult.ALLOWED
                }
                UNAUTHORIZED -> return PairResult.DENIED
                TIME_OUT -> return PairResult.TIMED_OUT
            }
        }
    }

    /**
     * Sends [keys] as clicks, [SamsungTvConfig.keyGapMillis] apart, on one connection.
     *
     * @throws SamsungNotAllowedException if not paired, or the TV no longer accepts the token (nothing was sent).
     * @throws SamsungUnreachableException if the TV does not answer (nothing was sent).
     * @throws SamsungProtocolException if the connection broke after keys started to go out.
     */
    suspend fun sendKeys(keys: List<SamsungKey>) {
        if (keys.isEmpty()) return
        val token = tokens.load() ?: throw SamsungNotAllowedException("This tablet is not paired with the TV")
        mutex.withLock {
            val plain = Socket()
            val ws = blockingOn(plain, io) { open(plain, token).also { awaitConnect(plain, it) } }
            try {
                keys.forEachIndexed { i, key ->
                    if (i > 0) delay(config.keyGapMillis)
                    try {
                        blockingOn(plain, io) { ws.sendText(click(key)) }
                    } catch (e: IOException) {
                        throw SamsungProtocolException("The TV dropped the connection after ${i} of ${keys.size} keys", e)
                    }
                }
                // Closing right after the last click can lose it on some TVs.
                delay(CLOSE_GRACE_MILLIS)
            } finally {
                blockingOn(plain, io) { ws.close() }
            }
        }
    }

    /**
     * Whether the TV still takes the saved token: connects with it, waits for the answer and closes, sending nothing.
     * Used after the TV was found at a new address. False when never paired, or when the TV refuses or starts asking
     * on screen (it may then show its Allow prompt until it times out); the token is kept either way.
     *
     * @throws SamsungUnreachableException if the TV's remote does not answer.
     */
    suspend fun check(): Boolean {
        val token = tokens.load() ?: return false
        return mutex.withLock {
            val plain = Socket()
            try {
                blockingOn(plain, io) { open(plain, token).also { awaitConnect(plain, it) }.close() }
                true
            } catch (e: SamsungNotAllowedException) {
                false
            }
        }
    }

    /** Blocking: the TV's first answer on a connection with a token. */
    private fun awaitConnect(plain: Socket, ws: WebSocket) {
        try {
            plain.soTimeout = config.answerTimeoutMillis
            while (true) {
                val message = try {
                    ws.receiveText()
                } catch (e: SocketTimeoutException) {
                    throw SamsungNotAllowedException("The TV is asking to allow this tablet again", e)
                } catch (e: IOException) {
                    throw SamsungUnreachableException("The TV dropped the connection", e)
                } ?: throw SamsungUnreachableException("The TV closed the connection before it was ready")
                val event = parse(message) ?: continue
                when (event.event()) {
                    CONNECT -> {
                        event.token()?.takeIf { it.isNotEmpty() && it != tokens.load() }?.let { tokens.save(it) }
                        return
                    }
                    UNAUTHORIZED, TIME_OUT -> throw SamsungNotAllowedException("The TV no longer allows this tablet")
                }
            }
        } catch (e: SamsungTvException) {
            ws.close()
            throw e
        }
    }

    /** Blocking: TCP, TLS if [SamsungTvConfig.secure], then the WebSocket upgrade. */
    private fun open(plain: Socket, token: String?): WebSocket = try {
        plain.connect(InetSocketAddress(host, config.remotePort), config.connectTimeoutMillis)
        plain.soTimeout = config.connectTimeoutMillis
        val socket = if (config.secure) tlsOver(plain, host, config.remotePort) else plain
        WebSocket.open(socket, "$host:${config.remotePort}", path(token))
    } catch (e: IOException) {
        runCatching { plain.close() }
        throw SamsungUnreachableException("Couldn't reach the TV's remote at $host:${config.remotePort} (${e.message ?: e::class.simpleName})", e)
    }

    private fun parse(message: String): JsonObject? = runCatching { json.parseToJsonElement(message) as? JsonObject }.getOrNull()

    private fun click(key: SamsungKey): String = buildJsonObject {
        put("method", "ms.remote.control")
        putJsonObject("params") {
            put("Cmd", "Click")
            put("DataOfCmd", key.code)
            put("Option", "false")
            put("TypeOfRemote", "SendRemoteKey")
        }
    }.toString()

    private companion object {
        const val CONNECT = "ms.channel.connect"
        const val UNAUTHORIZED = "ms.channel.unauthorized"
        const val TIME_OUT = "ms.channel.timeOut"
        const val CLOSE_GRACE_MILLIS = 100L
    }
}
