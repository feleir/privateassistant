package dev.privateassistant.assistant.eval

import dev.privateassistant.assistant.AssistantReply.Outcome
import dev.privateassistant.assistant.AssistantReply.Route
import dev.privateassistant.assistant.IntentTable
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.assistant.Reading
import dev.privateassistant.assistant.Understanding
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.int
import dev.privateassistant.core.str
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Scores the command model on a set of evaluation cases, the way docs/NLU.md reports it:
 *
 *     ./gradlew :assistant:eval                                  # templates.json and the hand-written set, sample home
 *     ./gradlew :assistant:evalBlind -Pcases=evaluation/blind1/cases.json -Phome=evaluation/blind1/home.json
 *
 * Arguments: `--cases <file or "builtin">` (repeatable), `--home <file or "sample">`, `--failures`.
 * Without a language model, what the command model declines counts as handed to it.
 */
object EvalMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val cases = ArrayList<String>()
        var homeArg = "sample"
        var failures = false
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--cases" -> cases += args[++i]
                "--home" -> homeArg = args[++i]
                "--failures" -> failures = true
            }
            i++
        }
        if (cases.isEmpty()) cases += "builtin"
        val (devices, config) = if (homeArg == "sample") SampleHome.devices to HomeConfig() else HomeFile.load(File(homeArg))
        val base = ModelUnderstanding.shared() ?: error("No command model found: set -Dnlu.model or run from the repository")
        for (set in cases) {
            val templates = if (set == "builtin") EvalSuite.loadTemplates() else EvalSuite.parseTemplates(File(set).readText())
            val built = EvalSuite.build(templates, devices)
            println("==== ${if (set == "builtin") "eval/templates.json" else File(set).name} on ${if (homeArg == "sample") "the sample home" else File(homeArg).name}: ${built.size} cases ====")
            println(evaluate(built, devices, config, base, failures))
        }
    }

    /** Full analysis of one case set: the report at the shipped threshold plus a threshold sweep. */
    fun evaluate(cases: List<EvalCase>, devices: List<Device>, config: HomeConfig, base: Understanding, showFailures: Boolean = false): String {
        val cached = Caching(base)
        fun run(threshold: Float?): EvalReport {
            val u = if (threshold == null) cached else cached.withThreshold(threshold)
            return runBlocking { EvalRunner(devices, config, understanding = u).run(cases) }
        }
        val report = run(null)
        return buildString {
            append(EvalAnalysis.summary(report, "command model (threshold ${base.table.threshold})"))
            appendLine()
            appendLine("Threshold sweep (coverage = in-domain cases handled without the language model):")
            appendLine("  threshold  coverage  correct-when-handled  wrong actions (in-domain / negative+ambiguous)  unneeded questions  claimed")
            for (t in listOf(0f, 0.5f, 0.7f, 0.8f, 0.85f, 0.88f, 0.9f, 0.93f, 0.95f, 0.97f, 0.99f)) {
                val m = EvalAnalysis.Metrics(run(t))
                appendLine("  %9.2f  %8s  %20s  %21s / %-22s %18s  %s".format(t, pct(m.coverage), pct(m.handledAccuracy), m.wrongInDomain, m.wrongOnNegatives, m.heldBackInDomain, pct(m.claimed)))
            }
            appendLine()
            append(EvalAnalysis.confusion(report))
            appendLine()
            appendLine(cached.latency())
            if (showFailures) {
                appendLine()
                appendLine(report.toText(200))
            }
        }
    }

    private fun pct(x: Double) = "%.1f%%".format(x * 100)

    /** Remembers each sentence's reading, so a threshold sweep reads every sentence once; also times the model. */
    private class Caching(private val base: Understanding) : Understanding {
        val readings = HashMap<String, Reading?>()
        val millis = ArrayList<Double>()
        override val table: IntentTable get() = base.table

        override fun read(utterance: String): Reading? = readings.getOrPut(utterance) {
            val start = System.nanoTime()
            val r = base.read(utterance)
            millis += (System.nanoTime() - start) / 1e6
            r
        }

        fun withThreshold(t: Float): Understanding = object : Understanding {
            override val table = base.table.copy(threshold = t)
            override fun read(utterance: String) = this@Caching.read(utterance)
        }

        fun latency(): String {
            if (millis.isEmpty()) return ""
            // The first readings include JIT warm-up; the steady state is what a running app sees.
            val steady = millis.drop(minOf(20, millis.size / 4)).sorted()
            if (steady.isEmpty()) return ""
            return "Command model on this machine: median %.1f ms, 90th percentile %.1f ms per sentence (%d sentences, JVM, one thread)".format(
                steady[steady.size / 2], steady[(steady.size * 9) / 10], steady.size,
            )
        }
    }
}

/** Numbers for docs/NLU.md, computed the same way for the command model and the old rules. */
object EvalAnalysis {
    /**
     * "Handled" and "coverage" count what the command model did itself (acted or answered), as
     * before ask and nothing existed; questions back and deliberate "nothing" answers are counted
     * apart. A question on an in-domain case is an unneeded question, not a wrong action.
     */
    class Metrics(report: EvalReport) {
        private val o = report.outcomes
        private val acted = o.filter { it.route == Route.FAST_PATH && !it.heldBack }
        private val inDomain = o.filter { !it.case.expectNothing }
        private val negatives = o.filter { it.case.expectNothing }
        val coverage = ratio(inDomain.count { it.route == Route.FAST_PATH && !it.heldBack }, inDomain.size)
        val handledAccuracy = ratio(acted.count { it.passed }, acted.size)
        val wrongInDomain = "${inDomain.count { it.wrongAction }}/${inDomain.size}"
        val wrongOnNegatives = "${negatives.count { it.wrongAction }}/${negatives.size}"
        val toModel = ratio(o.count { it.route != Route.FAST_PATH }, o.size)
        /** Answered without the language model in any way: acted, asked or declined. */
        val claimed = ratio(o.count { it.route == Route.FAST_PATH }, o.size)
        val asked = o.count { it.heldBack && it.outcome == Outcome.ASKED }
        val declined = o.count { it.heldBack && it.outcome == Outcome.DECLINED }
        /** In-domain cases answered with a question or "nothing" instead of the action. */
        val heldBackInDomain = "${inDomain.count { it.heldBack }}/${inDomain.size}"
        val askedInDomain = inDomain.count { it.heldBack && it.outcome == Outcome.ASKED }
        val declinedInDomain = inDomain.count { it.heldBack && it.outcome == Outcome.DECLINED }
        /** Do-nothing cases the command model answered itself (asked or declined) instead of passing them on. */
        val negativesHeldBack = "${negatives.count { it.heldBack }}/${negatives.size}"
    }

    fun summary(report: EvalReport, label: String): String = buildString {
        val m = Metrics(report)
        appendLine("$label: ${report.passed} of ${report.total} passed without a language model")
        appendLine("  handled without the language model: ${pct(m.coverage)} of in-domain cases; correct when handled: ${pct(m.handledAccuracy)}")
        appendLine("  wrong actions: in-domain ${m.wrongInDomain}, on negative and ambiguous cases ${m.wrongOnNegatives}; sent to the language model: ${pct(m.toModel)} of all cases")
        appendLine("  claimed by the command model: ${pct(m.claimed)} of all cases (asked back ${m.asked}, declined ${m.declined}); do-nothing cases answered without the language model: ${m.negativesHeldBack}")
        appendLine("  unneeded on in-domain cases: ${m.askedInDomain} questions, ${m.declinedInDomain} refusals (of ${report.outcomes.count { !it.case.expectNothing }})")
        appendLine("  by category: cases, passed, handled, wrong actions, asked, declined")
        for ((category, list) in report.outcomes.groupBy { it.case.category }.toSortedMap()) {
            val handled = list.filter { it.route == Route.FAST_PATH && !it.heldBack }
            appendLine(
                "    %-10s %4d %4d %4d %4d %4d %4d".format(
                    category, list.size, list.count { it.passed }, handled.size, list.count { it.wrongAction },
                    list.count { it.heldBack && it.outcome == Outcome.ASKED }, list.count { it.heldBack && it.outcome == Outcome.DECLINED },
                ),
            )
        }
    }

    /** What each case wanted (first acceptable call) against what was done, by tool and action. */
    fun confusion(report: EvalReport): String = buildString {
        val pairs = report.outcomes.map { o ->
            val want = when {
                o.case.expectRestored -> "undo"
                o.case.expectNothing -> "nothing"
                else -> o.case.acceptable.firstOrNull()?.firstOrNull()?.let(::label) ?: "nothing"
            }
            val got = when {
                o.route != Route.FAST_PATH -> "language model"
                o.calls.isEmpty() && o.outcome == Outcome.ASKED -> "asked"
                o.calls.isEmpty() && o.outcome == Outcome.DECLINED -> "declined"
                o.calls.isEmpty() -> "nothing"
                else -> label(o.calls.first())
            }
            want to got
        }
        appendLine("Confusion by intent (wanted: total, done right by the command model, sent to the language model, other actions):")
        for ((want, list) in pairs.groupBy { it.first }.toSortedMap()) {
            val toModel = list.count { it.second == "language model" }
            // For a case that must change nothing, declining, asking or handing it to the language model is right.
            val right = list.count { it.second == want || (want == "nothing" && it.second in setOf("language model", "asked", "declined")) }
            val wrong = list.filter { it.second != want && it.second != "language model" && !(want == "nothing" && it.second in setOf("asked", "declined")) }
                .groupingBy { it.second }.eachCount()
            appendLine("  %-28s %3d %3d %3d  %s".format(want, list.size, right, toModel, wrong.entries.joinToString { "${it.key} x${it.value}" }))
        }
    }

    /** A call reduced to its intent: tool plus the argument that says what it does. */
    fun label(call: ToolCall): String {
        val a = call.args
        val what = when (call.name) {
            "control_lights" -> when {
                a.str("action") != null -> a.str("action")
                a.int("brightness") != null -> "brightness"
                a.int("brightness_change") != null -> if (a.int("brightness_change")!! < 0) "dimmer" else "brighter"
                a.str("white") != null || a.int("kelvin") != null -> "white"
                a.str("color") != null -> "color"
                else -> "?"
            }
            "control_tv", "timer" -> a.str("action")
            "get_time" -> a.str("what") ?: "time"
            else -> null
        }
        return if (what == null) call.name else "${call.name}:$what"
    }

    private fun ratio(a: Int, b: Int) = if (b == 0) 0.0 else a.toDouble() / b
    private fun pct(x: Double) = "%.1f%%".format(x * 100)
}

/** A home described in JSON (core Device and HomeConfig fields), for evaluating on another home's names. */
object HomeFile {
    @Serializable
    private data class StateDto(
        val on: Boolean? = null, val level: Float? = null, val online: Boolean = true, val colorTempK: Int? = null,
        val rgb: Int? = null, val volume: Float? = null, val muted: Boolean? = null, val currentApp: String? = null,
    )

    @Serializable
    private data class DeviceDto(
        val id: String, val name: String, val kind: String, val capabilities: List<String> = emptyList(),
        val room: String? = null, val state: StateDto = StateDto(), val memberIds: List<String> = emptyList(),
    )

    @Serializable
    private data class HomeDto(val config: HomeConfig = HomeConfig(), val devices: List<DeviceDto>)

    private val json = Json { ignoreUnknownKeys = true }

    fun load(file: File): Pair<List<Device>, HomeConfig> {
        val dto = json.decodeFromString(HomeDto.serializer(), file.readText())
        val devices = dto.devices.map { d ->
            val s = d.state
            Device(
                d.id, d.name, DeviceKind.valueOf(d.kind), d.capabilities.map { Capability.valueOf(it) }.toSet(),
                DeviceState(s.online, s.on, s.level, s.colorTempK, s.rgb, s.currentApp, s.volume, s.muted),
                room = d.room, memberIds = d.memberIds,
            )
        }
        return devices to dto.config
    }
}
