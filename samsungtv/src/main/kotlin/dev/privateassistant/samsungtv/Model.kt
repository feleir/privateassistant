package dev.privateassistant.samsungtv

import java.io.IOException

/** Base class of the errors raised by this module. */
sealed class SamsungTvException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Nothing answered (wrong address, TV off or in standby, port closed). Nothing was sent to the TV. */
class SamsungUnreachableException(message: String, cause: Throwable? = null) : SamsungTvException(message, cause)

/**
 * The TV does not let this tablet send keys: never paired, the owner chose Deny, or the TV forgot the token and is
 * asking again on screen. Nothing was sent; pair again ([SamsungTvRemote.pair]).
 */
class SamsungNotAllowedException(message: String, cause: Throwable? = null) : SamsungTvException(message, cause)

/** The TV answered something unexpected, or the connection broke after keys had started to go out. */
class SamsungProtocolException(message: String, cause: Throwable? = null) : SamsungTvException(message, cause)

/** The remote's keys this app sends. Power is not here: the box's HDMI-CEC already switches the TV (docs/TV.md). */
enum class SamsungKey(val code: String) {
    VOLUME_UP("KEY_VOLUP"),
    VOLUME_DOWN("KEY_VOLDOWN"),
    MUTE("KEY_MUTE"),
}

/** Ports and timeouts. The defaults are the household's Q60AA (Tizen 2021). */
data class SamsungTvConfig(
    /** The remote-control WebSocket: `wss://` on 8002 for a TV with `TokenAuthSupport`, `ws://` on 8001 without. */
    val remotePort: Int = 8002,
    val secure: Boolean = true,
    /** `GET /api/v2/` answers the TV's name and model, without pairing. */
    val infoPort: Int = 8001,
    /** UPnP RenderingControl (`/upnp/control/RenderingControl1`), without pairing. */
    val upnpPort: Int = 9197,
    val connectTimeoutMillis: Int = 3_000,
    /**
     * With a token the TV accepts, `ms.channel.connect` comes at once. No answer by then means the TV is asking on
     * screen, which a key press should not wait for.
     */
    val answerTimeoutMillis: Int = 4_000,
    /** Between keys of one burst: the TV drops clicks that come too close together. */
    val keyGapMillis: Long = 250,
    val upnpTimeoutMillis: Int = 2_000,
)
