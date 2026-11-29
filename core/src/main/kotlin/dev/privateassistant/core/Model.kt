package dev.privateassistant.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * The household's measures, one choice for the whole app (Settings → Display → Units). [cupMl] is what "cup" means;
 * temperatures, weights and volumes are answered in this system unless the user names another unit.
 */
enum class MeasurementSystem(val cupMl: Double) {
    /** The metric (UK, Australian) cup; grams and kilograms; degrees Celsius. */
    METRIC(250.0),
    /** The US legal cup; ounces and pounds; degrees Fahrenheit. */
    US(240.0),
}

enum class DeviceKind { LIGHT, LIGHT_GROUP, SCENE, TV }

enum class Capability { ON_OFF, DIM, COLOR_TEMP, COLOR, ACTIVATE, MEDIA_REMOTE, VOLUME, APP_LAUNCH, TEXT_INPUT }

/** Last state a device reported. Null fields mean "not applicable or not yet known". */
data class DeviceState(
    val online: Boolean = true,
    val on: Boolean? = null,
    /** Brightness, 0.0–1.0. */
    val level: Float? = null,
    val colorTempK: Int? = null,
    /** 0xRRGGBB. */
    val rgb: Int? = null,
    val currentApp: String? = null,
    /** Volume, 0.0–1.0. */
    val volume: Float? = null,
    val muted: Boolean? = null,
    /** What the TV's media is doing, when the TV's debugging link reads it (docs/TV.md); null means not known. */
    val playback: Playback? = null,
    /** The title of what plays, when the app gives one (many don't). */
    val mediaTitle: String? = null,
    /** The app [playback] is about, by its household name: usually [currentApp], or music playing behind the home screen. */
    val mediaApp: String? = null,
    /** Whether that app offers stop at all; null when not known. Some (YouTube, Netflix) only pause. */
    val mediaCanStop: Boolean? = null,
)

/** A TV's playback state. Unknown is a null [DeviceState.playback], never one of these. */
enum class Playback {
    PLAYING, PAUSED,
    /** Nothing is playing in the app that is open (after Stop, or before anything was started). */
    STOPPED,
    /** About to play: loading, connecting or skipping. */
    BUFFERING,
    ;

    /** Playing or about to: what the Pause button and "it's already playing" are about. */
    val isPlaying: Boolean get() = this == PLAYING || this == BUFFERING
}

data class Device(
    /** Globally unique and stable, prefixed with the driver id, e.g. `casambi:unit:12`. */
    val id: String,
    val name: String,
    val kind: DeviceKind,
    val capabilities: Set<Capability>,
    val state: DeviceState = DeviceState(),
    val room: String? = null,
    val colorTempRangeK: IntRange? = null,
    /** Ids of the devices a group contains, when the driver knows them. */
    val memberIds: List<String> = emptyList(),
) {
    val isLight: Boolean get() = kind == DeviceKind.LIGHT || kind == DeviceKind.LIGHT_GROUP
    fun can(capability: Capability): Boolean = capability in capabilities
}

enum class TvKey {
    UP, DOWN, LEFT, RIGHT, OK, BACK, HOME, MENU, POWER, SETTINGS, SEARCH,
    VOLUME_UP, VOLUME_DOWN, MUTE,
    PLAY_PAUSE, PLAY, PAUSE, STOP, NEXT, PREVIOUS, REWIND, FAST_FORWARD,
    CHANNEL_UP, CHANNEL_DOWN,
}

sealed interface Command {
    data class SetPower(val on: Boolean) : Command
    data object Toggle : Command
    /** Absolute brightness, 0.0–1.0. A level above zero also turns the light on. */
    data class SetLevel(val level: Float) : Command
    /** Relative brightness change, -1.0–1.0. */
    data class AdjustLevel(val delta: Float) : Command
    data class SetColorTemp(val kelvin: Int) : Command
    data class SetColor(val rgb: Int) : Command
    /** Activate a scene. */
    data object Activate : Command
    data class PressKey(val key: TvKey, val longPress: Boolean = false) : Command
    /** [app] is a package name (what [TvAppTool] sends), a deep link, or an app's name. */
    data class LaunchApp(val app: String) : Command
    data class SetVolume(val level: Float) : Command
    data class AdjustVolume(val steps: Int) : Command
    data class TypeText(val text: String) : Command

    /**
     * Search on the TV by typing, over the remote protocol only (docs/TV.md, "Search on the TV"): the SEARCH key, then,
     * once the TV reports a focused text field, [query] typed into it and Enter. With an app in front that has its own
     * search, the key may open that one. The driver throws a [CommandException] when no field takes focus in time.
     */
    data class SearchTv(val query: String) : Command
}

enum class DriverStatus { NOT_CONFIGURED, CONNECTING, CONNECTED, DISCONNECTED, ERROR }

class CommandException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** User-editable settings that are independent of any one driver. */
@Serializable
data class HomeConfig(
    /**
     * The household's language, one per tablet (docs/ADDING-A-LANGUAGE.md §1 and §2.2): a BCP 47 tag ("en", "es-ES") naming a
     * [dev.privateassistant.core.i18n.LanguagePack]; read it with [dev.privateassistant.core.i18n.Languages.of]. A
     * tag with no pack in this version is kept as saved and read as English. English is the only pack so far, and
     * Settings does not offer the choice yet (phase 1.2).
     */
    val language: String = dev.privateassistant.core.i18n.Languages.DEFAULT_TAG,
    /** Room this tablet lives in; "the lights" with no target means this room when set. */
    val defaultRoom: String? = null,
    /**
     * Device id → room name chosen by the user. It replaces whatever room the driver reports
     * (for Casambi, the first group holding the light); a blank name means "in no room".
     * Devices without an entry keep the driver's room, so a home nobody has edited looks as Casambi has it.
     */
    val rooms: Map<String, String> = emptyMap(),
    /** Device id → extra spoken names. */
    val aliases: Map<String, List<String>> = emptyMap(),
    /** Devices removed everywhere: from Home, the voice assistant, routines and "all lights off". The app does not offer this; see [hiddenOnHome]. */
    val hiddenDeviceIds: Set<String> = emptySet(),
    /** Lights left off the Home cards (and the idle screen). They still answer to voice and routines and are switched by "All lights off". */
    val hiddenOnHome: Set<String> = emptySet(),
    /** Room name → icon key chosen by the user; rooms without an entry get one guessed from their name. */
    val roomIcons: Map<String, String> = emptyMap(),
    val locationName: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /**
     * The household's measures ([measurement]): false for metric (the default), true for US. It replaced the
     * weather's "Fahrenheit" switch, so a tablet that had Fahrenheit on reads as US measures.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @JsonNames("useFahrenheit")
    val usMeasures: Boolean = false,
    /** Feed addresses for "the news": one picked from [NewsFeeds] or typed in Settings → Advanced → News feed. */
    val newsFeeds: List<String> = listOf(NewsFeeds.DEFAULT.url),
    /** The TV's apps as the household knows them, see [TvApps]. Their names are what voice and the remote use. */
    val tvApps: List<TvApp> = emptyList(),
) {
    /** Metric or US: the weather's degrees, and what "cup" means and which units answer in the kitchen tools. */
    val measurement: MeasurementSystem get() = if (usMeasures) MeasurementSystem.US else MeasurementSystem.METRIC

    /** The room [device] is in once [rooms] is applied to what its driver reported; null for no room. */
    fun roomOf(device: Device): String? = rooms[device.id]?.takeIf { it.isNotBlank() } ?: device.room.takeIf { device.id !in rooms }

    /** The drivers' devices as everyone else sees them: [hiddenDeviceIds] removed and [rooms] applied. */
    fun applyTo(devices: List<Device>): List<Device> =
        devices.filterNot { it.id in hiddenDeviceIds }.map { d -> if (d.id in rooms) d.copy(room = roomOf(d)) else d }
}
