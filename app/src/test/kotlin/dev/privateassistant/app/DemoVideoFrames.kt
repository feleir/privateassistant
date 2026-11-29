package dev.privateassistant.app

import android.Manifest
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.HomeLayout
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.ScreenSaverContent
import dev.privateassistant.app.ui.VoiceFeedbackStyle
import dev.privateassistant.app.voice.VoiceDone
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.assistant.Article
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.ExtractiveAnswerer
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.FoodSafetyTool
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.Playback
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.WeatherDay
import dev.privateassistant.core.WeatherNow
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The frames of the demo video (docs/media/demo.mp4): one evening in the kitchen, told through the real screens with a
 * fake home, at the tablet's landscape size. Each answer is what the app's own code says: the lights, timer and
 * food-safety tools run against the fake home, and the lookup is worded by [ExtractiveAnswerer] from a fixed
 * Wikipedia summary. Nothing here is drawn by hand.
 *
 * Skipped unless `-PdemoVideoFrames=<dir>` is given (app/build.gradle.kts passes it on as `demoVideo.frames`), so the
 * ordinary test run never writes these. `scripts/demo-video.sh` runs it and assembles the video from what it writes
 * there: numbered PNGs and `frames.tsv`, one line per frame:
 *
 *     file  ms  xfade_ms  wait  caption  voice  say
 *
 * `ms` is how long the frame is shown; `xfade_ms` a crossfade into it from the frame before; `wait` = 1 holds it until
 * every sound started so far has finished; `caption` is shown from this frame on (empty keeps the last, `-` clears
 * it); `voice` (`person`, `assistant` or `tone`) says `say` starting with this frame.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class DemoVideoFrames {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private val dir: File? = System.getProperty("demoVideo.frames")?.takeIf { it.isNotBlank() }?.let(::File)

    /** Lights that do what they are told, so the room panel shows the result of a request. */
    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        override suspend fun execute(deviceId: String, command: Command) {
            devices.update { all ->
                all.map { d ->
                    if (d.id != deviceId) d else when (command) {
                        is Command.SetPower -> d.copy(state = d.state.copy(on = command.on))
                        is Command.SetLevel -> d.copy(state = d.state.copy(on = command.level > 0f, level = command.level))
                        is Command.SetColorTemp -> d.copy(state = d.state.copy(colorTempK = command.kelvin))
                        else -> d
                    }
                }
            }
        }
    }

    private lateinit var lights: FakeDriver
    private lateinit var tv: FakeDriver

    private fun at(hour: Int, minute: Int) {
        val zone = ZoneId.systemDefault()
        AppClock.fixed = Clock.fixed(LocalDateTime.of(2026, 11, 26, hour, minute).atZone(zone).toInstant(), zone)
    }

    /** Moves the app's clock on, and the screen's clock with it (it looks again at the turn of each minute). */
    private fun later(hour: Int, minute: Int) {
        at(hour, minute)
        advance(61_000)
    }

    private fun populate() {
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        // The app's defaults for the layout and the voice feedback; Paper by day, and lookups switched on.
        graph.settings.update {
            it.copy(
                onboardingDone = true, lookupChoiceMade = true, lookUpOnline = true, voiceEnabled = true, theme = "paper", roomTaps = 1,
                firstUseAtMillis = 1L, homeLayout = HomeLayout.DEFAULT.key, voiceFeedback = VoiceFeedbackStyle.DEFAULT.key,
            )
        }
        val full = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP, Capability.COLOR)
        val white = setOf(Capability.ON_OFF, Capability.DIM, Capability.COLOR_TEMP)
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        fun light(n: Int, name: String, room: String, caps: Set<Capability>, on: Boolean, level: Float = 0.8f, kelvin: Int? = null) =
            Device("casambi:unit:$n", name, DeviceKind.LIGHT, caps, DeviceState(online = true, on = on, level = level, colorTempK = kelvin), room = room, colorTempRangeK = 2200..6000)
        lights = FakeDriver(
            "casambi",
            listOf(
                light(1, "Kitchen Island", "Kitchen", full, true, 0.9f, kelvin = 4000),
                light(2, "Kitchen Ceiling", "Kitchen", white, true, 0.9f, kelvin = 4000),
                light(3, "Floor Lamp", "Living Room", full, true, 1f, kelvin = 5000),
                light(4, "Sofa Spots", "Living Room", white, true, 1f, kelvin = 5000),
                light(5, "Dining Pendant", "Living Room", dim, false),
                light(6, "Bedside Lamp", "Bedroom", full, false),
                light(7, "Wardrobe", "Bedroom", dim, false),
                light(8, "Hallway", "Hall", dim, false),
                Device("casambi:scene:1", "Movie Night", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:2", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("casambi:scene:3", "Relax", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        graph.home.addDriver(lights)
        tv = FakeDriver(
            "androidtv",
            listOf(Device("androidtv:main", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = false, currentApp = "Netflix"))),
        )
        graph.home.addDriver(tv)
        val today = LocalDate.of(2026, 11, 26)
        graph.showWeatherForPreview(
            WeatherReport(
                "Madrid", "°C", WeatherNow(12.0, 10.0, 2, 9.0),
                listOf(WeatherDay(today, 7.0, 14.0, 2, 30), WeatherDay(today.plusDays(1), 5.0, 11.0, 61, 80), WeatherDay(today.plusDays(2), 4.0, 12.0, 3, 20), WeatherDay(today.plusDays(3), 6.0, 15.0, 0, 0)),
            ),
        )
        graph.timeAndLists.lists.clear(ListBook.SHOPPING)
        val agenda = graph.timeAndLists.agenda
        agenda.alarms.value.forEach { agenda.cancelAlarm(it.id) }
        idle()
    }

    private fun idle() = graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.IDLE, micActive = true))

    // ---- frames ----

    private val manifest = StringBuilder()
    private var count = 0

    /** Captures the screen as the next frame; see the class comment for the fields. */
    private fun frame(ms: Int = STEP, xfade: Int = 0, wait: Boolean = false, caption: String = "", voice: String = "", say: String = "") {
        val name = "%04d.png".format(count++)
        compose.onRoot().captureRoboImage(File(dir, name).path)
        manifest.append(listOf(name, ms, xfade, if (wait) 1 else 0, caption, voice, say).joinToString("\t") { it.toString().replace('\t', ' ') }).append('\n')
    }

    private fun advance(ms: Long) = compose.mainClock.advanceTimeBy(ms)

    /** [frames] frames [STEP] ms apart, the app's clock moving between them, as a video at 10 frames a second. */
    private fun run(frames: Int, first: () -> Unit = { frame() }, each: (Int) -> Unit = {}) {
        for (i in 0 until frames) {
            each(i)
            advance(STEP.toLong())
            if (i == 0) first() else frame()
        }
    }

    /** A tap on Home, with the clock running until the screen has settled (nothing on Home moves for ever). */
    private fun tap(text: String) {
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        advance(300)
    }

    private fun voice(state: VoiceUiState) {
        graph.voice.showForPreview(state)
        advance(16)
    }

    /**
     * One spoken request, from the wake phrase to the answer on screen: the wake phrase said over Home, the listening
     * screen moving with the voice, the transcript while it works, then the reply, said by the answering voice. [act]
     * runs the request's tool when the app would, and gives the reply and what it changed.
     */
    private fun request(heard: String, said: String, xfade: Int = 0, workingFrames: Int = 12, act: () -> Pair<String, VoiceDone?>) {
        frame(ms = 900, xfade = xfade, caption = "“Hey computer…”", voice = "person", say = "Hey computer.", wait = true)
        // The wake phrase heard: the tone, and the listening screen's entrance.
        voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.1f))
        run(7, first = { frame(voice = "tone") }) { voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = 0.1f)) }
        // The request, the screen following the voice; then the short silence that ends it.
        val levels = SPEECH + FloatArray(6)
        run(levels.size, first = { frame(caption = "“$said”", voice = "person", say = said) }) { i ->
            voice(VoiceUiState(phase = VoicePhase.LISTENING, micActive = true, level = levels[i]))
        }
        frame(wait = true)
        voice(VoiceUiState(phase = VoicePhase.THINKING, heard = heard, micActive = true))
        run(workingFrames)
        val (reply, done) = act()
        voice(VoiceUiState(phase = VoicePhase.SPEAKING, heard = heard, reply = reply, done = done, micActive = true))
        run(8, first = { frame(caption = "-", voice = "assistant", say = reply) })
        frame(ms = 1_200, wait = true)
        // Finished talking. A confirmation goes by itself 1.5 s later; an answer offers Close until the controller
        // clears it. Then Home comes back with the app's own 400 ms fade.
        voice(VoiceUiState(phase = VoicePhase.IDLE, heard = heard, reply = reply, done = done, micActive = true))
        if (done != null) {
            advance(1_500)
        } else {
            advance(300)
            frame(ms = 700)
            idle()
        }
        run(5)
        idle()
        advance(1_000)
    }

    private fun call(name: String, vararg args: Pair<String, Any?>): Pair<ToolCall, dev.privateassistant.core.ToolResult> {
        val call = ToolCall(name, jsonArgs(*args))
        val result = runBlocking { graph.tools.invoke(call) }
        assertTrue(result.message, result.ok)
        return call to result
    }

    private fun doneOf(action: Pair<ToolCall, dev.privateassistant.core.ToolResult>) =
        VoiceDone.of(AssistantReply(action.second.message, AssistantReply.Route.MODEL, listOf(action)))

    @Test
    fun anEveningInTheKitchen() {
        assumeTrue("set -PdemoVideoFrames=<dir> to render the demo video's frames", dir != null)
        dir!!.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".png") || f.name == "frames.tsv" }?.forEach { it.delete() }

        at(18, 40)
        populate()
        // The app, until the story reaches the night and the screen saver takes over.
        val night = mutableStateOf(false)
        compose.setContent { if (night.value) HomeTheme { ScreenSaverContent(graph, nightOverride = true) } else AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        advance(500)

        // 1. Home, waiting for the wake phrase.
        frame(ms = 3_500, caption = "Private Assistant: a kitchen tablet with a voice assistant")

        // 2. The lights. FunctionGemma reads "cosy" as warm white at a low level, as the evaluation's own templates expect.
        request(heard = "make it cosy in the living room", said = "Make it cosy in the living room.") {
            val cosy = call(LightsTool.NAME, "target" to "living room", "brightness" to 30, "white" to "warm")
            cosy.second.message to doneOf(cosy)
        }
        // Home again, then the room: each light now warm and low.
        frame(ms = 1_200)
        tap("Living Room")
        advance(600)
        frame(ms = 3_200, xfade = 300, caption = "Tap a room to see each light")
        tap("Done")
        advance(600)

        // 3. A timer, then on Home.
        request(heard = "set a timer for ten minutes", said = "Set a timer for ten minutes.", xfade = 300) {
            val timer = call(TimerTool.NAME, "action" to "start", "seconds" to 600)
            timer.second.message to doneOf(timer)
        }
        frame(ms = 2_500, caption = "The timer stays on Home")

        // 4. A general question: looked up on Wikipedia (lookups are on), the start of its summary said.
        later(18, 41)
        request(heard = "what is umami", said = "What is umami?", xfade = 300, workingFrames = 16) {
            val umami = runBlocking { ExtractiveAnswerer.answer("what is umami", Article("Umami", UMAMI)) }
            assertTrue(umami, umami.startsWith("Wikipedia says:"))
            umami to null
        }

        // 5. Food safety, from the app's own table (USDA), offline.
        request(heard = "is it safe to eat rice left out overnight", said = "Is it safe to eat rice left out overnight?") {
            val rice = call(FoodSafetyTool.NAME, "food" to "cooked_rice", "about" to "left_out")
            assertEquals(null, doneOf(rice))
            rice.second.message to null
        }

        // 6. The TV: playing, and its remote one tap away.
        tv.devices.update { all -> all.map { it.copy(state = it.state.copy(on = true, playback = Playback.PLAYING, mediaApp = "Netflix")) } }
        later(18, 42)
        frame(ms = 2_000, caption = "The TV, from Home")
        tap("More")
        advance(300)
        tap("Remote")
        advance(600)
        frame(ms = 3_000, xfade = 300, caption = "and its remote")

        // 7. Late at night, everything off: the screen saver's dim clock (and a forecast fetched since).
        call(TimerTool.NAME, "action" to "cancel")
        lights.devices.update { all -> all.map { it.copy(state = it.state.copy(on = false)) } }
        tv.devices.update { all -> all.map { it.copy(state = it.state.copy(on = false, playback = null)) } }
        // Home gathers the drivers' devices on the main thread: let it see both changes.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(graph.home.devices.value.none { it.state.on == true })
        at(23, 34)
        graph.showWeatherForPreview(graph.weather.value)
        night.value = true
        advance(1_000)
        frame(ms = 3_000, xfade = 700, caption = "At night, a dim clock")
        frame(ms = 3_000, caption = "Rendered from the app's tests with a pretend home, not filmed")

        File(dir, "frames.tsv").writeText(manifest.toString())
    }

    private companion object {
        const val STEP = 100

        /** A voice saying a few words, 100 ms apart as the microphone reports them (as VoiceFeedbackScreenshotTest). */
        val SPEECH = floatArrayOf(0.1f, 0.5f, 0.8f, 0.6f, 0.2f, 0.7f, 0.9f, 0.75f, 0.3f, 0.15f, 0.6f, 0.85f, 0.5f, 0.25f, 0.7f, 0.95f, 0.8f, 0.4f, 0.55f, 0.7f)

        /**
         * English Wikipedia's summary of "Umami" (revision 1386835649, fetched 29 November 2026; CC BY-SA 4.0), as the
         * lookup receives it. Fixed here so the video is the same on every run and the test never goes online.
         */
        const val UMAMI = "Umami, or savoriness, is one of the five basic tastes. It is characteristic of broths and cooked meats."
    }
}
