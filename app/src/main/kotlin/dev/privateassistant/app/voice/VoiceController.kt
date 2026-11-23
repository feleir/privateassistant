package dev.privateassistant.app.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.WakePhraseTokenizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.concurrent.thread

enum class VoicePhase { OFF, IDLE, LISTENING, THINKING, SPEAKING }

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.OFF,
    /** What the assistant understood the user to say. */
    val heard: String = "",
    val reply: String = "",
    /** Why voice is unavailable, when it is. */
    val problem: String? = null,
    /** A request that failed ("I didn't catch that"); shown until the next request or a few seconds pass. */
    val notice: String? = null,
    /** True once the model has been working long enough that the user needs reassurance. */
    val slow: Boolean = false,
    /** Loudness of what the microphone hears while listening, 0–1, so the screen visibly reacts to speech. */
    val level: Float = 0f,
    val micActive: Boolean = false,
)

/**
 * The voice loop: wake phrase → record until the speaker pauses → transcribe →
 * assistant → speak. One thread owns the microphone; audio is processed in
 * memory and never written to disk or sent anywhere.
 */
class VoiceController(
    private val context: Context,
    private val settings: SettingsStore,
    private val models: ModelManager,
    private val speaker: Speaker,
    private val scope: CoroutineScope,
    private val handle: suspend (String) -> AssistantReply,
) {
    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    @Volatile private var running = false
    @Volatile private var phase = VoicePhase.OFF
    @Volatile private var listenRequested = false
    private var micThread: Thread? = null
    private var work: Job? = null
    private var clearJob: Job? = null
    @Volatile private var retried = false
    @Volatile private var keepNotice = false

    private fun setPhase(p: VoicePhase) {
        phase = p
        _state.update { it.copy(phase = p) }
    }

    fun hasMicPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun missingModel(): String? =
        listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT).firstOrNull { !models.isReady(it) }?.title

    /** Starts the microphone loop. Safe to call repeatedly. */
    @Synchronized
    fun start() {
        if (running) return
        val problem = when {
            !hasMicPermission() -> "Microphone permission is needed."
            missingModel() != null -> when {
                models.states.value.values.any { it is dev.privateassistant.app.models.ModelState.Downloading && it.unpacking } -> "Voice is getting ready. Try again in a moment."
                models.states.value.values.any { it is dev.privateassistant.app.models.ModelState.Downloading } -> "Speech models are still downloading."
                else -> "Voice needs its speech models. Download them in Settings."
            }
            else -> null
        }
        if (problem != null) {
            _state.update { it.copy(phase = VoicePhase.OFF, problem = problem) }
            return
        }
        running = true
        _state.update { it.copy(problem = null) }
        setPhase(VoicePhase.IDLE)
        micThread = thread(name = "voice-mic", isDaemon = true) { micLoop() }
    }

    @Synchronized
    fun stop() {
        running = false
        work?.cancel()
        speaker.stop()
        micThread?.join(1500)
        micThread = null
        _state.update { it.copy(phase = VoicePhase.OFF, micActive = false) }
        phase = VoicePhase.OFF
    }

    /** Restarts with current settings, e.g. after the wake phrase changed or a model finished downloading. */
    fun restart() {
        val wasRunning = running
        stop()
        if (wasRunning || settings.value.voiceEnabled) start()
    }

    /** Push-to-talk from the screen. */
    fun listenNow() {
        if (!running) {
            start()
            if (!running) {
                // Never leave a tap on the microphone unanswered: say why it cannot listen.
                val why = _state.value.problem ?: "Voice isn't available right now."
                _state.update { it.copy(notice = why) }
                scheduleClear()
                scope.launch { speaker.speak(why) }
                return
            }
        }
        if (phase == VoicePhase.SPEAKING) speaker.stop()
        work?.cancel()
        listenRequested = true
    }

    /** Stops listening, thinking or talking and returns to idle. */
    fun cancel() {
        work?.cancel()
        speaker.stop()
        if (running) setPhase(VoicePhase.IDLE)
    }

    /** Typed input goes through the same path as speech. */
    fun submitText(text: String, speak: Boolean = false) {
        if (text.isBlank()) return
        work?.cancel()
        work = scope.launch { respond(text.trim(), speak) }
    }

    private suspend fun respond(text: String, speak: Boolean) {
        val idlePhase = if (running) VoicePhase.IDLE else VoicePhase.OFF
        clearJob?.cancel()
        try {
            _state.update { it.copy(heard = text, reply = "", notice = null, slow = false) }
            setPhase(VoicePhase.THINKING)
            val slowJob = scope.launch {
                delay(SLOW_MS)
                _state.update { it.copy(slow = true) }
            }
            val reply = try {
                handle(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Request failed", e)
                null
            } finally {
                slowJob.cancel()
            }
            if (reply == null) {
                fail("Something went wrong. Try again.")
                return
            }
            _state.update { it.copy(reply = reply.text, slow = false) }
            if (speak) {
                setPhase(VoicePhase.SPEAKING)
                speaker.speak(reply.text)
            }
        } finally {
            // A new push-to-talk may already have moved on to listening; don't undo it.
            if (phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING) setPhase(idlePhase)
            scheduleClear()
        }
    }

    /** Shows why nothing happened, instead of silently going back to idle. */
    private fun fail(message: String, listenAgain: Boolean = false) {
        speaker.chime(false)
        _state.update { it.copy(notice = message, slow = false, level = 0f) }
        if (phase != VoicePhase.OFF) setPhase(if (running) VoicePhase.IDLE else VoicePhase.OFF)
        scheduleClear()
        // Someone across the room cannot tap "Try again": reopen the microphone once by itself.
        if (listenAgain && running && !retried) {
            retried = true
            scope.launch {
                delay(900)
                if (phase == VoicePhase.IDLE) {
                    keepNotice = true
                    listenRequested = true
                }
            }
        }
    }

    /** Old transcripts and answers should not linger on an always-on screen. */
    private fun scheduleClear() {
        clearJob?.cancel()
        clearJob = scope.launch {
            delay(CLEAR_MS)
            if (phase == VoicePhase.IDLE || phase == VoicePhase.OFF) _state.update { it.copy(heard = "", reply = "", notice = null) }
        }
    }

    /** For previews and screenshot tests only. */
    fun showForPreview(state: VoiceUiState) {
        _state.value = state
    }

    fun dismiss() {
        clearJob?.cancel()
        _state.update { it.copy(heard = "", reply = "", notice = null) }
    }

    @SuppressLint("MissingPermission")
    private fun micLoop() {
        var wake: WakeDetector? = null
        var utterance: UtteranceDetector? = null
        var transcriber: Transcriber? = null
        var record: AudioRecord? = null
        try {
            val s = settings.value
            val keywords = File(context.filesDir, "keywords.txt")
            // The wake model is open-vocabulary: the phrase only has to be split into its sub-word pieces.
            val tokenizer = WakePhraseTokenizer.load(File(models.path(ModelCatalog.WAKE), "bpe.model").readBytes())
            val tokens = tokenizer.tokenize(s.wakePhrase) ?: tokenizer.tokenize(DEFAULT_WAKE_PHRASE)!!.also {
                _state.update { st -> st.copy(problem = "“${s.wakePhrase}” can't be used as a wake phrase; using “$DEFAULT_WAKE_PHRASE”.") }
            }
            keywords.writeText("$tokens @wake\n")
            // Sensitivity 0 → 0.05 (triggers easily), 1 → 0.45 (strict). Measured with the bundled models:
            // phrases of several syllables are caught reliably up to 0.3, while very short ones
            // ("hey home" is three sound pieces) need a much lower bar, so they get one automatically.
            val base = 0.05f + 0.40f * s.wakeSensitivity.coerceIn(0f, 1f)
            val threshold = if (tokens.split(' ').size <= 3) base * 0.4f else base
            wake = WakeDetector(models.path(ModelCatalog.WAKE), keywords, threshold)
            utterance = UtteranceDetector(models.path(ModelCatalog.VAD))
            // The larger recogniser is used when the owner has chosen to download it.
            val recogniser = if (models.isReady(ModelCatalog.STT_BETTER)) ModelCatalog.STT_BETTER else ModelCatalog.STT
            transcriber = Transcriber(models.path(recogniser))

            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // VOICE_COMMUNICATION enables the platform echo canceller, so the assistant does not hear itself or the TV as loudly.
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE),
            )
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone is unavailable" }
            if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.enabled = true }
            if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(record.audioSessionId)?.enabled = true }

            val pcm = ShortArray(CHUNK)
            var recording = false
            var listenStartedAt = 0L
            var heardSpeech = false

            fun beginListening() {
                utterance.reset()
                heardSpeech = false
                listenStartedAt = System.currentTimeMillis()
                clearJob?.cancel()
                val notice = if (keepNotice) _state.value.notice else null
                if (!keepNotice) retried = false
                keepNotice = false
                _state.update { it.copy(heard = "", reply = "", notice = notice, slow = false, level = 0f) }
                setPhase(VoicePhase.LISTENING)
                speaker.chime(true)
            }

            while (running) {
                if (listenRequested) {
                    listenRequested = false
                    beginListening()
                }
                val wakeOn = settings.value.wakeWordEnabled
                val needMic = phase == VoicePhase.LISTENING || (phase == VoicePhase.IDLE && wakeOn)
                if (needMic != recording) {
                    if (needMic) record.startRecording() else record.stop()
                    recording = needMic
                    if (needMic) wake.reset()
                    _state.update { it.copy(micActive = needMic) }
                }
                if (!recording) {
                    Thread.sleep(40)
                    continue
                }
                val n = record.read(pcm, 0, pcm.size)
                if (n <= 0) continue
                val samples = FloatArray(n) { pcm[it] / 32768f }

                when (phase) {
                    VoicePhase.IDLE -> if (wake.accept(samples)) beginListening()
                    VoicePhase.LISTENING -> {
                        var sum = 0f
                        for (v in samples) sum += v * v
                        // Speech at arm's length is roughly 0.02–0.2 RMS; scale that range to 0–1.
                        val loudness = (kotlin.math.sqrt(sum / samples.size) * 6f).coerceIn(0f, 1f)
                        _state.update { it.copy(level = loudness) }
                        var done = utterance.accept(samples)
                        if (utterance.speaking) heardSpeech = true
                        val elapsed = System.currentTimeMillis() - listenStartedAt
                        if (done == null && elapsed > MAX_UTTERANCE_MS) done = utterance.finish()
                        if (done != null && done.size >= SAMPLE_RATE / 4) {
                            val audio = done
                            val stt = transcriber
                            // A second, softer tone: "got it, stop talking".
                            speaker.heard()
                            _state.update { it.copy(notice = null, level = 0f) }
                            setPhase(VoicePhase.THINKING)
                            work = scope.launch {
                                val text = runCatching { stt.transcribe(audio) }.getOrDefault("")
                                if (text.isBlank()) {
                                    fail("Didn't catch that. Say it again.", listenAgain = true)
                                } else {
                                    respond(text, speak = true)
                                }
                            }
                        } else if (!heardSpeech && elapsed > NO_SPEECH_MS) {
                            fail("I didn't hear anything.")
                        }
                    }
                    else -> {}
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Voice loop stopped", t)
            running = false
            _state.update { it.copy(phase = VoicePhase.OFF, problem = "Voice stopped: ${t.message ?: t.javaClass.simpleName}") }
            phase = VoicePhase.OFF
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { wake?.release() }
            runCatching { utterance?.release() }
            runCatching { transcriber?.release() }
            _state.update { it.copy(micActive = false) }
        }
    }

    companion object {
        private const val TAG = "Voice"
        const val DEFAULT_WAKE_PHRASE = "hey computer"
        private const val CHUNK = 1600 // 100 ms
        private const val NO_SPEECH_MS = 6000L
        private const val SLOW_MS = 3000L
        private const val CLEAR_MS = 12_000L
        private const val MAX_UTTERANCE_MS = 15000L
    }
}
