package dev.privateassistant.llmeval

/** One table across runs, for docs/LLM-EVAL.md. */
object Compare {
    fun table(runs: List<Summary>): String = buildString {
        appendLine("| Run | Variant | Cases | Right | Exact | Intent | Wrong action | Wrong on do-nothing | Malformed | Refused | Timeouts | Median s/request (x86) | Decode tok/s (x86) | Size MB |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        for (s in runs) {
            appendLine(
                "| ${s.label} | ${s.variant} | ${s.cases} | ${s.pct(s.passed)} | ${s.pct(s.exact)} | ${s.pct(s.intent)} | ${s.pct(s.wrongAction)} | " +
                    "${s.doNothingWrong}/${s.doNothingCases} | ${s.pct(s.malformed)} | ${s.refused}/${s.actionable} | ${s.timedOut} | " +
                    "%.1f | %s | ${s.modelMegabytes} |".format(s.medianCaseSeconds, s.meanDecodeTps?.let { "%.1f".format(it) } ?: "–"),
            )
        }
        val categories = runs.flatMap { r -> r.categories.map { it.category } }.distinct()
        if (runs.size > 1 && categories.isNotEmpty()) {
            appendLine()
            appendLine("| Category | " + runs.joinToString(" | ") { "${it.label} (${it.variant})" } + " |")
            appendLine("|---|" + runs.joinToString("") { "---|" })
            for (c in categories) {
                appendLine("| $c | " + runs.joinToString(" | ") { r ->
                    r.categories.firstOrNull { it.category == c }?.let { "${it.passed}/${it.cases} right, ${it.wrongAction} wrong" } ?: "–"
                } + " |")
            }
        }
    }
}
