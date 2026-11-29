package dev.privateassistant.app

import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.voice.VoiceController
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.assistant.AssistantReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/** The controller's side of "Listen for a follow-up" that runs without a microphone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FollowUpControllerTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    /** A typed request never opens the microphone, and never turns the TV down. */
    @Test
    fun aTypedRequestDoesNotListenForAFollowUp() = runBlocking {
        assertEquals(true, graph.settings.value.followUpEnabled)
        val hook = Collections.synchronizedList(mutableListOf<Boolean>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val voice = VoiceController(app, graph.settings, graph.models, graph.speaker, scope, onListeningChanged = { hook += it }) {
            AssistantReply("Kitchen off.", AssistantReply.Route.FAST_PATH)
        }
        val seen = Collections.synchronizedList(mutableListOf<Boolean>())
        val watch = scope.launch { voice.state.collect { seen += it.followUp || it.phase == VoicePhase.LISTENING } }
        voice.submitText("turn off the kitchen")
        val done = withTimeout(5_000) { voice.state.first { it.reply == "Kitchen off." && it.phase != VoicePhase.THINKING } }
        assertFalse(done.followUp)
        // The collector may still be adding: read both lists under their own locks.
        assertFalse("never listening", synchronized(seen) { seen.any { it } })
        assertEquals("the TV is left alone", emptyList<Boolean>(), synchronized(hook) { hook.toList() })
        watch.cancel()
        scope.cancel()
    }
}
