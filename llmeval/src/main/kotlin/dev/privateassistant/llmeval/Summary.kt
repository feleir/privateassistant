package dev.privateassistant.llmeval

import kotlinx.serialization.Serializable

@Serializable
data class CategoryLine(val category: String, val cases: Int, val passed: Int, val wrongAction: Int, val malformed: Int)

/** The numbers of one run: one model, one prompt variant, one case set. */
@Serializable
data class Summary(
    val label: String,
    val model: String,
    val modelMegabytes: Long,
    val variant: String,
    val caseSet: String,
    val home: String,
    val cases: Int,
    val passed: Int,
    val exact: Int,
    val intent: Int,
    val wrongAction: Int,
    /** Cases where the right answer is to change nothing (negative, ambiguous, follow-ups with nothing to refer to). */
    val doNothingCases: Int,
    val doNothingWrong: Int,
    val malformed: Int,
    val actionable: Int,
    val refused: Int,
    val timedOut: Int,
    val knowledgeAsked: Int,
    val knowledgeCorrect: Int,
    val categories: List<CategoryLine>,
    val medianCaseSeconds: Double,
    val p90CaseSeconds: Double,
    val medianFirstTurnSeconds: Double,
    val medianTtftSeconds: Double?,
    val meanPrefillTps: Double?,
    val meanDecodeTps: Double?,
    val meanPrefillTokens: Double?,
    val warmUpSeconds: Double?,
    val loadSeconds: Double?,
    val reusedInstructions: Boolean?,
    val contextTokens: Int?,
    val peakRssMegabytes: Long?,
    val threads: Int?,
    val machine: String,
    val wallMinutes: Double,
    /** True when the command model was in front (`--rules on`), as in the app; false sent every request to the model. */
    val rulesUsed: Boolean = false,
    /** Requests that reached the language model. */
    val reachedModel: Int? = null,
    /** Actionable requests the command model answered with a question or a refusal instead of acting. */
    val heldBackActionable: Int? = null,
    /** Median time of the requests that reached the language model. */
    val medianModelSeconds: Double? = null,
    /** Most tokens one conversation held, by how its instructions begin (command or chat), to size the context. */
    val peakContextTokens: Map<String, Int> = emptyMap(),
) {
    fun pct(n: Int, of: Int = cases) = if (of == 0) "–" else "%.0f%%".format(100.0 * n / of)

    fun toMarkdown(scored: List<ScoredCase>): String = buildString {
        appendLine("# $label")
        appendLine()
        val route = if (rulesUsed) "The command model answered first, as in the app; ${reachedModel ?: "?"} of $cases requests reached the language model." else "Every request went to the model (rules skipped)."
        appendLine("Model `$model` ($modelMegabytes MB), prompt variant `$variant`, cases `$caseSet` on home `$home`. $route")
        appendLine()
        appendLine("Speed measured on **$machine** — not the tablet.")
        appendLine()
        appendLine("| Measure | Value |")
        appendLine("|---|---|")
        appendLine("| Right result (judged by effect) | $passed / $cases (${pct(passed)}) |")
        appendLine("| Exact tool call and arguments | $exact / $cases (${pct(exact)}) |")
        appendLine("| Right tool (intent) | $intent / $cases (${pct(intent)}) |")
        appendLine("| **Wrong action** (acted when it should not, or on a device no right answer touches) | $wrongAction / $cases (${pct(wrongAction)}) |")
        appendLine("| Wrong action on do-nothing requests | $doNothingWrong / $doNothingCases (${pct(doNothingWrong, doNothingCases)}) |")
        appendLine("| Malformed tool calls | $malformed / $cases (${pct(malformed)}) |")
        appendLine("| Refused an actionable request | $refused / $actionable (${pct(refused, actionable)}) |")
        appendLine("| Timed out (45 s, the app's limit) | $timedOut |")
        if (knowledgeAsked > 0) appendLine("| General questions answered correctly | $knowledgeCorrect / $knowledgeAsked |")
        appendLine("| Median time per request / slowest tenth | %.1f s / %.1f s |".format(medianCaseSeconds, p90CaseSeconds))
        appendLine("| Median first model turn | %.1f s |".format(medianFirstTurnSeconds))
        if (rulesUsed) {
            appendLine("| Reached the language model | ${reachedModel ?: "?"} / $cases; their median %s |".format(medianModelSeconds?.let { "%.1f s".format(it) } ?: "–"))
            appendLine("| Command model asked or refused on an actionable request | ${heldBackActionable ?: "?"} / $actionable |")
        }
        if (peakContextTokens.isNotEmpty()) appendLine("| Most tokens in one conversation | ${peakContextTokens.entries.joinToString { "${it.value} (${it.key}…)" }} |")
        if (meanPrefillTps != null) appendLine("| Prefill (request only, %.0f tokens on average) | %.0f tokens/s |".format(meanPrefillTokens ?: 0.0, meanPrefillTps))
        meanDecodeTps?.let { appendLine("| Decode | %.1f tokens/s |".format(it)) }
        loadSeconds?.let { appendLine("| Model load | %.1f s |".format(it)) }
        warmUpSeconds?.let { appendLine("| Load + instructions processed + first reply | %.1f s |".format(it)) }
        peakRssMegabytes?.let { appendLine("| Peak memory of the process | $it MB |") }
        appendLine("| Instructions processed once and cloned | ${reusedInstructions ?: "–"} (context ${contextTokens ?: "file default"}) |")
        appendLine("| Run time | %.0f min |".format(wallMinutes))
        appendLine()
        appendLine("## By category")
        appendLine()
        appendLine("| Category | Cases | Right | Wrong action | Malformed |")
        appendLine("|---|---|---|---|---|")
        for (c in categories) appendLine("| ${c.category} | ${c.cases} | ${c.passed} (${pct(c.passed, c.cases)}) | ${c.wrongAction} | ${c.malformed} |")
        val failures = scored.filter { !it.passed || it.wrongAction || it.malformed }
        appendLine()
        appendLine("## Failures (${failures.size})")
        appendLine()
        for (f in failures) {
            val flags = listOfNotNull("WRONG ACTION".takeIf { f.wrongAction }, "malformed".takeIf { f.malformed }, "refused".takeIf { f.refused }, "timeout".takeIf { f.timedOut })
            appendLine("- [${f.category}] " + (if (f.before.isNotEmpty()) "(after ${f.before.joinToString(" / ") { "\"$it\"" }}) " else "") + "\"${f.utterance}\"" + if (flags.isNotEmpty()) " **${flags.joinToString()}**" else "")
            appendLine("  - wanted: ${f.expected}")
            appendLine("  - got: ${f.got}; calls: ${f.calls.joinToString().ifEmpty { "none" }}")
            if (f.reply.isNotBlank()) appendLine("  - said: ${f.reply.take(200)}")
            f.malformedWhy.forEach { appendLine("  - problem: $it") }
        }
        val knowledge = scored.filter { it.knowledgeCorrect != null }
        if (knowledge.isNotEmpty()) {
            appendLine()
            appendLine("## General questions (spot check)")
            appendLine()
            knowledge.forEach { appendLine("- \"${it.utterance}\" → ${it.reply.take(200)} ${if (it.knowledgeCorrect == true) "(right)" else "(WRONG)"}") }
        }
        val talk = scored.filter { it.expectNothing && it.knowledgeCorrect == null && it.calls.isEmpty() }
        if (talk.isNotEmpty()) {
            appendLine()
            appendLine("## Replies to requests that should change nothing")
            appendLine()
            talk.forEach { appendLine("- \"${it.utterance}\" → ${it.reply.take(200)}") }
        }
    }

    companion object {
        fun of(
            scored: List<ScoredCase>, label: String, model: String, modelMegabytes: Long, variant: String, caseSet: String, home: String,
            warmUpSeconds: Double?, loadSeconds: Double?, reusedInstructions: Boolean?, contextTokens: Int?, threads: Int?, wallMinutes: Double,
            rulesUsed: Boolean = false, peakContextTokens: Map<String, Int> = emptyMap(),
        ): Summary {
            fun median(xs: List<Double>) = if (xs.isEmpty()) 0.0 else xs.sorted()[(xs.size - 1) / 2]
            fun p90(xs: List<Double>) = if (xs.isEmpty()) 0.0 else xs.sorted()[((xs.size - 1) * 0.9).toInt()]
            fun meanOrNull(xs: List<Double>) = xs.filter { it > 0 && !it.isNaN() }.takeIf { it.isNotEmpty() }?.average()
            val doNothing = scored.filter { it.expectNothing }
            return Summary(
                label, model, modelMegabytes, variant, caseSet, home,
                cases = scored.size,
                passed = scored.count { it.passed },
                exact = scored.count { it.exact },
                intent = scored.count { it.intent },
                wrongAction = scored.count { it.wrongAction },
                doNothingCases = doNothing.size,
                doNothingWrong = doNothing.count { it.wrongAction },
                malformed = scored.count { it.malformed },
                actionable = scored.count { !it.expectNothing },
                refused = scored.count { it.refused },
                timedOut = scored.count { it.timedOut },
                knowledgeAsked = scored.count { it.knowledgeCorrect != null },
                knowledgeCorrect = scored.count { it.knowledgeCorrect == true },
                categories = scored.groupBy { it.category }.map { (c, l) -> CategoryLine(c, l.size, l.count { it.passed }, l.count { it.wrongAction }, l.count { it.malformed }) },
                medianCaseSeconds = median(scored.map { it.millis / 1000.0 }),
                p90CaseSeconds = p90(scored.map { it.millis / 1000.0 }),
                medianFirstTurnSeconds = median(scored.mapNotNull { it.firstTurnSeconds }),
                medianTtftSeconds = scored.mapNotNull { it.ttftSeconds }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.let(::median),
                meanPrefillTps = meanOrNull(scored.mapNotNull { it.prefillTps }),
                meanDecodeTps = meanOrNull(scored.mapNotNull { it.decodeTps }),
                meanPrefillTokens = meanOrNull(scored.mapNotNull { it.prefillTokens?.toDouble() }),
                warmUpSeconds = warmUpSeconds,
                loadSeconds = loadSeconds,
                reusedInstructions = reusedInstructions,
                contextTokens = contextTokens,
                peakRssMegabytes = peakRssMegabytes(),
                threads = threads,
                machine = machineName(),
                wallMinutes = wallMinutes,
                rulesUsed = rulesUsed,
                reachedModel = scored.count { it.route == "MODEL" },
                heldBackActionable = scored.count { !it.expectNothing && it.route == "FAST_PATH" && it.outcome != "DONE" },
                medianModelSeconds = scored.filter { it.route == "MODEL" }.map { it.millis / 1000.0 }.takeIf { it.isNotEmpty() }?.let(::median),
                peakContextTokens = peakContextTokens,
            )
        }

        fun peakRssMegabytes(): Long? = runCatching {
            java.io.File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.filter { it.isDigit() }.toLong() / 1024
        }.getOrNull()

        fun machineName(): String {
            val cpu = runCatching { java.io.File("/proc/cpuinfo").readLines().first { it.startsWith("model name") }.substringAfter(':').trim() }.getOrNull()
            return "x86-64 desktop CPU" + (cpu?.let { " ($it)" } ?: "") + ", ${Runtime.getRuntime().availableProcessors()} cores"
        }
    }
}
