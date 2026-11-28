package dev.privateassistant.app.voice

import dev.privateassistant.core.i18n.LanguagePack
import dev.privateassistant.core.i18n.Languages
import java.util.Locale

/**
 * Which recogniser turns the request after the wake phrase into text. Both run on the tablet: the
 * wake phrase and voice detection are always ours, and audio never leaves the device either way.
 */
enum class SpeechEngine(val key: String) {
    /** Android's on-device recogniser ([AndroidSpeech]); never the networked one. */
    ANDROID("android"),

    /** The bundled open-source Moonshine model ([Transcriber]). */
    MOONSHINE("moonshine"),
    ;

    companion object {
        /**
         * Android's, as it misheard fewer words than Moonshine Tiny and Base on the tablet, needs no download of
         * ours and no memory in this app; Moonshine stands in wherever it is missing. See docs/SPEECH.md.
         */
        val DEFAULT = ANDROID

        fun fromKey(key: String?): SpeechEngine = entries.firstOrNull { it.key == key } ?: DEFAULT

        /**
         * The engine for the next utterance: Android's only when chosen and its language pack is installed
         * (or the service cannot say). Meanwhile, and whenever Android fails on an utterance, Moonshine.
         */
        fun pick(chosen: SpeechEngine, onDevice: OnDeviceSpeech): SpeechEngine =
            if (chosen == ANDROID && onDevice.usable) ANDROID else MOONSHINE

        /**
         * The recogniser's language, from the household's language [pack] ([LanguagePack.recognizerTag]): the tablet's
         * own region if the tablet is set to that language, else the pack's tag. For English, the only pack so far:
         * the tablet's English, else US English.
         */
        fun language(locale: Locale = Locale.getDefault(), pack: LanguagePack = Languages.DEFAULT): String =
            pack.recognizerTag(locale)
    }
}

/** What the tablet's on-device recognition service can do for our language. */
enum class OnDeviceSpeech {
    /** Not asked yet: Moonshine until the service has answered. */
    CHECKING,

    /** No on-device recognition service on this tablet. */
    NOT_AVAILABLE,

    /** The service exists but does not offer the language. */
    NOT_SUPPORTED,

    /** Offered, but the language pack has to be downloaded first. */
    NEEDS_DOWNLOAD,

    /** The language pack download is scheduled or running. */
    DOWNLOADING,

    READY,

    /** The service does not report support (or has not answered yet); recognition is tried. */
    UNKNOWN,
    ;

    val usable: Boolean get() = this == READY || this == UNKNOWN

    companion object {
        /** From [android.speech.RecognitionSupport]'s lists. */
        fun of(language: String, installed: List<String>, pending: List<String>, supported: List<String>): OnDeviceSpeech {
            fun List<String>.has() = any { tag(it) == tag(language) }
            return when {
                installed.has() -> READY
                pending.has() -> DOWNLOADING
                supported.has() -> NEEDS_DOWNLOAD
                installed.isEmpty() && pending.isEmpty() && supported.isEmpty() -> UNKNOWN
                else -> NOT_SUPPORTED
            }
        }

        private fun tag(t: String) = t.trim().replace('_', '-').lowercase(Locale.ROOT)
    }
}
