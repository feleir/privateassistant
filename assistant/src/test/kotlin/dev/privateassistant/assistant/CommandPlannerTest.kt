package dev.privateassistant.assistant

import dev.privateassistant.assistant.CommandPlanner.Plan
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.jsonArgs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The intent table on its own, with scripted readings: what each reading becomes, and when it goes to the language model. */
class CommandPlannerTest {
    private val devices = sampleLights() + sampleTv()
    private val planner = CommandPlanner(shippedTable)

    private fun plan(
        intent: String, vararg slots: Pair<String, String>, last: ToolCall? = null, confidence: Float = 0.99f,
        devices: List<dev.privateassistant.core.Device> = this.devices, pending: ToolCall? = null, talking: Boolean = false,
    ) = planner.plan(Reading(intent, confidence, slots.toMap()), devices, last, pending, talking)

    private fun call(p: Plan): ToolCall = assertIs<Plan.Call>(p, p.toString()).call

    @Test
    fun explicitCommandsBecomeToolCalls() {
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "off", "target" to "kitchen")), call(plan("lights_off", "target" to "kitchen")))
        assertEquals(ToolCall("control_lights", jsonArgs("target" to "floor lamp", "brightness" to 40)), call(plan("lights_set_brightness", "target" to "floor lamp", "level" to "forty percent")))
        assertEquals(ToolCall("control_lights", jsonArgs("brightness_change" to -10, "target" to "kitchen")), call(plan("lights_dimmer", "target" to "kitchen", "amount" to "a bit")))
        assertEquals(ToolCall("control_lights", jsonArgs("brightness_change" to 25, "target" to "kitchen")), call(plan("lights_brighter", "target" to "kitchen")))
        assertEquals(ToolCall("control_lights", jsonArgs("white" to "warm", "target" to "bedroom")), call(plan("lights_white", "target" to "bedroom", "tone" to "warmer")))
        assertEquals(ToolCall("activate_scene", jsonArgs("scene" to "Movie Time")), call(plan("scene_activate", "scene" to "movie time")))
        assertEquals(ToolCall("timer", jsonArgs("action" to "start", "seconds" to 600, "label" to "pasta")), call(plan("timer_start", "duration" to "ten minutes", "label" to "pasta")))
        assertEquals(ToolCall("control_tv", jsonArgs("action" to "set_volume", "amount" to 30)), call(plan("tv_set_volume", "level" to "thirty")))
        assertEquals(ToolCall("open_tv_app", jsonArgs("app" to "netflix")), call(plan("tv_open_app", "app" to "netflix")))
        assertEquals(ToolCall("get_weather", jsonArgs("day" to "tomorrow", "location" to "paris")), call(plan("weather", "day" to "tomorrow", "place" to "paris")))
    }

    @Test
    fun followUpsUseTheLastCommand() {
        val last = ToolCall("control_lights", jsonArgs("target" to "living room", "brightness" to 30))
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "off", "target" to "living room")), call(plan("lights_off", last = last)))
        assertEquals(ToolCall("control_lights", jsonArgs("target" to "bedroom", "brightness" to 30)), call(plan("followup_target", "target" to "bedroom", last = last)))
        val tv = ToolCall("control_tv", jsonArgs("action" to "off"))
        assertEquals(ToolCall("control_tv", jsonArgs("action" to "on")), call(plan("lights_on", last = tv)))
        assertEquals(Plan.Undo, plan("undo"))
    }

    @Test
    fun anythingThatDoesNotFitGoesToTheLanguageModel() {
        // Not confident enough.
        assertIs<Plan.Model>(plan("lights_off", "target" to "kitchen", confidence = 0.5f))
        // The TV is not a light.
        assertIs<Plan.Model>(plan("lights_off", "target" to "tv"))
        // A follow-up after a scene or the TV, or while the language model is in the conversation ("it" may be something said there).
        assertIs<Plan.Model>(plan("lights_brighter", last = ToolCall("activate_scene")))
        assertIs<Plan.Model>(plan("followup_target", "target" to "bedroom", last = ToolCall("control_tv", jsonArgs("action" to "off"))))
        assertIs<Plan.Model>(plan("lights_off", talking = true))
        assertIs<Plan.Model>(plan("followup_target", "target" to "bedroom", talking = true))
        // A correction with nothing to correct.
        assertIs<Plan.Model>(plan("correct_target", "target" to "bedroom"))
        assertIs<Plan.Model>(plan("correct_other"))
        assertIs<Plan.Model>(plan("correct_less", last = ToolCall("control_lights", jsonArgs("target" to "kitchen", "action" to "on"))))
        // Unsure "nothing" or "ask" readings are the language model's too.
        assertIs<Plan.Model>(plan("nothing", confidence = 0.5f))
        assertIs<Plan.Model>(plan("ask", confidence = 0.5f))
        // A slot the intent does not use ("turn on the kitchen at forty") would be dropped silently.
        assertIs<Plan.Model>(plan("lights_on", "target" to "kitchen", "level" to "forty"))
        // Values that do not convert.
        assertIs<Plan.Model>(plan("lights_white", "target" to "kitchen", "tone" to "cosy"))
        assertIs<Plan.Model>(plan("lights_color", "target" to "kitchen", "color" to "mauve"))
        assertIs<Plan.Model>(plan("weather", "day" to "on monday"))
        assertIs<Plan.Model>(plan("timer_start"))
        // An app the TV is not known to have, without the TV being named.
        assertIs<Plan.Model>(plan("tv_open_app", "app" to "front door"))
        assertTrue(call(plan("tv_open_app", "app" to "mubi", "device" to "tv")).args.toString().contains("mubi"))
        assertIs<Plan.Model>(plan("tv_open_app", "app" to "cooking channel"))
        // No TV in this home.
        assertIs<Plan.Model>(plan("tv_pause", devices = sampleLights()))
        // The model's own "hand it on", and intents without a row.
        assertIs<Plan.Model>(plan("other"))
        assertIs<Plan.Model>(plan("order_pizza", "item" to "margherita"))
    }

    @Test
    fun sentencesThatAskForNothingAreDeclinedAndVagueOnesAskedBack() {
        // The model's own decisions: whatever slots it also found, nothing is done.
        assertEquals(Plan.Decline(CommandPlanner.DECLINE), plan("nothing"))
        assertEquals(Plan.Decline(CommandPlanner.DECLINE), plan("nothing", "target" to "hall"))
        assertEquals(Plan.Ask(CommandPlanner.VAGUE), plan("ask"))
    }

    @Test
    fun aLightReferenceThatFitsSeveralOrNoneIsAskedAbout() {
        val lamps = devices + listOf(
            dev.privateassistant.core.Device("casambi:unit:6", "Bedside Lamp", dev.privateassistant.core.DeviceKind.LIGHT, setOf(dev.privateassistant.core.Capability.ON_OFF), room = "Bedroom"),
            dev.privateassistant.core.Device("casambi:unit:7", "Bedroom Ceiling", dev.privateassistant.core.DeviceKind.LIGHT, setOf(dev.privateassistant.core.Capability.ON_OFF), room = "Bedroom"),
        )
        // "The lamp" with two lamps: asked, never guessed, and the model's call waits for the answer.
        val ask = assertIs<Plan.Ask>(plan("lights_off", "target" to "the lamp", devices = lamps))
        assertEquals("Which one do you mean: Floor Lamp or Bedside Lamp?", ask.question)
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "off")), ask.pending)
        // Two ceilings.
        assertEquals("Which one do you mean: Kitchen Ceiling or Bedroom Ceiling?", assertIs<Plan.Ask>(plan("lights_on", "target" to "ceiling", devices = lamps)).question)
        // Only one lamp in the home: that one.
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "on", "target" to "Floor Lamp")), call(plan("lights_on", "target" to "lamp")))
        // "The lights" still means every light, and a name that fits once acts.
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "on", "target" to "lights")), call(plan("lights_on", "target" to "lights", devices = lamps)))
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "on", "target" to "bedside lamp")), call(plan("lights_on", "target" to "bedside lamp", devices = lamps)))
        // Not in this home, and not a scene: asked, keeping the brightness the model read.
        val garage = assertIs<Plan.Ask>(plan("lights_set_brightness", "target" to "garage", "level" to "forty percent"))
        assertEquals("I don't know a light called garage. Which one do you mean?", garage.question)
        assertEquals(ToolCall("control_lights", jsonArgs("brightness" to 40)), garage.pending)
        // A follow-up with nothing to follow at all.
        assertEquals(Plan.Ask(CommandPlanner.WHICH_LIGHTS, ToolCall("control_lights", jsonArgs("action" to "off"))), plan("lights_off"))
        assertIs<Plan.Ask>(plan("followup_target", "target" to "bedroom"))
    }

    @Test
    fun theAnswerToAQuestionCompletesTheWaitingCall() {
        val waiting = ToolCall("control_lights", jsonArgs("brightness" to 40))
        assertEquals(ToolCall("control_lights", jsonArgs("brightness" to 40, "target" to "floor lamp")), call(plan("followup_target", "target" to "floor lamp", pending = waiting)))
        assertEquals(ToolCall("control_lights", jsonArgs("brightness" to 40, "target" to "bedroom")), call(plan("correct_target", "target" to "bedroom", pending = waiting)))
        // Nothing was done yet, so nothing is taken back.
        assertEquals(false, assertIs<Plan.Call>(plan("correct_target", "target" to "bedroom", pending = waiting)).undoFirst)
        // An answer that still does not fit asks again, with the same call waiting.
        assertEquals(waiting, assertIs<Plan.Ask>(plan("followup_target", "target" to "attic", pending = waiting)).pending)
        // A new command ignores the question.
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "off", "target" to "kitchen")), call(plan("lights_off", "target" to "kitchen", pending = waiting)))
    }

    @Test
    fun correctionsChangeTheLastLightsCommand() {
        val last = ToolCall("control_lights", jsonArgs("action" to "on", "target" to "kitchen"))
        // "I meant the bedroom": take the kitchen back, then the same call for the bedroom.
        assertEquals(Plan.Call(ToolCall("control_lights", jsonArgs("action" to "on", "target" to "bedroom")), undoFirst = true), plan("correct_target", "target" to "bedroom", last = last))
        // "No, the other one": take it back and ask which.
        assertEquals(Plan.Ask(CommandPlanner.WHICH, ToolCall("control_lights", jsonArgs("action" to "on")), undoFirst = true), plan("correct_other", last = last))
        // "Not that much": half the change, taken back.
        val brighter = ToolCall("control_lights", jsonArgs("target" to "kitchen", "brightness_change" to 25))
        assertEquals(ToolCall("control_lights", jsonArgs("target" to "kitchen", "brightness_change" to -12)), call(plan("correct_less", last = brighter)))
        val dimmer = ToolCall("control_lights", jsonArgs("target" to "kitchen", "brightness_change" to -10))
        assertEquals(ToolCall("control_lights", jsonArgs("target" to "kitchen", "brightness_change" to 5)), call(plan("correct_less", last = dimmer)))
        // A corrected target that is not in the home is asked about; the kitchen is not taken back yet.
        val ask = assertIs<Plan.Ask>(plan("correct_target", "target" to "attic", last = last))
        assertEquals(false, ask.undoFirst)
    }

    @Test
    fun aSceneNameSaidLikeALightActivatesTheScene() {
        assertEquals(ToolCall("activate_scene", jsonArgs("scene" to "Relax")), call(plan("lights_on", "target" to "relax")))
    }

    /** Alarms, reminders and lists: the real tools, with times, days and items passed on as said. */
    @Test
    fun alarmsRemindersAndListsCallTheirTools() {
        fun r(intent: String, vararg slots: Pair<String, String>) = call(plan(intent, *slots))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "set", "time" to "half past six", "day" to "tomorrow")), r("alarm_set", "time" to "half past six", "day" to "tomorrow"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "set", "time" to "7", "repeat" to "every weekday", "label" to "gym")), r("alarm_set", "time" to "7", "repeat" to "every weekday", "label" to "gym"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "cancel", "time" to "6:30")), r("alarm_cancel", "time" to "6:30", "day" to "tomorrow's"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "cancel_all")), r("alarm_cancel_all"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "list")), r("alarm_list", "day" to "tomorrow"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "stop")), r("alarm_stop"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "snooze")), r("alarm_snooze"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "snooze", "minutes" to 5)), r("alarm_snooze", "duration" to "five"))
        assertEquals(ToolCall("alarm", jsonArgs("action" to "snooze", "minutes" to 10)), r("alarm_snooze", "duration" to "10 minutes"))
        assertEquals(ToolCall("reminder", jsonArgs("action" to "add", "text" to "call mum", "time" to "5", "day" to "friday")), r("reminder_set", "task" to "call mum", "time" to "5", "day" to "friday"))
        assertEquals(ToolCall("reminder", jsonArgs("action" to "add", "text" to "check the oven", "in" to "an hour and a half")), r("reminder_set", "task" to "check the oven", "duration" to "an hour and a half"))
        assertEquals(ToolCall("reminder", jsonArgs("action" to "list")), r("reminder_list"))
        assertEquals(ToolCall("reminder", jsonArgs("action" to "cancel", "about" to "the bins")), r("reminder_cancel", "task" to "the bins"))
        assertEquals(ToolCall("reminder", jsonArgs("action" to "cancel_all")), r("reminder_cancel_all"))
        assertEquals(ToolCall("lists", jsonArgs("action" to "add", "items" to "eggs and bread")), r("list_add", "item" to "eggs and bread"))
        assertEquals(ToolCall("lists", jsonArgs("action" to "add", "items" to "milk", "list" to "shopping")), r("list_add", "item" to "milk", "list" to "grocery"))
        assertEquals(ToolCall("lists", jsonArgs("action" to "remove", "items" to "fix the gate", "list" to "todo")), r("list_remove", "item" to "fix the gate", "list" to "to-do"))
        assertEquals(ToolCall("lists", jsonArgs("action" to "read", "list" to "todo")), r("list_show", "list" to "jobs"))
        assertEquals(ToolCall("lists", jsonArgs("action" to "clear", "list" to "shopping")), r("list_clear", "list" to "shopping"))
    }

    /** Values the alarm, reminder and list tools would not understand go to the language model. */
    @Test
    fun alarmValuesTheToolsCannotReadGoToTheLanguageModel() {
        assertIs<Plan.Model>(plan("alarm_set"))
        assertIs<Plan.Model>(plan("alarm_set", "time" to "half six"))
        assertIs<Plan.Model>(plan("alarm_set", "time" to "7", "day" to "next week"))
        assertIs<Plan.Model>(plan("alarm_set", "time" to "7", "repeat" to "sometimes"))
        assertIs<Plan.Model>(plan("alarm_cancel_all", "day" to "tomorrow"))
        assertIs<Plan.Model>(plan("alarm_snooze", "duration" to "a bit"))
        assertIs<Plan.Model>(plan("reminder_set", "time" to "5"))
        assertIs<Plan.Model>(plan("reminder_set", "task" to "call mum", "duration" to "a while"))
        assertIs<Plan.Model>(plan("list_add", "item" to "tent", "list" to "packing"))
        assertIs<Plan.Model>(plan("list_add", "list" to "shopping"))
        val noTools = CommandPlanner(shippedTable, hasTool = { it !in setOf("alarm", "lists", "reminder", "run_routine") })
        assertIs<Plan.Model>(noTools.plan(Reading("alarm_set", 0.99f, mapOf("time" to "seven")), devices, null))
        assertIs<Plan.Model>(noTools.plan(Reading("run_routine", 0.99f, mapOf("routine" to "goodnight")), devices, null))
    }

    @Test
    fun aToolTheAppLacksIsNotCalled() {
        val noTimers = CommandPlanner(shippedTable, hasTool = { it != "timer" })
        assertIs<Plan.Model>(noTimers.plan(Reading("timer_start", 0.99f, mapOf("duration" to "five minutes")), devices, null))
    }

    @Test
    fun theHouseholdsTvAppsAreKnownApps() {
        val config = HomeConfig(tvApps = listOf(TvApp("com.example.cooking.tv", "Cooking Channel"), TvApp("com.a3.sgt", "ATRESplayer")))
        val withApps = CommandPlanner(shippedTable, config)
        fun open(app: String) = withApps.plan(Reading("tv_open_app", 0.99f, mapOf("app" to app)), devices, null)
        assertEquals(ToolCall("open_tv_app", jsonArgs("app" to "cooking channel")), call(open("cooking channel")))
        assertEquals(ToolCall("open_tv_app", jsonArgs("app" to "atresplayer")), call(open("atresplayer")))
        // Catalog apps the household hasn't used yet are known too; anything else still goes to the model.
        assertEquals(ToolCall("open_tv_app", jsonArgs("app" to "hbo")), call(open("hbo")))
        assertIs<Plan.Model>(open("front door"))
    }

    /** The owner's home has a light group, a room and a scene called "TV" besides the TV (nlu/data/tv-names-home.json). */
    private val tvNamedHome = devices + listOf(
        Device("casambi:unit:20", "TV light 1", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(on = true, level = 0.5f), room = "TV"),
        Device("casambi:group:20", "TV", DeviceKind.LIGHT_GROUP, setOf(Capability.ON_OFF, Capability.DIM), room = "TV", memberIds = listOf("casambi:unit:20")),
        Device("casambi:scene:20", "TV", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
    )

    /** When the model says lights, the home's light group called "TV" is meant; in a home without one, the TV is not a light. */
    @Test
    fun aLightsReadingOfTheTvsNameIsTheLightGroupOfThatName() {
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "off", "target" to "tv")), call(plan("lights_off", "target" to "tv", devices = tvNamedHome)))
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "off", "target" to "the tv")), call(plan("lights_off", "target" to "the tv", devices = tvNamedHome)))
        // A lights_on reading: the group's exact name beats the scene's, as for any room and scene.
        assertEquals(ToolCall("control_lights", jsonArgs("action" to "on", "target" to "tv")), call(plan("lights_on", "target" to "tv", devices = tvNamedHome)))
        assertIs<Plan.Model>(plan("lights_off", "target" to "tv"))
        // The TV's own readings stay the TV's, and the scene's the scene's.
        assertEquals(ToolCall("control_tv", jsonArgs("action" to "off")), call(plan("tv_off", "device" to "tv", devices = tvNamedHome)))
        assertEquals(ToolCall("activate_scene", jsonArgs("scene" to "TV")), call(plan("scene_activate", "scene" to "tv", devices = tvNamedHome)))
    }

    /**
     * "set the TV lights to 30 percent" read as {device: "tv", target: "lights"}: the model marked the TV inside a
     * lights request, so "lights" is not the whole target. It set every light; now the language model gets it.
     */
    @Test
    fun aLightsReadingThatAlsoMarksTheTvGoesToTheLanguageModel() {
        assertIs<Plan.Model>(plan("lights_set_brightness", "device" to "tv", "target" to "lights", "level" to "30 percent", devices = tvNamedHome))
        assertIs<Plan.Model>(plan("lights_off", "device" to "tv", "target" to "lights", devices = tvNamedHome))
        assertIs<Plan.Model>(plan("lights_off", "device" to "tv"))
        // The marker still only marks the TV for the TV's own intents.
        assertTrue(call(plan("tv_open_app", "app" to "mubi", "device" to "tv", devices = tvNamedHome)).args.toString().contains("mubi"))
    }
}
