package dev.privateassistant.app.voice

/**
 * Whisper writes what it hears that is not speech as a tag in brackets ("[ Silence ]", "[ Sound Effects ]",
 * "(static)", "[BLANK_AUDIO]"), and does so for silence and room noise (docs/SPEECH.md, "More recognisers, measured"),
 * sometimes cut short ("[") or as a row of asterisks. Those are no words of the speaker's, so they are taken out; what is
 * left may be nothing, which the voice loop treats as nothing heard.
 */
object WhisperText {
    private val TAG = Regex("""\[[^\]]*]|\([^)]*\)|\*[^*]*\*""")

    /** A tag left open at the end: "[" or "(buzzer". */
    private val OPEN_TAG = Regex("""[\[(][^\])]*$""")

    fun clean(text: String): String {
        val left = text.replace(TAG, " ").replace(OPEN_TAG, " ").replace(Regex("\\s+"), " ").trim()
        // Marks with no word in them ("* * *", "...") are not speech either.
        return if (left.none { it.isLetterOrDigit() }) "" else left
    }
}
