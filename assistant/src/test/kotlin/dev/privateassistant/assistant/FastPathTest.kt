package dev.privateassistant.assistant

import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.int
import dev.privateassistant.core.str
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FastPathTest {
    private val devices = sampleLights() + sampleTv()
    private val fp = FastPath()

    private fun parse(s: String): ToolCall? = fp.parse(s, devices)

    private fun lights(s: String): ToolCall {
        val c = assertNotNull(parse(s), "no match for: $s")
        assertEquals("control_lights", c.name, s)
        return c
    }

    @Test
    fun onOff() {
        for (s in listOf(
            "Turn on the kitchen", "turn the kitchen on", "switch on the kitchen lights", "Kitchen on.",
            "kitchen lights on", "please turn on the kitchen light", "Could you turn the kitchen lights on, please?",
        )) {
            val c = lights(s)
            assertEquals("on", c.args.str("action"), s)
            assertEquals("kitchen", c.args.str("target")?.replace("the ", "")?.replace(" lights", "")?.replace(" light", ""), s)
        }
        assertEquals("off", lights("turn off the floor lamp").args.str("action"))
        assertEquals("off", lights("floor lamp off").args.str("action"))
        assertEquals("off", lights("turn the lights off").args.str("action"))
        assertEquals("all", lights("turn off all the lights").args.str("target")?.let { if ("all" in it) "all" else it })
        assertEquals("off", lights("lights out").args.str("action"))
        assertEquals("off", lights("turn everything off").args.str("action"))
    }

    @Test
    fun brightness() {
        assertEquals(40, lights("set the kitchen to 40 percent").args.int("brightness"))
        assertEquals(40, lights("set the kitchen to forty percent").args.int("brightness"))
        assertEquals(20, lights("dim the floor lamp to 20").args.int("brightness"))
        assertEquals(75, lights("kitchen at 75%").args.int("brightness"))
        assertEquals(25, lights("bedroom to twenty five percent").args.int("brightness"))
        assertEquals(100, lights("set the bedroom to full brightness").args.int("brightness"))
        assertEquals(50, lights("kitchen lights to half").args.int("brightness"))
        assertEquals(100, lights("set the lights to a hundred percent").args.int("brightness"))
        assertEquals(-25, lights("dim the kitchen").args.int("brightness_change"))
        assertEquals(25, lights("brighten the bedroom").args.int("brightness_change"))
        assertEquals(-10, lights("dim the kitchen a bit").args.int("brightness_change"))
        assertEquals(25, lights("make the kitchen brighter").args.int("brightness_change"))
        assertEquals(-25, lights("kitchen dimmer").args.int("brightness_change"))
    }

    @Test
    fun colour() {
        assertEquals("warm", lights("make the kitchen warm white").args.str("white"))
        assertEquals("blue", lights("set the floor lamp to blue").args.str("color"))
        assertEquals("red", lights("floor lamp red").args.str("color"))
        assertEquals("daylight", lights("set the kitchen lights to daylight").args.str("white"))
    }

    @Test
    fun scenes() {
        assertEquals("Movie Time", parse("activate movie time")?.args?.str("scene"))
        assertEquals("Movie Time", parse("movie time")?.args?.str("scene"))
        assertEquals("Relax", parse("set the relax scene")?.args?.str("scene"))
        assertEquals("Relax", parse("relax mode")?.args?.str("scene"))
        assertEquals("Movie Time", parse("turn on movie time")?.args?.str("scene"))
    }

    @Test
    fun tv() {
        fun action(s: String) = assertNotNull(parse(s), s).also { assertEquals("control_tv", it.name, s) }.args.str("action")
        assertEquals("on", action("turn on the tv"))
        assertEquals("off", action("switch the television off"))
        assertEquals("off", action("tv off"))
        assertEquals("pause", action("pause"))
        assertEquals("pause", action("pause the tv"))
        assertEquals("play", action("resume"))
        assertEquals("volume_up", action("volume up"))
        assertEquals("volume_down", action("turn the volume down"))
        assertEquals("volume_down", action("lower the volume"))
        assertEquals("mute", action("mute the tv"))
        assertEquals("back", action("go back"))
        assertEquals(5, parse("volume up 5")?.args?.int("amount"))
        assertEquals(30, parse("set the volume to 30 percent")?.args?.int("amount"))
        assertEquals("set_volume", parse("tv volume to 30")?.args?.str("action"))
        val open = assertNotNull(parse("open netflix"))
        assertEquals("open_tv_app", open.name)
        assertEquals("netflix", open.args.str("app"))
        assertEquals("youtube", parse("launch youtube on the tv")?.args?.str("app"))
    }

    @Test
    fun timers() {
        assertEquals(300, parse("set a timer for 5 minutes")?.args?.int("seconds"))
        assertEquals(300, parse("set a five minute timer")?.args?.int("seconds"))
        assertEquals(5400, parse("timer for 1 hour and 30 minutes")?.args?.int("seconds"))
        assertEquals(90, parse("start a timer for ninety seconds")?.args?.int("seconds"))
        assertEquals(1800, parse("set a timer for half an hour")?.args?.int("seconds"))
        val pasta = assertNotNull(parse("set a pasta timer for 10 minutes"))
        assertEquals(600, pasta.args.int("seconds"))
        assertEquals("pasta", pasta.args.str("label"))
        assertEquals("eggs", parse("set a timer for 6 minutes for the eggs")?.args?.str("label"))
        assertEquals("cancel", parse("cancel the timer")?.args?.str("action"))
        assertEquals("status", parse("how much time is left")?.args?.str("action"))
    }

    @Test
    fun info() {
        assertEquals("get_time", parse("What time is it?")?.name)
        assertEquals("date", parse("what's the date today")?.args?.str("what"))
        assertEquals("get_weather", parse("what's the weather like")?.name)
        assertEquals("tomorrow", parse("what's the weather tomorrow")?.args?.str("day"))
        assertEquals("paris", parse("what's the weather in Paris")?.args?.str("location"))
        assertEquals("get_weather", parse("will it rain tomorrow")?.name)
        assertEquals("get_news", parse("what's the news")?.name)
        assertEquals("get_news", parse("read me the headlines")?.name)
        assertEquals("home_status", parse("which lights are on")?.name)
        assertEquals("kitchen", parse("is the kitchen light on")?.args?.str("target")?.removePrefix("the "))
    }

    @Test
    fun leavesEverythingElseToTheModel() {
        for (s in listOf(
            "", "off", "on", "red", "warm", "what's going on", "turn on the garage", "who was the first person on the moon",
            "tell me a joke", "set the mood", "how do I turn off notifications", "is it on", "what is orange",
            "make it cozy in here", "turn off the oven", "remind me to call mum", "what should I watch on netflix",
        )) {
            assertNull(parse(s), "should not match: '$s' -> ${parse(s)}")
        }
    }

    @Test
    fun withoutTvNothingIsSentToIt() {
        val fp = FastPath()
        assertNull(fp.parse("turn on the tv", sampleLights()))
        assertNull(fp.parse("pause", sampleLights()))
    }

    /** Each of these was produced by the speech recogniser from a correctly spoken command. */
    @Test
    fun misheardCommandWordsAreRepaired() {
        assertEquals("on", lights("Twitch the kitchen lights on.").args.str("action"))
        assertEquals("on", lights("Which the kitchen lights on.").args.str("action"))
        assertEquals(30, lights("Didn't the kitchen to 30 percent?").args.int("brightness"))
        assertEquals(30, lights("Dimmed the kitchen to 30%.").args.int("brightness"))
        assertEquals("off", lights("Run off the floor lamp.").args.str("action"))
        assertEquals("off", lights("Off the floor lamp.").args.str("action"))
        assertEquals("get_weather", parse("Plus the weather tomorrow.")?.name)
        // A sentence that already means something is left alone.
        assertEquals("home_status", parse("which lights are on")?.name)
        assertNull(parse("which film should we watch"))
        assertNull(parse("then the dog ran off"))
    }

    @Test
    fun numberWords() {
        assertEquals("set to 25 percent", Numbers.wordsToDigits("set to twenty five percent"))
        assertEquals("100 percent", Numbers.wordsToDigits("a hundred percent"))
        assertEquals("100", Numbers.wordsToDigits("one hundred"))
        assertEquals("90 seconds", Numbers.wordsToDigits("ninety seconds"))
        assertEquals("room 2 and 3", Numbers.wordsToDigits("room two and three"))
    }
}
