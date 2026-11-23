package dev.privateassistant.androidtv

import java.io.IOException

/** Base class of the errors raised by [AndroidTvRemote]. */
sealed class AndroidTvException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Couldn't open a connection to the TV (wrong IP address, TV off or unreachable, port closed). */
class CannotConnectException(message: String, cause: Throwable? = null) : AndroidTvException(message, cause)

/** The connection was lost, closed by the TV, never opened, or the TV stopped responding. */
class ConnectionClosedException(message: String, cause: Throwable? = null) : AndroidTvException(message, cause)

/**
 * The TV doesn't accept our client certificate (pairing is needed, again), there is no client
 * certificate yet, or the pairing code was wrong.
 */
class InvalidAuthException(message: String, cause: Throwable? = null) : AndroidTvException(message, cause)

enum class ConnectionState {
    /** No connection and no attempt in progress (a reconnect loop may be waiting to retry). */
    DISCONNECTED,

    /** Connecting, or connected and waiting for the TV to finish the handshake. */
    CONNECTING,

    /** Handshake finished; commands can be sent. */
    CONNECTED,

    /** The TV rejected the client certificate (or there is none): pair before connecting. */
    PAIRING_REQUIRED,
}

/** Reported by the TV in its `remote_configure` message. */
data class DeviceInfo(val manufacturer: String, val model: String, val swVersion: String)

/** Reported by the TV in `remote_set_volume_level` messages. */
data class VolumeInfo(val level: Int, val max: Int, val muted: Boolean)

/** Name and MAC address as found in the subject of the TV's certificate. */
data class TvIdentity(val name: String, val mac: String)

/** Tunables of [AndroidTvRemote]. The defaults match the reference implementation. */
data class AndroidTvConfig(
    /** Port for connecting and sending commands. */
    val apiPort: Int = 6466,
    /** Port for pairing. */
    val pairPort: Int = 6467,
    /**
     * Needed for [AndroidTvRemote.currentApp] and [AndroidTvRemote.sendText]. Disable for devices
     * that then show "Use keyboard on mobile device screen" instead of their on-screen keyboard.
     */
    val enableIme: Boolean = true,
    /** TCP connect + TLS handshake timeout. */
    val connectTimeoutMillis: Int = 5_000,
    /** How long to wait for each answer of the TV while pairing. */
    val pairingTimeoutMillis: Int = 10_000,
    /**
     * The connection is dropped when the TV sent nothing for this long. The TV pings every
     * 5 seconds, and itself closes connections after 3 unanswered pings.
     */
    val idleTimeoutMillis: Int = 16_000,
    /** First delay of the reconnect loop; doubled after every failed attempt. */
    val reconnectInitialDelayMillis: Long = 100,
    /** Upper bound of the reconnect delay. */
    val reconnectMaxDelayMillis: Long = 30_000,
)
