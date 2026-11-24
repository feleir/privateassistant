package dev.privateassistant.app

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Speed and memory of a candidate middle-tier model on the tablet (docs/MODEL-PLAN.md, revised step 3),
 * with the kind of prompt a fine-tuned one would get: a short instruction and the home's names, no tool
 * declarations, a small context, and the processed instructions reused for every request as the app does.
 * An untrained model's answers are not scored; only time and memory are.
 *
 * Copy the file into the app's `files/models/bench/` first (docs/TESTING.md), then:
 * `am instrument --user 10 -w -e class dev.privateassistant.app.SmallModelBenchmark -e model NAME.litertlm [-e ctx 1024] [-e out 16]`.
 * The app's own language model must not be loaded at the same time (stop the app first).
 */
@RunWith(AndroidJUnit4::class)
class SmallModelBenchmark {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val lines = ArrayList<String>()

    private fun report(line: String) {
        Log.i("Bench", line)
        lines += line
        instrumentation.sendStatus(0, Bundle().apply { putString("bench", line) })
    }

    @OptIn(ExperimentalApi::class)
    @Test
    fun shortPrompt() {
        val name = args.getString("model") ?: "model.litertlm"
        val file = File(context.filesDir, "models/bench/$name").takeIf { it.exists() }
            ?: File(context.filesDir, "models/$name").takeIf { it.exists() }
        assumeTrue("No model file $name in files/models/bench or files/models", file != null)
        val ctx = args.getString("ctx")?.toIntOrNull() ?: 1024
        val maxOut = args.getString("out")?.toIntOrNull() ?: 16
        report("model ${file!!.name} (${file.length() / 1_000_000} MB), context $ctx, at most $maxOut output tokens; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")

        ExperimentalFlags.enableBenchmark = true
        val loadStart = SystemClock.elapsedRealtimeNanos()
        val engine = Engine(EngineConfig(modelPath = file.path, backend = Backend.CPU(), maxNumTokens = ctx, cacheDir = context.cacheDir.path))
        engine.initialize()
        report("engine load: %.1f s; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB".format(ms(loadStart) / 1000))

        val prefillStart = SystemClock.elapsedRealtimeNanos()
        val base = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(PROMPT),
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                prefillPrefaceOnInit = true,
                maxOutputToken = maxOut,
            ),
        )
        report("instructions processed: %.1f s; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB".format(ms(prefillStart) / 1000))

        val millis = ArrayList<Double>()
        val decode = ArrayList<Double>()
        for ((i, utterance) in UTTERANCES.withIndex()) {
            val start = SystemClock.elapsedRealtimeNanos()
            val c = base.clone()
            val answer = runCatching { c.sendMessage(utterance) }
            val took = ms(start)
            val info = runCatching { c.getBenchmarkInfo() }.getOrNull()
            runCatching { c.close() }
            millis += took
            info?.lastDecodeTokensPerSecond?.let { decode += it }
            val text = answer.getOrNull()?.toString()?.replace('\n', ' ')?.take(60) ?: "error: ${answer.exceptionOrNull()?.javaClass?.simpleName}"
            report("%2d  %5.0f ms  read %d tok, wrote %d tok at %.1f tok/s  | %s".format(
                i, took, info?.lastPrefillTokenCount ?: -1, info?.lastDecodeTokenCount ?: -1, info?.lastDecodeTokensPerSecond ?: 0.0, text,
            ))
        }
        val warm = millis.drop(1).sorted()
        report("median %.0f ms, slowest %.0f ms over %d warm requests; writing %.1f tok/s on average".format(
            warm[warm.size / 2], warm.last(), warm.size, decode.average(),
        ))
        report("peak: ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")
        runCatching { base.close() }
        runCatching { engine.close() }
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("small-${file.nameWithoutExtension}-$ctx.txt").writeText(lines.joinToString("\n") + "\n") }
    }

    private fun pssMb(): Long = Debug.getPss() / 1024

    private fun ms(startNanos: Long) = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1e6

    companion object {
        /** About 150 tokens: the shape of a fine-tuned command model's input, without tool declarations. */
        private val PROMPT = """
            You turn one spoken request for a home assistant into one command line, or "none", or "ask(...)", or "chat".
            Commands: lights target=NAME action=on|off brightness=0-100 white=warm|neutral|cool|daylight color=NAME; scene name=NAME;
            tv action=on|off|play|pause|volume_up|volume_down|mute|back|home; tv_app app=NAME; timer seconds=N; alarm time=HH:MM; list add=ITEM list=NAME.
            Lights: Kitchen Island, Kitchen Ceiling, Floor Lamp, Sofa Spots, Bedroom, Hallway, Dining Table, Desk Lamp.
            Rooms: Kitchen, Living Room, Bedroom, Hall, Dining Room, Office. Scenes: Movie Time, Relax, Dinner, Bright.
            Answer with the command line only.
        """.trimIndent()

        private val UTTERANCES = listOf(
            "turn off the kitchen",
            "dim the living room to 30 percent",
            "make the bedroom warm white",
            "movie time",
            "pause the tv",
            "set a timer for ten minutes",
            "add milk to the shopping list",
            "turn on the desk lamp",
            "it's too bright in here",
            "I'll do the kitchen myself",
            "what's the capital of France",
        )
    }
}
