package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmEngine
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * `finetune/dev_eval.py`'s exact match on a generated dev split, run on a converted model file in the app's runtime
 * (`llmeval --dev-split FILE.jsonl --model FILE.litertlm`) instead of on the training checkpoint. Data v6 added it: the
 * pinned fg-v4's training weights are deleted, and an int4 file has no checkpoint of its own, so every file a round
 * compares is scored on the same split by the same code.
 *
 * Each row is sent as the training file holds it: its own home's short prompt as the instructions, and the user turn
 * (time, earlier exchanges, request) as written. Measures, per kind of request, as dev_eval.py has them:
 * - **exact**: the same command lines in any order, or the same `none` / `chat` / `reply`; `ask(...)` needs the same question;
 * - **outcome**: the same kind of answer: commands with the same tools, `none`, `ask` or `chat`.
 */
object DevSplit {
    private fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.sorted()

    fun same(a: String, b: String): Boolean = lines(a) == lines(b)

    fun outcome(text: String): String {
        val ls = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (ls.isEmpty()) return "empty"
        val first = ls[0].lowercase()
        return when {
            first == "none" -> "none"
            first == "chat" -> "chat"
            first.startsWith("ask(") -> "ask"
            else -> "calls:" + ls.map { it.substringBefore(' ') }.sorted().joinToString(",")
        }
    }

    class Row(val kind: String, val system: String, val user: String, val target: String)

    fun read(file: File): List<Row> = file.readLines().filter { it.isNotBlank() }.map { line ->
        val o = Json.parseToJsonElement(line).jsonObject
        val messages = o["messages"]!!.jsonArray
        Row(
            o["kind"]!!.jsonPrimitive.content, o["system"]!!.jsonPrimitive.content,
            messages[0].jsonObject["content"]!!.jsonPrimitive.content,
            messages[1].jsonObject["content"]!!.jsonPrimitive.content.replace("<end_of_turn>", "").trim(),
        )
    }

    /** One answer per row; [progress] after each. */
    fun answer(engine: LlmEngine, rows: List<Row>, progress: (Int) -> Unit = {}): List<String> = rows.mapIndexed { i, r ->
        val text = runBlocking {
            val session = engine.newSession(r.system, emptyList(), emptyList())
            try {
                // No preamble and no history: the user turn is already the full text the model was trained on.
                session.send(r.user, null).text.trim()
            } catch (t: Throwable) {
                "error: ${t.message?.lineSequence()?.firstOrNull()}"
            } finally {
                session.close()
            }
        }
        progress(i + 1)
        text
    }

    /** The per-kind table (kind, rows, exact, outcome), all rows last, as dev_eval.py prints it. */
    fun table(rows: List<Row>, answers: List<String>): String = buildString {
        val byKind = rows.indices.groupBy { rows[it].kind }.toSortedMap()
        fun line(name: String, idx: List<Int>) {
            val exact = idx.count { same(answers[it], rows[it].target) }
            val outcome = idx.count { outcome(answers[it]) == outcome(rows[it].target) }
            appendLine("%-26s %5d  exact %5.1f%%  outcome %5.1f%%  (%d / %d)".format(name, idx.size, 100.0 * exact / idx.size, 100.0 * outcome / idx.size, exact, outcome))
        }
        for ((k, idx) in byKind) line(k, idx)
        line("all", rows.indices.toList())
    }

    fun run(opts: Map<String, String>) {
        val model = File(opts.getValue("model"))
        require(model.exists()) { "No model at $model" }
        var rows = read(File(opts.getValue("dev-split")))
        opts["limit"]?.toInt()?.let { rows = rows.take(it) }
        val started = System.nanoTime()
        val answers = EvalEngine.forModel(model, File(System.getProperty("java.io.tmpdir"), "llmeval-cache"), opts["threads"]?.toInt(), opts["llama-server"], opts["llama-args"], opts["llama-url"]).use { engine ->
            answer(engine, rows) { done -> if (done % 100 == 0 || done == rows.size) System.err.println("  $done / ${rows.size}  (%.1f min)".format((System.nanoTime() - started) / 6e10)) }
        }
        val text = table(rows, answers)
        println(text)
        opts["out"]?.let { path ->
            val dir = File(path).apply { mkdirs() }
            File(dir, "dev-table.txt").writeText(text)
            File(dir, "dev-answers.jsonl").writeText(rows.indices.joinToString("\n", postfix = "\n") { i ->
                buildJsonObject {
                    put("kind", rows[i].kind); put("target", rows[i].target); put("answer", answers[i])
                    put("exact", same(answers[i], rows[i].target))
                }.toString()
            })
        }
    }
}
