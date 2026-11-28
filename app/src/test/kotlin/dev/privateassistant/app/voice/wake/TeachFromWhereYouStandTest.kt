package dev.privateassistant.app.voice.wake

import dev.privateassistant.app.voice.CuedRecorder
import dev.privateassistant.app.voice.FakeCues
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Teaching from where you stand: [TeachFlow]'s steps run hands-free by [CuedRecorder] through [CuedTeachScript]. The
 * takes reach scoring ([WakeTeacher] hands `takes()` and `others()` to `WakeTraining.analyse`) exactly as tap-then-say
 * gives them.
 */
class TeachFromWhereYouStandTest {
    private fun clip(seconds: Float, n: Int) = FloatArray((seconds * 16_000).toInt()) { n / 1000f }

    @Test
    fun twelveTakesOfThePhraseThenTheSameThreeOtherClips() {
        val flow = TeachFlow("hey computer", takes = WakeTraining.TAKES_HANDS_FREE)
        assertEquals(12, WakeTraining.TAKES_HANDS_FREE)
        assertEquals(15, flow.steps.size)
        assertEquals("1 of 12", flow.progress)
        assertEquals("Now say just “Computer”", flow.steps[12].prompt)
        assertEquals(12, flow.takesWanted)
    }

    /** The same clips, said hands-free or each after a tap, give scoring the same lists, sample for sample. */
    @Test
    fun everyTakeIsPassedToScoringAsATapWouldPassIt() = runTest {
        val clips = List(12) { clip(1.2f, it + 1) } + listOf(clip(0.8f, 50), clip(1.6f, 51), clip(2.5f, 52))

        val tapped = TeachFlow("hey computer", takes = 12)
        for (c in clips) tapped.record(c)

        val away = TeachFlow("hey computer", takes = 12)
        CuedRecorder(FakeCues(clips, now = { currentTime })).run(CuedTeachScript(away) { false })

        assertTrue(away.done)
        assertEquals(tapped.takes().size, away.takes().size)
        assertEquals(tapped.others().size, away.others().size)
        for (i in clips.indices.take(12)) assertSame(tapped.takes()[i], away.takes()[i])
        for (i in 0 until 3) assertSame(tapped.others()[i], away.others()[i])
        assertEquals(12, away.takesHeard)
    }

    /** Nothing heard twice: the take is given up, scoring gets the others, and the summary says 11 of 12 were heard. */
    @Test
    fun aTakeWithNothingInItTwiceIsLeftOutAndCounted() = runTest {
        val clips = listOf<FloatArray?>(clip(1f, 1), null, null) + List(11) { clip(1f, it + 2) } + listOf(clip(1f, 50), clip(1f, 51), clip(1f, 52))
        val cues = FakeCues(clips, now = { currentTime })
        val flow = TeachFlow("hey computer", takes = 12)
        val summary = CuedRecorder(cues).run(CuedTeachScript(flow) { false })
        assertTrue(flow.done)
        assertEquals(11, flow.takes().size)
        assertEquals(11, flow.takesHeard)
        assertEquals(3, flow.others().size)
        assertEquals(1, summary.givenUp)
        // The hint is the hands-free one, said once.
        assertEquals(listOf("hint I didn't hear anything. Once more, a little louder."), cues.log.filter { it.startsWith("hint") })
    }

    /** "Computer" heard as the whole phrase (the TV, or the phrase said out of turn): asked again once, then left out. */
    @Test
    fun aNegativeHeardAsThePhraseIsAskedForOnceMoreThenLeftOut() = runTest {
        val clips = List(12) { clip(1f, it + 1) } + listOf(clip(1f, 50), clip(1f, 50), clip(1f, 51), clip(1f, 52))
        val cues = FakeCues(clips, now = { currentTime })
        val flow = TeachFlow("hey computer", takes = 12)
        CuedRecorder(cues).run(CuedTeachScript(flow) { audio -> audio[0] == 50 / 1000f })
        assertTrue(flow.done)
        assertEquals(12, flow.takes().size)
        assertEquals(2, flow.others().size)
        assertEquals(listOf("hint That sounded like “Hey computer”. Say just “Computer”."), cues.log.filter { it.startsWith("hint") })
    }

    /** As tap-then-say: a "take" of the phrase over 4 s is asked for again. */
    @Test
    fun aTakeFarLongerThanThePhraseIsAskedForAgain() = runTest {
        val flow = TeachFlow("hey computer", takes = 12)
        val script = CuedTeachScript(flow) { false }
        assertEquals("That was longer than “Hey computer”. Say just the phrase.", script.take(clip(4.5f, 1)))
        assertEquals("1 of 12", flow.progress)
        assertEquals(null, script.take(clip(1.2f, 1)))
        assertEquals("2 of 12", flow.progress)
    }
}
