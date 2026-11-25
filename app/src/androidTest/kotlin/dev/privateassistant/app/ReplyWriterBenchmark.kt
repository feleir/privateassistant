package dev.privateassistant.app

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.privateassistant.app.llm.LiteRtLlmEngine
import dev.privateassistant.assistant.ModelReplyWriter
import dev.privateassistant.assistant.eval.ReplyCases
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The reply writer on the tablet (docs/MODEL-PLAN.md, "Reply writer"): the app's own engine and writer, with the
 * settings AppGraph gives them (context 1,024, at most 64 tokens), over the reply cases ([ReplyCases]).
 * Reports the load, the first reply, the median and slowest replies, how many pass the guard, and peak memory.
 *
 * Copy the model into `files/models/bench/` (docs/TESTING.md), or install it as the reply model, then:
 * `am instrument --user 10 -w -e class dev.privateassistant.app.ReplyWriterBenchmark -e model NAME.litertlm [-e limit 60] [-e budget 30000] [-e prompting inline]`.
 * The budget is long by default so every reply is timed; the app uses 2 s.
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

    @Test
    fun replies() = runBlocking {
        val name = args.getString("model") ?: "reply.litertlm"
        val file = File(context.filesDir, "models/bench/$name").takeIf { it.exists() }
            ?: File(context.filesDir, "models/$name").takeIf { it.exists() }
        assumeTrue("No model file $name in files/models/bench or files/models", file != null)
        val limit = args.getString("limit")?.toIntOrNull() ?: Int.MAX_VALUE
        val budget = args.getString("budget")?.toLongOrNull() ?: 30_000L
        val prompting = if (args.getString("prompting") == "inline") ModelReplyWriter.Prompting.INLINE else ModelReplyWriter.Prompting.SYSTEM
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = LiteRtLlmEngine({ file }, context.cacheDir, { false }, scope, contextTokens = 1024, outputTokens = 64, tag = "ReplyBench")
        val writer = ModelReplyWriter(engine, budgetMillis = budget, prompting = prompting)
        report("model ${file!!.name} (${file.length() / 1_000_000} MB), prompting $prompting, budget $budget ms; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")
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
        scope.cancel()
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("reply-${file.nameWithoutExtension}.txt").writeText(lines.joinToString("\n") + "\n") }
        Unit
    }

    private fun pssMb(): Long = Debug.getPss() / 1024
}
