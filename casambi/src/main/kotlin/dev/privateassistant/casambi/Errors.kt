package dev.privateassistant.casambi

/** Base class of every error raised by this module. */
open class CasambiException(message: String? = null, cause: Throwable? = null) :
    RuntimeException(message, cause)

/** The network is unknown to the Casambi cloud, or no cached configuration exists for it. */
class NetworkNotFoundException(message: String? = null, cause: Throwable? = null) :
    CasambiException(message, cause)

/** The Casambi cloud could not be reached and no usable cached data exists. */
class CloudUnreachableException(message: String? = null, cause: Throwable? = null) :
    CasambiException(message, cause)

/** The cloud answered, but the network configuration could not be fetched. */
open class NetworkUpdateException(message: String? = null, cause: Throwable? = null) :
    CasambiException(message, cause)

/** An offline start was requested but the network has never been set up (nothing cached). */
class NetworkNotCachedException(message: String? = null) : NetworkUpdateException(message)

/** The cloud refused the session login. [status] is the HTTP status code. */
open class CloudAuthenticationException(val status: Int, message: String? = null) :
    CasambiException(message)

/** The cloud refused the network password (HTTP 401/403 on session login). */
class WrongPasswordException(status: Int, message: String? = null) :
    CloudAuthenticationException(status, message)

/** The network speaks a protocol version this module refuses to talk to. */
class UnsupportedProtocolVersionException(val version: Int, message: String? = null) :
    CasambiException(message)

/** The BLE peer did not follow the expected protocol. */
open class ProtocolException(message: String? = null, cause: Throwable? = null) :
    CasambiException(message, cause)

/** The Classic connection hash could not be read / was too short. */
class ClassicHandshakeException(message: String? = null) : ProtocolException(message)

/** The Evolution session-key authentication with the device failed (bad key, bad MAC, or no answer). */
class AuthenticationFailedException(message: String? = null, cause: Throwable? = null) :
    ProtocolException(message, cause)

/** An operation needs an established connection (or cached network) that is not there. */
class NotConnectedException(message: String? = null, cause: Throwable? = null) :
    CasambiException(message, cause)

/** The platform Bluetooth stack reported an error (connect, read, write, notify). */
class BluetoothException(message: String? = null, cause: Throwable? = null) :
    CasambiException(message, cause)
