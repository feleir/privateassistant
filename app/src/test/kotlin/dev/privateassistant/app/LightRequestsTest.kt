package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.failureMessage
import dev.privateassistant.app.ui.lightStateDescription
import dev.privateassistant.app.ui.lightStatus
import dev.privateassistant.app.ui.needsMessage
import dev.privateassistant.app.ui.roomsOf
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Requested against reported light state: shown at once, confirmed by the report, reverted and retried when it doesn't take. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LightRequestsTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val caps = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
    private fun light(id: String, on: Boolean, level: Float = 0.8f, online: Boolean = true, kelvin: Int? = null, room: String = "Kitchen") =
        Device(id, id, DeviceKind.LIGHT, caps, DeviceState(online = online, on = on, level = level, colorTempK = kelvin), room = room)

    private fun List<Device>.state(id: String) = first { it.id == id }.state

    // ---- the state on its own ------------------------------------------------------------------

    @Test
    fun aRequestShowsAtOnceAndTheReportSettlesIt() {
        val off = listOf(light("a", on = false))
        val s = LightRequestState().sent(LightSend(1, "a", Command.SetPower(true), setOf("a"), "Kitchen"), off)
        assertEquals(true, s.overlay(off).state("a").on)
        assertEquals(LightActivity.Pending(turningOn = true), s.activity(setOf("a")))

        val on = listOf(light("a", on = true))
        val settled = s.reported(on)
        assertTrue(settled.sends.isEmpty())
        assertEquals(LightActivity.Settled, settled.activity(setOf("a")))
        assertEquals(on, settled.overlay(on))
    }

    @Test
    fun aFailedRequestRevertsToTheReportAndKeepsTheCommandForRetry() {
        val off = listOf(light("a", on = false))
        val s = LightRequestState().sent(LightSend(1, "a", Command.SetPower(true), setOf("a"), "Kitchen"), off).failed(1)
        assertEquals(false, s.overlay(off).state("a").on)
        val failed = s.activity(setOf("a")) as LightActivity.Failed
        assertEquals(LightFailure(1, "a", Command.SetPower(true), setOf("a"), "Kitchen"), failed.failures.single())
        // Shown long enough, it goes.
        assertEquals(LightActivity.Settled, s.cleared(1).activity(setOf("a")))
    }

    @Test
    fun brightnessAndToneAreShownAsAskedAndConfirmedWithinTolerance() {
        val lit = listOf(light("a", on = true, level = 0.3f, kelvin = 2700))
        val s = LightRequestState()
            .sent(LightSend(1, "a", Command.SetLevel(0.6f), setOf("a"), "Kitchen"), lit)
            .sent(LightSend(2, "a", Command.SetColorTemp(4000), setOf("a"), "Kitchen"), lit)
        val shown = s.overlay(lit).state("a")
        assertEquals(0.6f, shown.level!!, 0f)
        assertEquals(4000, shown.colorTempK)
        // A brightness change is not a power change: the card keeps its "On 60%", not "Turning on…".
        assertEquals(LightActivity.Pending(turningOn = null), s.activity(setOf("a")))
        // Casambi's 0–255 steps report 153/255 for 60%, and the fitting rounds the tone.
        val settled = s.reported(listOf(light("a", on = true, level = 153 / 255f, kelvin = 3980)))
        assertTrue(settled.sends.isEmpty())
    }

    @Test
    fun aLaterStepReplacesAnEarlierOneSoOnlyTheLastIsWaitedFor() {
        val lit = listOf(light("a", on = true, level = 0.5f, kelvin = 2700))
        val s = LightRequestState()
            .sent(LightSend(1, "a", Command.SetLevel(0.6f), setOf("a"), "Kitchen"), lit)
            .sent(LightSend(2, "a", Command.SetLevel(0.7f), setOf("a"), "Kitchen"), lit)
        assertEquals(listOf(2L), s.sends.map { it.id })
        assertEquals(0.7f, s.overlay(lit).state("a").level!!, 0f)
        // The first step timing out later is not a failure: it was replaced.
        assertTrue(s.failed(1).failures.isEmpty())
        // Switching off replaces a pending brightness, but not a pending tone.
        val tone = s.sent(LightSend(3, "a", Command.SetColorTemp(5000), setOf("a"), "Kitchen"), lit)
            .sent(LightSend(4, "a", Command.SetPower(false), setOf("a"), "Kitchen"), lit)
        assertEquals(listOf(3L, 4L), tone.sends.map { it.id })
        assertEquals(LightActivity.Pending(turningOn = false), tone.activity(setOf("a")))
    }

    @Test
    fun aLightAlreadyInTheAskedForStateIsNotWaitedFor() {
        // "1 of 2 on" switched off: only the lit one has anything to confirm.
        val room = listOf(light("a", on = true), light("b", on = false))
        val s = LightRequestState().sent(LightSend(1, "g", Command.SetPower(false), setOf("a", "b"), "Kitchen"), room)
        assertEquals(setOf("a"), s.sends.single().waitingOn)
        // Nothing to change at all: nothing pending, and a failure later has nothing to report.
        val none = LightRequestState().sent(LightSend(2, "b", Command.SetPower(false), setOf("b"), "Kitchen"), room)
        assertTrue(none.sends.isEmpty())
        assertTrue(none.failed(2).failures.isEmpty())
    }

    @Test
    fun silentLightsAreNeverWaitedForSoTheyNeverShowAsDidntRespond() {
        // A light that doesn't report is a Settings matter (524794f), not a failure of the command.
        val room = listOf(light("a", on = false), light("silent", on = false, online = false))
        val s = LightRequestState().sent(LightSend(1, "g", Command.SetPower(true), setOf("a", "silent"), "Kitchen"), room)
        assertEquals(setOf("a"), s.sends.single().waitingOn)
        assertTrue(s.reported(listOf(light("a", on = true), light("silent", on = false, online = false))).sends.isEmpty())
        // One that goes quiet while the command is on its way is dropped too, not failed.
        val quiet = s.reported(listOf(light("a", on = false, online = false), light("silent", on = false, online = false)))
        assertTrue(quiet.sends.isEmpty())
        assertTrue(quiet.failures.isEmpty())
    }

    @Test
    fun aRoomFailureShowsOnTheCardAndOnlyForTheLightsThatDidntTakeIt() {
        val room = listOf(light("a", on = false), light("b", on = false), light("c", on = false, room = "Hall"))
        val sent = LightRequestState().sent(LightSend(1, "g", Command.SetPower(true), setOf("a", "b"), "Kitchen"), room)
        // "a" takes it, "b" never reports.
        val partly = sent.reported(listOf(light("a", on = true), light("b", on = false), light("c", on = false, room = "Hall"))).failed(1)
        val failure = (partly.activity(setOf("a", "b")) as LightActivity.Failed).failures.single()
        assertEquals(setOf("b"), failure.lights)
        assertEquals("g", failure.target)
        assertEquals(LightActivity.Settled, partly.activity(setOf("c")))
    }

    @Test
    fun aLateReportOrANewCommandClearsTheFailure() {
        val off = listOf(light("a", on = false))
        val failed = LightRequestState().sent(LightSend(1, "a", Command.SetPower(true), setOf("a"), "Kitchen"), off).failed(1)
        // The light took it after all, just late.
        assertTrue(failed.reported(listOf(light("a", on = true))).failures.isEmpty())
        // Or the user moved on (or pressed Retry): the new command replaces the message.
        val next = failed.sent(LightSend(2, "a", Command.SetPower(true), setOf("a"), "Kitchen"), off)
        assertTrue(next.failures.isEmpty())
        assertEquals(LightActivity.Pending(turningOn = true), next.activity(setOf("a")))
    }

    @Test
    fun aRoomSendsToItsGroupOnBehalfOfItsLights() {
        val group = Device("g", "Kitchen", DeviceKind.LIGHT_GROUP, caps, room = "Kitchen", memberIds = listOf("a", "b"))
        val room = roomsOf(listOf(light("a", on = false), light("b", on = true), group)).single()
        assertEquals(listOf("g"), room.targets)
        assertEquals(setOf("a", "b"), room.lightsOf("g"))
        val ungrouped = roomsOf(listOf(light("a", on = false), light("b", on = true))).single()
        assertEquals(setOf("b"), ungrouped.lightsOf("b"))
    }

    @Test
    fun theCardSaysWhatIsHappeningInWords() {
        assertEquals("Turning on…", lightStatus(context, "On 80%", LightActivity.Pending(turningOn = true)))
        assertEquals("Turning off…", lightStatus(context, "Off", LightActivity.Pending(turningOn = false)))
        // A brightness step shows the level asked for, which the summary already carries.
        assertEquals("On 60%", lightStatus(context, "On 60%", LightActivity.Pending(turningOn = null)))
        // After a failure the status is the reported state again; TalkBack hears the failure first.
        val failure = LightFailure(1, "a", Command.SetPower(true), setOf("a"), "Hall")
        assertEquals("Off", lightStatus(context, "Off", LightActivity.Failed(listOf(failure))))
        assertEquals("Didn't respond. Still off", lightStateDescription(context, "Off", failed = true))
        assertEquals("Didn't respond. Still 1 of 2 on", lightStateDescription(context, "1 of 2 on", failed = true))
        assertEquals("Turning on…", lightStateDescription(context, "Turning on…", failed = false))
    }

    @Test
    fun aSnackbarIsOnlyForAFailureNoCardShows() {
        val failure = LightFailure(1, "a", Command.SetPower(true), setOf("a"), "Hall")
        assertEquals("Hall didn't respond", failureMessage(context, failure))
        assertFalse(needsMessage(failure, homeShown = true, hiddenOnHome = emptySet()))
        assertTrue(needsMessage(failure, homeShown = false, hiddenOnHome = emptySet()))
        assertTrue(needsMessage(failure, homeShown = true, hiddenOnHome = setOf("a")))
    }

    // ---- the coordinator, against a fake driver ------------------------------------------------

    private class Lights(initial: List<Device>) {
        val reported = MutableStateFlow(initial)
        val sent = mutableListOf<Pair<String, Command>>()
        /** What the fake does with a command: report it at once, never, after a delay, or throw. */
        var behaviour: suspend (String, Command) -> Unit = { id, c -> report(id, c) }

        fun report(id: String, c: Command) = reported.update { all -> all.map { if (it.id == id) it.copy(state = LightRequestState.applied(c, it.state)) else it } }
    }

    private fun TestScope.requests(lights: Lights) = LightRequests(backgroundScope, lights.reported) { id, c ->
        lights.sent += id to c
        lights.behaviour(id, c)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aLightThatReportsSettlesWithoutAFailure() = runTest {
        val lights = Lights(listOf(light("a", on = false)))
        val r = requests(lights)
        r.send("a", Command.SetPower(true), setOf("a"), "Kitchen")
        assertEquals(true, r.devices.value.state("a").on)
        runCurrent()
        advanceTimeBy(LightRequests.CONFIRM_MILLIS + 1)
        assertEquals(LightActivity.Settled, r.state.value.activity(setOf("a")))
        assertEquals(true, r.devices.value.state("a").on)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aLightThatNeverReportsRevertsAfterTheTimeoutAndTheFailureClearsOnItsOwn() = runTest {
        val lights = Lights(listOf(light("a", on = false)))
        lights.behaviour = { _, _ -> }
        val r = requests(lights)
        val announced = mutableListOf<LightFailure>()
        backgroundScope.launch { r.failed.collect { announced += it } }
        runCurrent()

        r.send("a", Command.SetPower(true), setOf("a"), "Kitchen")
        advanceTimeBy(LightRequests.CONFIRM_MILLIS - 1)
        runCurrent()
        // Still within the time a light has to answer: shown as asked.
        assertEquals(true, r.devices.value.state("a").on)
        assertEquals(LightActivity.Pending(turningOn = true), r.state.value.activity(setOf("a")))

        advanceTimeBy(2)
        runCurrent()
        assertEquals(false, r.devices.value.state("a").on)
        assertTrue(r.state.value.activity(setOf("a")) is LightActivity.Failed)
        assertEquals(listOf("Kitchen"), announced.map { it.label })

        advanceTimeBy(LightRequests.FAILURE_SHOWN_MILLIS + 1)
        runCurrent()
        assertEquals(LightActivity.Settled, r.state.value.activity(setOf("a")))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aCommandThatThrowsFailsAtOnceWithoutWaitingForTheTimeout() = runTest {
        val lights = Lights(listOf(light("a", on = true)))
        lights.behaviour = { _, _ -> throw CommandException("The lights didn't respond.") }
        val r = requests(lights)
        r.send("a", Command.SetPower(false), setOf("a"), "Kitchen")
        runCurrent()
        assertEquals(true, r.devices.value.state("a").on)
        assertTrue(r.state.value.activity(setOf("a")) is LightActivity.Failed)
        // The cancelled timeout doesn't announce it a second time.
        advanceTimeBy(LightRequests.CONFIRM_MILLIS + 1)
        assertEquals(1, r.state.value.failures.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aLateReportAfterTheTimeoutClearsTheFailure() = runTest {
        val lights = Lights(listOf(light("a", on = false)))
        lights.behaviour = { id, c ->
            kotlinx.coroutines.delay(LightRequests.CONFIRM_MILLIS + 2_000)
            lights.report(id, c)
        }
        val r = requests(lights)
        r.send("a", Command.SetPower(true), setOf("a"), "Kitchen")
        advanceTimeBy(LightRequests.CONFIRM_MILLIS + 1)
        runCurrent()
        assertTrue(r.state.value.activity(setOf("a")) is LightActivity.Failed)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(LightActivity.Settled, r.state.value.activity(setOf("a")))
        assertEquals(true, r.devices.value.state("a").on)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun retrySendsTheSameCommandAgainAndASuccessClearsTheFailure() = runTest {
        val lights = Lights(listOf(light("a", on = false), light("b", on = false)))
        lights.behaviour = { _, _ -> throw CommandException("The lights didn't respond.") }
        val r = requests(lights)
        r.send("g", Command.SetPower(true), setOf("a", "b"), "Kitchen")
        runCurrent()
        val failed = r.state.value.activity(setOf("a", "b")) as LightActivity.Failed

        lights.behaviour = { _, c -> lights.report("a", c); lights.report("b", c) }
        r.retry(failed.failures)
        // Retry shows the request again straight away.
        assertEquals(LightActivity.Pending(turningOn = true), r.state.value.activity(setOf("a", "b")))
        runCurrent()
        assertEquals(listOf("g" to Command.SetPower(true), "g" to Command.SetPower(true)), lights.sent)
        assertEquals(LightActivity.Settled, r.state.value.activity(setOf("a", "b")))
        assertFalse(r.devices.value.any { it.state.on == false })
        advanceTimeBy(LightRequests.CONFIRM_MILLIS + 1)
        assertTrue(r.state.value.failures.isEmpty())
    }
}
