package dev.privateassistant.app.voice

import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import java.io.File
import java.util.Locale

// The voice that speaks answers: a natural (Piper) voice made on the tablet, or one of Android's own voices.
// Chosen in Settings → Voice → Speech → Spoken answers (ui/SpokenAnswers.kt), spoken by Speaker.

/** The household's choice, kept in [AppSettings.spokenVoice] as its [key]. */
sealed interface VoiceChoice {
    val key: String

    /** A natural voice, by its model id in [ModelCatalog.naturalVoices]. */
    data class Natural(val modelId: String) : VoiceChoice {
        override val key get() = "$NATURAL$modelId"
    }

    /** One of Android's voices by its name, or [name] null for the engine's default. */
    data class Tablet(val name: String?) : VoiceChoice {
        override val key get() = if (name == null) TABLET else "$TABLET:$name"
    }

    companion object {
        private const val NATURAL = "natural:"
        private const val TABLET = "tablet"

        val BUNDLED = Natural(ModelCatalog.TTS.id)
        val TABLET_DEFAULT = Tablet(null)

        /**
         * Null for a key that is missing or not understood. A choice of Lessac, the bundled voice until it was
         * replaced ([ModelCatalog.RETIRED_BUNDLED_VOICE_ID]), is read as the bundled voice of today.
         */
        fun fromKey(key: String?): VoiceChoice? = when {
            key == null -> null
            key == TABLET -> TABLET_DEFAULT
            key.startsWith("$TABLET:") -> key.removePrefix("$TABLET:").takeIf { it.isNotBlank() }?.let { Tablet(it) }
            key.startsWith(NATURAL) -> key.removePrefix(NATURAL).takeIf { it.isNotBlank() }
                ?.let { if (it == ModelCatalog.RETIRED_BUNDLED_VOICE_ID) BUNDLED else Natural(it) }
            else -> null
        }
    }
}

/** The chosen voice; before one was picked in the list, the old "Natural voice" switch decides. */
val AppSettings.voiceChoice: VoiceChoice
    get() = VoiceChoice.fromKey(spokenVoice) ?: if (neuralVoice) VoiceChoice.BUNDLED else VoiceChoice.TABLET_DEFAULT

/** [choice] as the household's voice, with the old switch kept in step for an app that only knows it. */
fun AppSettings.withVoice(choice: VoiceChoice): AppSettings = copy(spokenVoice = choice.key, neuralVoice = choice is VoiceChoice.Natural)

/** What will actually speak, after the fallbacks. */
sealed interface SpeechRoute {
    data class Natural(val spec: ModelSpec, val dir: File) : SpeechRoute
    data class Tablet(val name: String?) : SpeechRoute
}

/**
 * Where [choice] is spoken. A natural voice that is not installed (removed, its download failed or not finished, or
 * no longer in the catalog) falls back to the bundled one, and without that to the tablet's default voice.
 */
fun speechRoute(choice: VoiceChoice, isReady: (ModelSpec) -> Boolean, path: (ModelSpec) -> File): SpeechRoute = when (choice) {
    is VoiceChoice.Tablet -> SpeechRoute.Tablet(choice.name)
    is VoiceChoice.Natural -> {
        val wanted = ModelCatalog.naturalVoices.firstOrNull { it.spec.id == choice.modelId }?.spec
        val spec = wanted?.takeIf(isReady) ?: ModelCatalog.TTS.takeIf(isReady)
        if (spec != null) SpeechRoute.Natural(spec, path(spec)) else SpeechRoute.Tablet(null)
    }
}

/** The answering voice in a few words, for Settings → Voice: "Cori", "Android's voice", "Android's GBA voice". */
fun SpeechRoute.shortLabel(): String = when (this) {
    is SpeechRoute.Natural -> ModelCatalog.naturalVoices.firstOrNull { it.spec == spec }?.displayName ?: spec.title
    is SpeechRoute.Tablet -> if (name == null) "Android's voice" else "Android's ${tabletVoiceShortName(name)} voice"
}

/** The peak level natural speech is played at ([levelled]): Lessac's own, the bundled voice until November 2026. */
const val LEVEL_PEAK = 0.7f

/** The most [levelled] amplifies, so a near-silent rendering is not turned into loud noise. */
private const val LEVEL_MAX_GAIN = 4f

/**
 * [samples] scaled to peak at [LEVEL_PEAK]. Piper voices come out at different levels (Cori peaks at 0.15–0.35, Lessac
 * at about 0.7), and a quiet voice is hard to hear over a kitchen at the same volume. Never more than four times louder;
 * silence stays silent.
 */
fun levelled(samples: FloatArray): FloatArray {
    var peak = 0f
    for (x in samples) peak = maxOf(peak, kotlin.math.abs(x))
    if (peak <= 0f) return samples
    val gain = minOf(LEVEL_PEAK / peak, LEVEL_MAX_GAIN)
    return FloatArray(samples.size) { samples[it] * gain }
}

/** Three speeds; sherpa-onnx's `speed` and Android's speech rate both take 1.0 as normal. */
enum class SpeakingSpeed(val rate: Float, val label: String) {
    SLOWER(0.85f, "Slower"),
    NORMAL(1.0f, "Normal"),
    FASTER(1.15f, "Faster"),
    ;

    companion object {
        fun of(rate: Float): SpeakingSpeed = entries.minBy { kotlin.math.abs(it.rate - rate) }
    }
}

/** "British English", "American English"; "English (Jamaica)" for a region without a common adjective here. */
fun englishAccent(locale: Locale): String {
    val adjective = when (locale.country.uppercase()) {
        "" -> return "English"
        "US" -> "American"
        "GB" -> "British"
        "AU" -> "Australian"
        "CA" -> "Canadian"
        "IE" -> "Irish"
        "IN" -> "Indian"
        "NZ" -> "New Zealand"
        "ZA" -> "South African"
        "NG" -> "Nigerian"
        "SG" -> "Singaporean"
        else -> return "English (${locale.getDisplayCountry(Locale.UK)})"
    }
    return "$adjective English"
}

/** "en-gb-x-gba-local" → "GBA", "en-US-language" → "standard"; any other name as it is. */
fun tabletVoiceShortName(name: String): String {
    Regex("^[a-z]{2,3}-[a-z]{2,3}-x-([a-z0-9]+)-(local|network)$", RegexOption.IGNORE_CASE).find(name)?.let { return it.groupValues[1].uppercase() }
    if (name.endsWith("-language", ignoreCase = true)) return "standard"
    return name
}

/**
 * One of Android's text-to-speech voices. [needsNetwork] (Voice.isNetworkConnectionRequired) means the engine sends
 * the text to a server to speak it; [installed] false (Engine.KEY_FEATURE_NOT_INSTALLED) means it is not on the
 * tablet yet. Neither is ever used.
 */
data class TabletVoice(
    val name: String,
    val locale: Locale,
    /** android.speech.tts.Voice.QUALITY_*: 100 very low … 500 very high. */
    val quality: Int,
    val needsNetwork: Boolean,
    val installed: Boolean = true,
) {
    /** "British English · GBA". */
    val title: String get() = "${englishAccent(locale)} · ${tabletVoiceShortName(name)}"

    val qualityWords: String
        get() = when {
            quality >= 500 -> "Very high quality"
            quality >= 400 -> "High quality"
            quality >= 300 -> "Normal quality"
            else -> "Low quality"
        }

    val usable: Boolean get() = !needsNetwork && installed
}

/**
 * Android's English voices that stay on the tablet ([offered], best first), and how many were left out because they
 * need the internet ([online]) or are not installed ([notInstalled]). [defaultName] is the engine's default voice.
 */
data class TabletVoices(val offered: List<TabletVoice>, val online: Int, val notInstalled: Int, val defaultName: String?) {
    /**
     * The voice to speak with for [wanted] (a name, or null for the default): it if offered, else the engine's
     * default if that is offered, else the best offered voice; null when none stays on the tablet.
     */
    fun pick(wanted: String?): TabletVoice? =
        offered.firstOrNull { it.name == wanted } ?: offered.firstOrNull { it.name == defaultName } ?: offered.firstOrNull()

    companion object {
        val NONE = TabletVoices(emptyList(), 0, 0, null)

        fun of(all: List<TabletVoice>, defaultName: String?): TabletVoices {
            val english = all.filter { it.locale.language == "en" }.distinctBy { it.name }
            val offered = english.filter { it.usable }
                .sortedWith(compareByDescending<TabletVoice> { it.quality }.thenBy { englishAccent(it.locale) }.thenBy { it.name })
            return TabletVoices(offered, english.count { it.needsNetwork }, english.count { !it.needsNetwork && !it.installed }, defaultName)
        }
    }
}
