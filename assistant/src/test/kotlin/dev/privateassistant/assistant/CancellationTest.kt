package dev.privateassistant.assistant

import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A model call that cannot be interrupted must not hold up the timeout, the Stop button or the next request. */
class CancellationTest {

    /** Blocks like a native call: it ignores cancellation until [release] is counted down, then asks to turn everything on. */
    private class StuckEngine : LlmEngine {
        override val isAvailable = true
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn = withContext(Dispatchers.IO + Job()) {
                started.countDown()
                release.await()
                returned.countDown()
                LlmTurn("", listOf(ToolCall(LightsTool.NAME, jsonArgs("target" to "all", "action" to "on"))))
            }
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Done.")
            override fun close() = closed.countDown()
        }
    }

    private fun <T> withHome(block: suspend CoroutineScope.(Home, FakeDriver) -> T): T = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try {
            val lights = FakeDriver("casambi", sampleLights())
            val home = Home(scope).also { it.addDriver(lights) }
            home.devices.first { it.isNotEmpty() }
            block(home, lights)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun timeoutAnswersWhileTheModelCallIsStillRunningAndItsLateAnswerNeverActs() = withHome { home, lights ->
        val engine = StuckEngine()
        val assistant = Assistant(home, ToolRegistry(listOf(LightsTool(home))), engine, modelTimeoutMillis = 300)
        val start = System.nanoTime()
        val reply = assistant.handle("make it nice in here")
        val millis = (System.nanoTime() - start) / 1_000_000
        assertEquals("Sorry, that took too long.", reply.text)
        assertTrue(millis < 3000, "the timeout waited $millis ms for the stuck call")
        assertEquals(1L, engine.returned.count, "the model call is still running")

        // The call finally returns with a tool call: it is abandoned, so nothing is switched.
        engine.release.countDown()
        assertTrue(engine.closed.awaitSuspending(), "the session is closed once the call ends")
        delay(100)
        assertTrue(lights.log.isEmpty(), "an abandoned answer acted: ${lights.log}")
    }

    @Test
    fun stopReturnsAtOnceEvenIfTheModelCallIgnoresIt() = withHome { home, lights ->
        val engine = StuckEngine()
        val assistant = Assistant(home, ToolRegistry(listOf(LightsTool(home))), engine)
        val job = launch(Dispatchers.Default) { assistant.handle("make it nice in here") }
        assertTrue(engine.started.awaitSuspending())
        withTimeout(2000) { job.cancelAndJoin() }
        engine.release.countDown()
        assertTrue(engine.closed.awaitSuspending())
        delay(100)
        assertTrue(lights.log.isEmpty())
    }

    @Test
    fun runnerReturnsOnCancelButKeepsTheNextSessionOutUntilTheCallEnds() = runBlocking {
        val runner = SerialRunner("test-model")
        val release = CountDownLatch(1)
        val cancelAsked = AtomicBoolean(false)
        val cleanedUp = AtomicBoolean(false)
        val order = AtomicInteger()

        runner.acquire()
        val started = CountDownLatch(1)
        val first = async(Dispatchers.Default) {
            runner.call(onCancel = { cancelAsked.set(true) }) {
                started.countDown()
                // A native call that ignores interrupts and only stops when told to.
                while (!release.await(10, TimeUnit.MILLISECONDS)) { /* busy */ }
                order.incrementAndGet()
            }
        }
        // Wait until the call is really running: a call cancelled before it starts is skipped instead
        // (tested separately), and a fixed delay made this test fail on a busy machine.
        assertTrue(started.await(5, TimeUnit.SECONDS), "the first call never started")
        withTimeout(1000) { first.cancelAndJoin() }
        assertTrue(cancelAsked.get(), "the native call was asked to stop")
        runner.release { cleanedUp.set(true) }

        // The next session waits until the abandoned call has ended and been cleaned up.
        val second = async(Dispatchers.Default) {
            runner.acquire()
            try {
                assertTrue(cleanedUp.get(), "a second session started before the first was closed")
                runner.call { order.incrementAndGet() }
            } finally {
                runner.release()
            }
        }
        delay(200)
        assertFalse(second.isCompleted, "the second session overlapped the first")
        release.countDown()
        assertEquals(2, withTimeout(5000) { second.await() })
    }

    /**
     * A cancellation the model's call threw by itself, while the request is still wanted (a native call that was
     * stopped, a future cancelled underneath), is a failure with its sentence. Passed on as a cancellation it ended the
     * spoken request with nothing said and nothing in the log.
     */
    @Test
    fun aStrayCancellationFromTheModelIsAFailureNotSilence() = withHome { home, lights ->
        val engine = object : LlmEngine {
            override val isAvailable = true
            override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>) = object : LlmSession {
                override suspend fun send(userText: String, preamble: String?): LlmTurn = throw java.util.concurrent.CancellationException("not ours")
                override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("Done.")
                override fun close() {}
            }
        }
        val reply = Assistant(home, ToolRegistry(listOf(LightsTool(home))), engine).handle("what does al dente mean")
        assertEquals(dev.privateassistant.core.i18n.Say.Assistant.modelFailed(), reply.text)
        assertTrue(lights.log.isEmpty())
    }

    @Test
    fun runnerSkipsACallCancelledBeforeItStarts() = runBlocking {
        val runner = SerialRunner("test-model")
        val gate = CountDownLatch(1)
        val ran = AtomicBoolean(false)
        val blocker = async(Dispatchers.Default) { runner.call { gate.await() } }
        delay(50)
        val queued = async(Dispatchers.Default) { runner.call { ran.set(true) } }
        delay(50)
        queued.cancelAndJoin()
        gate.countDown()
        blocker.await()
        runner.call { } // drains the worker
        assertFalse(ran.get())
    }
}

private suspend fun CountDownLatch.awaitSuspending(): Boolean = withContext(Dispatchers.IO) { await(5, TimeUnit.SECONDS) }
