package dev.privateassistant.llmeval

import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.assistant.eval.EvalCase
import dev.privateassistant.assistant.eval.EvalRunner
import dev.privateassistant.assistant.eval.EvalSuite
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.Device
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.i18n.Languages
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.system.exitProcess

private val json = Json { prettyPrint = true; encodeDefaults = true }

/** Minutes since [startNanos], a [System.nanoTime] reading: the progress lines and a run's wall time. */
internal fun minutesSince(startNanos: Long): Double = (System.nanoTime() - startNanos) / 6e10

private const val USAGE = """
Evaluates an on-device language model the way the app uses it, every request sent to the model.
--rules on puts the command model in front, as the app does (the whole stack); --nlu DIR picks its
weights (model.bin, intents.json, vocab.txt), by default the repository's nlu/assets/nlu/en.

  run:      --model FILE.litertlm|FILE.gguf [--label NAME] [--variant app|NAME] [--cases builtin|FILE.json]
            [--home sample|FILE.json] [--out DIR] [--limit N] [--threads N] [--timeout-ms 45000] [--veto on|off] [--skip-reply on|off] [--format native|compact|short]
            [--rules off|on] [--nlu DIR] [--chat-model FILE.litertlm|FILE.gguf] [--categories a,b] [--per-placeholder 3]
            [--command-data N]
            [--llama-server PATH] [--llama-args "-ngl 99 ..."] [--llama-url http://127.0.0.1:8190]
            (a .gguf model runs in llama.cpp's llama-server, the bridge engine: CPU unless --llama-args say otherwise;
            --llama-url uses a server already running with that model, e.g. on the tablet through adb forward)
            (--format short: compact lines with only the home's names as instructions, for a model fine-tuned
            on them such as FunctionGemma; a "chat" answer goes to --chat-model, or is only counted without one)
            (--command-data N: the FunctionGemma training data the file was trained on, as ModelCatalog's commandData:
            the model is given only the tools that data teaches, ToolRegistry.specsFor(N), as the app does; 6 for
            fg-v6, 7 for data v7. Left out, every tool)
  compare:  --compare DIR [DIR ...] [--out FILE.md]
  writer:   --writer templates|FILE.litertlm|FILE.gguf [--budget-ms 10000] [--context 1024] [--max-out 64] [--limit N] [--out DIR]
            [--prompting system|inline|plain] [--llama-url ...] (a .gguf runs in llama-server, as for run)
            (the reply writer on its ~120 cases, assistant/.../eval/ReplyCases.kt; --compare-writers DIR ... for a table)
  variants: --list-variants
  training: --generate-training COUNT --out FILE.jsonl [--seed 1] [--held-out FILE.json ...] [--format native|compact] [--language en]
            (compact: short prompt, no tools, the answer is the compact lines or none / ask(...) / chat;
            --language picks the phrase set, TrainingData.PHRASES, English by default)
  talker:   --reply-data COUNT --out FILE.jsonl [--seed 1]   (reply-writer inputs on random homes, ReplyCases held out)
            --check-replies FILE.jsonl --out FILE.jsonl     (ReplyGuard on each case's "candidates")
            --check-lookups FILE.jsonl --out FILE.jsonl     (LookupGuard on each lookup's "candidates")
  dev set:  --generate-dev COUNT --out DIR [--seed 1001] [--held-out FILE.json ...] [--language en]
            (the built-in evaluation templates are always held out)
            --dev-split FILE.jsonl --model FILE.litertlm|FILE.gguf [--out DIR] [--limit N] [--threads N]
            (finetune/dev_eval.py's exact match per kind on a compact training-format split, on a converted file:
            each row's own short prompt and user turn as written; DIR/dev-table.txt and dev-answers.jsonl)
  prompts:  --print-prompts DIR [--language en]
            (the talker's and the chat model's instructions as the app gives them, one exact UTF-8 file each, for the
            training scripts: reply.system.txt, lookup.system.txt, chat.system.txt; finetune/README.md)

--language picks the language pack too (lang/<tag>/), whose prompts the generators and --print-prompts write.

Writes DIR/summary.json, DIR/cases.json and DIR/report.md.
"""

fun main(args: Array<String>) {
    val opts = parseArgs(args)
    // The pack the prompts and replies are written in: English unless --language names another.
    opts["language"]?.let { tag -> Languages.use(Languages.find(tag) ?: error("No language pack for \"$tag\" (lang/<tag>/, Languages.TAGS)")) }
    when {
        "list-variants" in opts -> Variants.all.forEach { println("${it.name}: ${it.describe}") }
        "print-prompts" in opts -> PromptFiles.write(File(opts.getValue("print-prompts"))).forEach { println(it.path) }
        "compare" in opts -> {
            val dirs = opts.getValue("compare").split(' ').filter { it.isNotBlank() }.map(::File)
            val text = Compare.table(dirs.map { json.decodeFromString<Summary>(File(it, "summary.json").readText()) })
            opts["out"]?.let { File(it).writeText(text) }
            println(text)
        }
        "compare-writers" in opts -> println(WriterEval.compare(opts.getValue("compare-writers").split(' ').filter { it.isNotBlank() }.map(::File)))
        "writer" in opts -> WriterEval.run(opts)
        "rescore-writers" in opts -> opts.getValue("rescore-writers").split(' ').filter { it.isNotBlank() }.forEach { WriterEval.rescore(File(it)) }
        "generate-training" in opts -> generateTraining(opts)
        "reply-data" in opts -> ReplyData.generate(opts.getValue("reply-data").toInt(), opts["seed"]?.toInt() ?: 1, File(opts.getValue("out")))
            .toSortedMap().forEach { (k, v) -> println("$k: $v") }
        "check-replies" in opts -> ReplyData.checkReplies(File(opts.getValue("check-replies")), File(opts.getValue("out")))
        "check-lookups" in opts -> ReplyData.checkLookups(File(opts.getValue("check-lookups")), File(opts.getValue("out")))
        "generate-dev" in opts -> {
            val n = TrainingData.generateDev(
                opts.getValue("generate-dev").toInt(), opts["seed"]?.toInt() ?: 1001, File(opts["out"] ?: "build/dev"), heldOutPatterns(opts),
                TrainingData.phrases(opts["language"] ?: "en"),
            )
            println("Wrote $n cases to ${opts["out"] ?: "build/dev"}")
        }
        "dev-split" in opts -> DevSplit.run(opts)
        "model" in opts -> run(opts)
        else -> {
            System.err.println(USAGE)
            exitProcess(2)
        }
    }
    // The native engine keeps non-daemon threads alive.
    exitProcess(0)
}

fun parseArgs(args: Array<String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    var key: String? = null
    for (a in args) {
        if (a.startsWith("--")) {
            key = a.removePrefix("--")
            out[key] = ""
        } else if (key != null) {
            out[key] = (out[key]!! + " " + a).trim()
        }
    }
    return out
}

fun loadCases(spec: String, devices: List<Device>, perPlaceholder: Int): List<EvalCase> {
    val templates = if (spec == "builtin") EvalSuite.loadTemplates() else EvalSuite.parseTemplates(File(spec).readText())
    return EvalSuite.build(templates, devices, perPlaceholder = perPlaceholder)
}

private fun generateTraining(opts: Map<String, String>) {
    val heldOut = heldOutPatterns(opts)
    val out = File(opts["out"] ?: "build/training/train.jsonl")
    val compact = when (opts["format"] ?: "native") {
        "native" -> false
        "compact" -> true
        else -> error("--format for training data is native or compact")
    }
    val kinds = TrainingData.generate(
        opts.getValue("generate-training").toInt(), opts["seed"]?.toInt() ?: 1, out, heldOut, compact, TrainingData.phrases(opts["language"] ?: "en"),
        heldOutEarlier = heldOutPatterns(opts, builtIn = false),
    )
    println("Wrote ${out.absolutePath}")
    kinds.entries.sortedBy { it.key }.forEach { (k, v) -> println("  %-34s %d".format(k, v)) }
}

/** The built-in templates (unless [builtIn] is false) and the `--held-out` files' sentences, as patterns. */
private fun heldOutPatterns(opts: Map<String, String>, builtIn: Boolean = true): List<Regex> {
    val files = opts["held-out"].orEmpty().split(' ').filter { it.isNotBlank() }.flatMap { EvalSuite.parseTemplates(File(it).readText()) }
    val templates = (if (builtIn) EvalSuite.loadTemplates() else emptyList()) + files
    return templates.flatMap { listOf(it.say) + it.before }.distinct().map(TrainingData::pattern)
}

private fun run(opts: Map<String, String>) {
    val modelFile = File(opts.getValue("model"))
    require(modelFile.exists()) { "No model at $modelFile" }
    val variant = Variants.byName(opts["variant"] ?: "app")
    val homeSpec = opts["home"] ?: "sample"
    val (devices, config) = if (homeSpec == "sample") SampleHome.devices to HomeConfig() else HomeFile.parse(File(homeSpec).readText())
    val caseSpec = opts["cases"] ?: "builtin"
    var cases = loadCases(caseSpec, devices, opts["per-placeholder"]?.toInt() ?: 3)
    opts["categories"]?.split(',')?.map { it.trim() }?.toSet()?.let { keep -> cases = cases.filter { it.category in keep } }
    opts["limit"]?.toInt()?.let { cases = cases.take(it) }
    val threads = opts["threads"]?.toInt()
    val label = opts["label"] ?: modelFile.nameWithoutExtension
    val out = File(opts["out"] ?: "build/reports/$label-${variant.name}").apply { mkdirs() }

    System.err.println("$label: ${cases.size} cases, variant ${variant.name}, home ${File(homeSpec).name}")
    val engine = EvalEngine.forModel(modelFile, File(System.getProperty("java.io.tmpdir"), "llmeval-cache"), threads, opts["llama-server"], opts["llama-args"], opts["llama-url"])
    val recorder = RecordingEngine(engine, variant)
    val chatEngine = opts["chat-model"]?.let {
        EvalEngine.forModel(File(it), File(System.getProperty("java.io.tmpdir"), "llmeval-cache-chat"), threads, opts["llama-server"], opts["llama-args"])
    }
    val compactEngine = when (opts["format"] ?: "native") {
        "native" -> null
        "compact" -> CompactEngine(recorder)
        // Chat answers are not recorded: the case's last session stays its command session, which is what is scored.
        "short" -> CompactEngine(recorder, CompactEngine.Style.SHORT, chatEngine)
        else -> error("--format is native, compact or short")
    }
    val started = System.nanoTime()
    var mark = 0
    val perCase = ArrayList<RecordedSession?>()
    val rules = opts["rules"] == "on"
    val understanding = opts["nlu"]?.let { ModelUnderstanding.load(File(it)) } ?: ModelUnderstanding.shared()
    if (rules) System.err.println("Command model in front: ${opts["nlu"] ?: "the repository's nlu/assets/nlu/en"}")
    val commandData = opts["command-data"]?.toInt()
    System.err.println("Tools given to the model: ${commandData?.let { "those of data v$it (specsFor($it))" } ?: "all"}")
    val report = runBlocking {
        EvalRunner(
            devices, config, compactEngine ?: recorder, skipUnderstanding = !rules, understanding = understanding,
            modelTimeoutMillis = opts["timeout-ms"]?.toLong() ?: 45_000, veto = opts["veto"] != "off", skipReplyAfterActions = opts["skip-reply"] != "off",
            commandData = commandData ?: Int.MAX_VALUE,
        )
            .run(cases) { done, total ->
                synchronized(recorder.sessions) {
                    // The last session opened during a case is the case's own request; earlier ones are its "before" lines.
                    perCase += recorder.sessions.drop(mark).lastOrNull()
                    mark = recorder.sessions.size
                }
                if (done % 10 == 0 || done == total) System.err.println("  $done / $total  (%.1f min)".format(minutesSince(started)))
            }
    }
    val specs = compactEngine?.specs ?: recorder.sessions.firstOrNull()?.tools.orEmpty()
    val scored = report.outcomes.mapIndexed { i, o -> Scoring.score(o, perCase.getOrNull(i), specs, compact = compactEngine != null) }
    val summary = Summary.of(
        scored, label = label, model = modelFile.name, modelMegabytes = modelFile.length() / 1_000_000, variant = variant.name,
        caseSet = File(caseSpec).name, home = File(homeSpec).name, warmUpSeconds = report.warmUpMillis?.div(1000.0), loadSeconds = engine.loadSeconds, reusedInstructions = engine.reusesInstructions,
        contextTokens = engine.loadedContext, threads = threads, wallMinutes = minutesSince(started),
        rulesUsed = rules, peakContextTokens = engine.peakTokens.toSortedMap(),
    )
    File(out, "summary.json").writeText(json.encodeToString(summary))
    File(out, "cases.json").writeText(json.encodeToString(scored))
    File(out, "report.md").writeText(summary.toMarkdown(scored))
    File(out, "system-prompt.txt").writeText(recorder.sessions.firstOrNull()?.let { s -> s.systemPrompt + "\n\n" + s.tools.joinToString("\n") { it.toJson().toString() } } ?: "")
    println(Compare.table(listOf(summary)))
    println("Report: ${out.absolutePath}/report.md")
}
