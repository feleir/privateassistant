package dev.privateassistant.llmeval

import dev.privateassistant.assistant.AnswerSpeech
import dev.privateassistant.assistant.Article
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.assistant.ModelLookupAnswerer
import dev.privateassistant.assistant.SpokenSummary
import dev.privateassistant.assistant.WikipediaSearch
import dev.privateassistant.core.HttpFetcher
import dev.privateassistant.core.HttpStatusException
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The app's lookup code replayed on saved Wikipedia responses (`llmeval/tools/general-questions-wikipedia-top3.json`)
 * and saved talker answers, in virtual time at the tablet's speeds (docs/LOOKUP-SOURCES.md, "What was built"):
 * - **before:** the app before, Wikipedia's top hit alone: its REST summary as stored in
 *   `general-questions-wikipedia.json` (the two questions not in it: today's top hit);
 * - **ranked:** [WikipediaSearch]'s candidates (ranking, the second search), the first one only;
 * - **ranked + next:** the same, reading the next candidate after a decline while the 3 s budget has room;
 * - **next, 9 s budget:** the same with time for every candidate, to see what a longer budget would buy.
 *
 * [theSavedResponsesNeedAtMostTwoRequests] always runs. The replay needs the talker's answers to every candidate
 * (rows from `finetune/talker_eval.py`'s shape with `request_tokens` and `answer_tokens` in `meta`):
 * `LOOKUP_REPLAY=$PWD/llmeval/tools/general-questions-talker-v1-answers.jsonl ./gradlew :llmeval:test --tests '*LookupReplayTest*'`
 * (made by `tools/lookup_top3.py answers`); it writes
 * `build/reports/lookup-replay.md`.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LookupReplayTest {
    private object Tablet {
        /** Reading the request (docs/TALKER.md: 89–106 tokens a second on the tablet). */
        const val READ_TOKENS_PER_SECOND = 95.0

        /** Writing (docs/TALKER.md, "Time to first audio": 20.7 tokens a second). */
        const val WRITE_TOKENS_PER_SECOND = 20.7
    }

    private val json = Json { ignoreUnknownKeys = true }

    private class Saved(val id: String, val kind: String, val q: String, val key: String, val responses: Map<String, String>)

    private fun saved(): List<Saved> {
        val file = listOf(File("tools/general-questions-wikipedia-top3.json"), File("llmeval/tools/general-questions-wikipedia-top3.json")).first { it.exists() }
        val rows = json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject }
        return rows.groupBy { it.str("id") }.map { (id, rs) ->
            val first = rs.first { it.str("search") == "first" }
            Saved(id, first.str("kind"), first.str("q"), first.str("key"), rs.associate { it.str("query") to it.getValue("response").toString() })
        }
    }

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    private class SavedHttp(private val responses: Map<String, String>) : HttpFetcher {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): String {
            urls += url
            return responses.entries.firstOrNull { WikipediaSearch.url(it.key) == url }?.value ?: throw HttpStatusException(404, WikipediaSearch.HOST)
        }
    }

    private fun asked(q: String) = q.trim().trimEnd('?', '.', '!').trim()

    @Test
    fun theSavedResponsesNeedAtMostTwoRequests() = runTest {
        for (s in saved()) {
            val http = SavedHttp(s.responses)
            WikipediaSearch(http).candidates(asked(s.q))
            assertTrue(http.urls.size in 1..2, "${s.id}: ${http.urls}")
            assertTrue(http.urls.all { it.startsWith("https://${WikipediaSearch.HOST}/") })
        }
    }

    /** One talker answer: what it wrote, and how many tokens it read and wrote. */
    private class Said(val text: String, val readTokens: Int, val writtenTokens: Int)

    /** The talker's saved answers, by request text; writes each at the tablet's speeds in virtual time. */
    private class Replay(private val answers: Map<String, Said>) : LlmEngine {
        val missing = ArrayList<String>()
        override val isAvailable = true
        override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession = object : LlmSession {
            override suspend fun send(userText: String, preamble: String?): LlmTurn {
                val a = find(userText)
                delay(readMillis(a) + (a.writtenTokens * 1000 / Tablet.WRITE_TOKENS_PER_SECOND).toLong())
                return LlmTurn(a.text)
            }

            override suspend fun stream(userText: String, preamble: String?, onText: (String) -> Unit): LlmTurn {
                val a = find(userText)
                delay(readMillis(a))
                val pieces = Regex("\\s*\\S+").findAll(a.text).map { it.value }.toList()
                val each = a.writtenTokens * 1000 / Tablet.WRITE_TOKENS_PER_SECOND / pieces.size.coerceAtLeast(1)
                for (p in pieces) {
                    delay(each.toLong())
                    onText(p)
                }
                return LlmTurn(a.text)
            }

            override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = error("not used")
            override fun close() {}
        }

        private fun readMillis(a: Said) = (a.readTokens * 1000 / Tablet.READ_TOKENS_PER_SECOND).toLong()

        private fun find(userText: String): Said = answers[userText] ?: run {
            missing += userText.lineSequence().first() + " | " + userText.substringAfter("\nText: ").take(60)
            Said(ModelLookupAnswerer.DECLINE, 100, 7)
        }
    }

    private object Quiet : AnswerSpeech() {
        override fun prepare(text: String) {}
        override fun say(text: String) {}
    }

    private class Outcome(val spoken: String, val title: String?, val tried: Int, val millis: Long, val requests: Int)

    private suspend fun TestScope.run(engine: Replay, q: String, candidates: List<Article>, requests: Int, budget: Long = 3_000): Outcome {
        val start = currentTime
        val articles = candidates.filter { SpokenSummary.trim(it.extract) != null }
        if (articles.isEmpty()) return Outcome("", null, 0, 0, requests)
        val answerer = ModelLookupAnswerer(engine, budgetMillis = budget, clock = { currentTime }, readsNext = true)
        val d = withContext(Quiet) { answerer.draft(q, articles) }
        return Outcome(d.text, articles[d.tried - 1].title.takeIf { d.text.isNotEmpty() }, d.tried, currentTime - start, requests)
    }

    @Test
    fun replay() {
        val path = System.getenv("LOOKUP_REPLAY")
        assumeTrue("set LOOKUP_REPLAY=answers.jsonl to replay the saved talker answers", path != null)
        val byRun = HashMap<Int, HashMap<String, Said>>()
        for (f in path!!.split(',')) for (line in File(f).readLines().filter { it.isNotBlank() }) {
            val r = json.parseToJsonElement(line).jsonObject
            val meta = r.getValue("meta").jsonObject
            val request = ModelLookupAnswerer.request(r.str("question"), Article(r.str("title"), r.str("extract")))
            byRun.getOrPut(meta.str("run").toInt()) { HashMap() }[request] =
                Said(r.getValue("candidates").jsonArray.first().jsonPrimitive.content, meta.str("request_tokens").toInt(), meta.str("answer_tokens").toInt())
        }
        val report = StringBuilder("| id | question | run | before | ranked | ranked + next | next tried, ms | next, 9 s budget |\n|---|---|---|---|---|---|---|---|\n")
        val missing = ArrayList<String>()
        val restFile = listOf(File("tools/general-questions-wikipedia.json"), File("llmeval/tools/general-questions-wikipedia.json")).first { it.exists() }
        val rest = json.parseToJsonElement(restFile.readText()).jsonArray.map { it.jsonObject }
            .filter { it["extract"]?.jsonPrimitive?.contentOrNull?.isNotBlank() == true }
            .associate { it.str("id") to Article(it.str("title"), it.str("extract")) }
        for (s in saved()) for (run in byRun.keys.sorted()) {
            val engine = Replay(byRun.getValue(run))
            val q = asked(s.q)
            runTest {
                // The app before: the REST summary of the search's top hit, as stored on its day; else today's top hit.
                val top = rest[s.id]?.let { listOf(it) } ?: WikipediaSearch.parse(s.responses.getValue(q)).take(1)
                val before = run(engine, q, top, 1)
                val http = SavedHttp(s.responses)
                val candidates = WikipediaSearch(http).candidates(q)
                val ranked = run(engine, q, candidates.take(1), http.urls.size)
                val next = run(engine, q, candidates, http.urls.size)
                val unlimited = run(engine, q, candidates, http.urls.size, budget = 9_000)
                fun cell(o: Outcome) = if (o.spoken.isEmpty()) "–" else "${o.title}: ${o.spoken.removePrefix(ModelLookupAnswerer.SOURCE).trim()}"
                report.append("| ${s.id} | ${s.q} | $run | ${cell(before)} | ${cell(ranked)} (${ranked.requests} req) | ${cell(next)} | ${next.tried}, ${next.millis} | ${cell(unlimited)} (${unlimited.tried}, ${unlimited.millis}) |\n")
            }
            missing += engine.missing
        }
        if (missing.isNotEmpty()) report.append("\nNo saved answer for ${missing.size} requests:\n" + missing.distinct().joinToString("\n") { "- $it" })
        File("build/reports").mkdirs()
        File("build/reports/lookup-replay.md").writeText(report.toString())
        println(report)
    }
}
