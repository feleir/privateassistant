package dev.privateassistant.assistant

import dev.privateassistant.core.Agenda
import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.MemoryTextStore
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineDirectory
import dev.privateassistant.core.RoutineEngine
import dev.privateassistant.core.RoutineSteps
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.Text
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.jsonArgs
import dev.privateassistant.nlu.WordPieceTokenizer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A household with Spanish names, through the assistant and the shipped command model. The model strips
 * accents ("turn off salón" reaches the tools as "salon"); the home's names keep theirs. Both must meet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccentedNamesTest {
    private class Rig(scope: TestScope) {
        val dim = setOf(Capability.ON_OFF, Capability.DIM)
        val lamp = Device("casambi:unit:1", "Lámpara del salón", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.5f), room = "Salón")
        val floor = Device("casambi:unit:2", "Lámpara de pie", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.5f), room = "Salón")
        val mirror = Device("casambi:unit:3", "Espejo", DeviceKind.LIGHT, dim, DeviceState(on = false), room = "Baño")
        val shower = Device("casambi:unit:4", "Ducha", DeviceKind.LIGHT, dim, DeviceState(on = false), room = "Baño")
        val bedside = Device("casambi:unit:5", "Lámpara de mesa", DeviceKind.LIGHT, dim, DeviceState(on = true, level = 0.3f), room = "Dormitorio")
        val lights = FakeDriver(
            "casambi",
            listOf(
                lamp, floor, mirror, shower, bedside,
                Device("casambi:group:1", "Salón", DeviceKind.LIGHT_GROUP, dim, room = "Salón", memberIds = listOf(lamp.id, floor.id)),
                Device("casambi:scene:1", "Cena romántica", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
            ),
        )
        val tv = FakeDriver("androidtv", sampleTv(true))
        val home = Home(scope.backgroundScope, HomeConfig(tvApps = listOf(TvApp("com.example.cocina", "Cocina Fácil")))).also {
            it.addDriver(lights)
            it.addDriver(tv)
        }
        val book = ListBook(MemoryTextStore("""{"nextId":3,"lists":{"shopping":[{"id":1,"text":"Café"},{"id":2,"text":"leche"}]}}"""))
        val timers = TimerManager(scope.backgroundScope)
        val agenda = Agenda(scope.backgroundScope, timers)
        lateinit var tools: ToolRegistry
        val engine = RoutineEngine(scope.backgroundScope) { tools.invoke(it) }

        init {
            tools = ToolRegistry(
                listOf(
                    LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home),
                    ListTool(book), ReminderTool(agenda), TimerTool(timers), RunRoutineTool(engine),
                ),
            )
        }

        val assistant = Assistant(home, tools, null, understanding = commandModel)

        suspend fun say(text: String): AssistantReply {
            lights.log.clear()
            tv.log.clear()
            return assistant.handle(text)
        }
    }

    @AfterTest
    fun reset() = RoutineDirectory.publish(BuiltInRoutines.defaults())

    @Test
    fun theSalonIsTheSalonWithOrWithoutItsAccent() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("turn off the salon", "turn off salón", "turn off the salón")) {
            val reply = rig.say(text)
            assertEquals(AssistantReply.Route.FAST_PATH, reply.route, text)
            assertEquals(listOf("casambi:group:1" to Command.SetPower(false)), rig.lights.log.toList(), "$text: ${reply.text}")
            // Said back with the home's own spelling.
            assertTrue("Salón" in reply.text, "$text: ${reply.text}")
        }
    }

    @Test
    fun aLightWithAccentsIsFoundAsTheModelHandsItOver() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("turn off the lámpara del salón", "turn off the lampara del salon")) {
            val reply = rig.say(text)
            assertEquals(listOf("casambi:unit:1" to Command.SetPower(false)), rig.lights.log.toList(), "$text: ${reply.text}")
            assertTrue("Lámpara del salón" in reply.text, "$text: ${reply.text}")
        }
    }

    /** "Lámpara" fits three lights: asked which, naming them as the home spells them; the answer completes the call. */
    @Test
    fun anAccentedWordSharedByLightsAsksWhich() = runTest {
        val rig = Rig(this)
        runCurrent()
        val asked = rig.say("turn off the lámpara")
        assertEquals(AssistantReply.Outcome.ASKED, asked.outcome, asked.text)
        assertEquals("Which one do you mean: Lámpara del salón, Lámpara de pie or Lámpara de mesa?", asked.text)
        assertTrue(rig.lights.log.isEmpty())
        val reply = rig.say("the lámpara de mesa")
        assertEquals(listOf("casambi:unit:5" to Command.SetPower(false)), rig.lights.log.toList(), reply.text)
    }

    @Test
    fun aRoomWithoutAGroupIsFoundByItsAccentedName() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("turn on the baño", "turn on the bano")) {
            val reply = rig.say(text)
            assertEquals(
                listOf("casambi:unit:3" to Command.SetPower(true), "casambi:unit:4" to Command.SetPower(true)),
                rig.lights.log.toList(), "$text: ${reply.text}",
            )
            assertTrue("Baño" in reply.text, "$text: ${reply.text}")
        }
    }

    @Test
    fun aSceneWithAnAccentIsActivated() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("activate the cena romántica scene", "turn on cena romantica")) {
            val reply = rig.say(text)
            assertEquals(listOf("casambi:scene:1" to Command.Activate), rig.lights.log.toList(), "$text: ${reply.text}")
        }
    }

    @Test
    fun aTvAppWithAnAccentOpens() = runTest {
        val rig = Rig(this)
        runCurrent()
        for (text in listOf("open fácil on the tv", "open facil on the tv")) {
            val reply = rig.say(text)
            assertEquals(listOf("androidtv:main" to Command.LaunchApp("com.example.cocina")), rig.tv.log.toList(), "$text: ${reply.text}")
            assertEquals("Opening Cocina Fácil on the TV.", reply.text, text)
        }
    }

    /** "Café" was typed on the list; the model hands over "cafe". */
    @Test
    fun anAccentedListItemIsTickedOff() = runTest {
        val rig = Rig(this)
        runCurrent()
        val reply = rig.say("take café off the shopping list")
        assertEquals(listOf("leche"), rig.book.items(ListBook.SHOPPING).map { it.text }, reply.text)
        assertTrue("Café" in reply.text, reply.text)
    }

    @Test
    fun routinesWithAccentsRunByNameAndByPhrase() = runTest {
        val rig = Rig(this)
        RoutineDirectory.publish(
            listOf(
                Routine("r-1", "Buenas noches", phrases = listOf("buenas noches", "hasta mañana"), steps = listOf(RoutineSteps.allLightsOff())),
                Routine("r-2", "Noche de película", steps = listOf(RoutineSteps.lights("Salón", on = false))),
            ),
        )
        runCurrent()
        // The recogniser may write the phrase without its tilde.
        for (text in listOf("hasta mañana", "hasta manana")) {
            val reply = rig.say(text)
            assertEquals(AssistantReply.Source.ROUTINE, reply.source, "$text: ${reply.text}")
            assertEquals("Buenas noches", reply.actions.single().first.args["name"]?.toString()?.trim('"'), text)
        }
        val reply = rig.say("run the película routine")
        assertEquals(RunRoutineTool.NAME, reply.actions.firstOrNull()?.first?.name, reply.text)
        assertTrue(reply.actions.first().second.ok, reply.text)
        assertEquals(listOf("casambi:group:1" to Command.SetPower(false)), rig.lights.log.toList(), reply.text)
    }

    @Test
    fun aReminderIsCancelledByAnAccentedWord() = runTest {
        val rig = Rig(this)
        runCurrent()
        rig.agenda.addReminder("comprar café", System.currentTimeMillis() + 3_600_000)
        val reply = rig.say("cancel the reminder about café")
        assertEquals("Your reminder to comprar café is cancelled.", reply.text)
        assertTrue(rig.agenda.reminders.value.isEmpty())
    }

    /** Timers are not looked up by name (cancel and status take every timer), so a café timer only needs to start. */
    @Test
    fun aCafeTimerStarts() = runTest {
        val rig = Rig(this)
        runCurrent()
        val reply = rig.say("set a café timer for ten minutes")
        assertEquals(TimerTool.NAME, reply.actions.single().first.name, reply.text)
        assertEquals("cafe", Text.fold(rig.timers.timers.value.single().label.orEmpty()))
    }

    /** The language model writes the home's spelling, the recogniser may not: the veto lets the named room through either way. */
    @Test
    fun theVetoGroundsAnAccentedTargetInWordsSaidWithoutTheAccent() {
        fun lights(target: String) = ToolCall(LightsTool.NAME, jsonArgs("target" to target, "action" to "off"))
        assertTrue(ActionVeto.allows(lights("Salón"), "turn off the salon"))
        assertTrue(ActionVeto.allows(lights("salon"), "apaga el salón"))
        assertTrue(ActionVeto.allows(lights("Lámpara del salón"), "the lampara please"))
        assertTrue(ActionVeto.allows(ToolCall(SceneTool.NAME, jsonArgs("scene" to "Cena romántica")), "cena romantica"))
        assertFalse(ActionVeto.allows(lights("Baño"), "turn off the salon"))
    }

    /** [Text.fold] is the command model's own accent stripping, so a name and the model's words for it are the same key. */
    @Test
    fun foldAgreesWithTheCommandModelsTokenizer() {
        val dir = checkNotNull(ModelUnderstanding.findModelDir()) { "nlu/assets/nlu/en not found" }
        val tokenizer = File(dir, "vocab.txt").useLines { WordPieceTokenizer.load(it) }
        val names = listOf(
            "Salón", "Lámpara del salón", "Baño", "Habitación de Lucía", "Ñandú", "Cocina Fácil", "Cena romántica", "café",
            "Crème brûlée", "Ångström", "Çatalhöyük", "Dvořák", "Željko", "Ελληνικά", "Ölçü", "İzmir", "Mañana", "Pequeño",
        )
        for (name in names) {
            val model = tokenizer.basicTokens(name).joinToString(" ")
            assertEquals(Text.fold(name), model, name)
        }
        // Letters the tokenizer keeps whole are spelled out by fold; folding the model's words gives the same key.
        for (name in listOf("Straße", "Æble", "Øl", "Łódź", "Cœur")) {
            assertEquals(Text.fold(name), Text.fold(tokenizer.basicTokens(name).joinToString(" ")), name)
        }
    }
}
