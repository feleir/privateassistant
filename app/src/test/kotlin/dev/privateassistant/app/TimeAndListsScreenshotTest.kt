package dev.privateassistant.app

import android.Manifest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.ScreenSaverContent
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.Capability
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.RingKind
import dev.privateassistant.core.Ringing
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Timers, alarms, reminders and the shopping list on screen, in Midnight and Paper.
 * Images land in `docs/ux/proposed` beside the main screenshots (40–44).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class TimeAndListsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph
    private val agenda get() = graph.timeAndLists.agenda

    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {}
    }

    private fun populate(theme: String) {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, voiceEnabled = true, theme = theme, roomTaps = 1, firstUseAtMillis = 1L) }
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, on: Boolean) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, dim, DeviceState(online = true, on = on, level = 0.8f), room = room)
        graph.home.addDriver(
            FakeDriver(
                "casambi",
                listOf(
                    light(1, "Kitchen Island", "Kitchen", true), light(2, "Floor Lamp", "Living Room", true),
                    light(3, "Bedside Lamp", "Bedroom", false), light(4, "Hallway", "Hall", false),
                    Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                    Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                ),
            ),
        )
        graph.home.addDriver(FakeDriver("androidtv", listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = false)))))
        val today = LocalDate.of(2026, 11, 23)
        graph.showWeatherForPreview(
            WeatherReport(
                "Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0),
                listOf(WeatherDay(today, 7.0, 14.0, 2, 30), WeatherDay(today.plusDays(1), 5.0, 11.0, 61, 80), WeatherDay(today.plusDays(2), 4.0, 12.0, 3, 20), WeatherDay(today.plusDays(3), 6.0, 15.0, 0, 0)),
            ),
        )
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))
    }

    private fun schedule() {
        graph.timeAndLists.lists.clear(ListBook.SHOPPING)
        graph.timeAndLists.lists.add(ListBook.SHOPPING, listOf("milk", "eggs", "sourdough bread", "batteries"))
        graph.timeAndLists.lists.add(ListBook.TODO, listOf("call the plumber", "renew the car insurance"))
        agenda.alarms.value.forEach { agenda.cancelAlarm(it.id) }
        agenda.reminders.value.forEach { agenda.cancelReminder(it.id) }
        val now = agenda.now()
        agenda.addAlarm(ClockWords.nextOccurrence(7, 0, emptySet(), now), DayOfWeek.entries.take(5).toSet())
        agenda.addReminder("call mum", now.plusDays(1).withHour(17).withMinute(0).toInstant().toEpochMilli())
    }

    private fun show(night: Boolean = false) {
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = night) }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    private fun ring(kind: RingKind, title: String, detail: String? = null) {
        val now = System.currentTimeMillis()
        agenda.showRingingForPreview(Ringing(kind, title, detail, now, now))
    }

    private fun theme(name: String) = graph.settings.update { it.copy(theme = name) }

    @Test
    fun homeWithShoppingListAndAlarms() {
        populate("midnight")
        schedule()
        show()
        shot("40-home-shopping-list-midnight")
        theme("paper")
        shot("40-home-shopping-list-paper")
        // Home shows the list as one row; tapping it opens the whole list. Ticking an item off there
        // removes it, with an undo for a few seconds.
        compose.onNodeWithText("Shopping · 4 items").performClick()
        compose.onNodeWithText("Milk").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("eggs", "sourdough bread", "batteries"), graph.timeAndLists.lists.items(ListBook.SHOPPING).map { it.text })
        compose.onNodeWithText("Undo").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("milk", graph.timeAndLists.lists.items(ListBook.SHOPPING).first().text)
        compose.onNodeWithText("Done").performClick()
        // With a timer running as well, the column still fits: timer, list row.
        graph.timers.start(540, "pasta")
        shot("40-home-shopping-list-and-timer-paper")
        // Add is one tap from Home.
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Milk, eggs…").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun homeShowsNothingWhenThereIsNothing() {
        populate("midnight")
        show()
        assertTrue(compose.onAllNodesWithText("Shopping", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Alarm ", substring = true).fetchSemanticsNodes().isEmpty())
        // Only a quiet way in to alarms and lists.
        assertTrue(compose.onAllNodesWithText("Alarms and lists").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun alarmsAndListsPanel() {
        populate("midnight")
        schedule()
        show()
        compose.onNodeWithText("Shopping · 4 items").performClick()
        shot("44-alarms-and-lists-midnight")
        theme("paper")
        shot("44-alarms-and-lists-paper")
    }

    @Test
    fun deletingAnAlarmOrReminderCanBeUndone() {
        populate("midnight")
        schedule()
        show()
        compose.onNodeWithText("Shopping · 4 items").performClick()
        val alarm = agenda.alarms.value.single()
        // One tap deletes, as ticking off does; Undo takes its place for a few seconds.
        compose.onAllNodesWithText("Delete")[0].performClick()
        compose.waitForIdle()
        assertTrue(agenda.alarms.value.isEmpty())
        compose.onNodeWithText("Alarm 7:00 deleted").assertExists()
        shot("44-alarm-deleted-undo-midnight")
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(listOf(alarm), agenda.alarms.value)
        compose.onNodeWithText("Alarm 7:00 deleted").assertDoesNotExist()

        val reminder = agenda.reminders.value.single()
        compose.onAllNodesWithText("Delete")[1].performClick()
        compose.waitForIdle()
        assertTrue(agenda.reminders.value.isEmpty())
        compose.onNodeWithText("Reminder deleted: call mum").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(listOf(reminder), agenda.reminders.value)

        // Left alone, the undo goes and the delete stands.
        compose.onAllNodesWithText("Delete")[0].performClick()
        compose.mainClock.advanceTimeBy(7_000)
        compose.waitForIdle()
        compose.onNodeWithText("Alarm 7:00 deleted").assertDoesNotExist()
        assertTrue(agenda.alarms.value.isEmpty())
    }

    @Test
    fun ringingScreens() {
        populate("midnight")
        show()
        for (t in listOf("midnight", "paper")) {
            theme(t)
            ring(RingKind.TIMER, "Pasta timer")
            shot("41-ringing-timer-$t")
            ring(RingKind.ALARM, "Alarm", "gym")
            shot("42-ringing-alarm-$t")
            ring(RingKind.REMINDER, "Reminder", "take the bread out")
            shot("43-ringing-reminder-$t")
        }
        agenda.showRingingForPreview(null)
    }

    @Test
    fun ringingAtNight() {
        populate("midnight")
        show(night = true)
        ring(RingKind.TIMER, "Pasta timer")
        shot("41-ringing-timer-night")
        ring(RingKind.ALARM, "Alarm")
        shot("42-ringing-alarm-night")
        agenda.showRingingForPreview(null)
    }

    /**
     * An alarm while the screen saver shows: the screen saver shows it at once, then hands over to the
     * app (ClockDream ends itself), whose ringing screen has the Stop that works.
     */
    @Test
    fun ringingShowsOverTheScreenSaverAndStopsInTheApp() {
        populate("midnight")
        var dreaming by mutableStateOf(true)
        compose.setContent {
            if (dreaming) HomeTheme { ScreenSaverContent(graph, nightOverride = false) } else AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false)
        }
        ring(RingKind.ALARM, "Alarm")
        shot("45-ringing-alarm-over-idle")
        dreaming = false
        compose.waitForIdle()
        compose.onNodeWithText("Stop").performClick()
        compose.waitForIdle()
        assertTrue(agenda.ringing.value.isEmpty())
    }
}
