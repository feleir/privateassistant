package dev.privateassistant.app.voice

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.R
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.models.LanguageModels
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
 * no longer in the catalog) or not one of the language's ([LanguageModels.voices]) falls back to the language's
 * bundled one, and without that to the tablet's default voice.
 */
fun speechRoute(
    choice: VoiceChoice, isReady: (ModelSpec) -> Boolean, path: (ModelSpec) -> File, models: LanguageModels = LanguageModels.current,
): SpeechRoute = when (choice) {
    is VoiceChoice.Tablet -> SpeechRoute.Tablet(choice.name)
    is VoiceChoice.Natural -> {
        val wanted = models.voices.firstOrNull { it.spec.id == choice.modelId }?.spec
        val spec = wanted?.takeIf(isReady) ?: models.defaultVoice.spec.takeIf(isReady)
        if (spec != null) SpeechRoute.Natural(spec, path(spec)) else SpeechRoute.Tablet(null)
    }
}

/** The answering voice in a few words, for Settings → Voice: "Cori", "Android's voice", "Android's GBA voice". */
fun SpeechRoute.shortLabel(context: Context): String = when (this) {
    is SpeechRoute.Natural -> ModelCatalog.naturalVoices.firstOrNull { it.spec == spec }?.displayName ?: context.getString(spec.titleRes)
    is SpeechRoute.Tablet -> if (name == null) context.getString(R.string.spokenvoice_android) else context.getString(R.string.spokenvoice_android_named, tabletVoiceShortName(context, name))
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
fun levelled(samples: FloatArray): FloatArray = scaled(samples, peakOf(samples))

/**
 * One answer said in parts while it is written (a lookup, [SpeechQueue]), levelled as the same answer said whole
 * ([levelled]): the parts share one gain, set by the loudest part so far, rather than each part being scaled to the
 * peak on its own. A quiet sentence after a loud one stays as much quieter as it is in the whole answer, from the
 * loudest part on every part has exactly the whole answer's gain, and no part is played over [LEVEL_PEAK] (a louder
 * part lowers the gain from there on). One per answer, given its parts in the order they are played.
 */
class AnswerLevel {
    private var loudest = 0f

    /** [samples] (not changed: a part may be kept for later answers) at this answer's level so far. */
    fun of(samples: FloatArray): FloatArray {
        loudest = maxOf(loudest, peakOf(samples))
        return scaled(samples, loudest)
    }
}

private fun peakOf(samples: FloatArray): Float {
    var peak = 0f
    for (x in samples) peak = maxOf(peak, kotlin.math.abs(x))
    return peak
}

/** [samples] with the gain that brings [peak] to [LEVEL_PEAK], at most [LEVEL_MAX_GAIN]; silence stays silent. */
private fun scaled(samples: FloatArray, peak: Float): FloatArray {
    if (peak <= 0f) return samples
    val gain = minOf(LEVEL_PEAK / peak, LEVEL_MAX_GAIN)
    return FloatArray(samples.size) { samples[it] * gain }
}

/**
 * Seven speaking speeds, Normal in the middle. Both voices take the same number with 1.0 as normal: sherpa-onnx's
 * `speed` for a natural (Piper) voice (its length scale divided by it) and Android's `setSpeechRate` for a tablet
 * voice, for every part of a streamed answer too. Measured with Cori (docs/SPEECH.md, "Speaking speed"): recognised
 * about as well as at normal up to 1.5; at 1.7 the errors doubled, so the steps stop at 1.5.
 */
enum class SpeakingSpeed(val rate: Float, /** Its chip: "0.8×", "Normal". */ @StringRes val labelRes: Int, /** How it compares with normal. */ @StringRes val wordsRes: Int) {
    SLOWEST(0.8f, R.string.spokenvoice_speed_slowest, R.string.spokenvoice_speed_slowest_words),
    SLOWER(0.9f, R.string.spokenvoice_speed_slower, R.string.spokenvoice_speed_slower_words),
    NORMAL(1.0f, R.string.spokenvoice_speed_normal, R.string.spokenvoice_speed_normal_words),
    FASTER(1.1f, R.string.spokenvoice_speed_faster, R.string.spokenvoice_speed_faster_words),
    QUICK(1.2f, R.string.spokenvoice_speed_quick, R.string.spokenvoice_speed_quick_words),
    QUICKER(1.35f, R.string.spokenvoice_speed_quicker, R.string.spokenvoice_speed_quicker_words),
    FASTEST(1.5f, R.string.spokenvoice_speed_fastest, R.string.spokenvoice_speed_fastest_words),
    ;

    val label: String @Composable get() = stringResource(labelRes)
    val words: String @Composable get() = stringResource(wordsRes)

    companion object {
        /**
         * The step shown chosen for a saved [rate]: the nearest, and between two (the old 0.85 and 1.15) the one
         * nearer normal. The rate itself is not changed ([spoken]).
         */
        fun of(rate: Float): SpeakingSpeed {
            val r = spoken(rate)
            return entries.minWith(compareBy<SpeakingSpeed> { Math.round(kotlin.math.abs(it.rate - r) * 1000) }.thenBy { kotlin.math.abs(it.rate - 1f) })
        }

        /** What is spoken for a saved [rate]: as saved, within the steps' range; 1.0 for a value that is not a number. */
        fun spoken(rate: Float): Float = if (rate.isNaN()) 1.0f else rate.coerceIn(SLOWEST.rate, FASTEST.rate)
    }
}

/** "British English", "American English"; "English (Jamaica)" for a region without a common adjective here. */
fun englishAccent(context: Context, locale: Locale): String {
    val words = when (locale.country.uppercase()) {
        "" -> R.string.spokenvoice_accent_none
        "US" -> R.string.spokenvoice_accent_us
        "GB" -> R.string.spokenvoice_accent_gb
        "AU" -> R.string.spokenvoice_accent_au
        "CA" -> R.string.spokenvoice_accent_ca
        "IE" -> R.string.spokenvoice_accent_ie
        "IN" -> R.string.spokenvoice_accent_in
        "NZ" -> R.string.spokenvoice_accent_nz
        "ZA" -> R.string.spokenvoice_accent_za
        "NG" -> R.string.spokenvoice_accent_ng
        "SG" -> R.string.spokenvoice_accent_sg
        else -> return context.getString(R.string.spokenvoice_accent_other, locale.getDisplayCountry(Locale.UK))
    }
    return context.getString(words)
}

/** "en-gb-x-gba-local" → "GBA", "en-US-language" → "standard"; any other name as it is. */
fun tabletVoiceShortName(context: Context, name: String): String {
    Regex("^[a-z]{2,3}-[a-z]{2,3}-x-([a-z0-9]+)-(local|network)$", RegexOption.IGNORE_CASE).find(name)?.let { return it.groupValues[1].uppercase() }
    if (name.endsWith("-language", ignoreCase = true)) return context.getString(R.string.spokenvoice_standard)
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
    fun title(context: Context): String = context.getString(R.string.spokenvoice_tablet_voice_title, englishAccent(context, locale), tabletVoiceShortName(context, name))

    fun qualityWords(context: Context): String = context.getString(
        when {
            quality >= 500 -> R.string.spokenvoice_quality_very_high
            quality >= 400 -> R.string.spokenvoice_quality_high
            quality >= 300 -> R.string.spokenvoice_quality_normal
            else -> R.string.spokenvoice_quality_low
        },
    )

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

        /** Best first; voices as good as each other by their accent's name ([englishAccent], in [context]'s words), then by name. */
        fun of(context: Context, all: List<TabletVoice>, defaultName: String?): TabletVoices {
            val english = all.filter { it.locale.language == "en" }.distinctBy { it.name }
            val offered = english.filter { it.usable }
                .sortedWith(compareByDescending<TabletVoice> { it.quality }.thenBy { englishAccent(context, it.locale) }.thenBy { it.name })
            return TabletVoices(offered, english.count { it.needsNetwork }, english.count { !it.needsNetwork && !it.installed }, defaultName)
        }
    }
}
