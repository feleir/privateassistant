package dev.privateassistant.llmeval

import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.ModelReplyWriter
import dev.privateassistant.assistant.ReplyGuard
import dev.privateassistant.assistant.eval.ReplyCases
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Scores a reply writer on [ReplyCases] (docs/MODEL-PLAN.md, "Reply writer"):
 *
 *   --writer templates                    the tools' own sentences (the baseline)
 *   --writer FILE.litertlm [--budget-ms 10000] [--context 1024] [--max-out 64] [--limit N] [--out DIR] [--label NAME]
 *   --writer FILE.gguf --llama-url http://127.0.0.1:8190 [same options]
 *                                         a GGUF model in a running llama-server, e.g. on the tablet (or
 *                                         --llama-server PATH [--llama-args "..."] to start one here)
 *
 * For a model it reports how often its text passes [ReplyGuard] (and so would be spoken), every problem the guard
 * finds in what it wrote (invented numbers, names, missing results…), length, and time per reply. Writes
 * DIR/writer-summary.json, DIR/writer-cases.json and DIR/writer-report.md with a readable sample.
 */
object WriterEval {
    @Serializable
    data class Scored(
        val id: String, val category: String, val request: String, val template: String,
        val raw: String?, val spoken: String, val fromModel: Boolean, val problems: List<String>, val rejected: String?, val millis: Long,
    )

    @Serializable
    data class Result(
        val label: String, val cases: Int, val passed: Int, val passRate: Double, val byCategory: Map<String, String>,
        val inventedNumber: Int, val inventedName: Int, val missedResult: Int, val missedFailure: Int, val wrongOnOff: Int,
        val tooLong: Int, val tooManySentences: Int, val droppedNumberOrQuestion: Int = 0, val reworded: Int = 0, val timeouts: Int, val meanWords: Double, val maxWords: Int,
        val loadSeconds: Double?, val firstReplyMillis: Long?, val medianMillis: Long?, val p90Millis: Long?, val modelFile: String?, val modelMb: Long?,
    )

    private val json = Json { prettyPrint = true; encodeDefaults = true }

    /** Scores a run's saved replies again with today's guard; the times are the run's own. */
    fun rescore(dir: File) {
        val old = json.decodeFromString<Result>(File(dir, "writer-summary.json").readText())
        val inputs = ReplyCases.build().associateBy { it.id }
        val scored = json.decodeFromString<List<Scored>>(File(dir, "writer-cases.json").readText()).map { c ->
            val input = inputs.getValue(c.id).input()
            val text = c.raw?.let { Assistant.tidy(ModelReplyWriter.clean(it)) } ?: input.template
            val problems = if (c.raw == null && c.rejected != null) listOf(c.rejected) else ReplyGuard.problems(text, input)
            c.copy(problems = problems, fromModel = c.raw != null && problems.isEmpty(), spoken = if (c.raw != null && problems.isEmpty()) text else input.template)
        }
        val result = summarise(old.label, scored, null, null).copy(
            loadSeconds = old.loadSeconds, firstReplyMillis = old.firstReplyMillis, medianMillis = old.medianMillis, p90Millis = old.p90Millis,
            modelFile = old.modelFile, modelMb = old.modelMb,
        )
        File(dir, "writer-summary.json").writeText(json.encodeToString(result))
        File(dir, "writer-cases.json").writeText(json.encodeToString(scored))
        File(dir, "writer-report.md").writeText(report(result, scored))
        println(table(listOf(result)))
    }

    fun run(opts: Map<String, String>) {
        val spec = opts.getValue("writer")
        var cases = ReplyCases.build()
        opts["categories"]?.split(",")?.map { it.trim() }?.toSet()?.let { keep -> cases = cases.filter { it.category in keep } }
        opts["limit"]?.toInt()?.let { cases = cases.take(it) }
        val label = opts["label"] ?: if (spec == "templates") "templates" else File(spec).nameWithoutExtension
        val out = File(opts["out"] ?: "build/reports/writer-$label").apply { mkdirs() }
        var engine: EvalEngine? = null
        val writer = if (spec == "templates") null else {
            val file = File(spec)
            require(file.exists() || (spec.endsWith(".gguf") && opts["llama-url"] != null)) { "No model at $file" }
            val context = opts["context"]?.toInt() ?: 1024
            val maxOut = opts["max-out"]?.toInt() ?: 64
            engine = if (spec.endsWith(".gguf")) {
                LlamaServerEngine(
                    file, File(opts["llama-server"] ?: System.getenv("LLAMA_SERVER") ?: "llama-server"), opts["threads"]?.toInt(),
                    contextTokens = context, outputTokens = maxOut,
                    serverArgs = opts["llama-args"].orEmpty().split(' ').filter { it.isNotBlank() }, url = opts["llama-url"],
                )
            } else {
                JvmLiteRtLlmEngine(
                    file, File(System.getProperty("java.io.tmpdir"), "llmeval-writer-cache"), opts["threads"]?.toInt(),
                    contextTokens = context, outputTokens = maxOut,
                )
            }
            ModelReplyWriter(engine, budgetMillis = opts["budget-ms"]?.toLong() ?: 10_000, prompting = ModelReplyWriter.Prompting.valueOf((opts["prompting"] ?: "system").uppercase()))
        }
        System.err.println("$label: ${cases.size} reply cases")
        val started = System.nanoTime()
        val scored = runBlocking {
            cases.mapIndexed { i, c ->
                val input = c.input()
                val s = if (writer == null) {
                    Scored(c.id, c.category, c.request, input.template, null, input.template, false, ReplyGuard.problems(input.template, input), null, 0)
                } else {
                    val d = writer.draft(input)
                    Scored(c.id, c.category, c.request, input.template, d.raw, d.text, d.fromModel, d.raw?.let { ReplyGuard.problems(Assistant.tidy(ModelReplyWriter.clean(it)), input) } ?: listOf(d.rejected ?: "?"), d.rejected, d.millis)
                }
                if ((i + 1) % 10 == 0 || i + 1 == cases.size) System.err.println("  ${i + 1} / ${cases.size}  (%.1f min)".format((System.nanoTime() - started) / 6e10))
                s
            }
        }
        val result = summarise(label, scored, engine, spec.takeIf { it != "templates" }?.let(::File))
        File(out, "writer-summary.json").writeText(json.encodeToString(result))
        File(out, "writer-cases.json").writeText(json.encodeToString(scored))
        File(out, "writer-report.md").writeText(report(result, scored))
        println(table(listOf(result)))
        println("Report: ${out.absolutePath}/writer-report.md")
        engine?.close()
    }

    private fun summarise(label: String, s: List<Scored>, engine: EvalEngine?, file: File?): Result {
        fun count(prefix: String) = s.count { c -> c.problems.any { it.startsWith(prefix) } }
        val passed = s.count { it.problems.isEmpty() }
        val texts = s.map { it.raw?.let { r -> Assistant.tidy(ModelReplyWriter.clean(r)) } ?: it.template }
        val words = texts.map { ReplyGuard.words(it).size }
        val times = s.drop(1).map { it.millis }.sorted()
        return Result(
            label, s.size, passed, passed.toDouble() / s.size,
            s.groupBy { it.category }.mapValues { (_, cs) -> "${cs.count { it.problems.isEmpty() }}/${cs.size}" },
            inventedNumber = count("number"), inventedName = count("name not") + count("home name"),
            missedResult = count("a result is not"), missedFailure = count("a failure") + count("says something failed"),
            wrongOnOff = count("not in the input: on") + count("not in the input: off"),
            tooLong = count("too long"), tooManySentences = count("too many"),
            droppedNumberOrQuestion = count("drops") + count("changes the question"),
            reworded = s.count { it.fromModel && it.spoken.filter(Char::isLetterOrDigit).lowercase() != it.template.filter(Char::isLetterOrDigit).lowercase() }, timeouts = s.count { it.rejected == "timeout" },
            meanWords = words.average(), maxWords = words.maxOrNull() ?: 0,
            loadSeconds = engine?.loadSeconds, firstReplyMillis = s.firstOrNull()?.millis?.takeIf { engine != null },
            medianMillis = times.getOrNull(times.size / 2)?.takeIf { engine != null }, p90Millis = times.getOrNull(times.size * 9 / 10)?.takeIf { engine != null },
            modelFile = file?.name, modelMb = file?.length()?.div(1_000_000),
        )
    }

    /** The table for several runs' writer-summary.json, side by side. */
    fun compare(dirs: List<File>): String = table(dirs.map { json.decodeFromString<Result>(File(it, "writer-summary.json").readText()) })

    fun table(results: List<Result>): String = buildString {
        append("| | ").append(results.joinToString(" | ") { it.label }).append(" |\n")
        append("|---|").append(results.joinToString("") { "---|" }).append('\n')
        fun row(name: String, f: (Result) -> Any?) = append("| $name | ").append(results.joinToString(" | ") { f(it)?.toString() ?: "–" }).append(" |\n")
        row("Passes the guard (would be spoken)") { "${it.passed}/${it.cases} (%.0f%%)".format(it.passRate * 100) }
        for (cat in listOf("single", "combined", "failure", "partial", "lookup", "ask")) row("… $cat") { it.byCategory[cat] }
        row("… of them worded differently from the tools") { it.reworded }
        row("Invented a number") { it.inventedNumber }
        row("Invented a name") { it.inventedName }
        row("Left out a result") { it.missedResult }
        row("Failure dropped or invented") { it.missedFailure }
        row("On/off flipped") { it.wrongOnOff }
        row("Dropped a number or changed a question") { it.droppedNumberOrQuestion }
        row("Over 30 words / over 2 sentences") { "${it.tooLong} / ${it.tooManySentences}" }
        row("Timeouts") { it.timeouts }
        row("Words, mean / max") { "%.1f / %d".format(it.meanWords, it.maxWords) }
        row("Load, s") { it.loadSeconds?.let { s -> "%.1f".format(s) } }
        row("First reply, ms") { it.firstReplyMillis }
        row("Median / 90th percentile per reply, ms") { if (it.medianMillis == null) null else "${it.medianMillis} / ${it.p90Millis}" }
    }

    private fun report(r: Result, s: List<Scored>): String = buildString {
        append("# Reply writer: ${r.label}\n\n").append(table(listOf(r))).append("\n## Sample\n\n")
        val sample = s.groupBy { it.category }.values.flatMap { it.take(3) } + s.filter { it.problems.isNotEmpty() }.take(10)
        for (c in sample.distinctBy { it.id }) {
            append("- **${c.id} ${c.category}** \"${c.request}\"\n")
            append("  - tools: ${c.template}\n")
            if (c.raw != null) append("  - model: ${c.raw.trim().replace("\n", " ⏎ ")}\n")
            append("  - ${if (c.problems.isEmpty()) "passes" else "guard: " + c.problems.joinToString("; ")}\n")
        }
    }
}
