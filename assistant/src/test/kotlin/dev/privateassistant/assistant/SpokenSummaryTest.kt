package dev.privateassistant.assistant

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The extractive answer: the summary's first one or two sentences, trimmed for speech (GeneralQuestions). */
class SpokenSummaryTest {
    @Test
    fun pronunciationGuidesAndOtherBracketsAreDropped() {
        val extract = "Lima (/ˈliːmə/ LEE-mə; Spanish pronunciation: [ˈlima]), originally founded as Ciudad de los Reyes " +
            "(City of the Kings), is the capital and largest city of Peru. It is located in the valleys of the Chillón, Rímac and Lurín rivers."
        assertEquals(
            "Lima, originally founded as Ciudad de los Reyes, is the capital and largest city of Peru.",
            SpokenSummary.trim(extract),
        )
    }

    @Test
    fun nestedBracketsGoToo() {
        assertEquals("Roux is a mixture of flour and fat.", SpokenSummary.trim("Roux (/ruː/ (listen)) is a mixture of flour and fat [1]."))
    }

    @Test
    fun aSecondShortSentenceIsKept() {
        assertEquals(
            "Umami is one of the five basic tastes. It is often described as savoury.",
            SpokenSummary.trim("Umami is one of the five basic tastes. It is often described as savoury. It was named by Kikunae Ikeda in 1908."),
        )
    }

    @Test
    fun aSecondSentenceThatMakesItTooLongIsLeftOut() {
        val first = "Gluten is a structural protein complex found in wheat and other related grains, including barley and rye."
        val second = "Bread made from wheat flour rises because gluten traps the carbon dioxide made by yeast as the dough proves in a warm place for an hour."
        assertEquals(first, SpokenSummary.trim("$first $second"))
    }

    @Test
    fun abbreviationsInitialsAndDecimalsDoNotEndASentence() {
        assertEquals(
            "St. Louis is a city in the U.S. state of Missouri, about 1.5 km from the river.",
            SpokenSummary.trim("St. Louis is a city in the U.S. state of Missouri, about 1.5 km from the river. Its population is large and growing fast every year in all the counties around it."),
        )
        assertEquals(
            "Harry Potter is a series of novels by J. K. Rowling.",
            SpokenSummary.trim("Harry Potter is a series of novels by J. K. Rowling. The novels follow Harry Potter, a young wizard, and his friends Hermione Granger and Ron Weasley at Hogwarts."),
        )
    }

    @Test
    fun anOverlongFirstSentenceIsCutAtAPause() {
        val extract = "The Australian Capital Territory is a landlocked federal territory of Australia containing the national capital " +
            "Canberra and some surrounding townships, and it is located in the south-east of the country and is an enclave within the state of New South Wales, " +
            "founded after federation as the seat of government for the new nation."
        val spoken = SpokenSummary.trim(extract)!!
        assertTrue(spoken.split(' ').size <= SpokenSummary.MAX_WORDS, spoken)
        assertEquals(
            "The Australian Capital Territory is a landlocked federal territory of Australia containing the national capital Canberra and some surrounding townships.",
            spoken,
        )
    }

    @Test
    fun anOverlongSentenceWithNoPauseIsCutAtAWord() {
        val extract = (1..60).joinToString(" ") { "word$it" } + "."
        val spoken = SpokenSummary.trim(extract)!!
        assertEquals(SpokenSummary.MAX_WORDS, spoken.split(' ').size)
        assertTrue(spoken.endsWith("."))
    }

    @Test
    fun aListOfMeaningsOrNothingIsNoAnswer() {
        assertNull(SpokenSummary.trim("Mercury may refer to:"))
        assertNull(SpokenSummary.trim("   "))
        assertNull(SpokenSummary.trim("(listen)"))
    }

    @Test
    fun spacingIsTidiedForTheVoice() {
        assertEquals("Paris is the capital of France.", SpokenSummary.trim("Paris  ( French: [paʁi] ) is the capital\nof France ."))
    }
}
