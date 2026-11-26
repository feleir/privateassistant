package dev.privateassistant.assistant

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.Home
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.TvTool
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Mute and unmute through the shipped command model, as checked on the owner's TV (26 November): "unmute" was
 * trained as a way of saying "mute" while the key was only a toggle, so with the tool following the TV's mute flag
 * "unmute the tv" on a muted TV did nothing. The model now has its own unmute intent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MuteUnderstandingTest {
    private suspend fun kotlinx.coroutines.test.TestScope.say(text: String, muted: Boolean): Pair<AssistantReply, List<Command>> {
        val tv = Device("tv:1", "TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE, Capability.VOLUME), DeviceState(on = true, muted = muted))
        val driver = FakeDriver("tv", listOf(tv))
        val home = Home(backgroundScope).also { it.addDriver(driver) }
        home.devices.first { it.isNotEmpty() }
        val reply = Assistant(home, ToolRegistry(listOf(TvTool(home))), null, understanding = commandModel).handle(text)
        return reply to driver.log.map { it.second }
    }

    @Test
    fun unmuteUnmutesAMutedTv() = runTest {
        for (text in listOf("unmute the tv", "unmute", "turn the sound back on")) {
            val (reply, sent) = say(text, muted = true)
            assertEquals(listOf<Command>(Command.PressKey(TvKey.MUTE)), sent, text)
            assertEquals("TV unmuted.", reply.text, text)
        }
    }

    @Test
    fun muteTwiceStaysMuted() = runTest {
        val (first, sent) = say("mute the tv", muted = false)
        assertEquals(listOf<Command>(Command.PressKey(TvKey.MUTE)), sent)
        assertEquals("TV muted.", first.text)
        val (again, none) = say("mute the tv", muted = true)
        assertEquals(emptyList(), none)
        assertEquals("The TV is already muted.", again.text)
    }
}
