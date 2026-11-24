package dev.privateassistant.app.data

import dev.privateassistant.core.HomeConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class AppSettings(
    val home: HomeConfig = HomeConfig(),
    /** Bluetooth address of the Casambi node used for setup; null until a network is added. */
    val casambiAddress: String? = null,
    val casambiName: String? = null,
    val tvHost: String? = null,
    val tvName: String? = null,
    val tvPaired: Boolean = false,
    val voiceEnabled: Boolean = false,
    val wakeWordEnabled: Boolean = true,
    /** Longer phrases are detected more reliably; "hey computer" scored 8 of 8 in testing where "hey home" scored 3 of 8. */
    val wakePhrase: String = "hey computer",
    /** 0.0 (triggers easily) – 1.0 (strict). */
    val wakeSensitivity: Float = 0.5f,
    val neuralVoice: Boolean = true,
    val llmUseGpu: Boolean = true,
    /** Overrides the catalog's download address for the language model. */
    val llmUrl: String? = null,
    /** True when the weather location was guessed from the time zone rather than measured or typed. */
    val locationApproximate: Boolean = false,
    val onboardingDone: Boolean = false,
    /** Dim to a clock-only screen when nobody has used the tablet for a while. */
    val ambientMode: Boolean = true,
    /** Apps shown as large tiles on the Apps screen, in order, as "package/activity". The rest stay under "All apps". */
    val favouriteApps: List<String> = emptyList(),
    /** A theme key, or "auto" for light in daylight and dark otherwise. Automatic is the default so the screen suits the room without anyone opening Settings. */
    val theme: String = "auto",
    /** The dark theme Automatic uses after dark: the last dark theme the household picked. */
    val nightTheme: String = "midnight",
    /** How many times a room card has been tapped; the "Tap to turn off" hint retires once the gesture is learnt. */
    val roomTaps: Int = 0,
    /** Salted PBKDF2 hash of the optional Settings PIN (see diag/Pin.kt); null when no PIN is set. The PIN itself is never stored. */
    val pinHash: String? = null,
    /** "owner/name" of the GitHub repository whose latest release "Check for updates" compares with. */
    val updateRepository: String = "feleir/privateassistant",
)

/** App settings as one JSON file. Small, human-readable and trivially backed up. */
class SettingsStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val value: AppSettings get() = _settings.value

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(AppSettings.serializer(), next))
        tmp.renameTo(file)
    }

    private fun load(): AppSettings = try {
        if (file.exists()) json.decodeFromString(AppSettings.serializer(), file.readText()) else AppSettings()
    } catch (e: Exception) {
        AppSettings()
    }
}

/** String key/value persistence for the drivers (network keys, certificates), one file per key. */
class FileKeyValueStore(private val dir: File) {
    init {
        dir.mkdirs()
    }

    private fun fileFor(key: String) = File(dir, key.replace(Regex("[^A-Za-z0-9._-]"), "_"))

    @Synchronized
    fun get(key: String): String? = fileFor(key).takeIf { it.exists() }?.readText()

    @Synchronized
    fun put(key: String, value: String?) {
        val f = fileFor(key)
        if (value == null) f.delete() else f.writeText(value)
    }
}
