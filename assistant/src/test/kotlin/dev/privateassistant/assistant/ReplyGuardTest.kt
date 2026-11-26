package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.jsonArgs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplyGuardTest {
    private val names = listOf("Kitchen Island", "Kitchen Ceiling", "Floor Lamp", "Sofa Spots", "Bedside Lamp", "Hallway", "Kitchen", "Living Room", "Bedroom", "Movie Night", "Netflix", "YouTube")

    private fun input(request: String, vararg steps: Triple<String, Boolean, String>, args: Map<String, Any> = emptyMap()) =
        ReplyInput(request, steps.map { (tool, ok, msg) -> ReplyStep(ToolCall(tool, jsonArgs(*args.toList().toTypedArray())), ok, msg) }, names = names)

    private fun ok(tool: String, msg: String) = Triple(tool, true, msg)
    private fun fail(tool: String, msg: String) = Triple(tool, false, msg)

    private val kitchenAndTimer = input("kitchen off and a timer for ten minutes", ok("control_lights", "Kitchen off."), ok("timer", "Timer set for 10 minutes."))

    private fun passes(reply: String, input: ReplyInput) = assertNull(ReplyGuard.check(reply, input), "expected \"$reply\" to pass")
    private fun fails(reply: String, input: ReplyInput, reason: String) {
        val got = assertNotNull(ReplyGuard.check(reply, input), "expected \"$reply\" to fail")
        assertTrue(got.startsWith(reason), "\"$reply\": expected \"$reason…\", got \"$got\"")
    }

    // ---- what passes -----------------------------------------------------------

    @Test
    fun theToolSentencesThemselvesPass() = passes("Kitchen off. Timer set for 10 minutes.", kitchenAndTimer)

    @Test
    fun aSmoothedCombinationPasses() {
        passes("The kitchen is off, and your timer is set for 10 minutes.", kitchenAndTimer)
        passes("Kitchen's off and the timer is running for ten minutes.", kitchenAndTimer)
        passes("Done: the kitchen lights are off and a 10-minute timer is set.", kitchenAndTimer)
    }

    @Test
    fun aKindFailurePasses() {
        val i = input("turn on the tv and the floor lamp", fail("control_tv", "The TV isn't reachable."), ok("control_lights", "Floor Lamp on."))
        passes("The Floor Lamp is on, but I couldn't reach the TV.", i)
        passes("Sorry, the TV isn't reachable. The Floor Lamp is on.", i)
    }

    @Test
    fun numberWordsAndTimesMatchByValue() {
        val i = input("alarm for 6:30 tomorrow", ok("alarm", "Alarm set for 6:30 tomorrow."))
        passes("Your alarm is set for 6:30 tomorrow.", i)
        passes("I've set your alarm for six thirty tomorrow.", i)
        val t = input("timer for twenty five minutes", ok("timer", "Timer set for 25 minutes."))
        passes("Your 25-minute timer is running.", t)
        passes("Timer set for twenty-five minutes.", t)
    }

    @Test
    fun aQuestionPassesWhenAResultAsks() {
        val i = input("cancel my alarm", fail("alarm", "You have 2 alarms, 6:30 tomorrow and 9:00 on Saturday. Which one should I cancel?"))
        passes("You have 2 alarms, at 6:30 tomorrow and 9:00 on Saturday. Which one should I cancel?", i)
    }

    @Test
    fun aNegativeResultMayBeRepeated() {
        val i = input("any alarms?", ok("alarm", "You have no alarms set."))
        passes("You don't have any alarms set.", i)
    }

    @Test
    fun callArgumentsCountAsInput() {
        val i = ReplyInput("make it brighter", listOf(ReplyStep(ToolCall("control_lights", jsonArgs("target" to "Hallway", "brightness" to 70)), true, "Hallway at 70 percent.")), names = names)
        passes("The Hallway is at 70 percent now.", i)
    }

    @Test
    fun possessivesAndContractionsAreFine() {
        val i = input("is the kitchen on", ok("home_status", "Kitchen Island at 80 percent is on."))
        passes("The Kitchen Island's on, at 80 percent.", i)
    }

    // ---- invented facts -----------------------------------------------------------

    @Test
    fun anInventedNumberFails() {
        fails("The kitchen is off and your timer is set for 15 minutes.", kitchenAndTimer, "number")
        fails("Kitchen off, and a timer for fifteen minutes.", kitchenAndTimer, "number")
        fails("Kitchen off. Timer set for 10 minutes, ending at 6:10.", kitchenAndTimer, "number")
        fails("Kitchen off at 50%, timer 10 minutes.", kitchenAndTimer, "number")
    }

    @Test
    fun anInventedTimeFails() {
        val i = input("wake me at 7", ok("alarm", "Alarm set for 7:00 tomorrow."))
        fails("Your alarm is set for 7 am tomorrow.", i, "not in the input: am")
        fails("Alarm set for 7:30 tomorrow.", i, "number")
        fails("Alarm set for noon.", i, "number")
        fails("Your alarm is set for 7:00 on Thursday.", i, "name")
        fails("Your alarm is set for 7:00 tonight.", i, "not in the input: tonight")
    }

    @Test
    fun anInventedNameFails() {
        fails("The Garage is off and your timer is set for 10 minutes.", kitchenAndTimer, "name not in the input: Garage")
        fails("Kitchen off and the timer for 10 minutes is set, Sarah.", kitchenAndTimer, "name")
        fails("Netflix is paused. Kitchen off, timer 10 minutes.", kitchenAndTimer, "name not in the input: Netflix")
    }

    @Test
    fun anInventedSentenceStartingNameFails() {
        val i = input("pause the tv", ok("control_tv", "Paused."))
        fails("Spotify is paused.", i, "name not in the input: Spotify")
    }

    @Test
    fun aHomeNameInLowerCaseThatWasNotTouchedFails() {
        fails("The kitchen is off, the bedroom too, and your timer is set for 10 minutes.", kitchenAndTimer, "home name not in the input: Bedroom")
        fails("Kitchen off and the floor lamp too; timer set for 10 minutes.", kitchenAndTimer, "home name not in the input: Floor Lamp")
    }

    @Test
    fun anotherKindOfThingFails() {
        fails("The kitchen is off and your alarm is set for 10 minutes.", kitchenAndTimer, "not in the input: alarm")
        fails("Kitchen off, the TV too, and a timer for 10 minutes.", kitchenAndTimer, "name not in the input: TV")
        val w = input("weather", ok("get_weather", "It's 7 degrees and overcast. Today's high is 9, low 4."))
        fails("It's 7 degrees and overcast with rain later. High 9, low 4 today.", w, "not in the input: rain")
        fails("It's 7 degrees and overcast tomorrow, high 9 and low 4.", w, "not in the input: tomorrow")
    }

    @Test
    fun aFlippedStateFails() {
        fails("The kitchen is on, and your timer is set for 10 minutes.", kitchenAndTimer, "not in the input: on")
        val on = input("floor lamp on", ok("control_lights", "Floor Lamp on."))
        fails("The Floor Lamp is off.", on, "not in the input: off")
    }

    @Test
    fun onAsAPrepositionIsNotAState() {
        val i = input("add milk", ok("lists", "I've added milk to the shopping list."))
        passes("Milk is on your shopping list now.", i)
        val alarm = input("alarm off for friday", ok("alarm", "Your alarm for 7:00 on Friday is cancelled."))
        passes("Your alarm for 7:00 on Friday is cancelled.", alarm)
    }

    // ---- failures and success must be said as they were -------------------------------

    @Test
    fun aFailureThatIsNotMentionedFails() {
        val i = input("turn on the tv and the floor lamp", fail("control_tv", "The TV isn't reachable."), ok("control_lights", "Floor Lamp on."))
        fails("The TV and the Floor Lamp are on.", i, "a failure")
        fails("The Floor Lamp is on.", i, "a failure")
    }

    /** Seen on the tablet with Gemma 3 270M: the request's words echoed back as if they had happened. */
    @Test
    fun aFailedRequestEchoedAsDoneFails() {
        val alarm = input("cancel the alarm at 8", fail("alarm", "You don't have an alarm at 8:00."))
        fails("Alarm at 8:00.", alarm, "a failure")
        val lights = input("turn off the lights", fail("control_lights", "I couldn't find a light called those."))
        fails("The lights are off, and I couldn't find those.", lights, "not in the input: off")
        val tvOn = input("turn on the tv", fail("control_tv", "The TV isn't reachable."))
        fails("The TV is on, but it isn't reachable.", tvOn, "not in the input: on")
        passes("Sorry, the TV isn't reachable.", tvOn)
    }

    /** Seen on the tablet with Gemma 3 1B. */
    @Test
    fun twoStatesMustStayWithTheirNames() {
        val i = input("upstairs off and downstairs on", ok("control_lights", "Upstairs off."), ok("control_lights", "Downstairs on."))
        fails("You're upstairs and downstairs are on.", i, "a result is not kept whole: Upstairs off.")
        fails("The upstairs is on and downstairs is off.", i, "a state is swapped")
        passes("Upstairs is off and downstairs is on.", i)
    }

    /** Seen on the tablet with Gemma 3 1B: the question was the reply, and it was lost. */
    @Test
    fun aQuestionFromAResultMustStillBeAsked() {
        val i = input("set an alarm", fail("alarm", "What time should the alarm be?"))
        fails("I'm sorry, I couldn't set an alarm without a time. Please try again later.", i, "drops the question")
        passes("What time should I set the alarm for?", i)
    }

    /** Seen on the Mac with Gemma 3 270M. */
    @Test
    fun aLookupKeepsItsNumbersAndAQuestionItsWord() {
        val alarms = input("what alarms do I have", ok("alarm", "You have 3 alarms: 6:30 tomorrow, 8:00 on Saturday and 7:15 on Monday."))
        fails("You have 3 alarms.", alarms, "drops a number")
        passes("You have 3 alarms: 6:30 tomorrow, 8 on Saturday and 7:15 on Monday.", alarms)
        val which = input("cancel my reminder", fail("reminder", "You have 2 reminders. Which one should I cancel?"))
        fails("You have 2 reminders. Should I cancel them?", which, "changes the question")
        passes("You have 2 reminders. Which one should I cancel?", which)
    }

    @Test
    fun quotedWordsMustBeInTheInput() {
        val i = input("turn off the lights", fail("control_lights", "I couldn't find a light called those."))
        fails("I couldn't find any lights that were named \"sno.\"", i, "quotes something")
        passes("Sorry, I couldn't find a light called \"those\".", i)
    }

    @Test
    fun aSuccessDescribedAsAFailureFails() {
        fails("Sorry, I couldn't turn off the kitchen, but the timer is set for 10 minutes.", kitchenAndTimer, "says something failed")
    }

    @Test
    fun aResultThatIsLeftOutFails() {
        fails("Done, the kitchen is off.", kitchenAndTimer, "drops a number: 10")
        assertTrue(ReplyGuard.problems("Done, the kitchen is off.", kitchenAndTimer).contains("a result is not mentioned: Timer set for 10 minutes."))
        fails("Your timer is set for 10 minutes.", kitchenAndTimer, "a result is not mentioned: Kitchen off.")
    }

    @Test
    fun anInventedQuestionFails() {
        fails("The kitchen is off and the timer is set for 10 minutes. Is there anything else?", kitchenAndTimer, "asks a question")
    }

    // ---- shape -------------------------------------------------------------------

    @Test
    fun tooLongOrTooManySentencesFails() {
        fails("The kitchen is off. The timer is set for 10 minutes. Enjoy.", kitchenAndTimer, "too many sentences")
        val long = "The kitchen is off now and your timer is set for 10 minutes so you can relax while you wait for it and I will let you know when it rings out loud for you."
        fails(long, kitchenAndTimer, "too long")
    }

    @Test
    fun listsAndMarkdownFail() {
        fails("**Kitchen** off, timer set for 10 minutes.", kitchenAndTimer, "list or markdown")
        fails("- Kitchen off\n- Timer set for 10 minutes", kitchenAndTimer, "list or markdown")
        fails("Kitchen off.\nTimer set for 10 minutes.", kitchenAndTimer, "list or markdown")
        fails("", kitchenAndTimer, "empty")
    }

    // ---- the pieces ----------------------------------------------------------------

    @Test
    fun numbersAreReadAsValues() {
        assertEquals(setOf(7L, 30L), ReplyGuard.numbers("at 7:30"))
        assertEquals(setOf(25L), ReplyGuard.numbers("twenty-five minutes"))
        assertEquals(setOf(20L, 5L), ReplyGuard.numbers("twenty minutes and five seconds"))
        assertEquals(setOf(50L), ReplyGuard.numbers("50% brightness"))
        assertEquals(setOf(12L), ReplyGuard.numbers("at noon"))
        assertEquals(setOf(0L), ReplyGuard.numbers("07:00").minus(7L))
        assertEquals(emptySet(), ReplyGuard.numbers("the kitchen is off"))
    }

    @Test
    fun sentencesIgnoreTimesOfDay() {
        assertEquals(1, ReplyGuard.sentences("Your alarm is at 7 a.m. tomorrow.").size)
        assertEquals(2, ReplyGuard.sentences("Kitchen off. Timer set!").size)
    }
}
