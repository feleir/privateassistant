package dev.privateassistant.assistant.eval

import dev.privateassistant.assistant.AssistantReply.Route

/** Results of one run, with the numbers that decide whether the language model needs work. */
class EvalReport(
    val outcomes: List<EvalOutcome>,
    val modelUsed: Boolean,
    val warmUpMillis: Long?,
    /** True when every case went to the language model, bypassing the command model. */
    val rulesSkipped: Boolean = false,
) {
    private val actionable = outcomes.filterNot { it.case.expectNothing }
    private val fast = outcomes.filter { it.route == Route.FAST_PATH }
    private val model = outcomes.filter { it.route == Route.MODEL }

    val total: Int get() = outcomes.size
    val passed: Int get() = outcomes.count { it.passed }

    /** Share of real requests answered by the command model alone, without the language model. */
    val fastPathCoverage: Double get() = ratio(actionable.count { it.route == Route.FAST_PATH }, actionable.size)
    val fastPathAccuracy: Double get() = ratio(fast.count { it.passed }, fast.size)
    val modelAccuracy: Double get() = ratio(model.count { it.passed }, model.size)
    val fastPathMedianMillis: Long get() = percentile(fast.map { it.millis }, 0.5)
    val modelMedianMillis: Long get() = percentile(model.map { it.millis }, 0.5)
    val modelP90Millis: Long get() = percentile(model.map { it.millis }, 0.9)
    private val stats = model.mapNotNull { it.stats }

    /** The engine's own speed measurements, averaged over the model's answers, or null when it reported none. */
    fun speedLine(): String? {
        if (stats.isEmpty()) return null
        fun avg(f: (dev.privateassistant.assistant.LlmStats) -> Double) = stats.map(f).filter { it > 0 }.average().takeIf { !it.isNaN() } ?: 0.0
        return "Engine speed (last turn of each answer, ${stats.size} answers): reading %.0f tokens/s over %.0f tokens, writing %.1f tokens/s over %.0f tokens, first word after %.1f s".format(
            avg { it.prefillTokensPerSecond }, avg { it.prefillTokens.toDouble() },
            avg { it.decodeTokensPerSecond }, avg { it.decodeTokens.toDouble() }, avg { it.timeToFirstTokenSeconds },
        )
    }

    /** Rule-of-thumb reading of the numbers; the thresholds are judgement calls, not measurements. */
    fun verdict(): String {
        val lines = ArrayList<String>()
        if (fast.isNotEmpty() && fastPathAccuracy < 0.97) {
            lines += "The command model gets ${fast.count { !it.passed }} of its ${fast.size} answers wrong. Fix those first (more training sentences, or a higher threshold): they act instantly and without the language model."
        }
        if (!modelUsed) {
            lines += "The language model was not part of this run, so ${outcomes.count { it.route == Route.UNAVAILABLE }} requests went unanswered. Install it and run again to judge it."
            return lines.joinToString("\n")
        }
        if (model.isEmpty()) return (lines + "No request needed the language model.").joinToString("\n")
        val accurate = modelAccuracy >= 0.85
        val quick = modelMedianMillis <= 4000
        lines += when {
            accurate && quick -> "The language model is accurate and fast enough. No fine-tuning is called for; retrain the command model on any common misses."
            accurate -> "The language model is accurate but slow (median ${seconds(modelMedianMillis)}). A small fine-tuned tool-calling model in front of it is the likely fix."
            modelAccuracy >= 0.6 -> "The language model makes too many mistakes (${percent(modelAccuracy)} right). Improve the prompt and tool descriptions first; fine-tune only if that does not help."
            else -> "The language model rarely chooses the right action (${percent(modelAccuracy)} right). Check that tool calling works at all with this model before tuning anything."
        }
        return lines.joinToString("\n")
    }

    fun toText(maxFailures: Int = 60): String = buildString {
        appendLine("Assistant evaluation: $passed of $total passed")
        if (rulesSkipped) appendLine("Command model skipped: every request went to the language model.")
        appendLine()
        appendLine("Handled by the command model: ${percent(fastPathCoverage)} of requests, ${percent(fastPathAccuracy)} correct, median ${fastPathMedianMillis} ms")
        if (modelUsed) {
            appendLine("Handled by the model:     ${model.size} requests, ${percent(modelAccuracy)} correct, median ${seconds(modelMedianMillis)}, slowest tenth over ${seconds(modelP90Millis)}")
            warmUpMillis?.let { appendLine("Model load and first reply: ${seconds(it)}") }
            speedLine()?.let { appendLine(it) }
        } else {
            appendLine("Handled by the model:     not run")
        }
        appendLine()
        appendLine("By category (passed / total, of which answered by the command model):")
        for ((category, list) in outcomes.groupBy { it.case.category }) {
            appendLine("  %-9s %3d / %-3d  command model: %d".format(category, list.count { it.passed }, list.size, list.count { it.route == Route.FAST_PATH }))
        }
        appendLine()
        appendLine(verdict())
        val failures = outcomes.filter { !it.passed && !(it.route == Route.UNAVAILABLE && !modelUsed) }
        if (failures.isNotEmpty()) {
            appendLine()
            appendLine("Failures (${failures.size}):")
            for (f in failures.take(maxFailures)) {
                appendLine("- \"${f.case.utterance}\" [${f.route.name.lowercase()}, ${f.millis} ms]")
                appendLine("    wanted: ${f.expected}")
                appendLine("    got:    ${f.got}")
                if (f.reply.isNotBlank()) appendLine("    said:   ${f.reply}")
            }
            if (failures.size > maxFailures) appendLine("… and ${failures.size - maxFailures} more")
        }
        if (!modelUsed) {
            val waiting = outcomes.filter { it.route == Route.UNAVAILABLE && !it.case.expectNothing }
            if (waiting.isNotEmpty()) {
                appendLine()
                appendLine("Left for the language model (${waiting.size}):")
                waiting.take(maxFailures).forEach { appendLine("- \"${it.case.utterance}\"") }
            }
        }
    }

    private companion object {
        fun ratio(a: Int, b: Int) = if (b == 0) 0.0 else a.toDouble() / b
        fun percent(x: Double) = "${Math.round(x * 100)}%"
        fun seconds(ms: Long) = "%.1f s".format(ms / 1000.0)
        fun percentile(values: List<Long>, p: Double): Long {
            if (values.isEmpty()) return 0
            val sorted = values.sorted()
            return sorted[((sorted.size - 1) * p).toInt()]
        }
    }
}
