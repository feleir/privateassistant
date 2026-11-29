package dev.privateassistant.app.voice

import android.speech.SpeechRecognizer
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.Hypothesis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One spoken request in the "what it heard" list. */
@Serializable
data class HeardEntry(
    /** When it was heard, epoch millis. */
    val at: Long,
    /** The recogniser's alternatives as handed to the assistant (wake phrase removed), best first; empty when nothing was recognised. */
    val heard: List<String>,
    /** The recogniser's score for each of [heard], where it gave one. */
    val confidences: List<Float?> = emptyList(),
    /** Which of [heard] was acted on; -1 when nothing was recognised. */
    val chosen: Int,
    /** Which recogniser answered, and why Android did not when it was tried and failed. */
    val engine: String,
    /** Said in a follow-up window, without the wake phrase. */
    val followUp: Boolean,
    /** What answered and what was done: never the answer itself. */
    val outcome: String,
)

/**
 * Settings → Voice → "Keep a list of what I heard (on this tablet only)" (docs/SPEECH.md, "What it heard"): the last [MAX]
 * spoken requests, for seeing how an accent is heard. Off by default ([enabled] reads the setting); switching it off
 * deletes the list.
 *
 * Privacy: the file is in Android's no-backup folder ([android.content.Context.getNoBackupFilesDir]), which no backup or
 * device transfer copies; nothing here writes to the log; a diagnostics report includes the list only when the person
 * sharing it presses "Share diagnostics with this list" on its page.
 */
/*
 * i18n 0.3: left literal. The engine and outcome words are written into the list when a request is heard and kept in
 * heard.json, so the list (and the diagnostics it is shared in) shows them as they were written; translating them means
 * keeping a code and wording it on the page.
 */
class HeardLog(val file: File, private val enabled: () -> Boolean, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(HeardEntry.serializer())

    private val _entries = MutableStateFlow(load())

    /** Newest first. */
    val entries: StateFlow<List<HeardEntry>> = _entries.asStateFlow()

    val now: Long get() = clock()

    /** Keeps [entry] when the list is switched on; the oldest beyond [MAX] is dropped. */
    @Synchronized
    fun add(entry: HeardEntry) {
        if (!enabled()) return
        val next = (listOf(entry) + _entries.value).take(MAX)
        _entries.value = next
        runCatching { DurableFiles.write(file, json.encodeToString(serializer, next).toByteArray(Charsets.UTF_8), keepBackup = false) }
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
        file.delete()
        DurableFiles.backupOf(file).delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }

    private fun load(): List<HeardEntry> =
        runCatching { if (file.isFile) json.decodeFromString(serializer, file.readText(Charsets.UTF_8)).take(MAX) else emptyList() }.getOrDefault(emptyList())

    companion object {
        const val MAX = 50

        /** One request's entry. [reply] is null when handling it failed; [endedQuietly] when a follow-up was not a request. */
        fun entry(
            at: Long, heard: List<Hypothesis>, chosen: Int, engine: SpeechEngine, androidError: Int?,
            followUp: Boolean, reply: AssistantReply?, endedQuietly: Boolean, model: String? = null,
        ) = HeardEntry(
            at = at,
            heard = heard.map { it.text },
            confidences = heard.map { it.confidence },
            chosen = chosen,
            engine = engineLabel(engine, androidError, model),
            followUp = followUp,
            outcome = outcome(reply, endedQuietly),
        )

        /** Nothing was recognised ("Didn't catch that"). */
        fun nothing(at: Long, engine: SpeechEngine, androidError: Int?, followUp: Boolean, model: String? = null) =
            HeardEntry(at, emptyList(), emptyList(), -1, engineLabel(engine, androidError, model), followUp, "nothing recognised")

        /** [model] names our offline recogniser when known ("Whisper base.en"); "Moonshine" otherwise, as before. */
        fun engineLabel(engine: SpeechEngine, androidError: Int?, model: String? = null): String = when (engine) {
            SpeechEngine.ANDROID -> "Android"
            SpeechEngine.MOONSHINE -> {
                val name = model ?: "Moonshine"
                if (androidError == null) name else "$name (Android: ${errorName(androidError)}, error $androidError)"
            }
        }

        private fun errorName(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH -> "no match"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no speech"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language pack unavailable"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language not supported"
            AndroidSpeech.ERROR_TIMED_OUT -> "no answer in time"
            else -> "failed"
        }

        fun outcome(reply: AssistantReply?, endedQuietly: Boolean): String {
            if (reply == null) return "failed"
            val tools = reply.actions.map { (call, _) -> call.name }
            val failed = reply.actions.count { (_, result) -> !result.ok }
            val did = when {
                reply.route == AssistantReply.Route.UNAVAILABLE -> "not understood (no language model)"
                else -> "${reply.source.label}, ${reply.outcome.name.lowercase()}, " +
                    (if (tools.isEmpty()) "no action" else tools.joinToString(",")) + (if (failed > 0) " ($failed failed)" else "")
            }
            return if (endedQuietly) "$did; not a request, conversation ended" else did
        }

        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        /** The entry as one line, for the Settings page and a diagnostics report that includes the list. */
        fun line(e: HeardEntry, zone: ZoneId = ZoneId.systemDefault()): String {
            fun said(i: Int) = "“${e.heard[i]}”" + (e.confidences.getOrNull(i)?.let { " %.2f".format(java.util.Locale.ROOT, it) } ?: "")
            val parts = ArrayList<String>()
            parts += TIME.format(Instant.ofEpochMilli(e.at).atZone(zone))
            if (e.followUp) parts += "follow-up"
            parts += e.engine
            if (e.chosen in e.heard.indices) {
                parts += "acted on ${said(e.chosen)}" + if (e.heard.size > 1) " (${e.chosen + 1} of ${e.heard.size})" else ""
                val others = e.heard.indices.filter { it != e.chosen }
                if (others.isNotEmpty()) parts += "also heard: " + others.joinToString(", ") { said(it) }
            }
            parts += e.outcome
            return parts.joinToString(" · ")
        }
    }
}
