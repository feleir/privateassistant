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
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.CompactCalls
import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmPrompt
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmTurn
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime

/**
 * Speed and memory of a candidate middle-tier model on the tablet (docs/MODEL-PLAN.md, revised step 3),
 * with the kind of prompt a fine-tuned one would get: a short instruction and the home's names, no tool
 * declarations, a small context, and the processed instructions reused for every request as the app does.
 * An untrained model's answers are not scored; only time and memory are.
 *
 * Copy the file into the app's `files/models/bench/` first (docs/TESTING.md), then:
 * `am instrument --user 10 -w -e class dev.privateassistant.app.SmallModelBenchmark -e model NAME.litertlm [-e ctx 1024] [-e out 16]`.
 * `-e prompt short [-e limit 40]` gives the sample home's [dev.privateassistant.assistant.CompactFormat.shortPrompt], exactly
 * what `llmeval --format short` gives a fine-tuned model, and sends single-turn built-in cases with the app's time preamble;
 * each answer is also parsed against the tools' schemas, to compare with llmeval's `cases.json` on the Mac.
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
        val short = args.getString("prompt") == "short"
        val (prompt, specs) = if (short) sampleShortPrompt() else PROMPT to emptyList<ToolSpec>()
        val utterances = if (short) caseUtterances(args.getString("limit")?.toIntOrNull() ?: 40) else UTTERANCES
        report("prompt: ${if (short) "short (CompactFormat.shortPrompt, sample home)" else "built-in"}, ${prompt.length} characters, ${utterances.size} requests")
        report("model ${file!!.name} (${file.length() / 1_000_000} MB), context $ctx, at most $maxOut output tokens; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")

        ExperimentalFlags.enableBenchmark = true
        val loadStart = SystemClock.elapsedRealtimeNanos()
        val engine = Engine(EngineConfig(modelPath = file.path, backend = Backend.CPU(), maxNumTokens = ctx, cacheDir = context.cacheDir.path))
        engine.initialize()
        report("engine load: %.1f s; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB".format(ms(loadStart) / 1000))

        val prefillStart = SystemClock.elapsedRealtimeNanos()
        val base = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(prompt),
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                prefillPrefaceOnInit = true,
                maxOutputToken = maxOut,
            ),
        )
        report("instructions processed: %.1f s; ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB".format(ms(prefillStart) / 1000))

        val millis = ArrayList<Double>()
        val decode = ArrayList<Double>()
        for ((i, utterance) in utterances.withIndex()) {
            val start = SystemClock.elapsedRealtimeNanos()
            val c = base.clone()
            val user = if (short) LlmPrompt.firstTurn(utterance, Assistant.timePreamble(LocalDateTime.now()), emptyList()) else utterance
            val answer = runCatching { c.sendMessage(user) }
            val took = ms(start)
            val info = runCatching { c.getBenchmarkInfo() }.getOrNull()
            runCatching { c.close() }
            millis += took
            info?.lastDecodeTokensPerSecond?.let { decode += it }
            val raw = answer.getOrNull()?.toString()
            val text = raw?.replace('\n', ' ')?.take(if (short) 120 else 60) ?: "error: ${answer.exceptionOrNull()?.javaClass?.simpleName}"
            val parsed = if (short && raw != null) "  => " + parsedLine(CompactCalls.parse(raw, specs)) else ""
            report("%2d  %5.0f ms  read %d tok, wrote %d tok at %.1f tok/s  | %s | %s%s".format(
                i, took, info?.lastPrefillTokenCount ?: -1, info?.lastDecodeTokenCount ?: -1, info?.lastDecodeTokensPerSecond ?: 0.0, utterance, text, parsed,
            ))
        }
        val warm = millis.drop(1).sorted()
        report("median %.0f ms, slowest %.0f ms over %d warm requests; writing %.1f tok/s on average".format(
            warm[warm.size / 2], warm.last(), warm.size, decode.average(),
        ))
        report("peak: ${DeviceBenchmark.memory()}, PSS ${pssMb()} MB")
        runCatching { base.close() }
        runCatching { engine.close() }
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("small-${file.nameWithoutExtension}-$ctx${if (short) "-short" else ""}.txt").writeText(lines.joinToString("\n") + "\n") }
    }

    private fun pssMb(): Long = Debug.getPss() / 1024

    private fun ms(startNanos: Long) = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1e6

    companion object {
        /** The prompt `llmeval --format short` builds for the sample home, caught from one case run through [CompactEngine]. */
        internal fun sampleShortPrompt(): Pair<String, List<ToolSpec>> {
            var seen: Pair<String, List<ToolSpec>>? = null
            val catcher = object : LlmEngine {
                override val isAvailable = true
                override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession {
                    if (seen == null) seen = systemPrompt to tools
                    return object : LlmSession {
                        override suspend fun send(userText: String, preamble: String?) = LlmTurn("none")
                        override suspend fun sendToolResults(results: List<Pair<ToolCall, ToolResult>>) = LlmTurn("")
                        override fun close() {}
                    }
                }
            }
            val engine = CompactEngine(catcher, CompactEngine.Style.SHORT, chatEngine = null)
            val case = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices).first { it.before.isEmpty() && !it.expectNothing }
            runBlocking { EvalRunner(SampleHome.devices, HomeConfig(), engine, skipUnderstanding = true).run(listOf(case)) }
            return checkNotNull(seen).first to engine.specs
        }

        /** Single-turn built-in cases, spread evenly over the suite so every category is in. */
        internal fun caseUtterances(limit: Int): List<String> {
            val all = EvalSuite.build(EvalSuite.loadTemplates(), SampleHome.devices).filter { it.before.isEmpty() }.map { it.utterance }.distinct()
            val step = maxOf(1, all.size / limit)
            return all.filterIndexed { i, _ -> i % step == 0 }.take(limit)
        }

        internal fun parsedLine(p: CompactCalls.Parsed): String = when (p) {
            is CompactCalls.Parsed.Calls -> p.calls.joinToString("; ") { it.name + it.args.toString() }
            CompactCalls.Parsed.Nothing -> "nothing"
            CompactCalls.Parsed.Chat -> "chat"
            CompactCalls.Parsed.Reply -> "reply"
            is CompactCalls.Parsed.Ask -> "ask"
            is CompactCalls.Parsed.Invalid -> "malformed (${p.why})"
        }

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
