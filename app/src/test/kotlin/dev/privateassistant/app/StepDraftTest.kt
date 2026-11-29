package dev.privateassistant.app

import dev.privateassistant.app.ui.StepDraft
import dev.privateassistant.app.ui.StepKind
import dev.privateassistant.app.ui.minuteDown5
import dev.privateassistant.app.ui.minuteUp5
import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.RoutineStep
import dev.privateassistant.core.RoutineSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The routine step editor reads a saved step into a draft and writes the same step back when nothing is changed. */
class StepDraftTest {
    private val scenes = listOf("Movie", "Dinner")

    /** One or more saved steps for every kind the editor offers, and the kind each opens as. */
    private val examples: List<Pair<StepKind, RoutineStep>> = listOf(
        StepKind.ALL_OFF to RoutineSteps.allLightsOff(),
        StepKind.ROOM to RoutineSteps.lights("Kitchen", on = true, brightness = 40, white = "warm"),
        StepKind.ROOM to RoutineSteps.lights(null, on = true),
        StepKind.ROOM to RoutineSteps.lights("Desk lamp", on = false),
        StepKind.ROOM to RoutineSteps.lights("all", on = true, brightness = 60, except = listOf("Bedroom", "Hall")),
        StepKind.ROOM to RoutineSteps.lights("all", on = false, except = listOf("Bedroom")),
        StepKind.SCENE to RoutineSteps.scene("Dinner"),
        StepKind.SCENE to RoutineSteps.scene("A scene since removed"),
        StepKind.TV_OFF to RoutineSteps.tvOff(),
        StepKind.FADE to RoutineStep.Fade("Bedroom", fromPercent = 1, toPercent = 80, minutes = 15),
        StepKind.FADE to RoutineStep.Fade("all", fromPercent = null, toPercent = 0, minutes = 5, except = listOf("Bedroom")),
        StepKind.FADE to RoutineStep.Fade(null, fromPercent = 30, toPercent = 0, minutes = 2),
        StepKind.DND_ON to RoutineSteps.doNotDisturb(22, 30),
        StepKind.DND_OFF to RoutineSteps.doNotDisturbOff(),
    )

    @Test
    fun everyKindIsCovered() {
        assertEquals(StepKind.entries.toSet(), examples.map { it.first }.toSet())
    }

    @Test
    fun aSavedStepOpensAsItsKindAndIsKeptUnchanged() {
        for ((kind, step) in examples) {
            val draft = StepDraft.of(step, scenes)
            assertEquals("$step", kind, draft.kind)
            assertTrue("$step", draft.ready)
            assertEquals(step, draft.toStep())
        }
    }

    @Test
    fun theBuiltInRoutinesRoundTrip() {
        for (routine in BuiltInRoutines.defaults()) for (step in routine.steps) assertEquals(step, StepDraft.of(step, scenes).toStep())
    }

    @Test
    fun switchingKindAndBackLosesNothing() {
        for ((kind, step) in examples) {
            val draft = StepDraft.of(step, scenes)
            for (other in StepKind.entries) assertEquals("$step via $other", step, draft.copy(kind = other).copy(kind = kind).toStep())
        }
    }

    @Test
    fun aNewStepStartsAsAllLightsOffAndAFadeAsAFadeOutFromWhereTheLightsAre() {
        val draft = StepDraft.of(null, scenes)
        assertEquals(StepKind.ALL_OFF, draft.kind)
        assertEquals(RoutineSteps.allLightsOff(), draft.toStep())
        assertEquals(RoutineStep.Fade(null, fromPercent = null, toPercent = 0, minutes = 5), draft.copy(kind = StepKind.FADE).toStep())
        assertEquals(RoutineSteps.scene("Movie"), draft.copy(kind = StepKind.SCENE).toStep())
        assertEquals(RoutineSteps.lights(null, on = true), draft.copy(kind = StepKind.ROOM).toStep())
        assertEquals(RoutineSteps.doNotDisturb(7, 0), draft.copy(kind = StepKind.DND_ON).toStep())
    }

    @Test
    fun aSceneStepWithNoSceneCannotBeKept() {
        assertFalse(StepDraft.of(null, emptyList()).copy(kind = StepKind.SCENE).ready)
    }

    @Test
    fun allExceptKeepsItsLeftOutRoomsAndAnyOtherTargetDropsThem() {
        val allBut = StepDraft.of(RoutineSteps.lights("all", on = true, except = listOf("Bedroom")), scenes)
        assertEquals("all", allBut.room)
        assertEquals(listOf("Bedroom"), allBut.except)
        assertEquals(RoutineSteps.lights("Kitchen", on = true), allBut.copy(room = "Kitchen").toStep())
    }

    @Test
    fun minuteSteppersMoveByFiveRoundTheHour() {
        assertEquals(25, minuteDown5(30))
        assertEquals(55, minuteDown5(0))
        assertEquals(35, minuteUp5(30))
        assertEquals(0, minuteUp5(55))
        // Off the five-minute grid, + lands on the next five.
        assertEquals(10, minuteUp5(7))
        assertEquals(0, minuteUp5(58))
        for (m in 0 until 60 step 5) assertEquals(m, minuteDown5(minuteUp5(m)))
    }
}
