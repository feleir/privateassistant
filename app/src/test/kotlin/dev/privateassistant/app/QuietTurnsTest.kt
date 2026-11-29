package dev.privateassistant.app

import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.voice.VoiceController
import dev.privateassistant.app.voice.VoiceNotice
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * A request that was heard never ends in silence by accident (docs/TESTING.md, "Why nothing was said"): a failure, a
 * blank answer or a cancellation nobody asked for says the failed sentence, and a request that was abandoned does
 * not end the one after it. Silence stays for what is meant to be quiet (noise in a follow-up window).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuietTurnsTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said = Collections.synchronizedList(mutableListOf<String>())

    @After
    fun end() = scope.cancel()

    private fun voice(handle: suspend (String) -> AssistantReply) =
        VoiceController(app, graph.settings, graph.models, graph.speaker, scope, sayAloud = { said += it }, handle = handle)

    @Test
    fun anAnswerIsSaidAsBefore() = runBlocking {
        val voice = voice { AssistantReply("Wikipedia says: Al dente means cooked to be firm to the bite.", AssistantReply.Route.MODEL) }
        voice.submitText("what does al dente mean", speak = true)
        withTimeout(5_000) { voice.state.first { it.reply.isNotEmpty() && it.phase != VoicePhase.THINKING && it.phase != VoicePhase.SPEAKING } }
        assertEquals(listOf("Wikipedia says: Al dente means cooked to be firm to the bite."), said.toList())
        assertNull(voice.state.value.notice)
    }

    @Test
    fun aSpokenRequestThatFailsSaysSo() = runBlocking {
        val voice = voice { throw IllegalStateException("boom") }
        voice.submitText("what does al dente mean", speak = true)
        withTimeout(5_000) { voice.state.first { it.notice != null && it.phase != VoicePhase.THINKING && it.phase != VoicePhase.SPEAKING } }
        assertEquals(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE), voice.state.value.notice)
        assertEquals(listOf(Say.Voice.wentWrong()), said.toList())
    }

    /** A cancellation thrown from below while the request is still wanted: before, the request ended with nothing at all. */
    @Test
    fun aStrayCancellationIsAFailureNotSilence() = runBlocking {
        val voice = voice { throw CancellationException("not ours") }
        voice.submitText("what does al dente mean", speak = true)
        withTimeout(5_000) { voice.state.first { it.notice != null } }
        withTimeout(5_000) { voice.state.first { it.phase != VoicePhase.THINKING && it.phase != VoicePhase.SPEAKING } }
        assertEquals(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE), voice.state.value.notice)
        assertEquals(listOf(Say.Voice.wentWrong()), said.toList())
    }

    /** An answer with no words would be said as nothing and shown as nothing. */
    @Test
    fun aBlankAnswerIsAFailureNotSilence() = runBlocking {
        val voice = voice { AssistantReply("  ", AssistantReply.Route.MODEL) }
        voice.submitText("what does al dente mean", speak = true)
        withTimeout(5_000) { voice.state.first { it.notice != null } }
        assertEquals(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE), voice.state.value.notice)
        assertEquals(listOf(Say.Voice.wentWrong()), said.toList())

        // Typed: shown, not said.
        said.clear()
        val typed = voice { AssistantReply("", AssistantReply.Route.MODEL) }
        typed.submitText("what does al dente mean")
        withTimeout(5_000) { typed.state.first { it.notice != null } }
        assertEquals(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE), typed.state.value.notice)
        assertEquals(emptyList<String>(), said.toList())
    }

    /**
     * A request abandoned for a new one (Stop, a tap, the wake phrase over the answer) finishes in the background, and
     * may do so only once the new one is under way. It must not put the new one back to idle: on the microphone thread
     * that dropped the new request just after it was recognised, with nothing said.
     */
    @Test
    fun anAbandonedRequestDoesNotEndTheOneAfterIt() = runBlocking {
        val secondStarted = CompletableDeferred<Unit>()
        val secondGoes = CompletableDeferred<Unit>()
        val voice = voice { text ->
            if (text == "first") {
                try {
                    awaitCancellation()
                } finally {
                    // The abandoned request ends only once the next one is being worked on.
                    withContext(NonCancellable) { secondStarted.await() }
                }
            }
            secondStarted.complete(Unit)
            secondGoes.await()
            AssistantReply("Al dente means firm to the bite.", AssistantReply.Route.MODEL)
        }
        voice.submitText("first")
        withTimeout(5_000) { voice.state.first { it.phase == VoicePhase.THINKING } }
        voice.submitText("second")
        withTimeout(5_000) { secondStarted.await() }
        val idle = withTimeoutOrNull(1_000) { voice.state.first { it.phase == VoicePhase.IDLE || it.phase == VoicePhase.OFF } }
        assertNull("the abandoned request ended the one after it", idle)
        secondGoes.complete(Unit)
        val done = withTimeout(5_000) { voice.state.first { it.reply == "Al dente means firm to the bite." && it.phase != VoicePhase.THINKING } }
        assertEquals("second", done.heard)
    }
}
