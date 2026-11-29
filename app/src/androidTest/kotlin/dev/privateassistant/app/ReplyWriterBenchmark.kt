package dev.privateassistant.app

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.privateassistant.app.llm.LiteRtLlmEngine
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.CompactCalls
import dev.privateassistant.assistant.LiteRtSettings
import dev.privateassistant.assistant.ModelReplyWriter
import dev.privateassistant.assistant.eval.ReplyCases
import dev.privateassistant.assistant.eval.SampleHome
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime

/**
 * The app's LiteRT-LM engine ([LiteRtLlmEngine]) on the tablet, apart from the app's own copy of it. The class keeps
 * its old name; it measured a reply writer only until the engine was cut down to the command tier.
 *
 * - [commandTier]: a FunctionGemma file through the engine with the command tier's settings (CPU, context 1,024, at
 *   most 128 tokens an answer; [LiteRtSettings]) on the sample home's short prompt, the one `llmeval --format short`
 *   gives. It times the engine's own steps: the load, the instructions read once (AssistantLanguageModel.prepare),
 *   commands on clones of them (time, tokens read and written, the parsed answer), [LiteRtLlmEngine.touch] on a warm
 *   model (the wake word's warm-up), and the instructions read again after a light is renamed. DeviceBenchmark's
 *   `languageModel` measures the installed file by the app's whole route; this one takes any file.
 * - [replies]: a `.litertlm` reply-writer candidate (the retired Gemma 3 path; the talker's reply writer is measured by
 *   LlamaEngineBenchmark) with the app's writer (context 1,024, at most 64 tokens) over the reply cases ([ReplyCases]):
 *   the load, the first reply, the median and slowest replies, how many pass the guard, and peak memory.
 *
 * Copy the model into `files/models/bench/` (docs/TESTING.md), or name an installed one, and stop the app first so its
 * own FunctionGemma is not loaded beside the one measured. Then
 * `am instrument --user 10 -w -e class dev.privateassistant.app.ReplyWriterBenchmark#commandTier [-e model command.litertlm] [-e limit 40] [-e touches 10]`, or
 * `am instrument --user 10 -w -e class dev.privateassistant.app.ReplyWriterBenchmark#replies -e model NAME.litertlm [-e limit 60] [-e budget 30000] [-e prompting inline]`.
 * For [replies] the budget is long by default so every reply is timed; the app uses 2 s.
 */
@RunWith(AndroidJUnit4::class)
class ReplyWriterBenchmark {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val lines = ArrayList<String>()

    private fun report(line: String) {
        Log.i("Bench", line)
        lines += line
        instrumentation.sendStatus(0, Bundle().apply { putString("bench", line) })
    }

    private fun save(name: String) {
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("$name.txt").writeText(lines.joinToString("\n") + "\n") }
    }

    private fun modelFile(default: String): File {
        val name = args.getString("model") ?: default
        val file = File(context.filesDir, "models/bench/$name").takeIf { it.exists() }
            ?: File(context.filesDir, "models/$name").takeIf { it.exists() }
        assumeTrue("No model file $name in files/models/bench or files/models", file != null)
        return file!!
    }

    @Test
    fun commandTier() = runBlocking {
        val file = modelFile("command.litertlm")
        val limit = args.getString("limit")?.toIntOrNull() ?: 40
        val touches = args.getString("touches")?.toIntOrNull() ?: 10
        val (prompt, specs) = SmallModelBenchmark.sampleShortPrompt()
        // The command tier's settings are the engine's defaults.
        val engine = LiteRtLlmEngine({ file }, context.cacheDir, tag = "CommandTierBench")
        engine.setBenchmark(true)
        report(
            "model ${file.name} (${file.length() / 1_000_000} MB), context ${LiteRtSettings.COMMAND_TIER_CONTEXT_TOKENS}, at most " +
                "${LiteRtSettings.COMMAND_TIER_OUTPUT_TOKENS} tokens an answer, CPU; short prompt ${prompt.length} characters; " +
                "${DeviceBenchmark.memory()}, PSS ${pssMb()} MB",
        )
        var peak = pssMb()

        report("load: %.0f ms; PSS ${pssMb()} MB".format(timed { engine.load() }))
        report("instructions read once: %.0f ms; PSS ${pssMb()} MB".format(timed { engine.newSession(prompt, emptyList()).close() }))
        peak = maxOf(peak, pssMb())

        val utterances = SmallModelBenchmark.caseUtterances(limit)
        val millis = ArrayList<Double>()
        for ((i, utterance) in utterances.withIndex()) {
            var text = ""
            val took = timed { text = engine.newSession(prompt, emptyList()).use { it.send(utterance, preamble()) }.text }
            millis += took
            peak = maxOf(peak, pssMb())
            val stats = engine.lastStats
            report(
                "%2d  %5.0f ms  read %d tok, wrote %d tok  | %s | %s  => %s".format(
                    i, took, stats?.prefillTokens ?: -1, stats?.decodeTokens ?: -1, utterance,
                    text.replace('\n', ' ').take(100), SmallModelBenchmark.parsedLine(CompactCalls.parse(text, specs)),
                ),
            )
        }
        val warm = millis.drop(1).sorted()
        if (warm.isNotEmpty()) {
            report(
                "first command %.0f ms; then median %.0f ms, 90th percentile %.0f ms, slowest %.0f ms over %d".format(
                    millis.first(), warm[warm.size / 2], warm[warm.size * 9 / 10], warm.last(), warm.size,
                ),
            )
        }

        val touched = (1..touches).map { timed { engine.touch() } }.sorted()
        if (touched.isNotEmpty()) {
            report("touch on a warm model: median %.0f ms, slowest %.0f ms over %d".format(touched[touched.size / 2], touched.last(), touched.size))
        }

        // A light renamed: the changed prompt replaces the processed one, as when the home's names change in the app.
        val names = SampleHome.devices.map { it.name }
        val renamedLight = names.first { n -> names.none { it != n && n in it } && n in prompt }
        val renamed = prompt.replace(renamedLight, "$renamedLight Two")
        report("instructions read again after renaming $renamedLight: %.0f ms".format(timed { engine.newSession(renamed, emptyList()).close() }))
        report("then a command: %.0f ms".format(timed { engine.newSession(renamed, emptyList()).use { it.send(utterances.first(), preamble()) } }))
        peak = maxOf(peak, pssMb())

        report("peak PSS $peak MB; ${DeviceBenchmark.memory()}")
        engine.unload()
        save("command-tier-${file.nameWithoutExtension}")
    }

    @Test
    fun replies() = runBlocking {
        val file = modelFile("reply.litertlm")
        val limit = args.getString("limit")?.toIntOrNull() ?: Int.MAX_VALUE
        val budget = args.getString("budget")?.toLongOrNull() ?: 30_000L
        val prompting = ModelReplyWriter.Prompting.valueOf((args.getString("prompting") ?: "system").uppercase())
        val engine = LiteRtLlmEngine({ file }, context.cacheDir, contextTokens = 1024, outputTokens = 64, tag = "ReplyBench")
        val writer = ModelReplyWriter(engine, budgetMillis = budget, prompting = prompting)
        report("model ${file.name} (${file.length() / 1_000_000} MB), prompting $prompting, budget $budget ms; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")
        var peak = pssMb()

        val loadStart = SystemClock.elapsedRealtime()
        writer.warmUp()
        report("load + instructions + warm-up reply: ${SystemClock.elapsedRealtime() - loadStart} ms; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")
        peak = maxOf(peak, pssMb())

        val cases = ReplyCases.build().take(limit)
        val millis = ArrayList<Long>()
        var spoken = 0
        var underTwo = 0
        for ((i, c) in cases.withIndex()) {
            val d = writer.draft(c.input())
            millis += d.millis
            if (d.fromModel) spoken++
            if (d.fromModel && d.millis <= 2_000) underTwo++
            peak = maxOf(peak, pssMb())
            val text = (d.raw ?: "").replace('\n', ' ').take(90)
            report("%3d %-8s %5d ms  %s | %s".format(i, c.category, d.millis, if (d.fromModel) "spoken" else "fallback (${d.rejected?.take(40)})", text))
        }
        val sorted = millis.drop(1).sorted()
        report("first reply ${millis.firstOrNull()} ms; median ${sorted[sorted.size / 2]} ms, 90th percentile ${sorted[sorted.size * 9 / 10]} ms, slowest ${sorted.last()} ms over ${sorted.size}")
        report("passed the guard ${spoken}/${cases.size}; passed within 2 s $underTwo/${cases.size}")
        report("peak PSS $peak MB; ${DeviceBenchmark.memory()}")
        engine.unload()
        save("reply-${file.nameWithoutExtension}")
    }

    private fun preamble() = Assistant.timePreamble(LocalDateTime.now())

    private inline fun timed(block: () -> Unit): Double {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
    }

    private fun pssMb(): Long = Debug.getPss() / 1024
}
