package dev.privateassistant.app.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.assistant.Hypotheses
import dev.privateassistant.assistant.Hypothesis
import dev.privateassistant.core.i18n.LanguagePack
import dev.privateassistant.core.i18n.Languages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue

/** What one Android recognition gave: the text and its alternatives, or one of [SpeechRecognizer]'s ERROR_ codes. */
sealed interface AndroidSpeechResult {
    /** [hypotheses] best first, never empty ([Alternatives.from]); [text] is the first. */
    data class Text(val hypotheses: List<Hypothesis>) : AndroidSpeechResult {
        init {
            require(hypotheses.isNotEmpty()) { "at least one hypothesis" }
        }

        constructor(text: String) : this(listOf(Hypothesis(text)))

        val text: String get() = hypotheses.first().text
    }

    data class Failed(val error: Int) : AndroidSpeechResult
}

/**
 * Android's own speech recognition, and only ever the on-device kind.
 *
 * Privacy: this uses [SpeechRecognizer.createOnDeviceSpeechRecognizer] and never
 * `SpeechRecognizer.createSpeechRecognizer`. The latter binds to whichever recognition service the
 * tablet's settings name (here Google's), which is free to send the audio to a server;
 * [RecognizerIntent.EXTRA_PREFER_OFFLINE] is only a hint that recognisers "may ignore". The on-device
 * factory binds to the system's on-device recognition service, which recognises on the device, and it
 * throws when there is none ([isAvailable] is checked first). EXTRA_PREFER_OFFLINE is still set, as a
 * second request for the same thing.
 *
 * The microphone: Android never opens it here. Our own capture is written into a pipe that is handed to
 * the recogniser with [RecognizerIntent.EXTRA_AUDIO_SOURCE]. [VoiceController] passes the same request
 * Moonshine would get (the speech after the wake phrase, cut by our voice detection), so the wake-word
 * loop keeps its AudioRecord, nothing said before or during the hand-over is lost, no second recorder is
 * opened, and Moonshine can take the very same audio when Android fails. On the tablet, Android System
 * Intelligence logs "Create input stream from external audio PFD" and does not touch the microphone.
 *
 * [SpeechRecognizer] must be used from the main thread: every call to it is posted there. The other
 * methods may be called from any thread.
 */
class AndroidSpeech(context: Context, pack: LanguagePack = Languages.DEFAULT) {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { main.post(it) }

    // Main thread only.
    private var recognizer: SpeechRecognizer? = null
    private var active: Session? = null

    /**
     * The language asked for, from the household's language [pack] ([SpeechEngine.language]): for English, the tablet's
     * English, else US English. Fixed for this instance; changing the language at run time is phase 1.2's.
     */
    val language: String = SpeechEngine.language(pack = pack)

    private val _status = MutableStateFlow(OnDeviceSpeech.CHECKING)

    /** Whether [language] can be recognised; [refresh] asks the service again. */
    val status: StateFlow<OnDeviceSpeech> = _status.asStateFlow()

    suspend fun refresh(): OnDeviceSpeech = check(language).also { _status.value = it }

    /** Starts the download of [language]'s pack; [status] follows. */
    fun downloadLanguage(onDone: () -> Unit = {}) {
        _status.value = OnDeviceSpeech.DOWNLOADING
        download(language) { s ->
            _status.value = s
            onDone()
        }
    }

    /** True when the tablet has an on-device recognition service at all. */
    fun isAvailable(): Boolean = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /** Whether [language] can be recognised now, is being downloaded, or could be downloaded. */
    suspend fun check(language: String): OnDeviceSpeech {
        if (!isAvailable()) return OnDeviceSpeech.NOT_AVAILABLE
        val answer = CompletableDeferred<OnDeviceSpeech>()
        val checker = withContext(Dispatchers.Main) {
            runCatching {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { r ->
                    r.checkRecognitionSupport(
                        intent(language, emptyList()), mainExecutor,
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(support: RecognitionSupport) {
                                answer.complete(OnDeviceSpeech.of(language, support.installedOnDeviceLanguages, support.pendingOnDeviceLanguages, support.supportedOnDeviceLanguages))
                            }

                            override fun onError(error: Int) {
                                // ERROR_CANNOT_CHECK_SUPPORT: the service does not say; recognition is tried, with Moonshine behind it.
                                answer.complete(if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) OnDeviceSpeech.NOT_SUPPORTED else OnDeviceSpeech.UNKNOWN)
                            }
                        },
                    )
                }
            }.onFailure { answer.complete(OnDeviceSpeech.NOT_AVAILABLE) }.getOrNull()
        }
        return try {
            withTimeoutOrNull(CHECK_TIMEOUT_MS) { answer.await() } ?: OnDeviceSpeech.UNKNOWN
        } finally {
            withContext(Dispatchers.Main) { runCatching { checker?.destroy() } }
        }
    }

    /**
     * Asks the service to download [language]. Android may show its own confirmation. [onDone] gets the
     * new status as far as the service reports it (Android 14+ reports progress; 13 only starts it).
     */
    fun download(language: String, onDone: (OnDeviceSpeech) -> Unit) {
        main.post {
            val r = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
            if (r == null) {
                onDone(OnDeviceSpeech.NOT_AVAILABLE)
                return@post
            }
            val intent = intent(language, emptyList())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    r.triggerModelDownload(
                        intent, mainExecutor,
                        object : ModelDownloadListener {
                            override fun onProgress(completedPercent: Int) {}

                            override fun onSuccess() {
                                r.destroy()
                                onDone(OnDeviceSpeech.READY)
                            }

                            override fun onScheduled() {
                                r.destroy()
                                onDone(OnDeviceSpeech.DOWNLOADING)
                            }

                            override fun onError(error: Int) {
                                r.destroy()
                                onDone(OnDeviceSpeech.NEEDS_DOWNLOAD)
                            }
                        },
                    )
                }.onFailure {
                    // ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS can also surface as an exception: start it without a listener.
                    runCatching { r.triggerModelDownload(intent) }
                    r.destroy()
                    onDone(OnDeviceSpeech.DOWNLOADING)
                }
            } else {
                runCatching { r.triggerModelDownload(intent) }
                r.destroy()
                onDone(OnDeviceSpeech.DOWNLOADING)
            }
        }
    }

    /**
     * Starts recognising audio that the caller then [Session.write]s (16 kHz mono, -1..1) and ends with
     * [Session.finish]. Starting a new session cancels one still running.
     */
    fun start(language: String, hints: List<String>, tweak: (Intent) -> Unit = {}): Session =
        Session(intent(language, hints).also(tweak)).also { s -> main.post { s.begin() } }

    /**
     * Recognises a whole recording, with [padMs] of silence added before and after it.
     * [AndroidSpeechResult.Failed] with [ERROR_TIMED_OUT] if it did not answer within [timeoutMs].
     */
    suspend fun transcribe(
        samples: FloatArray, language: String, hints: List<String>,
        padMs: Int = PAD_MS, timeoutMs: Long = RESULT_TIMEOUT_MS, tweak: (Intent) -> Unit = {},
    ): AndroidSpeechResult {
        val session = start(language, hints, tweak)
        val pad = FloatArray(SAMPLE_RATE * padMs / 1000)
        session.write(pad)
        session.write(samples)
        session.write(pad)
        session.finish()
        return session.await(timeoutMs)
    }

    /** Frees the recogniser; a later [start] makes a new one. */
    fun release() {
        main.post {
            active?.cancel()
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    private fun intent(language: String, hints: List<String>) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        // Alternatives for the command model to choose from (Alternatives, docs/SPEECH.md); the service may give fewer.
        // Confidence scores come with the results where the service gives them (SpeechRecognizer.CONFIDENCE_SCORES).
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, Hypotheses.MAX)
        // The voice bar shows what was heard only once it is final, so no partial results are asked for.
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        if (hints.isNotEmpty()) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints))
    }

    /** One recognition. Thread-safe: audio may be written from the microphone thread. */
    inner class Session internal constructor(private val intent: Intent) {
        private val pipe: Array<ParcelFileDescriptor> = ParcelFileDescriptor.createPipe()
        private val audio = LinkedBlockingQueue<ShortArray>()
        private val result = CompletableDeferred<AndroidSpeechResult>()

        init {
            // A pipe holds about 64 kB (2 s of audio); the writer thread waits for the recogniser to read.
            Thread({
                try {
                    FileOutputStream(pipe[1].fileDescriptor).use { out ->
                        while (true) {
                            val chunk = audio.take()
                            if (chunk.isEmpty() || result.isCompleted) break
                            val bytes = ByteBuffer.allocate(chunk.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                            bytes.asShortBuffer().put(chunk)
                            out.write(bytes.array())
                        }
                    }
                } catch (e: IOException) {
                    // The recogniser closed its end: it has finished or failed, and says which through the listener.
                } finally {
                    runCatching { pipe[1].close() }
                }
            }, "android-speech-feed").apply { isDaemon = true }.start()
        }

        fun write(samples: FloatArray) {
            if (result.isCompleted || samples.isEmpty()) return
            audio.put(ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() })
        }

        /** No more audio: the recogniser gives its final text when it reads the end of the pipe. */
        fun finish() {
            audio.put(ShortArray(0))
        }

        suspend fun await(timeoutMs: Long = RESULT_TIMEOUT_MS): AndroidSpeechResult =
            withTimeoutOrNull(timeoutMs) { result.await() } ?: run {
                // A recogniser that stopped answering is replaced before the next request.
                cancel(ERROR_TIMED_OUT)
                AndroidSpeechResult.Failed(ERROR_TIMED_OUT)
            }

        fun cancel(reason: Int = ERROR_CANCELLED) {
            main.post {
                if (active === this) {
                    runCatching { recognizer?.cancel() }
                    active = null
                }
                complete(AndroidSpeechResult.Failed(reason))
            }
        }

        // Main thread.
        internal fun begin() {
            if (result.isCompleted) return
            active?.let { old ->
                runCatching { recognizer?.cancel() }
                old.complete(AndroidSpeechResult.Failed(ERROR_CANCELLED))
            }
            val r = recognizer ?: runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()?.also { recognizer = it }
            if (r == null) {
                complete(AndroidSpeechResult.Failed(SpeechRecognizer.ERROR_CLIENT))
                return
            }
            active = this
            r.setRecognitionListener(listener)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
            runCatching { r.startListening(intent) }.onFailure {
                Log.w(TAG, "startListening failed: ${it.javaClass.name}")
                complete(AndroidSpeechResult.Failed(SpeechRecognizer.ERROR_CLIENT))
            }
        }

        // Main thread.
        private fun complete(outcome: AndroidSpeechResult) {
            if (!result.complete(outcome)) return
            if (active === this) active = null
            // The writer stops at the next chunk; the empty chunk wakes it if it is waiting for one.
            audio.put(ShortArray(0))
            runCatching { pipe[0].close() }
            if (outcome is AndroidSpeechResult.Failed && outcome.error in RECREATE_AFTER) {
                runCatching { recognizer?.destroy() }
                recognizer = null
            }
        }

        // Main thread. Android System Intelligence delivers the final text as a last partial result marked
        // "final_result" and then calls onResults with an empty bundle (seen on the Fire tablet, Android 16).
        private var lastFinal: List<Hypothesis>? = null
        private var lastPartial: List<Hypothesis>? = null
        private var partials = 0

        private val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                if (active !== this@Session) return
                val heard = hypotheses(partialResults) ?: return
                partials++
                if (partialResults?.containsKey(FINAL_RESULT) == true) lastFinal = heard else lastPartial = heard
            }

            override fun onError(error: Int) {
                if (active !== this@Session) return
                // Counts only, never text: whether "no match" (7) came after partial results says where the service gave up.
                if (lastFinal == null) Log.i(TAG, "Recognition error $error after $partials partial results")
                // A final text already given counts, whatever the service says afterwards.
                complete(lastFinal?.let { AndroidSpeechResult.Text(it) } ?: AndroidSpeechResult.Failed(error))
            }

            override fun onResults(results: Bundle?) {
                if (active !== this@Session) return
                val heard = hypotheses(results) ?: lastFinal ?: lastPartial
                complete(if (heard == null) AndroidSpeechResult.Failed(SpeechRecognizer.ERROR_NO_MATCH) else AndroidSpeechResult.Text(heard))
            }
        }
    }

    private fun hypotheses(b: Bundle?): List<Hypothesis>? =
        b?.let { Alternatives.from(it.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), it.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)) }
            ?.takeIf { it.isNotEmpty() }

    companion object {
        private const val TAG = "AndroidSpeech"

        /** Not in the SDK: the key Android System Intelligence marks its last, final partial result with. */
        private const val FINAL_RESULT = "final_result"
        private const val CHECK_TIMEOUT_MS = 5_000L

        /**
         * Silence either side of an utterance. Without it the recogniser dropped the last word of recordings
         * that end abruptly ("make the kitchen brighter" → "make the kitchen"); see docs/SPEECH.md.
         */
        const val PAD_MS = 500

        /** After the last audio; a recogniser that has not answered by then is given up on for this request. */
        const val RESULT_TIMEOUT_MS = 6_000L

        /** Not SpeechRecognizer codes: ours, for a session that was cancelled or timed out. */
        const val ERROR_CANCELLED = -1
        const val ERROR_TIMED_OUT = -2

        private val RECREATE_AFTER = setOf(SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, ERROR_TIMED_OUT)
    }
}
