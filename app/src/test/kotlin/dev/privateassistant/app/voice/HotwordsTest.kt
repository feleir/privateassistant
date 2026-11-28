package dev.privateassistant.app.voice

import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.HomeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The home's names as sherpa-onnx hotwords for the zipformer recogniser (docs/SPEECH.md, "More recognisers, measured"). */
class HotwordsTest {
    @Test
    fun namesAreWrittenInTheModelsOwnLetters() {
        assertEquals(
            listOf("KITCHEN", "DISNEY PLUS", "HBO MAX", "TO DO LIST", "SALT AND PEPPER", "DON'T DISTURB"),
            Hotwords.lines(listOf("Kitchen", "Disney+", "HBO  Max", "To-do list", "Salt & Pepper", "Don’t disturb")),
        )
    }

    @Test
    fun whatTheModelCannotSpellIsLeftOutAndRepeatsOnce() {
        // Digits and letters outside A-Z have no tokens in the GigaSpeech model; "/" separates hotwords in a stream.
        assertEquals(listOf("LAMP", "A B"), Hotwords.lines(listOf("Lamp", "lamp", "Room 2", "Café", "", "  ", "a/b")))
    }

    @Test
    fun onlyTheHomesNamesNotTheCommandWords() {
        val hints = SpeechHints.build(SampleHome.devices, HomeConfig(), routines = listOf("Good morning"), lists = listOf("shopping list"))
        val words = Hotwords.names(hints, commandWords = SpeechHints.COMMAND_WORDS)
        assertTrue(words.isNotEmpty())
        for (w in SpeechHints.COMMAND_WORDS) assertFalse(w, words.any { it.equals(w, ignoreCase = true) })
        assertTrue("NETFLIX" in Hotwords.lines(words))
    }

    @Test
    fun aStreamTakesThemSeparatedBySlashes() {
        assertEquals("KITCHEN/DISNEY PLUS", Hotwords.stream(listOf("Kitchen", "Disney+")))
        assertEquals("", Hotwords.stream(emptyList()))
        // 300 different names in letters only ("name bc" for 12): at most MAX are kept.
        val many = (1..300).map { n -> "name " + n.toString().map { 'a' + (it - '0') }.joinToString("") }
        assertEquals(Hotwords.MAX, Hotwords.lines(many).size)
    }

    @Test
    fun theZipformersCapitalsBecomeASentence() {
        assertEquals("Turn on the kitchen lights", Hotwords.sentence("TURN ON THE KITCHEN LIGHTS"))
        assertEquals("Open netflix", Hotwords.sentence(" OPEN NETFLIX "))
        assertEquals("", Hotwords.sentence(""))
    }
}
