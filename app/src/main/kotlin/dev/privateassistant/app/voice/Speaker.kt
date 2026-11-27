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
import android.speech.tts.Voice
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Speaks replies in the chosen voice ([VoiceChoice], Settings → Voice → Speech): a natural Piper voice made on the
 * tablet, or one of Android's own voices that stays on the tablet. The choice is read again for every answer, so a
 * new voice speaks the next answer without a restart. A natural voice that fails falls back to the tablet's voice, so
 * the assistant is never mute; a tablet voice that needs the internet is never used ([applyTabletVoice]).
 *
 * @param chosen the household's choice, read at each answer.
 * @param resolve where a choice is spoken, after its fallbacks ([speechRoute]).
 * @param rate the speaking speed, 1.0 normal ([SpeakingSpeed]).
 */
class Speaker(
    private val context: Context,
    private val chosen: () -> VoiceChoice,
    private val resolve: (VoiceChoice) -> SpeechRoute,
    private val rate: () -> Float = { 1.0f },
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
    suspend fun speak(text: String) = speak(text, resolve(chosen()))

    /** "Hear it" in the voice list: a short sample in [choice], whichever voice is chosen. */
    suspend fun hear(choice: VoiceChoice) = speak(SAMPLE, resolve(choice))

    private suspend fun speak(text: String, route: SpeechRoute) {
        if (text.isBlank()) return
        lock.withLock {
            runCatching { audio.requestAudioFocus(speechFocus) }
            try {
                val spoken = route is SpeechRoute.Natural && runCatching { speakNeural(text, route.dir) }
                    // Only the type: the message could quote the reply.
                    .onFailure { Log.w(TAG, "Neural voice failed (${it.javaClass.name}), using system voice") }
                    .getOrDefault(false)
                // A natural voice that failed is answered by the tablet's default voice.
                val tabletVoice = (route as? SpeechRoute.Tablet)?.name
                // Neither voice available: a tone at least tells the listener that something was answered on screen.
                if (!spoken && !speakSystem(text, tabletVoice)) chime(false)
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

    private val _tabletVoices = MutableStateFlow<TabletVoices?>(null)

    /** Android's voices as the voice list shows them; null until [refreshTabletVoices] has asked the engine. */
    val tabletVoices: StateFlow<TabletVoices?> = _tabletVoices.asStateFlow()

    @Volatile private var tabletVoicesPreview = false

    /** Asks Android's speech engine for its voices again (one may have been installed since). */
    suspend fun refreshTabletVoices() {
        if (tabletVoicesPreview) return
        val tts = systemEngine()
        val list = if (tts == null) TabletVoices.NONE else runCatching { tabletVoicesOf(tts) }.getOrDefault(TabletVoices.NONE)
        if (!tabletVoicesPreview) _tabletVoices.value = list
    }

    /** For previews and screenshot tests only. */
    fun showTabletVoicesForPreview(list: TabletVoices) {
        tabletVoicesPreview = true
        _tabletVoices.value = list
    }

    /**
     * The natural voice saying [text], as audio at its own rate, without playing it (teaching the wake phrase uses
     * it for examples of ordinary speech): the chosen natural voice, or the bundled one when a tablet voice is chosen;
     * null when neither is on the tablet.
     */
    suspend fun synthesize(text: String, speed: Float = 1f): Pair<FloatArray, Int>? {
        val dir = (resolve(chosen()) as? SpeechRoute.Natural)?.dir ?: (resolve(VoiceChoice.BUNDLED) as? SpeechRoute.Natural)?.dir ?: return null
        // Under the speaking lock: loading a voice releases the one an answer may be using.
        return lock.withLock {
            val tts = neuralTts(dir) ?: return@withLock null
            val audio = withContext(Dispatchers.Default) { tts.generate(text, sid = 0, speed = speed) }
            if (audio.samples.isEmpty()) null else audio.samples to audio.sampleRate
        }
    }

    /** The natural voice in [voiceDir], loaded once; another voice chosen (or heard) since is released first. */
    private suspend fun neuralTts(voiceDir: File): OfflineTts? {
        val dir = voiceDir.takeIf { it.isDirectory } ?: return null
        return neural?.takeIf { neuralDir == dir.path } ?: withContext(Dispatchers.Default) {
            val loadStart = System.nanoTime()
            neural?.release()
            neural = null
            neuralDir = null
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
                Log.i(TAG, "Voice ${dir.name} loaded in ${(System.nanoTime() - loadStart) / 1_000_000} ms")
            }
        }
    }

    private suspend fun speakNeural(text: String, voiceDir: File): Boolean {
        val tts = neuralTts(voiceDir) ?: return false

        val genStart = System.nanoTime()
        val speed = rate()
        val audio = withContext(Dispatchers.Default) { tts.generate(text, sid = 0, speed = speed) }
        if (audio.samples.isEmpty()) return false
        // Lengths and times only, never the text.
        Log.i(TAG, "Made %.1f s of speech in %d ms".format(audio.samples.size.toDouble() / audio.sampleRate, (System.nanoTime() - genStart) / 1_000_000))
        withContext(Dispatchers.IO) { play(levelled(audio.samples), audio.sampleRate) }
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

    private suspend fun systemEngine(): TextToSpeech? {
        // The voice list (Settings) and an answer may both ask first: one engine is made.
        val ready = synchronized(this) {
            systemReady ?: CompletableDeferred<Boolean>().also { d ->
                systemReady = d
                system = TextToSpeech(context.applicationContext) { status -> d.complete(status == TextToSpeech.SUCCESS) }
            }
        }
        if (withTimeoutOrNull(5000) { ready.await() } != true) return null
        return system
    }

    /** Speaks with Android's engine in [voiceName], or its default voice when null. */
    private suspend fun speakSystem(text: String, voiceName: String?): Boolean {
        val tts = systemEngine() ?: return false
        if (!applyTabletVoice(tts, voiceName)) {
            Log.w(TAG, "No tablet voice works without the internet; not speaking")
            return false
        }
        tts.setSpeechRate(rate())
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

        /** What "Hear it" says. */
        const val SAMPLE = "Hello. This is how I will sound when I answer you."

        /** The engine's voices as the voice list sees them. */
        fun tabletVoicesOf(tts: TextToSpeech, voices: Set<Voice>? = runCatching { tts.voices }.getOrNull()): TabletVoices = TabletVoices.of(
            voices.orEmpty().map { v ->
                TabletVoice(
                    v.name, v.locale, v.quality,
                    needsNetwork = v.isNetworkConnectionRequired,
                    installed = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty(),
                )
            },
            defaultName = runCatching { tts.defaultVoice?.name }.getOrNull(),
        )

        /**
         * Sets the voice for the next utterance: [wanted] if it is still there, else the engine's default, else the
         * best English voice on the tablet ([TabletVoices.pick]). A voice that needs the internet would send the
         * answer off the tablet and is never set; false when no voice stays on the tablet. An engine that lists no
         * voices is only asked for American English, as before the voice list.
         */
        fun applyTabletVoice(tts: TextToSpeech, wanted: String?): Boolean {
            val voices = runCatching { tts.voices }.getOrNull().orEmpty()
            if (voices.isEmpty()) {
                tts.language = Locale.US
                return true
            }
            val pick = tabletVoicesOf(tts, voices).pick(wanted) ?: return false
            val voice = voices.first { it.name == pick.name }
            return tts.setVoice(voice) == TextToSpeech.SUCCESS
        }
    }
}
