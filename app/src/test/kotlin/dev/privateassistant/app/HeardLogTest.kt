package dev.privateassistant.app

import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.diag.DiagnosticsInput
import dev.privateassistant.app.diag.DiagnosticsReport
import dev.privateassistant.app.voice.HeardEntry
import dev.privateassistant.app.voice.HeardLog
import dev.privateassistant.app.voice.SpeechEngine
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.Hypothesis
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * Settings → Voice → "Keep a list of what I heard (on this tablet only)": off by default; the last 50 requests with
 * their alternatives and outcome, kept in the no-backup folder, never in the log, and in a diagnostics report only
 * when the person sharing it adds the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeardLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private var on = true
    private fun log(file: File = File(tmp.root, "heard/heard.json")) = HeardLog(file, enabled = { on }, clock = { 1_764_259_200_000L })

    private fun entry(text: String, n: Int = 0) = HeardEntry(
        at = 1_764_259_200_000L + n, heard = listOf(text, "alt $n"), confidences = listOf(0.5f, null), chosen = 0,
        engine = "Android", followUp = false, outcome = "command model, done, control_tv",
    )

    @Test
    fun offByDefault() {
        assertFalse(AppSettings().keepHeardLog)
    }

    @Test
    fun nothingIsKeptWhileItIsOff() {
        on = false
        val heard = log()
        heard.add(entry("play"))
        assertTrue(heard.entries.value.isEmpty())
        assertFalse(File(tmp.root, "heard/heard.json").exists())
    }

    @Test
    fun theLast50AreKeptNewestFirstAndSurviveARestart() {
        val file = File(tmp.root, "heard/heard.json")
        val heard = log(file)
        repeat(60) { heard.add(entry("request $it", it)) }
        assertEquals(HeardLog.MAX, heard.entries.value.size)
        assertEquals("request 59", heard.entries.value.first().heard.first())
        assertEquals("request 10", heard.entries.value.last().heard.first())
        assertEquals(heard.entries.value, log(file).entries.value)
    }

    @Test
    fun clearingDeletesTheFile() {
        val file = File(tmp.root, "heard/heard.json")
        val heard = log(file)
        heard.add(entry("play"))
        assertTrue(file.exists())
        heard.clear()
        assertTrue(heard.entries.value.isEmpty())
        assertFalse(file.exists())
        assertFalse(File(file.parentFile, file.name + ".bak").exists())
    }

    @Test
    fun anEntrySaysWhatWasChosenAndWhatHappened() {
        val reply = AssistantReply(
            "Playing.", AssistantReply.Route.FAST_PATH,
            actions = listOf(ToolCall("control_tv") to ToolResult(true, "Playing.")),
        )
        val e = HeardLog.entry(
            at = 5L, heard = listOf(Hypothesis("Blake", 0.5f), Hypothesis("play", 0.45f)), chosen = 1,
            engine = SpeechEngine.ANDROID, androidError = null, followUp = true, reply = reply, endedQuietly = false,
        )
        assertEquals(listOf("Blake", "play"), e.heard)
        assertEquals(listOf(0.5f, 0.45f), e.confidences)
        assertEquals(1, e.chosen)
        assertEquals("Android", e.engine)
        assertTrue(e.followUp)
        assertEquals("command model, done, control_tv", e.outcome)
        val moonshine = HeardLog.entry(5L, listOf(Hypothesis("play")), 0, SpeechEngine.MOONSHINE, androidError = 7, followUp = false, reply = null, endedQuietly = false)
        assertEquals("Moonshine (Android: no match, error 7)", moonshine.engine)
        assertEquals("failed", moonshine.outcome)
        val quiet = HeardLog.entry(5L, listOf(Hypothesis("thanks")), 0, SpeechEngine.ANDROID, null, true, AssistantReply("", AssistantReply.Route.FAST_PATH, outcome = AssistantReply.Outcome.DECLINED), endedQuietly = true)
        assertEquals("command model, declined, no action; not a request, conversation ended", quiet.outcome)
    }

    @Test
    fun theLinesNameTheChoiceAndTheOthers() {
        val e = HeardEntry(at = 0L, heard = listOf("Blake", "play", "plate"), confidences = listOf(0.5f, 0.45f, null), chosen = 1, engine = "Android", followUp = true, outcome = "command model, done, control_tv")
        val line = HeardLog.line(e, java.time.ZoneOffset.UTC)
        assertEquals("1970-01-01 00:00:00 · follow-up · Android · acted on “play” 0.45 (2 of 3) · also heard: “Blake” 0.50, “plate” · command model, done, control_tv", line)
        val single = HeardEntry(at = 0L, heard = listOf("play"), chosen = 0, engine = "Android", followUp = false, outcome = "command model, done, control_tv")
        assertEquals("1970-01-01 00:00:00 · Android · acted on “play” · command model, done, control_tv", HeardLog.line(single, java.time.ZoneOffset.UTC))
        val nothing = HeardEntry(at = 0L, heard = emptyList(), chosen = -1, engine = "Moonshine", followUp = false, outcome = "nothing recognised")
        assertEquals("1970-01-01 00:00:00 · Moonshine · nothing recognised", HeardLog.line(nothing, java.time.ZoneOffset.UTC))
    }

    @Test
    fun neverWrittenToTheLog() {
        ShadowLog.clear()
        val heard = log()
        heard.add(entry("unlock the secret drawer"))
        heard.clear()
        assertFalse(ShadowLog.getLogs().any { "secret drawer" in it.msg })
    }

    @Test
    fun itLivesInTheNoBackupFolder() {
        val app = ApplicationProvider.getApplicationContext<App>()
        assertTrue(app.graph.heardLog.file.canonicalPath.startsWith(app.noBackupFilesDir.canonicalPath))
    }

    @Test
    fun aDiagnosticsReportLeavesItOutUnlessAdded() {
        fun input(heard: List<String>) = DiagnosticsInput(
            appVersion = "1", versionCode = 1, android = "16", device = "Tablet", theme = "auto", health = emptyList(),
            drivers = emptyMap(), models = emptyMap(), voice = "", log = emptyList(), heard = heard,
        )
        val without = DiagnosticsReport.build(input(emptyList()))
        assertFalse("What it heard" in without)
        val line = HeardLog.line(entry("turn on the kitchen"), java.time.ZoneOffset.UTC)
        val with = DiagnosticsReport.build(input(listOf(line)))
        assertTrue("== What it heard" in with)
        // Added on purpose by the person sharing it, so it is not masked like the log.
        assertTrue("turn on the kitchen" in with)
    }
}
