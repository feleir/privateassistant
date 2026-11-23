package dev.privateassistant.casambi

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CasambiHttpRequest(
    /** `GET`, `POST` or `PUT`. */
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** JSON document to send as `application/json` body, or `null` for no body. */
    val jsonBody: String? = null,
)

class CasambiHttpResponse(val status: Int, val body: String)

/**
 * The only way this module talks to the Casambi cloud (`https://api.casambi.com`). The calls made are:
 *
 * - `GET  /network/uuid/{mac}` — look up the cloud id of a network by its Bluetooth MAC;
 * - `POST /network/{id}/session` — log in with the network password;
 * - `PUT  /network/{id}/` — fetch the network configuration (units, groups, scenes, keys);
 * - `GET  /fixture/{typeId}` — fetch the description of a fixture type.
 *
 * See [CasambiClient.setup] for when they happen.
 */
fun interface CasambiHttp {
    /**
     * Performs the request and returns status and body for **any** HTTP status.
     * @throws IOException if the server could not be reached (DNS, connect, TLS, timeout...).
     */
    suspend fun execute(request: CasambiHttpRequest): CasambiHttpResponse
}

/** Default [CasambiHttp] on top of [HttpURLConnection]. */
class UrlConnectionCasambiHttp(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) : CasambiHttp {
    override suspend fun execute(request: CasambiHttpRequest): CasambiHttpResponse = withContext(Dispatchers.IO) {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = request.method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "application/json")
            request.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (request.jsonBody != null) {
                val bytes = request.jsonBody.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            CasambiHttpResponse(status, body)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Persistent key/value storage for everything that has to survive a restart: the network id, the
 * cloud session, the network configuration JSON (which contains the keys!) and fixture descriptions.
 * Values are small JSON / text documents. Store them privately (they contain key material).
 * Implementations must be safe to call from any thread.
 */
interface CasambiStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

/** Non-persistent [CasambiStore], for tests and one-shot tools. */
class InMemoryCasambiStore : CasambiStore {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
    val keys: Set<String> get() = map.keys.toSet()
}
