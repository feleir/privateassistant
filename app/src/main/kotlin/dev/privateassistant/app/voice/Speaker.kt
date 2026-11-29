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
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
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

    /** The natural voice loaded (about 60–80 MB for a medium Piper voice), at most one. Only under [lock]. */
    private val neural = VoiceSlot(load = ::loadVits, release = { it.release() }, log = { Log.i(TAG, it) })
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
                val spoken = route is SpeechRoute.Natural && failuresOnly { speakNeural(text, route.dir) }
                    // Only the type: the message could quote the reply.
                    .onFailure { Log.w(TAG, "Neural voice failed (${it.javaClass.name}), using system voice") }
                    .getOrDefault(false)
                // A natural voice that failed is answered by the tablet's default voice.
                val tabletVoice = (route as? SpeechRoute.Tablet)?.name
                // Neither voice available: a tone at least tells the listener that something was answered on screen.
                if (!spoken && !speakSystem(text, tabletVoice)) {
                    Log.w(TAG, "No voice could say an answer; the error tone instead")
                    chime(false)
                }
            } finally {
                runCatching { audio.abandonAudioFocusRequest(speechFocus) }
            }
        }
    }

    /** The answer being said while it is written, if any: [stop] stops it too. */
    @Volatile private var answer: SpeechQueue? = null

    /**
     * A queue for one spoken answer, said in parts while it is still being written (docs/TALKER.md, "Streaming into
     * speech"), in the voice chosen now. It runs in [scope] (the request's), holds the speaking lock from its first
     * part to its last, and makes each part while the one before plays. [onStart] hears of each part as it begins.
     */
    fun answerQueue(scope: CoroutineScope, onStart: (String) -> Unit): SpeechQueue =
        SpeechQueue(scope, QueueVoice(resolve(chosen())), log = { Log.w(TAG, it) }, onStart = onStart).also { answer = it }

    fun stop() {
        answer?.cancel()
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
        val list = if (tts == null) TabletVoices.NONE else runCatching { tabletVoicesOf(context, tts) }.getOrDefault(TabletVoices.NONE)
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
            val audio = generate(tts, text, speed)
            if (audio.samples.isEmpty()) null else audio.samples to audio.sampleRate
        }
    }

    /**
     * After teaching: the natural voice [synthesize] loaded is released when it is not the one that answers (the
     * bundled voice borrowed while a tablet voice is chosen, 110–150 MB, docs/MEMORY.md S2). The answering voice stays.
     */
    suspend fun releaseBorrowedVoice() {
        val answering = (resolve(chosen()) as? SpeechRoute.Natural)?.dir?.path
        lock.withLock {
            val had = neural.dir
            if (withContext(Dispatchers.Default) { neural.releaseUnless(answering) }) {
                kept.clear()
                Log.i(TAG, "Voice ${had?.let { File(it).name }} released after teaching")
            }
        }
    }

    /** The natural voice in [voiceDir], loaded once; another voice chosen (or heard) since is released first. */
    private suspend fun neuralTts(voiceDir: File): OfflineTts? {
        val dir = voiceDir.takeIf { it.isDirectory } ?: return null
        // On the thread that loads: a cancelled caller still leaves the voice in the slot, never loaded and lost.
        return withContext(Dispatchers.Default) { neural.get(dir) }
    }

    private fun loadVits(dir: File): OfflineTts? {
        val model = dir.listFiles { f -> f.name.endsWith(".onnx") }?.firstOrNull() ?: return null
        return OfflineTts(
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
        )
    }

    /**
     * Makes [route] ready before its first answer (AppGraph, while voice is on): a natural voice is loaded, at low
     * priority, replacing any other; a tablet voice releases the natural one and starts Android's engine, which only
     * binds to its service. Under the speaking lock, so an answer that comes meanwhile waits for the load it would
     * otherwise do itself.
     */
    suspend fun preload(route: SpeechRoute) {
        when (route) {
            is SpeechRoute.Natural -> lock.withLock {
                val dir = route.dir.takeIf { it.isDirectory } ?: return
                withContext(Dispatchers.Default) {
                    val tid = Process.myTid()
                    val priority = Process.getThreadPriority(tid)
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    try {
                        neural.get(dir, preload = true)
                    } finally {
                        Process.setThreadPriority(priority)
                    }
                }
            }
            is SpeechRoute.Tablet -> {
                releaseVoice()
                val start = System.nanoTime()
                val existed = synchronized(this) { systemReady != null }
                if (systemEngine() != null && !existed) Log.i(TAG, "Tablet voice engine ready in ${nanosToMillis(System.nanoTime() - start)} ms")
            }
        }
    }

    /** Releases the natural voice and the parts made ahead in it (voice turned off): the next answer loads it again. */
    suspend fun releaseVoice() {
        lock.withLock {
            val had = neural.dir
            withContext(Dispatchers.Default) { neural.clear() }
            kept.clear()
            if (had != null) Log.i(TAG, "Voice ${File(had).name} released")
        }
    }

    /** A whole answer in the natural voice in [voiceDir], made as a streamed part is (or kept from before); false when it cannot be made. */
    private suspend fun speakNeural(text: String, voiceDir: File): Boolean =
        playNatural(natural(text, voiceDir, keep = false, part = false)) { samples, sampleRate -> withContext(Dispatchers.IO) { play(samples, sampleRate) } }

    /** [text] in [tts] at [speed], made off the main thread. */
    private suspend fun generate(tts: OfflineTts, text: String, speed: Float) =
        withContext(Dispatchers.Default) { tts.generate(text, sid = 0, speed = speed) }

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
        val utterance = startSystem(text, voiceName, TextToSpeech.QUEUE_FLUSH) ?: return false
        awaitSystem(utterance)
        return true
    }

    private class Utterance(val id: String, val done: CompletableDeferred<Unit>)

    private val utterances = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) {
            pending.remove(utteranceId)?.complete(Unit)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            // Nothing was heard of it: say so in the log (never the text), as the answer would otherwise end in silence.
            Log.w(TAG, "Tablet voice failed on an utterance")
            pending.remove(utteranceId)?.complete(Unit)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            Log.w(TAG, "Tablet voice failed on an utterance (error $errorCode)")
            pending.remove(utteranceId)?.complete(Unit)
        }
    }

    /**
     * Hands [text] to Android's engine in [voiceName] ([mode]: instead of what it is saying, or after it); null when it
     * cannot speak.
     */
    private suspend fun startSystem(text: String, voiceName: String?, mode: Int): Utterance? {
        val tts = systemEngine() ?: return null
        if (!applyTabletVoice(context, tts, voiceName)) {
            Log.w(TAG, "No tablet voice works without the internet; not speaking")
            return null
        }
        tts.setSpeechRate(rate())
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(utterances)
        val id = System.nanoTime().toString()
        val done = CompletableDeferred<Unit>()
        pending[id] = done
        if (tts.speak(text, mode, null, id) != TextToSpeech.SUCCESS) {
            pending.remove(id)
            return null
        }
        return Utterance(id, done)
    }

    private suspend fun awaitSystem(u: Utterance) {
        withTimeoutOrNull(60_000) { u.done.await() }
        pending.remove(u.id)
    }

    // Parts made ahead and kept for later answers ("Wikipedia says:"), by voice, speed and text. Only under [lock].
    private val kept = LinkedHashMap<String, Pair<FloatArray, Int>>()

    /**
     * [text] in the natural voice in [voiceDir], or null when it cannot be made; [keep] keeps it for next time. As made,
     * not [levelled]: a whole answer is levelled where it is played ([playNatural]), a streamed one part by part at one
     * level for the answer ([QueueVoice], [AnswerLevel]). [part] (a part of a streamed answer, else a whole one) is for the log.
     */
    private suspend fun natural(text: String, voiceDir: File, keep: Boolean, part: Boolean = true): Pair<FloatArray, Int>? {
        val speed = rate()
        val key = "${voiceDir.path}|$speed|$text"
        kept[key]?.let { return it }
        val tts = neuralTts(voiceDir) ?: return null
        val genStart = System.nanoTime()
        val audio = generate(tts, text, speed)
        if (audio.samples.isEmpty()) return null
        // Lengths and times only, never the text.
        Log.i(TAG, "Made %.1f s of speech in %d ms${if (part) " (part)" else ""}".format(audio.samples.size.toDouble() / audio.sampleRate, nanosToMillis(System.nanoTime() - genStart)))
        val made = audio.samples to audio.sampleRate
        if (keep) {
            kept[key] = made
            while (kept.size > KEPT_PARTS) kept.remove(kept.keys.first())
        }
        return made
    }

    /**
     * Speaker's voices for a [SpeechQueue], in [route] (read once per answer). A natural voice makes each part while
     * the one before plays; a tablet voice hands each part to Android's engine as soon as it is known, after the one it
     * is saying, so it follows without a pause. A natural voice that fails says the rest in the tablet's voice. Natural
     * parts are levelled as the whole answer would be ([AnswerLevel]: one gain across the parts), so a quiet voice such
     * as Cori is as loud streamed as whole.
     */
    private inner class QueueVoice(route: SpeechRoute) : SpeechQueue.Voice {
        private var naturalDir: File? = (route as? SpeechRoute.Natural)?.dir
        private val tabletVoice = (route as? SpeechRoute.Tablet)?.name
        private val queuesOnEngine = route !is SpeechRoute.Natural

        // Parts are made one at a time in the order they play (SpeechQueue's one maker), so one level serves them all.
        private val level = AnswerLevel()

        private inner class Audio(text: String, val samples: FloatArray, val rate: Int) : SpeechQueue.Part(text)
        private inner class Queued(text: String, val utterance: Utterance) : SpeechQueue.Part(text)

        override suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock { block() }

        override fun focus(on: Boolean) {
            runCatching { if (on) audio.requestAudioFocus(speechFocus) else audio.abandonAudioFocusRequest(speechFocus) }
        }

        override suspend fun prepare(text: String) {
            val dir = naturalDir ?: return
            failuresOnly { natural(text, dir, keep = true) }
        }

        override suspend fun make(text: String): SpeechQueue.Part {
            naturalDir?.let { dir ->
                val made = failuresOnly { natural(text, dir, keep = false) }
                    // Only the type: the message could quote the answer.
                    .onFailure { Log.w(TAG, "Neural voice failed (${it.javaClass.name}), using system voice") }
                    .getOrNull()
                if (made != null) return Audio(text, level.of(made.first), made.second)
                naturalDir = null
            }
            if (queuesOnEngine) startSystem(text, tabletVoice, TextToSpeech.QUEUE_ADD)?.let { return Queued(text, it) }
            return SpeechQueue.Part(text)
        }

        override suspend fun play(part: SpeechQueue.Part) {
            when (part) {
                is Audio -> withContext(Dispatchers.IO) { this@Speaker.play(part.samples, part.rate) }
                is Queued -> try {
                    awaitSystem(part.utterance)
                } catch (c: CancellationException) {
                    // Android's engine would go on with what it was given.
                    runCatching { system?.stop() }
                    throw c
                }
                else -> if (!speakSystem(part.text, tabletVoice)) {
                    Log.w(TAG, "No voice could say a part; the error tone instead")
                    chime(false)
                }
            }
        }
    }

    companion object {
        private const val TAG = "Speaker"
        private const val ALARM_MS = 1500

        /** Parts kept made ahead: "Wikipedia says:" in the voices and speeds used lately. */
        private const val KEPT_PARTS = 4

        /** What "Hear it" says. */
        val SAMPLE: String get() = dev.privateassistant.core.i18n.Say.Voice.sample()

        /** The engine's voices as the voice list sees them. */
        fun tabletVoicesOf(context: Context, tts: TextToSpeech, voices: Set<Voice>? = runCatching { tts.voices }.getOrNull()): TabletVoices = TabletVoices.of(
            context,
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
        fun applyTabletVoice(context: Context, tts: TextToSpeech, wanted: String?): Boolean {
            val voices = runCatching { tts.voices }.getOrNull().orEmpty()
            if (voices.isEmpty()) {
                tts.language = Locale.US
                return true
            }
            val pick = tabletVoicesOf(context, tts, voices).pick(wanted) ?: return false
            val voice = voices.first { it.name == pick.name }
            return tts.setVoice(voice) == TextToSpeech.SUCCESS
        }
    }
}

/**
 * Plays a whole answer [made] in a natural voice (its audio and rate; null when it could not be made) through [play],
 * at one peak level ([levelled]), whether it was made now or kept from an earlier answer. False when nothing was made.
 */
internal suspend fun playNatural(made: Pair<FloatArray, Int>?, play: suspend (FloatArray, Int) -> Unit): Boolean {
    val (samples, rate) = made ?: return false
    play(levelled(samples), rate)
    return true
}
