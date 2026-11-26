package dev.privateassistant.androidtv.playback

import dadb.AdbAuthException
import dadb.AdbConnectException
import dadb.AdbException
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Every command the playback link may run on the TV. This connection has shell rights on the box, so it is limited in
 * code, not by convention: [TvShell.read] takes only one of these, and [DadbTvShell] checks the text again before it
 * goes out. Control (keys, apps, power, volume) stays on the remote protocol; nothing here can send a key, install,
 * copy a file or change a setting. docs/TV.md lists this allowlist; a test pins it.
 */
enum class TvReadCommand(val shell: String) {
    /** The TV's media sessions: which app plays or is paused, its position and sometimes the title. */
    MEDIA_SESSIONS("dumpsys media_session"),
    ;

    companion object {
        /** The exact command lines that may be sent. */
        val ALLOWED: Set<String> = entries.map { it.shell }.toSet()
    }
}

/** Why the link could not read the TV. */
enum class TvLinkFailure {
    /** Nothing answers on the debugging port: network debugging is off (or the box is asleep). */
    UNREACHABLE,
    /** The port answered but did not let this tablet in within the wait: the TV is asking "Allow debugging?". */
    NOT_ALLOWED_YET,
    /** The TV turned this tablet's key down, or closed the connection while asking. */
    REFUSED,
    /** A connection that worked stopped answering. */
    DROPPED,
}

class TvLinkException(val failure: TvLinkFailure, cause: Throwable? = null) : IOException("TV link: $failure", cause)

/** A read-only shell on the TV. */
interface TvShell : AutoCloseable {
    /** Runs [command] and returns what it printed. @throws TvLinkException */
    fun read(command: TvReadCommand): String

    override fun close()
}

/**
 * The tablet's ADB key, generated once and kept in app-private storage ([dir]). The TV remembers its public half after
 * "Always allow"; forgetting it here means the TV asks again (Developer options → "Revoke USB debugging
 * authorizations" removes it from the TV too).
 */
class AdbKeyFiles(dir: File) {
    private val privateKey = File(dir, "adbkey")
    private val publicKey = File(dir, "adbkey.pub")

    val exists: Boolean get() = privateKey.isFile && publicKey.isFile

    /** The key pair, made on first use. */
    @Synchronized
    fun loadOrCreate(): AdbKeyPair {
        if (!exists) AdbKeyPair.generate(privateKey, publicKey)
        return AdbKeyPair.read(privateKey, publicKey)
    }

    @Synchronized
    fun forget() {
        privateKey.delete()
        publicKey.delete()
    }
}

/**
 * Classic ADB over TCP (the box's "network debugging", port 5555) through dadb. dadb has no TLS transport, so Android
 * 11's pairing-code wireless debugging is not supported; a TLS [TvShell] could be added beside this one.
 *
 * [handshakeTimeoutMs] bounds the wait for the TV to let this tablet in: long when the user has just pressed Connect
 * and walks to the TV, short for a reconnect with a key the TV already allows. dadb uses it for every read too.
 */
class DadbTvShell(
    host: String,
    keys: AdbKeyFiles,
    handshakeTimeoutMs: Int,
    port: Int = DEFAULT_PORT,
) : TvShell {
    // Never handed out: the only call made on it is shell() with an allowlisted line, in read() below.
    private val dadb: Dadb = Dadb.create(host, port, keys.loadOrCreate(), CONNECT_TIMEOUT_MS, handshakeTimeoutMs)

    override fun read(command: TvReadCommand): String {
        val line = command.shell
        check(line in TvReadCommand.ALLOWED) { "Not an allowed TV command" }
        val response = try {
            dadb.shell(line)
        } catch (e: IOException) {
            throw TvLinkException(classify(e), e)
        }
        return response.output
    }

    override fun close() {
        runCatching { dadb.close() }
    }

    companion object {
        const val DEFAULT_PORT = 5555
        const val CONNECT_TIMEOUT_MS = 3_000

        /** dadb 2.0's failures → what the user is told. Pinned by TvShellTest against a fake adbd. */
        fun classify(e: Throwable): TvLinkFailure = when {
            e is TvLinkException -> e.failure
            // DadbImpl: "Failed to connect to host:port" wraps the socket's own failure.
            e is AdbConnectException && e.message.orEmpty().startsWith("Failed to connect") -> TvLinkFailure.UNREACHABLE
            // The TV holds the handshake open while it asks; dadb gives up when the socket times out.
            e is AdbConnectException && e.cause is SocketTimeoutException -> TvLinkFailure.NOT_ALLOWED_YET
            e is AdbConnectException || e is AdbAuthException -> TvLinkFailure.REFUSED
            e is AdbException -> TvLinkFailure.DROPPED
            else -> TvLinkFailure.DROPPED
        }
    }
}
