package dev.privateassistant.app

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.privateassistant.androidtv.AndroidTvRemote
import dev.privateassistant.androidtv.ConnectionState
import dev.privateassistant.androidtv.KeyCode
import dev.privateassistant.androidtv.proto.ProtoReader
import dev.privateassistant.androidtv.proto.RemoteMessage
import dev.privateassistant.app.drivers.TvController
import dev.privateassistant.core.Command
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Search probe for the household's Android TV box (docs/TV.md, "Search probe"), run by hand while someone watches the
 * TV. It uses the app's own paired remote session ([TvController]: the certificate and address the app already has;
 * it never pairs) and only the Android TV Remote protocol v2: keys, text input (`remote_ime_batch_edit`) and app-link
 * launches. Nothing on the box's developer side (no adb to the box). It never sends POWER or a volume key, and ends on
 * HOME.
 *
 * Every message the box sends is logged with its time ([AndroidTvRemote.inboundListener], debug only), pings counted
 * rather than printed, and every message sent is logged too. Each step prints `STEP n: <what to look at on the TV>`,
 * captures for `capture` ms, then waits `pause` ms. The lines are logged under the tag `TvProbe`, printed as
 * instrumentation status (`am instrument -w` shows them as they come), and written to `files/probe/tv-search.txt`.
 *
 * Arguments (`-e name value`): `pause` (default 6000) ms between steps, `capture` (default 6000) ms to listen after
 * each key, `poll` (default 12000) ms to wait for the box to report the app in front after a launch.
 */
@RunWith(AndroidJUnit4::class)
class TvSearchProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val graph: AppGraph get() = (context.applicationContext as App).graph
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val pauseMs = args.getString("pause")?.toLongOrNull() ?: 6_000
    private val captureMs = args.getString("capture")?.toLongOrNull() ?: 6_000
    private val pollMs = args.getString("poll")?.toLongOrNull() ?: 12_000
    /**
     * `-e script "KEY,wait:1500,text:probe,link:https://…,app:Netflix,long:SEARCH"`: run only these steps, in order,
     * logging what the box sends after each (KEY is a [KeyCode] name). Without it the full probe runs.
     */
    private val script = args.getString("script")

    private val t0 = SystemClock.elapsedRealtime()
    private val lines = ArrayList<String>()
    private val received = CopyOnWriteArrayList<Inbound>()
    private val results = ArrayList<StepResult>()
    private lateinit var remote: AndroidTvRemote

    @Volatile private var currentStep = "0"
    @Volatile private var pings = 0
    @Volatile private var lastAppReport: Inbound? = null

    /** A message from the box: [app] is the package it named, if any (only `remote_ime_key_inject` carries one). */
    private class Inbound(val at: Long, val step: String, val type: String, val app: String?, val summary: String)

    private class StepResult(val id: String, val what: String, val received: String, val app: String?, val fields: Long)

    private fun now() = SystemClock.elapsedRealtime() - t0

    private fun report(line: String): Unit = synchronized(lines) {
        val stamped = "[%7.1fs] %s".format(now() / 1000.0, line)
        Log.i(TAG, stamped)
        lines += stamped
        runCatching {
            instrumentation.sendStatus(0, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, stamped + "\n")
                putString("probe", stamped)
            })
        }
        Unit
    }

    @Test
    fun probe(): Unit = runBlocking {
        report("TvSearchProbe: pause=$pauseMs ms, capture=$captureMs ms, poll=$pollMs ms")
        val s = graph.settings.value
        val r = graph.tv.remoteForProbe
        if (!s.tvPaired || s.tvHost == null || r == null) {
            report("FAIL: the app has no paired TV (paired=${s.tvPaired}, address set=${s.tvHost != null}). Pair it in the app first (Settings → TV); this probe never pairs.")
            fail("No paired TV in the app")
        }
        remote = r!!
        val state = withTimeoutOrNull(20_000) {
            remote.connectionState.first { it == ConnectionState.CONNECTED || it == ConnectionState.PAIRING_REQUIRED }
        }
        when (state) {
            ConnectionState.CONNECTED -> Unit
            ConnectionState.PAIRING_REQUIRED -> {
                report("FAIL: the TV no longer accepts this tablet's certificate. Pair again in the app (Settings → TV).")
                fail("Pairing required")
            }
            else -> {
                report("FAIL: the app's TV connection is ${remote.connectionState.value} after 20 s. Is the box on and on the network?")
                fail("TV not connected")
            }
        }
        val oldLogger = remote.logger
        remote.inboundListener = ::onInbound
        remote.logger = { line -> if (!line.startsWith("Received: ")) report("  lib: ${compact(line)}") }
        try {
            if (script != null) runScript(script) else runSteps()
        } finally {
            currentStep = "end"
            runCatching { remote.sendKey(KeyCode.HOME) }
            delay(1_000)
            remote.inboundListener = null
            remote.logger = oldLogger
            report("Probe ended (HOME pressed). Pings from the box: $pings.")
            save()
        }
    }

    private suspend fun runSteps() {
        step("0", "connect, handshake", "Nothing to look at yet: the app's connection to the box is opened again so its handshake can be logged.") {
            report("  before: on=${remote.isOn.value} currentApp=${remote.currentApp.value} volume=${remote.volumeInfo.value} device=${remote.deviceInfo.value} textFieldsFocused=${remote.textFieldsFocused.value}")
            // The handshake (remote_configure, remote_set_active, remote_start, the first IME and volume reports) came
            // before this probe was listening: reconnect, as the app does whenever the connection drops.
            remote.connect()
            delay(1_000)
            withTimeoutOrNull(15_000) { remote.connectionState.first { it == ConnectionState.CONNECTED } }
            delay(3_000)
            val configure = received.lastOrNull { it.type == "remote_configure" }
            val active = received.lastOrNull { it.type == "remote_set_active" }
            report("  handshake: TV remote_configure ${configure?.summary ?: "NOT RECEIVED"}")
            report("  handshake: TV remote_set_active ${active?.summary ?: "NOT RECEIVED"}")
            report("  the client asks for ${features(OUR_FEATURES)} and sends back (ours AND the TV's code1); see the lib: Sending remoteConfigure line above")
            report("  IME advertised by the TV: ${configure?.let { tvCode1 and IME != 0 } ?: "unknown"}")
            report("  after: on=${remote.isOn.value} currentApp=${remote.currentApp.value} (from ${lastAppReport?.type ?: "no report yet"}) volume=${remote.volumeInfo.value} device=${remote.deviceInfo.value}")
            if (remote.isOn.value == false) report("  WARNING: the box reports standby. Turn the TV on; the rest is meaningless while it is off.")
            press(KeyCode.HOME)
            capture(2_000, "HOME, so the probe starts from the home screen")
        }
        step("1", "capture on", "From now on every message from the box is printed as '<- type …' (pings only counted).") {}

        step("2", "SEARCH (home)", "Pressing SEARCH from the home screen. Look: a text box with an on-screen keyboard? A voice / Assistant / Gemini panel (listening animation, mic)? Nothing?") {
            press(KeyCode.SEARCH)
            capture(captureMs, "what SEARCH brings back (remote_ime_show_request / remote_ime_key_inject = text field; remote_voice_begin = voice panel asking for the remote's mic)")
        }
        step("3a", "sendText", "Typing 'probe' without waiting for a field. Look: does 'probe' appear in a box?") {
            report("  -> sendText(\"probe\") (remote_ime_batch_edit with the last counters the box reported)")
            remote.sendText("probe")
            capture(captureMs, "answers to the text")
        }
        step("3b", "ENTER", "Pressing ENTER. Look: does a search run?") {
            press(KeyCode.ENTER)
            capture(captureMs, "after ENTER")
        }
        step("3c", "DPAD_CENTER", "Pressing DPAD_CENTER (OK). Look: what gets selected?") {
            press(KeyCode.DPAD_CENTER)
            capture(captureMs, "after DPAD_CENTER")
        }
        step("4", "BACK BACK HOME", "BACK twice, then HOME. Look: back on the home screen?") {
            press(KeyCode.BACK); delay(1_000)
            press(KeyCode.BACK); delay(1_000)
            press(KeyCode.HOME)
            capture(captureMs, "after returning")
        }
        for ((id, key, look) in listOf(
            Triple("5a", null, "Long press of SEARCH (held 1 s). Look: what opens?"),
            Triple("5b", KeyCode.ASSIST, "KEYCODE_ASSIST (219). Look: what opens?"),
            Triple("5c", KeyCode.VOICE_ASSIST, "KEYCODE_VOICE_ASSIST (231). Look: what opens?"),
        )) {
            step(id, key?.name ?: "long SEARCH", look) {
                if (key == null) {
                    report("  -> long press SEARCH (START_LONG, 1 s, END_LONG)")
                    remote.longPress(KeyCode.SEARCH, 1_000)
                } else {
                    press(key)
                }
                capture(captureMs, "after ${key?.name ?: "long SEARCH"}")
                press(KeyCode.BACK); delay(1_000)
                press(KeyCode.HOME); delay(1_000)
            }
        }

        launchStep("6a", "YouTube results link", "Look: does YouTube open on results for 'probe'?",
            link = "https://www.youtube.com/results?search_query=probe")
        launchStep("6b", "Netflix search link", "Look: does Netflix open on a search for 'probe'?",
            link = "https://www.netflix.com/search?q=probe")
        launchStep("6c", "Netflix title link", "Look: does Netflix open a title page (80057281)?",
            link = "https://www.netflix.com/title/80057281")
        launchStep("6d", "open Netflix (app's way)", "The app's own 'open Netflix': https://www.netflix.com/title, then market://launch after 5 s if the box has not reported Netflix in front. Look: does Netflix open, and when?",
            viaApp = NETFLIX)
        launchStep("6e", "Netflix market link", "market://launch?id=$NETFLIX. Look: does Netflix open?",
            link = "market://launch?id=$NETFLIX")
        launchStep("6f", "open YouTube (app's way)", "The app's own 'open YouTube': https://www.youtube.com, then market://launch after 5 s. Look: does YouTube open, and when?",
            viaApp = YOUTUBE)
        launchStep("6g", "YouTube market link", "market://launch?id=$YOUTUBE. Look: does YouTube open?",
            link = "market://launch?id=$YOUTUBE")

        launchStep("7", "open YouTube for 7a-c", "Opening YouTube (the app's way) for the next steps; stays open.",
            viaApp = YOUTUBE, home = false)
        step("7a", "SEARCH in YouTube", "SEARCH with YouTube in front. Look: YouTube's own search box with its keyboard, the box's search, or a voice panel?") {
            press(KeyCode.SEARCH)
            capture(captureMs, "what SEARCH brings back inside YouTube")
        }
        step("7b", "sendText in YouTube", "Typing 'probe'. Look: does it land in YouTube's search box?") {
            report("  -> sendText(\"probe\")")
            remote.sendText("probe")
            capture(captureMs, "answers to the text")
        }
        step("7c", "ENTER in YouTube", "ENTER. Look: does YouTube search for 'probe'?") {
            press(KeyCode.ENTER)
            capture(captureMs, "after ENTER")
            press(KeyCode.BACK); delay(1_000)
            press(KeyCode.BACK); delay(1_000)
            press(KeyCode.HOME)
            delay(1_000)
        }

        currentStep = "8"
        report("STEP 8: summary (also in files/probe/tv-search.txt)")
        report("| step | what | received from the box | current app at the end | text fields reported |")
        for (r in results) report("| ${r.id} | ${r.what} | ${r.received} | ${r.app ?: "-"} | +${r.fields} |")
        val appReports = received.filter { it.app != null }
        report("current-app reports: ${appReports.size}, all from remote_ime_key_inject (the only message that names the app); per step: " +
            appReports.groupBy { it.step }.entries.joinToString("; ") { (k, v) -> "$k: " + v.joinToString(",") { it.app ?: "" } })
        report("message types over the whole probe: " + received.groupingBy { it.type }.eachCount().entries.joinToString(", ") { "${it.key}×${it.value}" } + ", pings×$pings")
    }

    /** One step: [look] says what to watch on the TV; [block] sends and captures; then a pause. */
    /** The `-e script` steps; `;` separates them too, since `,` may appear in a link. */
    private suspend fun runScript(script: String) {
        val tokens = script.split(";").flatMap { if (it.contains("://")) listOf(it) else it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
        report("SCRIPT: ${tokens.size} steps; start app=${remote.currentApp.value}")
        tokens.forEachIndexed { i, t ->
            currentStep = "s${i + 1}"
            val from = received.size
            val fieldsBefore = remote.textFieldsFocused.value
            when {
                t.startsWith("wait:") -> { report("  [${currentStep}] wait ${t.removePrefix("wait:")} ms"); delay(t.removePrefix("wait:").toLong()) }
                t.startsWith("text:") -> { report("  [${currentStep}] sendText(\"${t.removePrefix("text:")}\")"); remote.sendText(t.removePrefix("text:")); delay(1_500) }
                t.startsWith("link:") -> { report("  [${currentStep}] app link ${t.removePrefix("link:")}"); remote.launchApp(t.removePrefix("link:")); delay(1_500) }
                t.startsWith("app:") -> { report("  [${currentStep}] the app's open-app path for ${t.removePrefix("app:")}"); graph.tv.execute(TvController.DEVICE_ID, Command.LaunchApp(t.removePrefix("app:"))); delay(1_500) }
                t.startsWith("long:") -> { val k = KeyCode.valueOf(t.removePrefix("long:")); report("  [${currentStep}] long press ${k.name}"); remote.longPress(k, 1_000); delay(1_500) }
                else -> { val k = KeyCode.valueOf(t); press(k); delay(1_200) }
            }
            val got = received.drop(from).joinToString(", ") { it.type + (it.app?.let { a -> "($a)" } ?: "") }.ifEmpty { "nothing" }
            report("  [${currentStep}] -> received: $got; app=${remote.currentApp.value}; fields +${remote.textFieldsFocused.value - fieldsBefore}")
        }
        report("SCRIPT done; leaving the TV as it is for 8 s before HOME")
        delay(8_000)
    }

    private suspend fun step(id: String, what: String, look: String, block: suspend () -> Unit) {
        currentStep = id
        val fieldsBefore = remote.textFieldsFocused.value
        report("STEP $id: $look")
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("  step $id failed: $e")
        }
        val mine = received.filter { it.step == id }
        val types = mine.groupingBy { it.type }.eachCount().entries.joinToString(", ") { "${it.key}×${it.value}" }.ifEmpty { "nothing" }
        val fields = remote.textFieldsFocused.value - fieldsBefore
        results += StepResult(id, what, types, remote.currentApp.value, fields)
        report("  step $id done: received $types; currentApp=${remote.currentApp.value}; text fields reported +$fields; connection ${remote.connectionState.value}")
        if (id != "1") {
            report("  (pause ${pauseMs} ms: note what the TV shows)")
            delay(pauseMs)
        }
    }

    /**
     * An app launch by [link] or by the app's own open-app path ([viaApp], `TvController.execute(LaunchApp)`), then up to
     * [pollMs] for the box to report an app in front, then HOME unless [home] is false.
     */
    private suspend fun launchStep(id: String, what: String, look: String, link: String? = null, viaApp: String? = null, home: Boolean = true) =
        step(id, what, look) {
            val before = remote.currentApp.value
            val from = received.size
            val sentAt = now()
            if (viaApp != null) {
                report("  -> the app's open-app path: TvController.execute(LaunchApp(\"$viaApp\")) (catalog link first, market://launch after 5 s)")
                graph.tv.execute(TvController.DEVICE_ID, Command.LaunchApp(viaApp))
            } else {
                report("  -> app link launch \"$link\"")
                remote.launchApp(link!!)
            }
            var first: Inbound? = null
            while (now() - sentAt < pollMs) {
                first = received.drop(from).firstOrNull { it.app != null }
                if (first != null) break
                delay(100)
            }
            if (first != null) {
                report("  CURRENT APP reported ${first.at - sentAt} ms after the launch: '${first.app}' by ${first.type} (before: $before)")
            } else {
                val other = received.drop(from).joinToString(", ") { it.type }.ifEmpty { "nothing" }
                report("  NO current-app report within $pollMs ms (before: $before; received meanwhile: $other)")
            }
            capture(minOf(captureMs, 3_000), "after the launch")
            if (home) {
                press(KeyCode.HOME)
                delay(2_000)
            }
        }

    private suspend fun press(key: KeyCode) {
        report("  -> key ${key.name} (${key.code})")
        remote.sendKey(key)
    }

    private suspend fun capture(ms: Long, what: String) {
        report("  capturing $ms ms: $what")
        delay(ms)
    }

    // ------------------------------------------------------------ inbound messages

    @Volatile private var tvCode1 = 0

    private fun onInbound(msg: RemoteMessage?, raw: ByteArray) {
        if (msg?.remotePingRequest != null) {
            pings++
            return
        }
        val (type, app, summary) = describe(msg)
        val inbound = Inbound(now(), currentStep, type, app, summary)
        received += inbound
        if (app != null) lastAppReport = inbound
        report("  <- $type $summary | top-level fields [${topFields(raw)}] ${raw.size} B ${hex(raw)}")
    }

    private fun describe(msg: RemoteMessage?): Triple<String, String?, String> {
        if (msg == null) return Triple("undecodable", null, "")
        msg.remoteConfigure?.let { c ->
            tvCode1 = c.code1
            val d = c.deviceInfo
            return Triple("remote_configure", null,
                "code1=${c.code1} ${features(c.code1)} device: vendor='${d?.vendor}' model='${d?.model}' package='${d?.packageName}' appVersion='${d?.appVersion}' unknown1=${d?.unknown1} unknown2='${d?.unknown2}'")
        }
        msg.remoteSetActive?.let { return Triple("remote_set_active", null, "active=${it.active} ${features(it.active)}") }
        msg.remoteImeKeyInject?.let { k ->
            val a = k.appInfo
            val f = k.textFieldStatus
            return Triple("remote_ime_key_inject", a?.appPackage ?: "",
                "app='${a?.appPackage}' label='${a?.label}' imeCounter=${a?.counter} (int2=${a?.int2} int3=${a?.int3} int4='${a?.int4}' int7=${a?.int7} int8=${a?.int8} int13=${a?.int13})" +
                    " field: counter=${f?.counterField} value='${f?.value}' start=${f?.start} end=${f?.end} int5=${f?.int5} label='${f?.label}'")
        }
        msg.remoteImeShowRequest?.let { sr ->
            val f = sr.remoteTextFieldStatus
            return Triple("remote_ime_show_request", null,
                "field: counter=${f?.counterField} value='${f?.value}' start=${f?.start} end=${f?.end} int5=${f?.int5} label='${f?.label}'")
        }
        msg.remoteImeBatchEdit?.let { b ->
            return Triple("remote_ime_batch_edit", null,
                "imeCounter=${b.imeCounter} fieldCounter=${b.fieldCounter} edits=" +
                    b.editInfo.joinToString(";") { "insert=${it.insert} '${it.textFieldStatus?.value}' ${it.textFieldStatus?.start}-${it.textFieldStatus?.end}" })
        }
        msg.remoteSetVolumeLevel?.let { v ->
            return Triple("remote_set_volume_level", null,
                "level=${v.volumeLevel}/${v.volumeMax} muted=${v.volumeMuted} player='${v.playerModel}' (${v.unknown1},${v.unknown2},${v.unknown4},${v.unknown5})")
        }
        msg.remoteStart?.let { return Triple("remote_start", null, "started=${it.started}") }
        msg.remoteError?.let { return Triple("remote_error", null, "value=${it.value} message=${it.message?.let { m -> compact(m.toString()) }}") }
        msg.remoteKeyInject?.let { return Triple("remote_key_inject", null, "keyCode=${it.keyCode} direction=${it.direction}") }
        msg.remoteVoiceBegin?.let { return Triple("remote_voice_begin", null, "VOICE: the box asks for the remote's microphone: session=${it.sessionId} package='${it.packageName}'") }
        msg.remoteVoicePayload?.let { return Triple("remote_voice_payload", null, it.toString()) }
        msg.remoteVoiceEnd?.let { return Triple("remote_voice_end", null, "session=${it.sessionId}") }
        msg.remotePingResponse?.let { return Triple("remote_ping_response", null, "val1=${it.val1}") }
        msg.remoteAppLinkLaunchRequest?.let { return Triple("remote_app_link_launch_request", null, "link='${it.appLink}'") }
        if (msg.remoteAdjustVolumeLevel) return Triple("remote_adjust_volume_level", null, "")
        if (msg.remoteSetPreferredAudioDevice) return Triple("remote_set_preferred_audio_device", null, "")
        if (msg.remoteResetPreferredAudioDevice) return Triple("remote_reset_preferred_audio_device", null, "")
        return Triple("unknown", null, "(no field this client decodes; see the top-level field numbers)")
    }

    private fun features(bits: Int): String {
        val known = FEATURES.filter { bits and (1 shl it.first) != 0 }.map { it.second }
        val other = (0..30).filter { b -> bits and (1 shl b) != 0 && FEATURES.none { it.first == b } }.map { "bit$it" }
        return "[" + (known + other).joinToString(" ") + "]"
    }

    private fun topFields(raw: ByteArray): String = try {
        val r = ProtoReader(raw)
        val out = ArrayList<Int>()
        while (true) {
            val f = r.nextField()
            if (f == 0) break
            out += f
            r.skip()
        }
        out.joinToString(",")
    } catch (e: Exception) {
        "?"
    }

    private fun hex(raw: ByteArray): String =
        raw.take(HEX_BYTES).joinToString("") { "%02x".format(it) } + if (raw.size > HEX_BYTES) "…" else ""

    /** A data class's toString without its null and false fields: RemoteMessage prints every one of them. */
    private fun compact(line: String): String =
        line.replace(Regex("""\w+=(?:null|false)(?:, )?"""), "").replace(", )", ")")

    private fun save() {
        runCatching {
            val text = synchronized(lines) { lines.joinToString("\n") + "\n" }
            File(context.filesDir, "probe").apply { mkdirs() }.resolve("tv-search.txt").writeText(text)
        }
    }

    private companion object {
        const val TAG = "TvProbe"
        const val NETFLIX = "com.netflix.ninja"
        const val YOUTUBE = "com.google.android.youtube.tv"
        const val HEX_BYTES = 160
        const val IME = 1 shl 2

        /** The feature bits of `remote_configure.code1` / `remote_set_active.active` (AndroidTvRemote.Feature). */
        val FEATURES = listOf(0 to "PING", 1 to "KEY", 2 to "IME", 3 to "VOICE", 4 to "UNKNOWN_1", 5 to "POWER", 6 to "VOLUME", 9 to "APP_LINK")

        /** What AndroidTvRemote offers with the default config: PING KEY IME POWER VOLUME APP_LINK. */
        const val OUR_FEATURES = (1 shl 0) or (1 shl 1) or (1 shl 2) or (1 shl 5) or (1 shl 6) or (1 shl 9)
    }
}
