package dev.privateassistant.app.diag

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.app.voice.HeardLog
import dev.privateassistant.app.voice.shortLabel
import dev.privateassistant.app.voice.speechRoute
import dev.privateassistant.app.voice.voiceChoice
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Everything a diagnostics report says, gathered first so the text itself can be built and tested off-device. */
data class DiagnosticsInput(
    val appVersion: String,
    val versionCode: Long,
    val android: String,
    val device: String,
    val theme: String,
    /** Status page rows: name, state, detail. */
    val health: List<Triple<String, String, String>>,
    /** Driver id → state, e.g. "casambi" → "CONNECTED, 12 lights, 1 silent". */
    val drivers: Map<String, String>,
    /** Model title → state. */
    val models: Map<String, String>,
    val voice: String,
    val log: List<String>,
    /** Quoted text equal to one of these is kept (the wake phrase). */
    val keepPhrases: List<String> = emptyList(),
    /** Literal strings that must never appear: network and TV names, the TV address, the town. */
    val secrets: List<String> = emptyList(),
    val createdAt: String = "",
    /**
     * The "what it heard" list ([dev.privateassistant.app.voice.HeardLog.line]), only when the person sharing the report
     * chose to add it ("Share diagnostics with this list"); empty otherwise. Not redacted: it is there on purpose.
     */
    val heard: List<String> = emptyList(),
)

object DiagnosticsReport {
    /**
     * Builds the plain-text report. Everything except the version header passes through [Redaction]; the "what it
     * heard" list, when the person sharing added it, comes last as it is.
     */
    fun build(input: DiagnosticsInput): String {
        val header = buildString {
            appendLine("Private Assistant diagnostics")
            if (input.createdAt.isNotEmpty()) appendLine("Created: ${input.createdAt}")
            appendLine("App: ${input.appVersion} (versionCode ${input.versionCode})")
            appendLine("Android: ${input.android}")
            appendLine("Device: ${input.device}")
        }
        val body = buildString {
            appendLine("Theme: ${input.theme}")
            appendLine()
            appendLine("== Status ==")
            for ((name, state, detail) in input.health) appendLine("$name: $state. $detail")
            appendLine()
            appendLine("== Devices ==")
            for ((id, state) in input.drivers) appendLine("$id: $state")
            appendLine()
            appendLine("== Models ==")
            for ((id, state) in input.models) appendLine("$id: $state")
            appendLine()
            appendLine("== Voice ==")
            appendLine(input.voice)
            appendLine()
            appendLine("== Log (last ${input.log.size} lines of this app only; quoted text, addresses and keys removed) ==")
            for (line in input.log) appendLine(line)
        }
        val heard = if (input.heard.isEmpty()) "" else buildString {
            appendLine()
            appendLine("== What it heard (added by the person sharing this report; last ${input.heard.size} requests, newest first) ==")
            for (line in input.heard) appendLine(line)
        }
        return header + Redaction.redact(body, input.keepPhrases, input.secrets) + heard
    }

    /** Reads this app's own recent log. Android lets an app read its own process's log without any permission. */
    fun readOwnLog(lines: Int = 300): List<String> = runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", lines.toString(), "--pid", Process.myPid().toString()))
        val out = process.inputStream.bufferedReader().use { it.readLines() }
        process.waitFor(5, TimeUnit.SECONDS)
        process.destroy()
        out.takeLast(lines)
    }.getOrElse { listOf("(log unavailable: ${it.javaClass.simpleName})") }

    /**
     * Collects the current state of the app. Call off the main thread: it reads the log. [includeHeard] adds the "what it
     * heard" list, only ever from that list's own page, where the person sharing chose it.
     */
    fun collect(context: Context, graph: AppGraph, health: List<Triple<String, String, String>>, includeHeard: Boolean = false): DiagnosticsInput {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val settings = graph.settings.value
        val devices = graph.home.devices.value
        val drivers = buildMap {
            val lights = devices.filter { it.kind == DeviceKind.LIGHT }
            put("lights (casambi)", "${graph.casambi.status.value}, ${lights.size} lights, ${lights.count { !it.state.online }} without signal" + (graph.casambi.error.value?.let { ", error: $it" } ?: ""))
            // Finding the box (docs/TV.md): whether its service name is kept, and how the last look while away ended.
            put("tv (androidtv)", "${graph.tv.status.value}, paired=${settings.tvPaired}, service name kept=${settings.tvServiceName != null}, last look=${graph.tv.lastLook.value?.let { it::class.simpleName } ?: "none"}")
            put("tv playback link", "${graph.tv.linkStatus.value}, on=${settings.tvPlaybackLink}, allowed=${settings.tvPlaybackLinkApproved}")
            put("tv sound (samsung)", "${graph.tv.sound.status.value}, paired=${settings.samsungPaired}, upnp follows keys: volume=${settings.samsungVolumeFollowsKeys}, mute=${settings.samsungMuteFollowsKeys}, id kept=${settings.samsungId != null}, ducked=${graph.tv.ducked}")
        }
        val states = graph.models.states.value
        val models = graph.packModels.all.associate { spec ->
            context.getString(spec.titleRes) to when (val s = states[spec.id] ?: ModelState.Missing) {
                ModelState.Ready -> "ready"
                ModelState.Missing -> "not installed"
                is ModelState.Downloading -> if (s.unpacking) "unpacking" else "downloading ${s.fraction?.let { "${(it * 100).toInt()}%" } ?: ""}".trim()
                is ModelState.Failed -> "failed: ${s.reason}"
            }
        }
        val v = graph.voice.state.value
        val voice = "phase=${v.phase}, enabled=${settings.voiceEnabled}, wake word=${if (settings.wakeWordEnabled) "\"${settings.wakePhrase}\"" else "off"}, " +
            "sensitivity=${settings.wakeSensitivity}, mic active=${v.micActive}, problem=${v.problem ?: "none"}, " +
            "speech recognition=${settings.speechEngine} (Android on-device ${graph.androidSpeech.language}: ${graph.androidSpeech.status.value}), " +
            "answering voice=${settings.voiceChoice.key} (speaks: ${speechRoute(settings.voiceChoice, graph.models::isReady, graph.models::path, graph.packModels).shortLabel(context)}, speed ${settings.speechRate}), " +
            "language model ${if (graph.llm.commandTierReady) "ready" else "not in use"}, " +
            "replies ${if (settings.replyWithSmallModel) "worded by the small model" else "from the tools"}, " +
            "general questions ${if (settings.lookUpOnline) "looked up on Wikipedia" else "declined (lookups off)"}, " +
            // Whether the list is kept and how long it is; what is in it only when added below.
            "what-it-heard list ${if (settings.keepHeardLog) "on (${graph.heardLog.entries.value.size} kept)" else "off"}"
        return DiagnosticsInput(
            appVersion = info?.versionName ?: "unknown",
            versionCode = info?.longVersionCode ?: 0,
            android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            theme = "${settings.theme} (night: ${settings.nightTheme})",
            health = health,
            drivers = drivers,
            models = models,
            voice = voice,
            log = readOwnLog(),
            keepPhrases = listOf(settings.wakePhrase),
            secrets = listOfNotNull(settings.casambiName, settings.casambiAddress, settings.tvName, settings.tvHost, settings.samsungName, settings.samsungHost, settings.samsungId, settings.home.locationName),
            createdAt = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            heard = if (includeHeard) graph.heardLog.entries.value.map { HeardLog.line(it) } else emptyList(),
        )
    }

    fun share(context: Context, report: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diag_share_subject))
            .putExtra(Intent.EXTRA_TEXT, report)
        runCatching { context.startActivity(Intent.createChooser(send, context.getString(R.string.diag_share_title)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
