package dev.privateassistant.app.voice

/**
 * Whisper writes what it hears that is not speech as a tag in brackets ("[ Silence ]", "[ Sound Effects ]",
 * "[ Music ]", "(laughs)"), and does so for silence and room noise (docs/SPEECH.md, "More recognisers, measured").
 * Those tags are no words of the speaker's, so they are taken out; what is left may be nothing, which the voice loop
 * treats as nothing heard.
 */
object WhisperText {
    private val TAG = Regex("""\[[^\]]*]|\([^)]*\)|\*[^*]*\*""")

    fun clean(text: String): String = text.replace(TAG, " ").replace(Regex("\\s+"), " ").trim()
}
