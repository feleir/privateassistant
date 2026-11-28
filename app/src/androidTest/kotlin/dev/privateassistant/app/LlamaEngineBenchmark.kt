package dev.privateassistant.app

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.privateassistant.assistant.ModelLookupAnswerer
import dev.privateassistant.assistant.ModelReplyWriter
import dev.privateassistant.assistant.eval.ReplyCases
import dev.privateassistant.llamacpp.LlamaCppEngine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * [LlamaCppEngine] (the :llamacpp module) on the tablet (docs/MODEL-PLAN.md, "The llama.cpp engine"), inside the
 * app's process as the other benchmarks: load times, memory split, replies through the app's [ModelReplyWriter] over
 * [ReplyCases], lookup answers over the Wikipedia fixture, and the saved instructions restored after a process
 * restart. The engine is not part of the app; only this test uses it. Nothing here touches a light or the TV.
 *
 * Files go in `files/models/bench/llama/` (llmeval/tools/tablet-llama.sh install and push put them there): the
 * model, the official prebuilt libraries with `libpa_llama.so` (llamacpp/tools/build-jni-prebuilt.sh; `-e libs apk`
 * once the APK carries its own), and for `lookup` the fixture `general-questions-wikipedia.json`. Then one test at a
 * time: `am instrument --user 10 -w -e class dev.privateassistant.app.LlamaEngineBenchmark#replies -e model NAME.gguf
 * dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner`. Never `connectedAndroidTest`.
 *
 * Arguments: `model`, `threads`, `ctx`, `ubatch`, `mmap` and `drop` true|false (each the app's own setting by default), `limit`,
 * `prompting` system|plain, `fresh` true (delete saved instruction states first), `libs` apk|DIR. The app's own talker
 * is held unloaded meanwhile ([AppTalker]), so only this one is in memory.
 * Results: instrumentation status lines, logcat tag `LlamaBench`, and `files/bench/llama-<test>.txt`.
 */
@RunWith(AndroidJUnit4::class)
class LlamaEngineBenchmark {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val lines = ArrayList<String>()
    private val dir get() = File(context.filesDir, "models/bench/llama")

    private fun report(line: String) {
        Log.i("LlamaBench", line)
        lines += line
        instrumentation.sendStatus(0, Bundle().apply { putString("bench", line) })
    }

    private fun save(name: String) {
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("llama-$name.txt").writeText(lines.joinToString("\n") + "\n") }
    }

    private val graph: AppGraph get() = (context.applicationContext as App).graph

    private fun engine(): LlamaCppEngine {
        // The app's own talker is held unloaded in this process, so only the one measured here is in memory.
        val appTalker = runBlocking { AppTalker.holdOff(graph) }
        report("app's talker ${if (appTalker) "was loaded: unloaded for this run" else "not loaded"} (held off; settings untouched)")
        val name = args.getString("model") ?: "talker.gguf"
        val file = File(dir, name)
        assumeTrue("no model file ${file.path}", file.isFile)
        val libs: File? = when (val l = args.getString("libs")) {
            null -> dir
            "apk" -> null
            else -> File(l)
        }
        val app = LlamaCppEngine.Config()
        val config = app.copy(
            contextTokens = args.getString("ctx")?.toIntOrNull() ?: app.contextTokens,
            ubatchTokens = args.getString("ubatch")?.toIntOrNull() ?: app.ubatchTokens,
            threads = args.getString("threads")?.toIntOrNull() ?: app.threads,
            mmap = args.getString("mmap")?.toBooleanStrictOrNull() ?: app.mmap,
            dropMapped = args.getString("drop")?.toBooleanStrictOrNull() ?: app.dropMapped,
        )
        val e = LlamaCppEngine({ file }, File(context.filesDir, "models/bench/llama-state"), config, libs)
        report("model ${file.name} (${file.length() / 1_000_000} MB); $config; libraries ${libs?.path ?: "APK"}")
        return e
    }

    private fun freshIfAsked(e: LlamaCppEngine) = runBlocking {
        if (args.getString("fresh") == "true") {
            e.forgetSavedStates()
            report("saved instruction states deleted")
        }
    }

    @Test
    fun load() = runBlocking {
        val e = engine()
        // The app's start-up (FunctionGemma, the voice loop) carries on beside the test: measure from a still baseline.
        val (still, seconds) = AppTalker.settle()
        report("before (settled after $seconds s): $still")
        val t0 = SystemClock.elapsedRealtime()
        val first = e.load()
        report("load, first in this process: ${SystemClock.elapsedRealtime() - t0} ms (engine ${first.millis} ms) — ${first.description}, " +
            "${first.parameters / 1_000_000}M parameters, ${first.bytes / 1_000_000} MB, ${first.format}, recurrent ${first.recurrent}, hybrid ${first.hybrid}; mapped pages dropped ${first.droppedBytes / 1_000_000} MB")
        report("after load: ${memory()}")
        e.unload()
        report("after unload: ${memory()}")
        val t1 = SystemClock.elapsedRealtime()
        val again = e.load()
        report("load again, same process (file in the page cache): ${SystemClock.elapsedRealtime() - t1} ms (engine ${again.millis} ms)")
        report("after second load: ${memory()}")
        e.unload()
        save("load")
    }

    @Test
    fun replies() = runBlocking {
        val e = engine()
        freshIfAsked(e)
        val prompting = ModelReplyWriter.Prompting.valueOf((args.getString("prompting") ?: "system").uppercase())
        val t0 = SystemClock.elapsedRealtime()
        val info = e.load()
        report("load ${SystemClock.elapsedRealtime() - t0} ms (${info.format}); ${memory()}")
        val system = if (prompting == ModelReplyWriter.Prompting.SYSTEM) ModelReplyWriter.SYSTEM_PROMPT else ""
        val p = e.prepare(system)
        report("instructions: ${p.source}, ${p.tokens} tokens, %.1f ms, state %.1f MB".format(p.millis, p.stateBytes / 1e6))
        val writer = ModelReplyWriter(e, budgetMillis = args.getString("budget")?.toLongOrNull() ?: 30_000L, prompting = prompting)
        val cases = ReplyCases.build().take(args.getString("limit")?.toIntOrNull() ?: Int.MAX_VALUE)
        val millis = ArrayList<Long>()
        val first = ArrayList<Double>()
        val read = ArrayList<Int>()
        val readRate = ArrayList<Double>()
        val writeRate = ArrayList<Double>()
        val sources = HashMap<LlamaCppEngine.PrefixSource, Int>()
        var spoken = 0
        var reworded = 0
        var underTwo = 0
        for ((i, c) in cases.withIndex()) {
            val input = c.input()
            val d = writer.draft(input)
            val g = e.lastGeneration
            millis += d.millis
            if (d.fromModel) spoken++
            if (d.fromModel && d.millis <= 2_000) underTwo++
            if (d.fromModel && norm(d.text) != norm(input.template)) reworded++
            if (g != null) {
                first += g.firstTextMillis
                read += g.promptTokens
                if (g.promptMillis > 0) readRate += g.promptTokens * 1000 / g.promptMillis
                if (g.outputMillis > 0 && g.outputTokens > 1) writeRate += g.outputTokens * 1000 / g.outputMillis
                sources.merge(g.prefix.source, 1, Int::plus)
            }
            report("%3d %-8s %5d ms  %s | %s".format(i, c.category, d.millis, if (d.fromModel) "spoken" else "fallback (${d.rejected?.take(40)})",
                (d.raw ?: "").replace('\n', ' ').take(90)))
        }
        report("replies ${cases.size}: median ${med(millis)} ms, 90th percentile ${p90(millis)} ms, slowest ${millis.maxOrNull()} ms; " +
            "under 2 s and spoken $underTwo")
        report("first word: median %.0f ms, 90th percentile %.0f ms".format(med(first), p90(first)))
        report("read per reply: median ${med(read)} tokens at %.0f tok/s; writing %.1f tok/s (medians); instructions ${sources}".format(med(readRate), med(writeRate)))
        report("passed the guard $spoken/${cases.size}; worded differently from the tools $reworded")
        report("after: ${memory()}")
        e.unload()
        save("replies-${prompting.name.lowercase()}")
    }

    @Test
    fun lookup() = runBlocking {
        val fixture = File(dir, "general-questions-wikipedia.json")
        assumeTrue("no ${fixture.path}", fixture.isFile)
        val e = engine()
        freshIfAsked(e)
        e.load()
        val p = e.prepare(LOOKUP_PROMPT)
        report("instructions: ${p.source}, ${p.tokens} tokens, %.1f ms".format(p.millis))
        val qs = JSONArray(fixture.readText())
        val out = JSONArray()
        val first = ArrayList<Double>()
        val total = ArrayList<Double>()
        for (i in 0 until qs.length()) {
            val q = qs.getJSONObject(i)
            val text = q.optString("extract").trim().ifEmpty { "(no article found)" }
            val g = e.generate(LOOKUP_PROMPT, "${ModelLookupAnswerer.QUESTION} ${q.getString("q")}\n${ModelLookupAnswerer.TEXT} $text", maxTokens = 80)
            first += g.firstTextMillis
            total += g.totalMillis
            out.put(JSONObject().put("id", q.getString("id")).put("q", q.getString("q")).put("answer", g.text)
                .put("first_ms", g.firstTextMillis).put("total_ms", g.totalMillis).put("prompt_n", g.promptTokens))
            report("%s %4.0f/%4.0f ms n=%d | %s".format(q.getString("id"), g.firstTextMillis, g.totalMillis, g.promptTokens, g.text.replace('\n', ' ').take(120)))
        }
        report("first word median %.0f ms, 90th percentile %.0f; whole answer median %.0f ms, 90th percentile %.0f".format(med(first), p90(first), med(total), p90(total)))
        report("after: ${memory()}")
        File(context.filesDir, "bench").apply { mkdirs() }.resolve("llama-lookup.json").writeText(out.toString(1))
        e.unload()
        save("lookup")
    }

    /**
     * The saved instructions across a process restart: run once with `-e fresh true` (processes and saves both
     * prompts), then again without (a new process restores them from the files). Each run then times one reply and
     * one lookup answer, and a cancelled reply.
     */
    @Test
    fun restore() = runBlocking {
        val e = engine()
        freshIfAsked(e)
        val t0 = SystemClock.elapsedRealtime()
        e.load()
        report("load ${SystemClock.elapsedRealtime() - t0} ms")
        for ((name, prompt) in listOf("reply" to ModelReplyWriter.SYSTEM_PROMPT, "lookup" to LOOKUP_PROMPT)) {
            val p = e.prepare(prompt)
            report("$name instructions: ${p.source}, ${p.tokens} tokens, %.1f ms, state %.1f MB".format(p.millis, p.stateBytes / 1e6))
        }
        val reply = "Request: kitchen off and a timer for ten minutes\nResults:\ndone: Kitchen off.\ndone: Timer set for 10 minutes.\nReply:"
        repeat(2) {
            val g = e.generate(ModelReplyWriter.SYSTEM_PROMPT, reply)
            report("reply: instructions ${g.prefix.source} %.1f ms; read ${g.promptTokens} tokens %.0f ms; wrote ${g.outputTokens} %.0f ms; first word %.0f ms; total %.0f ms | ${g.text}"
                .format(g.prefix.millis, g.promptMillis, g.outputMillis, g.firstTextMillis, g.totalMillis))
            val l = e.generate(LOOKUP_PROMPT, "Question: What's the capital of Peru?\nText: Lima is the capital and largest city of Peru.", maxTokens = 80)
            report("lookup: instructions ${l.prefix.source} %.1f ms; read ${l.promptTokens} tokens %.0f ms; first word %.0f ms; total %.0f ms | ${l.text}"
                .format(l.prefix.millis, l.promptMillis, l.firstTextMillis, l.totalMillis))
        }
        // Stop: a caller that gives up after 300 ms gets control back at once; the next request is unaffected.
        val c0 = SystemClock.elapsedRealtime()
        val cut = withTimeoutOrNull(300) { e.generate(LOOKUP_PROMPT, "Question: What is gluten?\nText: " + "Gluten is a structural protein complex. ".repeat(20), maxTokens = 80) }
        report("cancelled after 300 ms: returned in ${SystemClock.elapsedRealtime() - c0} ms (${if (cut == null) "cancelled" else "finished"})")
        val g = e.generate(ModelReplyWriter.SYSTEM_PROMPT, reply)
        report("reply after the cancel: instructions ${g.prefix.source}, total %.0f ms | ${g.text}".format(g.totalMillis))
        report("after: ${memory()}")
        e.unload()
        save("restore")
    }

    private fun memory(): String = Memory.now().toString()

    private fun norm(s: String) = s.filter(Char::isLetterOrDigit).lowercase()
    private fun <T : Comparable<T>> med(xs: List<T>): T = xs.sorted()[xs.size / 2]
    private fun <T : Comparable<T>> p90(xs: List<T>): T = xs.sorted()[xs.size * 9 / 10]

    companion object {
        /** The lookup prompt measured with llama-server (scratchpad wikisyn.py), so the numbers compare: the app's own. */
        val LOOKUP_PROMPT: String get() = ModelLookupAnswerer.INSTRUCTIONS
    }
}
