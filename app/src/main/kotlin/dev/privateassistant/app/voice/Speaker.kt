package dev.privateassistant.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Speaks replies. Uses the downloaded Piper voice when present and falls back
 * to the tablet's built-in speech engine, so the assistant is never mute.
 */
class Speaker(
    private val context: Context,
    private val voiceDir: () -> File?,
    private val preferNeural: () -> Boolean,
) {
    private val lock = Mutex()
    private var neural: OfflineTts? = null
    private var neuralDir: String? = null
    private var track: AudioTrack? = null
    private var system: TextToSpeech? = null
    private var systemReady: CompletableDeferred<Boolean>? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val tone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }.getOrNull() }

    // Timer alarms use the alarm stream, which has its own volume: a muted TV or media volume must not
    // silence a timer.
    private val alarmTone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 90) }.getOrNull() }

    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val main = Handler(Looper.getMainLooper())

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val alarmAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    // Speech asks other apps (music, a cast stream) to duck or pause for a moment, and gives focus back after.
    private val speechFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { }
        .build()

    private val alarmFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(alarmAttributes)
        .setOnAudioFocusChangeListener { }
        .build()
    private val releaseAlarmFocus = Runnable { runCatching { audio.abandonAudioFocusRequest(alarmFocus) } }

    /** Short cue that the assistant is listening. */
    fun chime(listening: Boolean) {
        tone?.startTone(if (listening) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_NACK, 120)
    }

    /** End of speech was detected and the request is being worked on. */
    fun heard() {
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 100)
    }

    /** A timer went off: loud, on the alarm stream, with other audio paused for its length. */
    fun alarm() {
        runCatching { audio.requestAudioFocus(alarmFocus) }
        alarmTone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, ALARM_MS)
        main.removeCallbacks(releaseAlarmFocus)
        main.postDelayed(releaseAlarmFocus, ALARM_MS + 200L)
    }

    /** Suspends until the sentence has been spoken or [stop] is called. */
    suspend fun speak(text: String) {
        if (text.isBlank()) return
        lock.withLock {
            runCatching { audio.requestAudioFocus(speechFocus) }
            try {
                val spoken = preferNeural() && runCatching { speakNeural(text) }
                    // Only the type: the message could quote the reply.
                    .onFailure { Log.w(TAG, "Neural voice failed (${it.javaClass.name}), using system voice") }
                    .getOrDefault(false)
                // Neither voice available: a tone at least tells the listener that something was answered on screen.
                if (!spoken && !speakSystem(text)) chime(false)
            } finally {
                runCatching { audio.abandonAudioFocusRequest(speechFocus) }
            }
        }
    }

    fun stop() {
        runCatching { track?.pause(); track?.flush() }
        runCatching { system?.stop() }
        pending.values.forEach { it.complete(Unit) }
    }

    /**
     * The natural voice saying [text], as audio at its own rate, without playing it (teaching the wake phrase uses
     * it for examples of ordinary speech); null when the voice is not on the tablet.
     */
    suspend fun synthesize(text: String, speed: Float = 1f): Pair<FloatArray, Int>? {
        val tts = neuralTts() ?: return null
        val audio = withContext(Dispatchers.Default) { tts.generate(text, sid = 0, speed = speed) }
        return if (audio.samples.isEmpty()) null else audio.samples to audio.sampleRate
    }

    private suspend fun neuralTts(): OfflineTts? {
        val dir = voiceDir()?.takeIf { it.isDirectory } ?: return null
        return neural?.takeIf { neuralDir == dir.path } ?: withContext(Dispatchers.Default) {
            val loadStart = System.nanoTime()
            neural?.release()
            val model = dir.listFiles { f -> f.name.endsWith(".onnx") }?.firstOrNull() ?: return@withContext null
            OfflineTts(
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = model.path,
                            tokens = File(dir, "tokens.txt").path,
                            dataDir = File(dir, "espeak-ng-data").path,
                        ),
                        numThreads = 2,
                    ),
                ),
            ).also {
                neural = it
                neuralDir = dir.path
                Log.i(TAG, "Voice loaded in ${(System.nanoTime() - loadStart) / 1_000_000} ms")
            }
        }
    }

    private suspend fun speakNeural(text: String): Boolean {
        val tts = neuralTts() ?: return false

        val genStart = System.nanoTime()
        val audio = withContext(Dispatchers.Default) { tts.generate(text, sid = 0, speed = 1.0f) }
        if (audio.samples.isEmpty()) return false
        // Lengths and times only, never the text.
        Log.i(TAG, "Made %.1f s of speech in %d ms".format(audio.samples.size.toDouble() / audio.sampleRate, (System.nanoTime() - genStart) / 1_000_000))
        withContext(Dispatchers.IO) { play(audio.samples, audio.sampleRate) }
        return true
    }

    private suspend fun play(samples: FloatArray, sampleRate: Int) {
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 4)
            .build()
        track = t
        try {
            t.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            t.play()
            val limit = samples.size * 1000L / sampleRate + 1500
            withTimeoutOrNull(limit) {
                while (t.playState == AudioTrack.PLAYSTATE_PLAYING && t.playbackHeadPosition < samples.size) delay(40)
            }
        } finally {
            track = null
            runCatching { t.release() }
        }
    }

    private suspend fun speakSystem(text: String): Boolean {
        val ready = systemReady ?: CompletableDeferred<Boolean>().also { d ->
            systemReady = d
            system = TextToSpeech(context.applicationContext) { status -> d.complete(status == TextToSpeech.SUCCESS) }
        }
        if (withTimeoutOrNull(5000) { ready.await() } != true) return false
        val tts = system ?: return false
        tts.language = Locale.US
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                pending.remove(utteranceId)?.complete(Unit)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                pending.remove(utteranceId)?.complete(Unit)
            }
        })
        val id = System.nanoTime().toString()
        val done = CompletableDeferred<Unit>()
        pending[id] = done
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            pending.remove(id)
            return false
        }
        withTimeoutOrNull(60_000) { done.await() }
        pending.remove(id)
        return true
    }

    companion object {
        private const val TAG = "Speaker"
        private const val ALARM_MS = 1500
    }
}
