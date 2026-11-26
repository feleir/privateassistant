package dev.privateassistant.app

import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.assistant.eval.EvalCase
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.HomeConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device measurements for docs/MODEL-PLAN.md ("Measure on the tablet"). They run inside the app's
 * own process with its real engines, against the evaluation's recorded copy of a sample home: no
 * light or TV is ever touched.
 *
 * Install the app and this test APK for the tablet's user, then run one test at a time with
 * `am instrument`. Never use `connectedAndroidTest`: it uninstalls the app, and with it the
 * pairing, the lights and the downloaded model. See docs/TESTING.md.
 *
 * Arguments (`-e name value`): `limit` cases (default all), `skipReply` on|off (default on, as in
 * the app), `skipUnderstanding` true|false (default true: every case goes to the language model),
 * `format` compact|native (default the owner's setting, compact unless changed under Advanced),
 * `minutes` and `everySeconds` for the heat loop.
 *
 * Results are printed as instrumentation status lines, logged under the tag `Bench`, and written to
 * `files/bench/<test>.txt` in the app's data.
 */
@RunWith(AndroidJUnit4::class)
class DeviceBenchmark {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val graph: AppGraph get() = (context.applicationContext as App).graph
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val lines = ArrayList<String>()

    private fun report(line: String) {
        Log.i(TAG, line)
        lines += line
        instrumentation.sendStatus(0, Bundle().apply { putString("bench", line) })
    }

    private fun save(name: String) {
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("$name.txt").writeText(lines.joinToString("\n") + "\n") }
    }

    private fun cases(): List<EvalCase> {
        val all = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices)
        return args.getString("limit")?.toIntOrNull()?.let { all.take(it) } ?: all
    }

    @Test
    fun commandModel() {
        report("device: ${android.os.Build.MODEL} ${android.os.Build.SOC_MODEL}, Android ${android.os.Build.VERSION.RELEASE}; ${thermal()}")
        report("memory before: ${memory()}")
        val loadStart = SystemClock.elapsedRealtimeNanos()
        val model = checkNotNull(ModelUnderstanding.load { name -> context.assets.open("nlu/$name") }) { "command model missing from assets" }
        report("load: %.0f ms".format(ms(loadStart)))

        val sentences = cases().map { it.utterance }.distinct()
        val millis = sentences.map { s ->
            val start = SystemClock.elapsedRealtimeNanos()
            model.read(s)
            ms(start)
        }
        report("first sentence (cold): %.1f ms".format(millis.first()))
        // The first readings include ART's JIT warm-up; the steady state is what a running app sees.
        val steady = millis.drop(minOf(20, millis.size / 4)).sorted()
        report(
            "steady state: median %.1f ms, 90th percentile %.1f ms, slowest %.1f ms over %d sentences (one thread, scheduler's choice of core)".format(
                steady[steady.size / 2], steady[steady.size * 9 / 10], steady.last(), steady.size,
            ),
        )
        report("memory after: ${memory()}")
        save("commandModel")
    }

    @Test
    fun languageModel() = runBlocking {
        val llm = graph.llm
        // The model catalogue is scanned at start-up; give it a moment before deciding there is no model.
        repeat(50) { if (!llm.isAvailable) delay(200) }
        assumeTrue("The language model is not installed (files/models/llm.litertlm)", llm.isAvailable)
        val skipReply = args.getString("skipReply") != "off"
        val skipUnderstanding = args.getString("skipUnderstanding") != "false"
        // `-e gpu true|false` overrides the owner's setting for this run only; it is put back afterwards.
        val ownGpu = graph.settings.value.llmUseGpu
        args.getString("gpu")?.let { g -> graph.settings.update { it.copy(llmUseGpu = g == "true") } }
        // `-e format native|compact` likewise, for the command format.
        val ownNative = graph.settings.value.llmNativeTools
        args.getString("format")?.let { f -> graph.settings.update { it.copy(llmNativeTools = f == "native") } }
        val cases = cases()
        report(
            "device: ${android.os.Build.MODEL} ${android.os.Build.SOC_MODEL}; ${cases.size} cases; skipReply=$skipReply skipUnderstanding=$skipUnderstanding; " +
                "gpu=${graph.settings.value.llmUseGpu}; format=${if (graph.settings.value.llmNativeTools) "native" else "compact"}; " +
                "command tier (FunctionGemma)=${if (llm.commandTierReady) "installed" else "not installed"}",
        )
        report("before: ${memory()}; ${thermal()}")
        // How long the screen says "Getting ready…": the model's own load, without its instructions.
        var loadingSince = 0L
        val loads = ArrayList<Long>()
        val watch = launch(Dispatchers.Default) {
            llm.loading.collect { on -> if (on) loadingSince = SystemClock.elapsedRealtime() else if (loadingSince > 0) loads += SystemClock.elapsedRealtime() - loadingSince }
        }
        llm.setBenchmark(true)
        val start = SystemClock.elapsedRealtimeNanos()
        val result = try {
            EvalRunner(
                SampleHome.devices, HomeConfig(), llm,
                skipUnderstanding = skipUnderstanding, understanding = graph.understanding, skipReplyAfterActions = skipReply,
            ).run(cases) { done, total -> if (done % 10 == 0 || done == total) Log.i(TAG, "$done / $total, ${thermal()}") }
        } finally {
            llm.setBenchmark(false)
            graph.settings.update { it.copy(llmUseGpu = ownGpu, llmNativeTools = ownNative) }
            // Gigabytes while loaded: release it now rather than leave the tablet in swap.
            llm.unload()
            watch.cancel()
        }
        report("wall time: %.1f min".format(ms(start) / 60_000))
        report("model load (\"Getting ready…\" shown): ${loads.joinToString { "%.1f s".format(it / 1000.0) }.ifEmpty { "not seen" }}")
        report("load and instructions (first request): ${result.warmUpMillis?.let { "%.1f s".format(it / 1000.0) } ?: "n/a"}")
        result.speedLine()?.let(::report)
        report("after: ${memory()}; ${thermal()}")
        result.toText(maxFailures = 40).lines().forEach(::report)
        save("languageModel-" + (if (skipReply) "skip" else "reply") + (if (args.getString("gpu") == "true") "-gpu" else ""))
    }

    /**
     * The Piper voice as [dev.privateassistant.app.voice.Speaker] runs it (two threads): load time and
     * how long typical replies take to synthesise. Nothing is played.
     */
    @Test
    fun speech() {
        val dir = graph.models.path(ModelCatalog.TTS)
        assumeTrue("The voice is not unpacked yet (start the app once)", File(dir, "tokens.txt").exists())
        val threads = args.getString("threads")?.toIntOrNull() ?: 2
        report("device: ${android.os.Build.MODEL}; Piper with $threads threads; ${thermal()}")
        val loadStart = SystemClock.elapsedRealtimeNanos()
        val model = checkNotNull(dir.listFiles { f -> f.name.endsWith(".onnx") }?.firstOrNull())
        val tts = OfflineTts(
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(model = model.path, tokens = File(dir, "tokens.txt").path, dataDir = File(dir, "espeak-ng-data").path),
                    numThreads = threads,
                ),
            ),
        )
        report("load: %.0f ms; ${memory()}".format(ms(loadStart)))
        val replies = listOf(
            "Living Room off.",
            "Timer set for ten minutes.",
            "It's 12 degrees and cloudy, with light rain later this afternoon.",
            "Living Room off.",
        )
        for (text in replies) {
            val start = SystemClock.elapsedRealtimeNanos()
            val audio = tts.generate(text, sid = 0, speed = 1.0f)
            val seconds = audio.samples.size.toDouble() / audio.sampleRate
            report("%-70s %5.0f ms for %.1f s of speech (%.2f× real time)".format("\"$text\"", ms(start), seconds, ms(start) / 1000 / seconds))
        }
        tts.release()
        report("after: ${memory()}")
        save("speech")
    }

    /** One model command every [everySeconds] for [minutes], logging latency and heat: does it slow down when warm? */
    @Test
    fun heatLoop() = runBlocking {
        val llm = graph.llm
        repeat(50) { if (!llm.isAvailable) delay(200) }
        assumeTrue("The language model is not installed", llm.isAvailable)
        val minutes = args.getString("minutes")?.toIntOrNull() ?: 30
        val every = (args.getString("everySeconds")?.toIntOrNull() ?: 20) * 1000L
        val commands = cases().filter { !it.expectNothing && it.before.isEmpty() }
        val end = SystemClock.elapsedRealtime() + minutes * 60_000L
        report("heat loop: $minutes min, one command every ${every / 1000} s; ${thermal()}")
        var i = 0
        while (SystemClock.elapsedRealtime() < end) {
            val started = SystemClock.elapsedRealtime()
            val case = commands[i % commands.size]
            val r = EvalRunner(SampleHome.devices, HomeConfig(), llm, skipUnderstanding = true, understanding = graph.understanding).run(listOf(case))
            val o = r.outcomes.single()
            report("%3d  %5.1f s  %s  %s  %s".format(i, o.millis / 1000.0, if (o.passed) "ok  " else "FAIL", thermal(), memory()))
            i++
            delay((every - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0))
        }
        llm.unload()
        save("heatLoop")
    }

    private fun thermal(): String {
        val pm = context.getSystemService(PowerManager::class.java)
        return "thermal status ${pm.currentThermalStatus}, headroom %.2f".format(pm.getThermalHeadroom(10))
    }

    companion object {
        private const val TAG = "Bench"

        private fun ms(startNanos: Long) = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1e6

        /** Resident memory now and at its peak, from the kernel's view of this process. */
        fun memory(): String {
            val status = File("/proc/self/status").readLines()
            fun kb(key: String) = status.firstOrNull { it.startsWith("$key:") }?.filter(Char::isDigit)?.toLongOrNull() ?: 0
            return "RSS %d MB, peak %d MB".format(kb("VmRSS") / 1024, kb("VmHWM") / 1024)
        }
    }
}
