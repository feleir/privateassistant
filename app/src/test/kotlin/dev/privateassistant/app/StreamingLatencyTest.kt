package dev.privateassistant.app

import dev.privateassistant.app.voice.SpeechQueue
import dev.privateassistant.assistant.Article
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.assistant.ModelLookupAnswerer
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Time to first audio of a looked-up answer, before (the talker's whole answer, then the whole answer synthesised,
 * then played) and after streaming into speech (docs/TALKER.md, "Streaming into speech"), with a fake talker and a
 * fake voice at the tablet's measured speeds:
 * - talker (docs/MODEL-PLAN.md, Qwen3-0.6B in the app's engine): first visible text 1.16 s after the request (the
 *   median, reading the summary included), then 20.7 tokens a second;
 * - Piper voice (docs/MODEL-PLAN.md, "Piper voice"): synthesis at 0.27× real time (measured 0.2–0.35×), speech about
 *   2.7 words a second.
 *
 * [timesToFirstAudioOnTheTabletsNumbers] runs in virtual time, so its numbers are the model's exactly.
 * [timesToFirstAudioInRealTimeOnThisComputer] runs the same with real threads and clocks (the talker writing from its
 * own thread, as the JNI loop does): `STREAMING_BENCH=1 ./gradlew :app:testDebugUnitTest --tests '*StreamingLatencyTest*'`.
 */
class StreamingLatencyTest {
    private object Tablet {
        const val FIRST_TEXT_MS = 1_160L
        const val TOKEN_MS = 48L
        const val SYNTH_SHARE = 0.27
        fun speechMs(text: String): Long = 200 + 370L * text.split(' ').count { it.isNotBlank() }
        fun synthMs(text: String): Long = (speechMs(text) * SYNTH_SHARE).toLong()
    }

    private class Case(val name: String, val question: String, val article: Article, val talker: String)

    private val roux = Article(
        "Roux",
        "Roux is a mixture of flour and fat cooked together and used to thicken sauces. Roux is typically made from equal parts of flour and fat by weight.",
    )
    private val umami = Article("Umami", "Umami, or savoriness, is one of the five basic tastes. It is characteristic of broths and cooked meats.")
    private val brazil = Article(
        "Languages of Brazil",
        "Portuguese is the official and national language of Brazil, being widely spoken by nearly all of its population. Brazil is the most populous " +
            "Portuguese-speaking country in the world, with its lands comprising the majority of Portugal's former colonial holdings in the Americas.",
    )
    private val continent = Article(
        "Continent",
        "A continent is any of several large terrestrial geographical regions. Due to these varying definitions, the number of continents varies, up to " +
            "seven or as few as four. Most English-speaking countries recognize seven continents.",
    )
    private val chasseur = Article(
        "Chasseur (sauce)",
        "Sauce chasseur is a brown sauce used in French cuisine. It is typically made using demi-glace or espagnole sauce as a base, and includes " +
            "mushrooms and shallots or onions. It may also include tomatoes and a finishing of fines herbes.",
    )
    private val film = Article("Spy Hard", "Spy Hard is a 1996 American spy parody film starring Leslie Nielsen.")

    private val cases = listOf(
        Case("roux, 1 sentence", "What is a roux", roux, "A roux is a mixture of flour and fat cooked together to thicken sauces."),
        Case("umami, 1 sentence", "What is umami", umami, "Umami is one of the five basic tastes, characterized by its savoriness found in broths and cooked meats."),
        Case("continents, 1 sentence", "How many continents are there", continent,
            "There are up to seven or as few as four continents, with most English-speaking countries recognizing seven."),
        Case("Brazil, 2 sentences", "What language do they speak in Brazil", brazil,
            "Portuguese is the official language of Brazil. It is spoken by nearly all of its population."),
        Case("roux, 2 sentences", "What is a roux", roux,
            "Roux is a mixture of flour and fat cooked together and used to thicken sauces. It is typically made from equal parts of flour and fat by weight."),
        Case("invented: summary instead", "What does sauté mean", chasseur,
            "Sauté refers to a cooking technique where food is sautéed in a pan over low heat, often used to cook ingredients until they are tender."),
        Case("decline", "What does al dente mean", film, "The article doesn't say."),
    )

    /** The clock a run is measured on, and where the talker and the voice do their work. */
    private class Clock(val now: () -> Long, val talkerThread: CoroutineContext, val voiceThread: CoroutineContext)

    /** Writes [text] in Qwen-sized pieces at the tablet's speed, then the end-of-turn token. */
    private class Talker(private val text: String, private val clock: Clock) : LlmEngine {
        override val isAvailable = true
        private fun pieces() = Regex("\\s*\\S+").findAll(text).flatMap { it.value.chunked(6) }.toList()

        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn = LlmTurn(write {}.trim())
            override suspend fun stream(userText: String, preamble: String?, onText: (String) -> Unit): LlmTurn = LlmTurn(write(onText).trim())
            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
            override fun close() {}
        }

        private suspend fun write(onText: (String) -> Unit): String = withContext(clock.talkerThread) {
            val out = StringBuilder()
            delay(Tablet.FIRST_TEXT_MS)
            for ((i, p) in pieces().withIndex()) {
                if (i > 0) delay(Tablet.TOKEN_MS)
                out.append(p)
                onText(p)
            }
            delay(Tablet.TOKEN_MS) // the end-of-turn token
            out.toString()
        }
    }

    /** Piper at the tablet's speed: making takes [Tablet.synthMs], playing [Tablet.speechMs]. */
    private class Voice(private val clock: Clock, private val start: Long) : SpeechQueue.Voice {
        val plays = ArrayList<Pair<Long, String>>()
        var endedAt = 0L
        var silentMs = 0L
        private val kept = HashSet<String>()
        override suspend fun <T> exclusive(block: suspend () -> T): T = block()
        override fun focus(on: Boolean) {}
        override suspend fun prepare(text: String) {
            make(text)
            kept += text
        }

        // As Speaker keeps a prepared part made ("Wikipedia says:"), so saying it later costs nothing.
        override suspend fun make(text: String): SpeechQueue.Part {
            if (text !in kept) withContext(clock.voiceThread) { delay(Tablet.synthMs(text)) }
            return SpeechQueue.Part(text)
        }

        override suspend fun play(part: SpeechQueue.Part) {
            val at = clock.now() - start
            if (plays.isNotEmpty()) silentMs += at - endedAt
            plays += at to part.text
            delay(Tablet.speechMs(part.text))
            endedAt = clock.now() - start
        }
    }

    private class Timing(val firstAudio: Long, val answerAudio: Long, val end: Long, val silentMs: Long, val text: String)

    /** Today: the whole answer, then the whole of it made, then played. */
    private suspend fun before(case: Case, clock: Clock): Timing {
        val start = clock.now()
        val text = ModelLookupAnswerer(Talker(case.talker, clock), budgetMillis = BUDGET_MS).draft(case.question, case.article).text.ifEmpty { NOT_FOUND }
        val voice = Voice(clock, start)
        voice.play(voice.make(text))
        val first = voice.plays.first().first
        return Timing(first, first, voice.endedAt, 0, text)
    }

    /** Streamed: the queue in the request's context, then finished with the reply, as VoiceController does. */
    private suspend fun after(case: Case, clock: Clock): Timing {
        val start = clock.now()
        val voice = Voice(clock, start)
        val queue = SpeechQueue(CoroutineScope(kotlin.coroutines.coroutineContext), voice)
        val text = withContext(queue) { ModelLookupAnswerer(Talker(case.talker, clock), budgetMillis = BUDGET_MS).draft(case.question, case.article).text }.ifEmpty { NOT_FOUND }
        if (!queue.finish(text)) voice.play(voice.make(text))
        val first = voice.plays.first().first
        val answer = voice.plays.firstOrNull { it.second != ModelLookupAnswerer.SOURCE }?.first ?: first
        return Timing(first, answer, voice.endedAt, voice.silentMs, voice.plays.joinToString(" ") { it.second })
    }

    private fun table(rows: List<Triple<Case, Timing, Timing>>): String = buildString {
        appendLine("| Case | Before: first audio | After: first audio (\"Wikipedia says:\") | After: answer's own first word | Before / after: speech ends | After: silence between parts |")
        appendLine("|---|---|---|---|---|---|")
        fun s(ms: Long) = "%.2f s".format(ms / 1000.0)
        for ((c, b, a) in rows) appendLine("| ${c.name} | ${s(b.firstAudio)} | ${s(a.firstAudio)} | ${s(a.answerAudio)} | ${s(b.end)} / ${s(a.end)} | ${s(a.silentMs)} |")
    }

    @Test
    fun timesToFirstAudioOnTheTabletsNumbers() = runTest {
        val clock = Clock({ testScheduler.currentTime }, EmptyCoroutineContext, EmptyCoroutineContext)
        val rows = cases.map { c -> Triple(c, before(c, clock), after(c, clock)) }
        println(table(rows))
        for ((c, b, a) in rows) {
            // The same words are said either way.
            assertEquals(c.name, b.text, a.text)
            if (c.name == "decline") {
                assertEquals("a decline is not streamed", b.firstAudio, a.firstAudio)
            } else {
                assertTrue("${c.name}: ${a.firstAudio} < ${b.firstAudio}", a.firstAudio < b.firstAudio)
                // The source comes one piece after the talker's first: the answer can no longer be the decline.
                assertTrue("${c.name}: ${a.firstAudio}", a.firstAudio <= Tablet.FIRST_TEXT_MS + 2 * Tablet.TOKEN_MS)
                assertTrue("${c.name}: speech ends no later", a.end <= b.end)
            }
        }
    }

    @Test
    fun timesToFirstAudioInRealTimeOnThisComputer() {
        assumeTrue("set STREAMING_BENCH=1 to measure in real time", System.getenv("STREAMING_BENCH") == "1")
        val talkerThread = Executors.newSingleThreadExecutor { Thread(it, "talker").apply { isDaemon = true } }.asCoroutineDispatcher()
        val clock = Clock({ System.nanoTime() / 1_000_000 }, talkerThread, Dispatchers.Default)
        val rows = runBlocking(Dispatchers.Default) { cases.map { c -> Triple(c, before(c, clock), after(c, clock)) } }
        talkerThread.close()
        println(table(rows))
        for ((c, b, a) in rows) {
            assertEquals(c.name, b.text, a.text)
            if (c.name != "decline") assertTrue("${c.name}: ${a.firstAudio} < ${b.firstAudio}", a.firstAudio < b.firstAudio)
        }
    }

    private companion object {
        const val NOT_FOUND = "Sorry, I couldn't find an answer to that."

        /**
         * Above the app's 3 s, so both ways say the same words: the two-sentence roux answer takes 2.94 s at these
         * speeds, and in real time it can run over 3 s and fall back to the summary (streamed, its first sentence is kept).
         */
        const val BUDGET_MS = 5_000L
    }
}
