package dev.privateassistant.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.privateassistant.app.R
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.app.models.PackModels
import dev.privateassistant.app.voice.pipeline.BargeInBar
import dev.privateassistant.app.voice.pipeline.BargeInKeywords
import dev.privateassistant.app.voice.pipeline.MicParts
import dev.privateassistant.app.voice.pipeline.MicParts.Part
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.app.voice.pipeline.SpeechSegmenterHook
import dev.privateassistant.app.voice.pipeline.WakeSpotterHook
import dev.privateassistant.app.voice.wake.WakeKeywords
import java.io.File

/**
 * What the voice loop's microphone thread opens: the wake phrase spotter and the voice detector (from the start), the
 * stricter spotter and the second voice detector for interrupting ([strictWake], [speechOver]: the first time each is
 * wanted, attached to [strictHook] and [speechHook]), the offline recogniser ([transcriber]), and the recorder with
 * Android's silencing callback. Made, used and closed by that thread alone; [close] lets go of everything that was
 * opened, in [MicParts]' order.
 */
internal class MicResources(
    private val context: Context,
    private val models: ModelManager,
    private val packModels: PackModels,
    private val strictHook: WakeSpotterHook,
    private val speechHook: SpeechSegmenterHook,
) : AutoCloseable {
    private val parts = MicParts()

    // For the stricter spotter: the wake keyword lines and their bar, from [openWake].
    private var keywordLines = ""
    private var threshold = 0f

    /** The offline recogniser while it is loaded. */
    var transcriber: Transcriber? = null
        private set

    /** The wake phrase spotter, from the keyword file [keywords] ([lines] in it) at [threshold]. */
    fun openWake(keywords: File, lines: String, threshold: Float): WakeDetector {
        keywordLines = lines
        this.threshold = threshold
        return parts.hold(Part.WAKE, WakeDetector(models.path(packModels.wake), keywords, threshold)) { it.release() }
    }

    /**
     * While the tablet talks: the same phrase and spellings at a stricter bar (BargeInBar), made the first time it is
     * needed (a second small spotter, about 10 MB) and fed only while the tablet talks.
     */
    fun strictWake() {
        if (parts.holds(Part.STRICT_WAKE)) return
        val bar = BargeInBar.DEFAULT
        val file = File(context.filesDir, "keywords-barge-in.txt")
        file.writeText(BargeInKeywords.stricter(keywordLines, bar))
        // At the beam its bar was measured at; the wider listening beam is for the wake phrase in a quiet room.
        val strict = WakeDetector(models.path(packModels.wake), file, bar.threshold(threshold), beam = WakeKeywords.BARGE_IN_BEAM)
            .also { strictHook.attach(it) }
        parts.hold(Part.STRICT_WAKE, strict) { mine ->
            strictHook.detach(mine)
            mine.release()
        }
    }

    /**
     * While the tablet talks, interrupting by speaking: a second Silero (about 2 MB) that needs a longer stretch of
     * speech before it counts (BargeInBar.speechMinSeconds), so a cough or a clatter does not; made when first needed.
     */
    fun speechOver() {
        if (parts.holds(Part.SPEECH_OVER)) return
        val overVad = SileroSegmenter(models.path(packModels.vad), minSpeechSeconds = BargeInBar.DEFAULT.speechMinSeconds)
            .also { speechHook.attach(it) }
        parts.hold(Part.SPEECH_OVER, overVad) { mine ->
            speechHook.detach(mine)
            mine.release()
        }
    }

    /** The voice detector for waiting for the wake phrase, listening and teaching. */
    fun openVad(): SileroSegmenter = parts.hold(Part.VAD, SileroSegmenter(models.path(packModels.vad))) { it.release() }

    /** The offline recogniser, made by [open] if it is not loaded. */
    fun transcriber(open: () -> Transcriber): Transcriber =
        transcriber ?: parts.hold(Part.RECOGNISER, open()) { it.release() }.also { transcriber = it }

    /** Frees the offline recogniser; [transcriber] loads it again. */
    fun releaseTranscriber() {
        parts.release(Part.RECOGNISER)
        transcriber = null
    }

    /**
     * The recorder, with Android's echo canceller and noise suppressor switched on where there are any. Throws, with
     * the words to show, when the microphone cannot be opened.
     */
    @SuppressLint("MissingPermission")
    fun openRecorder(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_COMMUNICATION enables the platform echo canceller, so the assistant does not hear itself or the TV as loudly.
        // Two seconds of buffer: audio keeps arriving while this thread transcribes.
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE * 2 * 2),
        )
        parts.hold(Part.RECORDING, record) { it.stop() }
        parts.hold(Part.RECORDER, record) { it.release() }
        check(record.state == AudioRecord.STATE_INITIALIZED) { context.getString(R.string.voicecontroller_mic_unavailable) }
        val aec = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true } }.getOrNull() else null
        val ns = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(record.audioSessionId)?.also { it.enabled = true } }.getOrNull() else null
        // For the barge-in check on the tablet (docs/TESTING.md): whether Android's echo canceller is there and on, and whose.
        Log.i(TAG, "Echo canceller: available=${AcousticEchoCanceler.isAvailable()}, on=${runCatching { aec?.enabled }.getOrNull() ?: false}" +
            (aec?.let { e -> runCatching { " (${e.descriptor.implementor}: ${e.descriptor.name})" }.getOrNull() } ?: "") +
            "; noise suppressor on=${runCatching { ns?.enabled }.getOrNull() ?: false}")
        return record
    }

    /** Registers [callback] for changes to who records, on the main thread, until [close]. */
    fun watchRecording(audioManager: AudioManager, callback: AudioManager.AudioRecordingCallback) {
        parts.hold(Part.SILENCE_WATCH, callback) { audioManager.unregisterAudioRecordingCallback(it) }
        audioManager.registerAudioRecordingCallback(callback, Handler(Looper.getMainLooper()))
    }

    override fun close() = parts.close()

    private companion object {
        /** The voice loop's own tag: these lines are read with its other lines (docs/TESTING.md). */
        const val TAG = "Voice"
    }
}
