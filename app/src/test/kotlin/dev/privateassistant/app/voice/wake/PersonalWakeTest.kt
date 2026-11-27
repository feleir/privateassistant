package dev.privateassistant.app.voice.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalWakeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val standard = "▁HE Y ▁COMP U TER"

    // ---- Calibration: thresholds from the scores of the user's own takes ----

    @Test
    fun aSingleLineSitsMidwayBetweenTheLoudestNegativeAndTheWeakestTake() {
        val r = WakeCalibration.calibrate(pos = listOf(listOf(0.3f, 0.2f, 0.4f)), neg = listOf(listOf(0f, 0.04f)))
        assertEquals(0.12f, r.thresholds[0]!!, 1e-4f)
        assertEquals(3, r.caught)
        assertTrue(r.givenUp.isEmpty())
    }

    @Test
    fun quietNegativesDoNotPullTheBarBelowTheFloorUnlessATakeNeedsIt() {
        // Nothing negative scored at all: midway (0.048) is below the floor, and the weakest take clears the floor.
        val easy = WakeCalibration.calibrate(listOf(listOf(0.096f, 0.5f)), listOf(listOf(0f)))
        assertEquals(WakeCalibration.T_MIN, easy.thresholds[0]!!, 1e-4f)
        // A take at 0.085 would miss the floor: the bar stops a margin below that take instead.
        val weak = WakeCalibration.calibrate(listOf(listOf(0.085f, 0.5f)), listOf(listOf(0f)))
        assertEquals(0.045f, weak.thresholds[0]!!, 1e-4f)
    }

    @Test
    fun aTakeTooCloseToANegativeIsGivenUpRatherThanLoweringTheBarOntoIt() {
        val r = WakeCalibration.calibrate(listOf(listOf(0.3f, 0.05f)), listOf(listOf(0.02f)))
        assertEquals(setOf(1), r.givenUp)
        assertEquals(1, r.caught)
        assertEquals(0.16f, r.thresholds[0]!!, 1e-4f)
    }

    @Test
    fun eachTakeIsOwnedByTheSpellingThatSeparatesItBest() {
        val r = WakeCalibration.calibrate(
            pos = listOf(
                listOf(0.40f, 0.00f, 0.00f), // the standard spelling catches only the first take
                listOf(0.00f, 0.60f, 0.40f), // the way this user says it catches the others
            ),
            neg = listOf(listOf(0f), listOf(0.20f)),
        )
        assertEquals(0.20f, r.thresholds[0]!!, 1e-4f)
        assertEquals(0.30f, r.thresholds[1]!!, 1e-4f)
        assertEquals(3, r.caught)
    }

    /**
     * At the wide beam a personal spelling with a low bar wakes on the user's own "computer" sentences (docs/WAKE-WORD.md,
     * A6: 0.16 woke on 12 of 56), so none is kept below the standard spelling's default; its takes are given up instead.
     */
    @Test
    fun aPersonalSpellingNeverGetsABarBelowTheStandardDefault() {
        val r = WakeCalibration.calibrate(
            pos = listOf(
                listOf(0.40f, 0.00f, 0.00f),
                listOf(0.00f, 0.32f, 0.30f), // separated, but only at about 0.16
            ),
            neg = listOf(listOf(0f), listOf(0f)),
        )
        assertFalse(1 in r.thresholds)
        assertEquals(1, r.caught)
        assertEquals(setOf(1, 2), r.givenUp)
        assertEquals(0.20f, r.thresholds[0]!!, 1e-4f)
    }

    @Test
    fun aKeptSpellingsBarComesFromEveryTakeItCatchesSafelyNotOnlyTheOnesItCatchesBest() {
        // The second take is the user's own spelling's (0.6 beats 0.2), but the standard spelling still separates it
        // safely: its bar is set low enough to catch it too, so the two spellings back each other up.
        val r = WakeCalibration.calibrate(
            pos = listOf(listOf(0.40f, 0.20f), listOf(0.00f, 0.60f)),
            neg = listOf(listOf(0f), listOf(0f)),
        )
        assertEquals(0.10f, r.thresholds[0]!!, 1e-4f)
        assertEquals(0.30f, r.thresholds[1]!!, 1e-4f)
    }

    @Test
    fun theStandardSpellingStaysAtTheDefaultWhenNoTakeNeedsItAndUnusedSpellingsAreDropped() {
        val r = WakeCalibration.calibrate(
            pos = listOf(listOf(0f, 0f), listOf(0.5f, 0.6f), listOf(0.2f, 0.1f)),
            neg = listOf(listOf(0f), listOf(0f), listOf(0f)),
        )
        assertTrue(r.thresholds.containsKey(0))
        assertNull(r.thresholds[0])
        assertTrue(1 in r.thresholds)
        assertFalse(2 in r.thresholds)
    }

    @Test
    fun theBarNeverGoesAboveTheCeiling() {
        val r = WakeCalibration.calibrate(listOf(listOf(0.95f, 0.98f)), listOf(listOf(0.5f)))
        assertEquals(WakeCalibration.T_MAX, r.thresholds[0]!!, 1e-4f)
    }

    // ---- Spellings: how the model heard the takes ----

    @Test
    fun aSpellingCountsOnceAndOnlyWhenHeardInTwoTakes() {
        val heard = listOf(
            listOf("▁YOU ▁COMP U TER", "▁YOU ▁COMP U TER"), // greedy and beam agree: still one take
            listOf("▁YOU ▁COMP U TER", "▁ Y ET ▁COMP U TER"),
            listOf("▁ Y ET ▁COMP U TER", standard),
            listOf("▁THE ▁A G O ▁IMP U TER", "▁THE ▁A G O ▁IMP U TER"),
            listOf(standard, standard),
        )
        assertEquals(listOf("▁YOU ▁COMP U TER", "▁ Y ET ▁COMP U TER"), WakeVariants.choose(heard, standard))
    }

    @Test
    fun spellingsShorterThanThreePiecesOrBlankAreNotUsed() {
        val heard = listOf(listOf("▁COMP UTER", ""), listOf("▁COMP UTER", "  "), listOf("▁HE Y ▁COMP", "▁HE Y ▁COMP"), listOf("▁HE Y ▁COMP"))
        assertEquals(listOf("▁HE Y ▁COMP"), WakeVariants.choose(heard, standard))
    }

    @Test
    fun recognisedPiecesAreTurnedBackIntoKeywordPieces() {
        // The recogniser spells the word-start mark as a space; a lone mark stays a piece of its own.
        assertEquals("▁HE Y ▁ N IGHT", WakeVariants.fromRecognised(arrayOf(" HE", "Y", " ", "N", "IGHT")))
        assertEquals("", WakeVariants.fromRecognised(emptyArray()))
    }

    // ---- The keyword file the detector reads ----

    @Test
    fun withoutAPersonalProfileTheFileIsTodaysOneLine() {
        assertEquals("▁HE Y ▁COMP U TER #0.2500 @wake\n", WakeKeywords.file(standard, sensitivity = 0.5f, personal = null))
        // A very short phrase gets a lower bar, as before.
        assertEquals("▁HE Y ▁HOME #0.1000 @wake\n", WakeKeywords.file("▁HE Y ▁HOME", sensitivity = 0.5f, personal = null))
        assertEquals(0.05f, WakeKeywords.defaultThreshold(0f, pieces = 5), 1e-5f)
        assertEquals(0.45f, WakeKeywords.defaultThreshold(1f, pieces = 5), 1e-5f)
    }

    private fun profile(phrase: String = "hey computer", tokens: String = standard) = PersonalWake(
        phrase = phrase,
        standardTokens = tokens,
        lines = listOf(WakeLine(standard, null), WakeLine("▁YOU ▁COMP U TER", 0.30f), WakeLine("▁ Y ET ▁COMP U TER", 0.20f)),
        takes = 6,
        caught = 6,
        madeAtMillis = 1L,
        beam = WakeKeywords.BEAM,
    )

    @Test
    fun aPersonalProfileAddsTheUsersSpellingsUnderTheSameName() {
        val text = WakeKeywords.file(standard, sensitivity = 0.5f, personal = profile())
        assertEquals(
            "▁HE Y ▁COMP U TER #0.2500 @wake\n▁YOU ▁COMP U TER #0.3000 @wake\n▁ Y ET ▁COMP U TER #0.2000 @wake\n",
            text,
        )
    }

    @Test
    fun theSensitivitySliderMovesEveryCalibratedBarAroundItsValue() {
        val strict = WakeKeywords.file(standard, sensitivity = 1f, personal = profile())
        val easy = WakeKeywords.file(standard, sensitivity = 0f, personal = profile())
        assertTrue(strict, strict.contains("▁YOU ▁COMP U TER #0.4500 @wake"))
        assertTrue(easy, easy.contains("▁YOU ▁COMP U TER #0.1500 @wake"))
        // The standard spelling, at the default, follows the slider exactly as without a profile.
        assertTrue(strict, strict.startsWith("▁HE Y ▁COMP U TER #0.4500 @wake"))
        assertTrue(easy, easy.startsWith("▁HE Y ▁COMP U TER #0.0500 @wake"))
    }

    @Test
    fun oneUsersTakesCanLowerTheStandardBarButNeverRaiseItForTheRestOfTheHousehold() {
        fun withStandard(t: Float) = profile().copy(lines = listOf(WakeLine(standard, t)))
        assertEquals("▁HE Y ▁COMP U TER #0.1200 @wake\n", WakeKeywords.file(standard, 0.5f, withStandard(0.12f)))
        assertEquals("▁HE Y ▁COMP U TER #0.2500 @wake\n", WakeKeywords.file(standard, 0.5f, withStandard(0.40f)))
    }

    /**
     * A profile taught before the wider beam (saved without the field, so at 4) had its bars measured where the search was
     * narrower: it is not listened with, and the page asks for teaching again (TeachWake), until it is.
     */
    @Test
    fun aProfileTaughtAtTheOldBeamIsNotListenedWith() {
        val old = profile().copy(beam = 4)
        assertFalse(old.current)
        assertEquals("▁HE Y ▁COMP U TER #0.2500 @wake\n", WakeKeywords.file(standard, sensitivity = 0.5f, personal = old))
        // What the tablet holds today reads as such: the field is missing from its file.
        val json = """{"phrase":"hey computer","standardTokens":"$standard","lines":[{"tokens":"$standard","threshold":0.2},""" +
            """{"tokens":"▁TAKE ▁COMP U TER","threshold":0.3717}],"takes":12,"caught":12,"madeAtMillis":1}"""
        val dir = tmp.newFolder("old")
        java.io.File(dir, "personal.json").writeText(json)
        val loaded = PersonalWakeStore(dir).load()!!
        assertEquals(4, loaded.beam)
        assertFalse(loaded.current)
        assertTrue(profile().current)
    }

    @Test
    fun changingTheWakePhraseInvalidatesThePersonalProfile() {
        val p = profile()
        assertTrue(p.appliesTo("hey computer", standard))
        assertFalse(p.appliesTo("hey jarvis", "▁HE Y ▁JAR VI S"))
        // The phrase spelt the same but split differently (a new model) is stale too.
        assertFalse(p.appliesTo("hey computer", "▁HEY ▁COMPUTER"))
        assertEquals(
            "▁HE Y ▁JAR VI S #0.2500 @wake\n",
            WakeKeywords.file("▁HE Y ▁JAR VI S", sensitivity = 0.5f, personal = p.takeIf { it.appliesTo("hey jarvis", "▁HE Y ▁JAR VI S") }),
        )
    }

    // ---- Storage on the tablet ----

    @Test
    fun theProfileIsSavedReadBackAndForgotten() {
        val store = PersonalWakeStore(tmp.newFolder("wake"))
        assertNull(store.load())
        store.save(profile())
        assertEquals(profile(), store.load())
        store.reset()
        assertNull(store.load())
    }

    @Test
    fun recordingsAreKeptOnlyWhenAskedAndDeleteRemovesEveryOne() {
        val dir = tmp.newFolder("wake")
        val store = PersonalWakeStore(dir)
        val take = FloatArray(1600) { if (it % 2 == 0) 0.25f else -0.5f }
        assertFalse(store.hasRecordings)
        store.keepRecordings(listOf(take, take), listOf(take))
        assertTrue(store.hasRecordings)
        val (pos, neg) = store.recordings()
        assertEquals(2, pos.size)
        assertEquals(1, neg.size)
        assertEquals(0.25f, pos[0][0], 1e-3f)
        assertEquals(-0.5f, pos[0][1], 1e-3f)
        store.deleteRecordings()
        assertFalse(store.hasRecordings)
        assertTrue(dir.walkTopDown().none { it.isFile && it.extension == "pcm" })
    }

    @Test
    fun aProfileForAnotherPhraseIsDeletedWithItsRecordingsWhenTheDetectorStarts() {
        val store = PersonalWakeStore(tmp.newFolder("wake"))
        store.save(profile())
        store.keepRecordings(listOf(FloatArray(16)), emptyList())
        assertEquals(profile(), store.forPhrase("hey computer", standard))
        assertTrue(store.hasRecordings)
        assertNull(store.forPhrase("hey jarvis", "▁HE Y ▁JAR VI S"))
        assertNull(store.load())
        assertFalse(store.hasRecordings)
    }

    @Test
    fun aDamagedProfileFileReadsAsNoProfile() {
        val dir = tmp.newFolder("wake")
        java.io.File(dir, "personal.json").writeText("{not json")
        assertNull(PersonalWakeStore(dir).load())
    }

    // ---- From takes to a profile ----

    @Test
    fun theHighestFiringBarIsFoundByHalving() {
        assertEquals(0.37f, WakeCalibration.highest { it <= 0.37f }, 0.01f)
        assertEquals(0f, WakeCalibration.highest { false }, 0f)
        // Firing at every bar the search tries.
        assertEquals(1f, WakeCalibration.highest { true }, 0.01f)
    }

    /** A wake model where each clip (identified by its first sample) has a fixed spelling and score per line. */
    private class FakeModel(val heard: Map<Float, List<String>>, val scores: Map<Pair<Float, String>, Float>) : WakeModel {
        var runs = 0
        override fun heard(audio: FloatArray) = heard[audio[0]].orEmpty()
        override fun fires(audio: FloatArray, tokens: String, threshold: Float): Boolean {
            runs++
            return (scores[audio[0] to tokens] ?: 0f) >= threshold
        }
    }

    private fun clip(id: Float) = FloatArray(10) { id }

    @Test
    fun takesTheModelHearsDifferentlyBecomeExtraSpellings() {
        val mine = "▁YOU ▁COMP U TER"
        val takes = (1..6).map { clip(it.toFloat()) }
        val talk = listOf(clip(100f), clip(101f))
        val model = FakeModel(
            heard = (1..6).associate { it.toFloat() to listOf(mine, mine) },
            scores = (1..6).associate { (it.toFloat() to mine) to 0.5f } + mapOf((100f to mine) to 0.1f),
        )
        val outcome = WakeTraining.analyse(model, "hey computer", standard, takes, talk, now = 5L)
        val p = outcome.profile!!
        assertEquals(6, outcome.caught)
        assertEquals(listOf(WakeLine(standard, null), WakeLine(mine, 0.3f)), p.lines.map { it.copy(threshold = it.threshold?.let { t -> Math.round(t * 100) / 100f }) })
        assertEquals("hey computer", p.phrase)
        assertEquals(5L, p.madeAtMillis)
        assertEquals("Caught 6 of 6. It now also listens for the way you say it.", outcome.message)
    }

    @Test
    fun aSpellingThatFiresOnTheUsersOrdinaryTalkIsNotUsed() {
        val loose = "▁THE ▁COMP U TER"
        val takes = (1..6).map { clip(it.toFloat()) }
        val talk = listOf(clip(100f))
        val model = FakeModel(
            heard = (1..6).associate { it.toFloat() to listOf(loose) },
            // It catches the takes, but "put the computer on the table" scores higher still.
            scores = (1..6).associate { (it.toFloat() to loose) to 0.5f } + mapOf((100f to loose) to 0.9f) +
                (1..6).associate { (it.toFloat() to standard) to 0.3f },
        )
        val outcome = WakeTraining.analyse(model, "hey computer", standard, takes, talk, now = 0L)
        assertEquals(listOf(standard), outcome.profile!!.lines.map { it.tokens })
        assertEquals("Caught 6 of 6. It is now tuned to your voice.", outcome.message)
    }

    /**
     * The owner's first teaching: the clip for "Computer" was a seventh "hey computer", and as a negative it pushed the
     * bars above most takes ("Caught 4 of 6"). A clip the model hears as exactly the phrase is left out of the negatives.
     */
    @Test
    fun aNegativeHeardAsExactlyThePhraseIsLeftOut() {
        val takes = (1..6).map { clip(it.toFloat()) }
        val misplaced = clip(100f)
        val model = FakeModel(
            heard = (1..6).associate { it.toFloat() to listOf(standard) } + mapOf(100f to listOf(standard, standard)),
            scores = (1..6).associate { (it.toFloat() to standard) to 0.5f } + mapOf((100f to standard) to 0.61f),
        )
        val outcome = WakeTraining.analyse(model, "hey computer", standard, takes, listOf(misplaced), now = 0L)
        assertEquals(6, outcome.caught)
        assertEquals(WakeKeywords.BEAM, outcome.profile!!.beam)
        assertTrue(WakeTraining.heardAsPhrase(model, misplaced, standard))
        assertFalse(WakeTraining.heardAsPhrase(model, clip(7f), standard))
    }

    @Test
    fun takesNothingCatchesLeaveTheWakePhraseAsItWas() {
        val takes = (1..6).map { clip(it.toFloat()) }
        val outcome = WakeTraining.analyse(FakeModel(emptyMap(), emptyMap()), "hey computer", standard, takes, emptyList(), now = 0L)
        assertNull(outcome.profile)
        assertEquals(0, outcome.caught)
        assertTrue(outcome.message, outcome.message.startsWith("Caught only 0 of 6"))
    }

    // ---- What the household is told ----

    @Test
    fun theResultIsSaidPlainly() {
        assertEquals("Caught 6 of 6. It now also listens for the way you say it.", WakeTraining.summary(caught = 6, takes = 6, spellings = 2))
        assertEquals("Caught 5 of 6. It is now tuned to your voice.", WakeTraining.summary(caught = 5, takes = 6, spellings = 0))
        assertEquals(
            "Caught only 2 of 6, so nothing was changed. Try again closer to the tablet, with the TV off.",
            WakeTraining.summary(caught = 2, takes = 6, spellings = 1),
        )
        assertEquals(
            "Caught 4 of 6. It is tuned to your voice; teaching it again somewhere quieter may catch more.",
            WakeTraining.summary(caught = 4, takes = 6, spellings = 1),
        )
        assertTrue(WakeTraining.worthKeeping(caught = 4, takes = 6))
        assertFalse(WakeTraining.worthKeeping(caught = 3, takes = 6))
        assertFalse(WakeTraining.worthKeeping(caught = 2, takes = 6))
    }
}
