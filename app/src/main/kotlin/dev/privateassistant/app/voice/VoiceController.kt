package dev.privateassistant.app.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.util.Log
import dev.privateassistant.app.R
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.models.LanguageModels
import dev.privateassistant.app.models.ModelCatalog.DEFAULT_WAKE_PHRASE
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.app.voice.pipeline.AudioRing
import dev.privateassistant.app.voice.pipeline.BargeIn
import dev.privateassistant.app.voice.pipeline.BargeInBar
import dev.privateassistant.app.voice.pipeline.BargeInKeywords
import dev.privateassistant.app.voice.pipeline.CuedTake
import dev.privateassistant.app.voice.pipeline.InterruptBy
import dev.privateassistant.app.voice.pipeline.Interruption
import dev.privateassistant.app.voice.pipeline.SpeechSegmenter
import dev.privateassistant.app.voice.pipeline.WakeCatchUp
import dev.privateassistant.app.voice.pipeline.WakeHit
import dev.privateassistant.app.voice.pipeline.WakeSpotter
import dev.privateassistant.app.voice.pipeline.ListenResult
import dev.privateassistant.app.voice.pipeline.ListeningSession
import dev.privateassistant.app.voice.pipeline.TapTake
import dev.privateassistant.app.voice.pipeline.MicRunner
import dev.privateassistant.app.voice.pipeline.PreRoll
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.assistant.Hypothesis
import dev.privateassistant.app.voice.wake.PersonalWakeStore
import dev.privateassistant.app.voice.wake.WakeKeywords
import dev.privateassistant.core.WakePhraseTokenizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

enum class VoicePhase { OFF, IDLE, LISTENING, THINKING, SPEAKING }

/** A System.nanoTime span in whole milliseconds, for the log. */
internal fun nanosToMillis(nanos: Long): Long = nanos / 1_000_000

/** [millis] as a System.nanoTime span. */
internal fun millisToNanos(millis: Long): Long = millis * 1_000_000

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.OFF,
    /** What the assistant understood the user to say. */
    val heard: String = "",
    val reply: String = "",
    /** What [reply] confirms having changed (a light, a timer…); null when it is an answer or nothing changed. */
    val done: VoiceDone? = null,
    /** Why voice is unavailable, when it is. */
    val problem: String? = null,
    /** A request that came to nothing ("I didn't catch that"); shown until the next request or a few seconds pass. */
    val notice: VoiceNotice? = null,
    /** True once the model has been working long enough that the user needs reassurance. */
    val slow: Boolean = false,
    /** True while the language model is being loaded for this request, not yet working on it. */
    val preparing: Boolean = false,
    /** Loudness of what the microphone hears while listening, 0–1, so the screen visibly reacts to speech. */
    val level: Float = 0f,
    val micActive: Boolean = false,
    /**
     * True while Android is feeding this app silence because another app (e.g. Alexa) has taken the
     * microphone. Recording continues, so nothing else would show that the wake phrase cannot be heard.
     */
    val micSilenced: Boolean = false,
    /**
     * True while the microphone is open for a follow-up after a spoken answer ([FollowUp]), which stays on screen
     * ([reply]); only ever with [VoicePhase.LISTENING].
     */
    val followUp: Boolean = false,
) {
    /** The answer has been said and the microphone is open for a follow-up: the answer stays on screen, with a quiet cue. */
    val isFollowUpListening: Boolean get() = phase == VoicePhase.LISTENING && followUp && reply.isNotEmpty()
}

/**
 * Why a request came to nothing, in the replies catalogue's words ([text]), and what kind of nothing it was ([kind]).
 * The kind, not the words, decides how the screen shows it, so it works the same in every language.
 */
data class VoiceNotice(val text: String, val kind: Kind) {
    enum class Kind {
        /** Something was said but nothing was understood (`Say.Voice.mishear`): say it again. */
        MISHEAR,

        /** Nothing was said after the wake phrase or the tap (`Say.Voice.noSpeech`): say it again. */
        NO_SPEECH,

        /** Something went wrong, or voice cannot listen: not the speaker's doing. */
        FAILURE,
    }
}

/**
 * The voice loop: wake phrase → record until the speaker pauses → transcribe →
 * assistant → speak. One thread owns the microphone and the speech models; audio
 * is processed in memory and never written to disk or sent anywhere.
 *
 * [onListeningChanged] is called with true when listening starts (after the wake phrase or a tap)
 * and with false when it ends, whatever the outcome, so e.g. the TV can be turned down meanwhile. With
 * "Listen for a follow-up" on it stays true for the whole spoken conversation ([Conversation.hookOn]):
 * through the answer and every follow-up window, until it goes back to waiting for the wake phrase.
 * It is called under the phase lock, on the thread that changed the phase (the microphone thread or main), and must
 * return quickly.
 */
class VoiceController(
    private val context: Context,
    private val settings: SettingsStore,
    private val models: ModelManager,
    private val speaker: Speaker,
    private val scope: CoroutineScope,
    /** The language's wake-word, voice-detection and recogniser models (docs/ADDING-A-LANGUAGE.md §2.4). */
    private val languageModels: LanguageModels = LanguageModels.current,
    private val onListeningChanged: (Boolean) -> Unit = {},
    /** True while the language model loads; shown as "Getting ready…" while a request waits for it. */
    private val modelLoading: StateFlow<Boolean> = MutableStateFlow(false),
    /** Android's on-device recogniser, used when chosen in Settings → Voice and ready; null leaves only Moonshine. */
    private val androidSpeech: AndroidSpeech? = null,
    /** The home's names for the recogniser to expect ([SpeechHints]); read for each request. */
    private val speechHints: () -> List<String> = { emptyList() },
    /** The wake phrase as this household's own voice says it ("Teach it your voice"); null listens for the standard one only. */
    private val wakeStore: PersonalWakeStore? = null,
    /**
     * Which of the recogniser's alternatives (best first, wake phrase removed) to act on, by index; false for words
     * heard in a follow-up window. The assistant's command model decides ([dev.privateassistant.assistant.Assistant.choose]);
     * the default takes the first.
     */
    private val choose: suspend (List<Hypothesis>, addressed: Boolean) -> Int = { _, _ -> 0 },
    /** Settings → Voice → "Keep a list of what I heard"; it keeps nothing while that is off. */
    private val heardLog: HeardLog? = null,
    /** Says a whole reply, or why a spoken request came to nothing; the speaker's, or a list in tests. */
    private val sayAloud: suspend (String) -> Unit = { speaker.speak(it) },
    private val handle: suspend (String) -> AssistantReply,
) {
    /** What was heard for the request being answered, for [heardLog]. */
    private class Spoken(val transcript: Transcript, val candidates: List<Hypothesis>, val chosen: Int, val followUp: Boolean)

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    // Who writes and reads the loop's shared fields. All are @Volatile and read without a lock; only run and phase are
    // written under one (the phase lock: this controller's monitor, taken by its @Synchronized functions).
    // - run: set by start() and stop(), under the phase lock; read on main and by the microphone thread
    //   (`running`, and the end of micLoop, which leaves the screen state to a newer loop).
    // - phase: written only by setPhase, under the phase lock, from main or the microphone thread; read anywhere.
    // - listenRequested: set on main (listenNow, fail's one retry) and by an interruption (the microphone thread for a
    //   voice, main for a tap); cleared by stop() and cancel(); taken and cleared by the microphone loop.
    // - clearAt: written by scheduleClear (main, or the microphone thread through fail); read by resumeClear on main.
    // - retried, keepNotice: the one automatic retry after a mishearing. fail sets retried and its delayed retry sets
    //   keepNotice, on main; beginListening, on the microphone thread, reads both, clears keepNotice, and clears
    //   retried unless it is starting that retry.
    private val mic = MicRunner()
    @Volatile private var run: MicRunner.Run? = null
    private val running: Boolean get() = run?.current == true

    @Volatile private var phase = VoicePhase.OFF
    @Volatile private var listenRequested = false

    // Set once a spoken answer has been said and a follow-up window should open; the microphone thread opens it.
    @Volatile private var followUpRequested = false

    // Set (System.nanoTime) as soon as an answer has been said and a follow-up window will open: the microphone starts
    // recording at once, and the window is handed the audio captured from this moment on ([PreRoll]). 0: none.
    @Volatile private var followUpFence = 0L
    private val conversation = Conversation()
    @Volatile private var work: Job? = null
    private var clearJob: Job? = null
    @Volatile private var clearAt = 0L
    @Volatile private var retried = false
    @Volatile private var keepNotice = false

    // Bumped by anything that abandons the current request (cancel, a new tap, typed text, stop), so a
    // transcription finishing afterwards on the microphone thread is dropped instead of acted on.
    @Volatile private var epoch = 0

    private var listening = false

    // "Let me interrupt it": someone talking over the tablet (the voice detector the loop makes for it), the wake phrase
    // (the stricter detector the loop makes), both on the microphone thread, or a tap on the answer, stops the speech and
    // starts listening. A voice hands its audio over in [pendingInterrupt], and the loop begins listening with it: after
    // the wake phrase as after any wake phrase, after speech as in a follow-up window.
    private val strictWake = object : WakeSpotter {
        @Volatile var detector: WakeSpotter? = null
        override fun accept(samples: FloatArray): WakeHit? = detector?.accept(samples)
        override fun reset() { detector?.reset() }
    }
    private val speechOver = object : SpeechSegmenter {
        @Volatile var detector: SpeechSegmenter? = null
        override fun accept(samples: FloatArray) { detector?.accept(samples) }
        override fun flush() { detector?.flush() }
        override val speaking: Boolean get() = detector?.speaking == true
        override fun drain(): List<IntRange> = detector?.drain() ?: emptyList()
        override fun reset() { detector?.reset() }
    }
    @Volatile private var pendingInterrupt: BargeIn.Interrupt? = null
    private val interruption = Interruption(
        enabled = { settings.value.interruptEnabled },
        by = { InterruptBy.fromKey(settings.value.interruptBy) },
        bargeIn = BargeIn(BargeInBar.DEFAULT, strictWake, speechOver),
        stopSpeaking = ::stopSpeaking,
        listen = { hit ->
            pendingInterrupt = hit
            listenRequested = true
        },
    )

    // Teaching the wake phrase (Settings → Voice → Teach it your voice): while true the microphone stays on but the
    // wake phrase is not listened for, and [recordTake] gets one utterance from the same audio the detector hears.
    @Volatile private var teaching = false
    @Volatile private var take: CompletableDeferred<FloatArray?>? = null
    // A second tap on the teaching screen: the take in progress ends with what was said (TapTake).
    @Volatile private var finishTakeWanted = false
    // Teaching from where you stand (CuedTake): when the cue tone began, and the first moment after it that may be in the
    // take (System.nanoTime). Null for a take started by a tap. Set before [take], so the loop reads the pair that goes with it.
    @Volatile private var takeCue: Pair<Long, Long>? = null

    // Phase changes come from the main and microphone threads; the lock keeps the phase and the
    // listening hook's true/false calls in the same order.
    @Synchronized
    private fun setPhase(p: VoicePhase) {
        phase = p
        // Waiting for the wake phrase again (or off) ends any conversation, so the TV is always given back.
        if (p == VoicePhase.IDLE || p == VoicePhase.OFF) conversation.end()
        _state.update { it.copy(phase = p, followUp = it.followUp && p == VoicePhase.LISTENING) }
        val now = conversation.hookOn(p)
        if (now == listening) return
        listening = now
        runCatching { onListeningChanged(now) }.onFailure { Log.w(TAG, "Listening hook failed: ${it.javaClass.name}") }
    }

    /** For the microphone thread: a loop that has just been stopped or replaced must not change the phase. */
    @Synchronized
    private fun setPhaseIfCurrent(r: MicRunner.Run, p: VoicePhase): Boolean {
        if (!r.current) return false
        setPhase(p)
        return true
    }

    fun hasMicPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun missingModel(): ModelSpec? =
        languageModels.voiceModels.firstOrNull { !models.isReady(it) }

    /** Starts the microphone loop. Safe to call repeatedly; never blocks. */
    @Synchronized
    fun start() {
        if (running) return
        // These problems are shown, and listenNow says the one that stops a tap.
        val problem = when {
            !hasMicPermission() -> Say.Voice.noMic()
            missingModel() != null -> when {
                models.states.value.values.any { it is dev.privateassistant.app.models.ModelState.Downloading && it.unpacking } -> Say.Voice.gettingReady()
                models.states.value.values.any { it is dev.privateassistant.app.models.ModelState.Downloading } -> Say.Voice.downloading()
                else -> Say.Voice.needsModels()
            }
            else -> null
        }
        if (problem != null) {
            _state.update { it.copy(phase = VoicePhase.OFF, problem = problem) }
            return
        }
        _state.update { it.copy(problem = null) }
        // Whether Android's language pack is there may have changed since the last start.
        refreshAndroidSpeech()
        setPhase(VoicePhase.IDLE)
        // The previous loop, if any, has been told to stop; the new thread waits for it to let go of
        // the microphone, so the main thread never waits and only one loop ever listens.
        run = mic.start { r -> micLoop(r) }
    }

    @Synchronized
    fun stop() {
        mic.stop()
        run = null
        epoch++
        listenRequested = false
        followUpRequested = false
        followUpFence = 0L
        work?.cancel()
        speaker.stop()
        setPhase(VoicePhase.OFF)
        _state.update { it.copy(micActive = false, micSilenced = false, level = 0f) }
    }

    /** Restarts with current settings, e.g. after the wake phrase changed or a model finished downloading. */
    @Synchronized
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
                val why = _state.value.problem ?: Say.Voice.unavailable()
                _state.update { it.copy(notice = VoiceNotice(why, VoiceNotice.Kind.FAILURE)) }
                scheduleClear()
                scope.launch { speaker.speak(why) }
                return
            }
        }
        stopSpeaking()
        pendingInterrupt = null
        listenRequested = true
    }

    /** Abandons the request in hand and stops anything being said: a new request is taking over. */
    private fun stopSpeaking() {
        epoch++
        work?.cancel()
        followUpRequested = false
        followUpFence = 0L
        speaker.stop()
    }

    /**
     * A tap on the answer (or on "Stop and listen") while the tablet talks: with "Let me interrupt it" on, it stops and
     * listens at once for a new request; otherwise, or when it is not talking, it stops, as [cancel] does.
     */
    fun interrupt() {
        if (running && interruption.tap(phase == VoicePhase.SPEAKING)) {
            Log.i(TAG, "Barge-in: tapped while speaking")
            return
        }
        cancel()
    }

    /** Stops listening, thinking or talking and returns to idle. */
    fun cancel() {
        epoch++
        listenRequested = false
        followUpRequested = false
        followUpFence = 0L
        work?.cancel()
        speaker.stop()
        if (running) setPhase(VoicePhase.IDLE) else if (phase != VoicePhase.OFF) setPhase(VoicePhase.OFF)
    }

    /** Typed input goes through the same path as speech. */
    fun submitText(text: String, speak: Boolean = false) {
        if (text.isBlank()) return
        val turn = ++epoch
        work?.cancel()
        // Typed text ends a spoken conversation; it never opens the microphone itself.
        followUpRequested = false
        followUpFence = 0L
        conversation.end()
        work = scope.launch { respond(text.trim(), speak, turn = turn) }
    }

    /**
     * The alternative to act on ([choose]); the first when there is only one or choosing fails. Takes a few readings of
     * the command model, logged as a time only.
     */
    private suspend fun pick(candidates: List<Hypothesis>, addressed: Boolean): Int {
        if (candidates.size <= 1) return 0
        val started = System.nanoTime()
        val i = try {
            choose(candidates, addressed).coerceIn(0, candidates.lastIndex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Choosing an alternative failed: ${e.javaClass.name}")
            0
        }
        // Positions and time only: diagnostics must not carry what was said.
        Log.i(TAG, "Chose alternative ${i + 1} of ${candidates.size} in ${nanosToMillis(System.nanoTime() - started)} ms")
        return i
    }

    /** Keeps what was heard and what came of it, when the list is switched on. Never logged. */
    private fun remember(spoken: Spoken?, reply: AssistantReply?, endedQuietly: Boolean = false) {
        val log = heardLog ?: return
        val s = spoken ?: return
        log.add(HeardLog.entry(log.now, s.candidates, s.chosen, s.transcript.engine, s.transcript.androidError, s.followUp, reply, endedQuietly, model = s.transcript.model))
    }

    /**
     * Answers [text], heard or typed, as the request of [turn] (the [epoch] it began in). Once a newer request, Stop or
     * a tap has moved on ([epoch] changed), it leaves the phase, the screen and the follow-up window to that: it may
     * finish only after the next request is under way, and on the microphone thread putting the phase back to idle
     * dropped that request just after it was recognised, with nothing said.
     */
    private suspend fun respond(text: String, speak: Boolean, spoken: Spoken? = null, turn: Int = epoch) {
        val idlePhase = if (running) VoicePhase.IDLE else VoicePhase.OFF
        val mine = turn
        if (epoch != mine) {
            Log.i(TAG, "Turn: ended without speaking (cancelled before it was answered)")
            return
        }
        clearJob?.cancel()
        var listeningOn = false
        var queue: SpeechQueue? = null
        // What the request was doing when it was cancelled, or that it came to an end of its own: for the log line.
        var end = TurnEnd.THINKING
        try {
            _state.update { it.copy(heard = text, reply = "", done = null, notice = null, slow = false) }
            setPhase(VoicePhase.THINKING)
            val slowJob = scope.launch {
                delay(SLOW_MS)
                _state.update { it.copy(slow = true) }
            }
            val loadingJob = scope.launch { modelLoading.collect { loading -> _state.update { it.copy(preparing = loading) } } }
            val started = System.nanoTime()
            // A spoken answer may be said while it is still being written (docs/TALKER.md, "Streaming into speech"): the
            // queue goes with the request, and the answer on screen grows as each part begins to play.
            var firstAudio = 0L
            queue = if (!speak) null else speaker.answerQueue(CoroutineScope(currentCoroutineContext())) { part ->
                if (epoch == mine) {
                    if (firstAudio == 0L) {
                        firstAudio = System.nanoTime()
                        if (end != TurnEnd.ENDED) end = TurnEnd.SPEAKING
                        slowJob.cancel()
                        setPhase(VoicePhase.SPEAKING)
                    }
                    _state.update { it.copy(reply = if (it.reply.isEmpty()) part else "${it.reply} $part", slow = false) }
                }
            }
            val reply = try {
                if (queue != null) withContext(queue) { handle(text) } else handle(text)
            } catch (e: CancellationException) {
                // Stop, a tap or a new request: passed on. One thrown from below while this request is still wanted
                // is a failure like any other; passed on, the request ended with nothing said and nothing logged.
                if (!currentCoroutineContext().isActive) throw e
                Log.e(TAG, "Request failed: ${e.javaClass.name} (a cancellation nobody asked for)")
                null
            } catch (e: Exception) {
                // Only the type: an exception message can quote the request.
                Log.e(TAG, "Request failed: ${e.javaClass.name}")
                null
            } finally {
                slowJob.cancel()
                loadingJob.cancel()
                _state.update { it.copy(preparing = false) }
            }
            if (epoch != mine) {
                // Moved on while it was worked on (the request is normally cancelled then, and does not get here).
                end = TurnEnd.ENDED
                Log.i(TAG, "Turn: ended without speaking (another request took over)")
                return
            }
            if (reply == null || reply.text.isBlank()) {
                // Nothing to say is never said as nothing: the failed sentence, aloud for a spoken request.
                if (reply != null) Log.w(TAG, "Request failed: a blank reply from ${reply.route} (${reply.outcome})")
                remember(spoken, reply)
                end = TurnEnd.ENDED
                if (speak) failAloud(Say.Voice.wentWrong()) else fail(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE))
                return
            }
            val answered = System.nanoTime()
            if (conversation.endsQuietly(reply)) {
                // A follow-up the models found nothing to do for ("thanks", talk not meant for the tablet): the
                // conversation ends without a word, and nothing is left on screen.
                queue?.cancel()
                end = TurnEnd.ENDED
                Log.i(TAG, "Follow-up: closed quietly (not a request: ${reply.route}, ${reply.outcome}); conversation ended")
                remember(spoken, reply, endedQuietly = true)
                _state.update { it.copy(heard = "", reply = "", done = null, slow = false) }
                return
            }
            remember(spoken, reply)
            // A streamed answer is already on screen as far as it has been said; the rest follows as it plays.
            val streamed = queue?.saidAnything == true
            _state.update { it.copy(reply = if (streamed) it.reply else reply.text, done = VoiceDone.of(reply), slow = false) }
            if (speak) {
                end = TurnEnd.SPEAKING
                setPhase(VoicePhase.SPEAKING)
                // The rest of a streamed answer, or (nothing streamed, or a reply other than what was being said) all of it.
                val said = queue?.finish(reply.text) == true
                _state.update { it.copy(reply = reply.text) }
                if (!said) sayAloud(reply.text)
            }
            val spokeAt = System.nanoTime()
            end = TurnEnd.ENDED
            logAnswered(reply, speak, started = started, firstAudio = firstAudio, answered = answered, spokeAt = spokeAt)
            // Only once the answer has been said (the microphone is never open while the tablet talks): listen for a
            // follow-up while the answer is still on screen. The microphone starts at once, and the window gets what it
            // hears from FollowUp.ECHO_MS on, when the room's echo of the answer has died away (PreRoll), so speech that
            // starts as the window opens keeps its first word.
            if (running && settings.value.followUpEnabled && conversation.opensWindow(spoken = speak, reply = reply)) {
                followUpFence = spokeAt + millisToNanos(FollowUp.ECHO_MS)
                delay(FollowUp.ECHO_MS)
                if (phase == VoicePhase.SPEAKING && running) {
                    conversation.openWindow()
                    followUpRequested = true
                    listeningOn = true
                }
            }
        } finally {
            // Whatever ended the request (Stop, a failure, a new request), nothing more of its answer is said.
            queue?.cancel()
            // Cancelled (Stop, a tap, the wake phrase or speech over the answer, a new request): what it was doing only.
            if (end != TurnEnd.ENDED) Log.i(TAG, "Turn: cancelled while ${end.name.lowercase()}")
            // Only while this is still the request in hand: a newer one owns the phase, the screen and the window.
            if (epoch == mine) {
                if (!listeningOn) followUpFence = 0L
                // A new push-to-talk may already have moved on to listening; don't undo it. A follow-up window
                // takes over from speaking on the microphone thread.
                if (!listeningOn && (phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING)) setPhase(idlePhase)
                scheduleClear(answerClearMillis(spoken = speak, text = _state.value.reply, recommended = ::recommended))
            }
        }
    }

    /** How a request's turn ended, for its log line: cancelled while thinking or speaking, or [ENDED] of its own. */
    private enum class TurnEnd { THINKING, SPEAKING, ENDED }

    /**
     * The answered request's log line, from its System.nanoTime marks ([firstAudio] 0 when nothing was streamed).
     * Timings and lengths only: diagnostics must not carry what was said.
     */
    private fun logAnswered(reply: AssistantReply, speak: Boolean, started: Long, firstAudio: Long, answered: Long, spokeAt: Long) {
        Log.i(TAG, "Answered by ${reply.route} in ${nanosToMillis(answered - started)} ms" +
            (if (firstAudio != 0L) ", first audio after ${nanosToMillis(firstAudio - started)} ms (streamed)" else "") +
            if (speak) ", spoke ${reply.text.length} characters in ${nanosToMillis(spokeAt - answered)} ms" else "")
    }

    /**
     * A spoken request that came to nothing: [message] is shown and said, since whoever asked may be across the room
     * and not looking. Said in place of the answer; no error tone over it.
     */
    private suspend fun failAloud(message: String) {
        _state.update { it.copy(notice = VoiceNotice(message, VoiceNotice.Kind.FAILURE), slow = false, level = 0f) }
        setPhase(VoicePhase.SPEAKING)
        try {
            sayAloud(message)
        } finally {
            if (phase == VoicePhase.SPEAKING) setPhase(if (running) VoicePhase.IDLE else VoicePhase.OFF)
            scheduleClear()
        }
    }

    /** Shows why nothing happened as the request's [notice], with the error tone, instead of silently going back to idle. */
    private fun fail(notice: VoiceNotice, listenAgain: Boolean = false) {
        speaker.chime(false)
        _state.update { it.copy(notice = notice, slow = false, level = 0f) }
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

    /** [millis], or longer if Android's accessibility "time to take action" asks for it (WCAG 2.2.1). */
    private fun recommended(millis: Long): Long {
        val a11y = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java) ?: return millis
        return a11y.getRecommendedTimeoutMillis(
            millis.toInt().coerceAtLeast(0),
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS,
        ).toLong().coerceAtLeast(millis)
    }

    /** Old transcripts and answers should not linger on an always-on screen. */
    private fun scheduleClear(after: Long = recommended(CLEAR_MS)) {
        clearAt = System.currentTimeMillis() + after
        clearJob?.cancel()
        clearJob = scope.launch {
            delay(after)
            // An answer kept on screen for a follow-up stays until the window has closed.
            _state.first { !it.followUp }
            if (phase == VoicePhase.IDLE || phase == VoicePhase.OFF) _state.update { it.copy(heard = "", reply = "", done = null, notice = null) }
        }
    }

    /** Clears what is on screen when it was due to, after a follow-up window that came to nothing. */
    private fun resumeClear() = scope.launch { scheduleClear((clearAt - System.currentTimeMillis()).coerceAtLeast(0L)) }

    private fun refreshAndroidSpeech() {
        val a = androidSpeech ?: return
        scope.launch { runCatching { a.refresh() } }
    }

    /** For previews and screenshot tests only. */
    fun showForPreview(state: VoiceUiState) {
        _state.value = state
    }

    fun dismiss() {
        clearJob?.cancel()
        _state.update { it.copy(heard = "", reply = "", done = null, notice = null) }
    }

    /** Records whether Android is silencing our recording session in favour of another app. */
    private fun updateSilenced(configs: List<AudioRecordingConfiguration>, session: Int) {
        val silenced = configs.any { it.clientAudioSessionId == session && it.isClientSilenced }
        if (silenced != _state.value.micSilenced) {
            Log.i(TAG, if (silenced) "Microphone silenced by another app" else "Microphone available again")
            _state.update { it.copy(micSilenced = silenced) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun micLoop(r: MicRunner.Run) {
        var wake: WakeDetector? = null
        var strict: WakeDetector? = null
        var vad: SileroSegmenter? = null
        var overVad: SileroSegmenter? = null
        // Owned by this thread alone: it transcribes here and releases it in finally, so a released
        // recogniser can never be used by queued work.
        var transcriber: Transcriber? = null
        var record: AudioRecord? = null
        val audioManager = context.getSystemService(AudioManager::class.java)
        var silenceWatch: AudioManager.AudioRecordingCallback? = null
        try {
            val s = settings.value
            val keywords = File(context.filesDir, "keywords.txt")
            // The wake model is open-vocabulary: the phrase only has to be split into its sub-word pieces.
            val tokenizer = WakePhraseTokenizer.load(File(models.path(languageModels.wake), "bpe.model").readBytes())
            var wakePhrase = s.wakePhrase
            val tokens = tokenizer.tokenize(s.wakePhrase) ?: tokenizer.tokenize(DEFAULT_WAKE_PHRASE)!!.also {
                wakePhrase = DEFAULT_WAKE_PHRASE
                _state.update { st -> st.copy(problem = context.getString(R.string.voicecontroller_bad_wake_phrase, s.wakePhrase, DEFAULT_WAKE_PHRASE)) }
            }
            if (!r.current) return
            // The standard spelling, plus the user's own spellings and bars when the phrase was taught (a profile for
            // another phrase is deleted here). The slider moves every bar around its calibrated value.
            val personal = runCatching { wakeStore?.forPhrase(wakePhrase, tokens) }.getOrNull()
            val keywordLines = WakeKeywords.file(tokens, s.wakeSensitivity, personal)
            keywords.writeText(keywordLines)
            if (personal != null) Log.i(TAG, "Wake phrase taught: ${personal.spellings} own spellings")
            val threshold = WakeKeywords.defaultThreshold(s.wakeSensitivity, tokens.split(' ').size)
            val spotter = WakeDetector(models.path(languageModels.wake), keywords, threshold)
            wake = spotter
            // While the tablet talks: the same phrase and spellings at a stricter bar (BargeInBar), made the first time it
            // is needed (a second small spotter, about 10 MB) and fed only while the tablet talks.
            fun strictDetector() {
                if (strict != null) return
                val bar = BargeInBar.DEFAULT
                val file = File(context.filesDir, "keywords-barge-in.txt")
                file.writeText(BargeInKeywords.stricter(keywordLines, bar))
                // At the beam its bar was measured at; the wider listening beam is for the wake phrase in a quiet room.
                strict = WakeDetector(models.path(languageModels.wake), file, bar.threshold(threshold), beam = WakeKeywords.BARGE_IN_BEAM)
                    .also { strictWake.detector = it }
            }
            // While the tablet talks, interrupting by speaking: a second Silero (about 2 MB) that needs a longer stretch of
            // speech before it counts (BargeInBar.speechMinSeconds), so a cough or a clatter does not; made when first needed.
            fun speechDetector() {
                if (overVad != null) return
                overVad = SileroSegmenter(models.path(languageModels.vad), minSpeechSeconds = BargeInBar.DEFAULT.speechMinSeconds)
                    .also { speechOver.detector = it }
            }
            val idleVad = SileroSegmenter(models.path(languageModels.vad))
            vad = idleVad
            // The second look for a wake phrase the spotter missed in its blind slot (WakeCatchUp, docs/WAKE-WORD.md), with
            // the same voice detection: idle while waiting for the wake phrase, and reset by every listening turn.
            val catchUp = WakeCatchUp(idleVad, spotter::check)
            // Whether the catch-up pass has been fed since the spotter last started afresh; when not, it starts afresh too.
            var catchUpLive = false
            val session = ListeningSession(vad, noSpeechMs = NO_SPEECH_MS, maxMs = MAX_UTTERANCE_MS)
            // A follow-up window: the same voice detection, with FollowUp.WINDOW_MS to start speaking.
            val followUpSession = ListeningSession(vad, noSpeechMs = FollowUp.WINDOW_MS, maxMs = MAX_UTTERANCE_MS)
            // A take for teaching, started by a tap with a short pre-roll: the same voice detection, and short.
            val tapTake = TapTake(vad, noSpeechMs = TAKE_NO_SPEECH_MS, maxMs = TAKE_MAX_MS)
            // A take started by a cue tone (teaching from where you stand): the same voice detection and cut, the tone left out.
            val cuedTake = CuedTake(vad)
            var cued = false
            var taking: CompletableDeferred<FloatArray?>? = null
            var wasTeaching = false
            // The larger Moonshine model is used when the owner has chosen to download it (the pack's optional recogniser),
            // or another recogniser when chosen in Settings → Voice → Speech and installed (docs/SPEECH.md).
            val recogniser = languageModels.recogniser(s.offlineSpeech, models::isReady)
            Log.i(TAG, "Offline recogniser: ${recogniser.name}")
            // As Android's fallback only, it is released after five minutes unused (docs/MEMORY.md S5).
            val fallbackIdle = IdleRelease(IdleRelease.FALLBACK_RECOGNISER_MILLIS) { SystemClock.elapsedRealtime() }
            fun moonshine(): Transcriber = (transcriber ?: Transcriber(
                recogniser, models.path(recogniser.spec),
                hotwords = { Hotwords.names(speechHints(), SpeechHints.COMMAND_WORDS) },
            ).also { transcriber = it }).also { fallbackIdle.used() }
            // With Android's recogniser chosen and usable, Moonshine (100-250 MB in memory) is loaded only when it is
            // first needed as the fallback (1.4 s for Tiny, 2.3 s for Base, measured on the tablet).
            val android = androidSpeech?.takeIf { it.isAvailable() }
            val onDevice = android?.status?.value ?: OnDeviceSpeech.NOT_AVAILABLE
            val androidFirst = SpeechEngine.fromKey(s.speechEngine) == SpeechEngine.ANDROID && (onDevice.usable || onDevice == OnDeviceSpeech.CHECKING)
            if (!androidFirst) moonshine()
            val router = SpeechRouter(
                chosen = { SpeechEngine.fromKey(settings.value.speechEngine) },
                status = { android?.status?.value ?: OnDeviceSpeech.NOT_AVAILABLE },
                android = { audio -> android?.transcribe(audio, android.language, speechHints()) ?: AndroidSpeechResult.Failed(SpeechRecognizer.ERROR_CLIENT) },
                moonshine = { audio -> moonshine().transcribe(audio) },
                onAndroidFailed = { code ->
                    Log.i(TAG, "Android recognition failed (error $code); Moonshine recognises this request")
                    if (SpeechRouter.languageProblem(code)) refreshAndroidSpeech()
                },
                offlineName = { recogniser.name },
            )
            if (!r.current) return

            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // VOICE_COMMUNICATION enables the platform echo canceller, so the assistant does not hear itself or the TV as loudly.
            // Two seconds of buffer: audio keeps arriving while this thread transcribes.
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE * 2 * 2),
            )
            check(record.state == AudioRecord.STATE_INITIALIZED) { context.getString(R.string.voicecontroller_mic_unavailable) }
            val aec = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true } }.getOrNull() else null
            val ns = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(record.audioSessionId)?.also { it.enabled = true } }.getOrNull() else null
            // For the barge-in check on the tablet (docs/TESTING.md): whether Android's echo canceller is there and on, and whose.
            Log.i(TAG, "Echo canceller: available=${AcousticEchoCanceler.isAvailable()}, on=${runCatching { aec?.enabled }.getOrNull() ?: false}" +
                (aec?.let { e -> runCatching { " (${e.descriptor.implementor}: ${e.descriptor.name})" }.getOrNull() } ?: "") +
                "; noise suppressor on=${runCatching { ns?.enabled }.getOrNull() ?: false}")

            val sessionId = record.audioSessionId
            val recordingNow = java.util.concurrent.atomic.AtomicBoolean(false)
            silenceWatch = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    // While we are not recording our session is absent; keep the last answer until we record again.
                    if (r.current && recordingNow.get()) updateSilenced(configs, sessionId)
                }
            }
            audioManager.registerAudioRecordingCallback(silenceWatch, Handler(Looper.getMainLooper()))

            val pcm = ShortArray(CHUNK)
            val ring = AudioRing(WakeSeed.RING)
            var wakeSeeded = false
            // This turn began with the wake phrase (with the request, or on its own first), for its log line.
            var heardWake = false
            // The session in use, and whether it is a follow-up window (no wake phrase, no tone, closes quietly).
            var listen = session
            var inWindow = false
            // Audio from just after an answer, for the follow-up window it is about to open (FollowUp.ECHO_MS, PreRoll).
            val preRoll = PreRoll()
            var primedFor = 0L
            // Loudness after each answer until its window opens, as numbers only: how much of the tablet's own voice
            // the echo canceller leaves (docs/TESTING.md, "No lost first word").
            val echoLevels = ArrayList<Int>()
            // While the tablet talks with "Let me interrupt it" on: whether this stretch of its speech is being listened to,
            // and, after an interruption by voice, until when the end of its voice is silenced (BargeIn.clean).
            var hearingSpeech = false
            var cleanFor: BargeIn.Interrupt? = null
            var cleanUntil = 0L

            fun beginListening(seed: WakeSeed.Seed?) {
                session.begin(System.currentTimeMillis(), seed?.audio ?: FloatArray(0), seed?.wakeEnd ?: 0)
                listen = session
                inWindow = false
                wakeSeeded = seed != null
                heardWake = seed != null
                conversation.begin(enabled = settings.value.followUpEnabled)
                clearJob?.cancel()
                val notice = if (keepNotice) _state.value.notice else null
                if (!keepNotice) retried = false
                keepNotice = false
                _state.update { it.copy(heard = "", reply = "", done = null, notice = notice, slow = false, level = 0f, followUp = false) }
                if (!setPhaseIfCurrent(r, VoicePhase.LISTENING)) return
                // Someone saying the command in one go is not waiting for the tone, and it would play over their words.
                if (seed == null || !WakeSeed.stillTalking(seed)) speaker.chime(true)
            }

            // The answer has been said: listen again without the wake phrase, the answer still on screen. No tone:
            // the screen shows it is listening, and silence must end it as quietly as it began. The window starts with
            // what the microphone heard since the echo of the answer died away, so a first word said a moment early is kept.
            fun beginFollowUp() {
                val seed = if (primedFor != 0L) preRoll.take(PreRoll.MAX_SAMPLES) else FloatArray(0)
                Log.i(TAG, "Follow-up window: ${seed.size * 1000 / SAMPLE_RATE} ms of pre-roll; levels after the answer (rms x1000 per 100 ms): ${echoLevels.joinToString(",")}")
                primedFor = 0L
                followUpFence = 0L
                echoLevels.clear()
                followUpSession.begin(System.currentTimeMillis(), seed)
                listen = followUpSession
                inWindow = true
                wakeSeeded = false
                _state.update { it.copy(notice = null, level = 0f, followUp = true) }
                setPhaseIfCurrent(r, VoicePhase.LISTENING)
            }

            // Someone talked over the answer and it stopped: what they said, from its start ([seed]), is heard exactly as in
            // a follow-up window (no tone, the answer still on screen, closes quietly if nothing comes of it), as a new
            // conversation.
            fun beginAfterSpeech(seed: WakeSeed.Seed) {
                conversation.begin(enabled = settings.value.followUpEnabled)
                followUpSession.begin(System.currentTimeMillis(), seed.audio)
                listen = followUpSession
                inWindow = true
                wakeSeeded = false
                _state.update { it.copy(notice = null, level = 0f, followUp = true) }
                setPhaseIfCurrent(r, VoicePhase.LISTENING)
            }

            // Nothing came of the window: back to the wake phrase, the answer left to clear as it would have. [why] is
            // for the log only (docs/TESTING.md, "Why nothing was said"): never what was heard.
            fun closeWindow(why: String) {
                Log.i(TAG, "Follow-up: closed quietly ($why)")
                inWindow = false
                if (setPhaseIfCurrent(r, VoicePhase.IDLE)) _state.update { it.copy(level = 0f) }
                resumeClear()
            }

            while (r.current) {
                // Between turns (recognition runs on this thread): the offline recogniser, unused for five minutes while
                // Android's recogniser answers, is released; it loads again when Android next fails.
                if (transcriber != null && fallbackIdle.due() &&
                    SpeechEngine.pick(SpeechEngine.fromKey(settings.value.speechEngine), android?.status?.value ?: OnDeviceSpeech.NOT_AVAILABLE) == SpeechEngine.ANDROID
                ) {
                    runCatching { transcriber?.release() }
                    transcriber = null
                    Log.i(TAG, "Offline recogniser released after ${IdleRelease.FALLBACK_RECOGNISER_MILLIS / 60_000} minutes unused (Android's recogniser answers)")
                }
                if (listenRequested) {
                    listenRequested = false
                    val hit = pendingInterrupt
                    pendingInterrupt = null
                    if (hit != null && hit.bySpeech) beginAfterSpeech(hit.seed) else beginListening(hit?.seed)
                    // After an interruption by voice the speaker's last buffer and the room's echo of it are still arriving.
                    cleanFor = hit
                    cleanUntil = if (cleanFor != null) System.nanoTime() + millisToNanos(BargeIn.CLEAN_MS) else 0L
                }
                val fence = followUpFence
                if (fence != primedFor) {
                    // An answer has just been said (or the window it was for was given up): record from now, keep from the fence.
                    primedFor = fence
                    echoLevels.clear()
                    if (fence != 0L) preRoll.start(fence)
                }
                // The window opens once audio from after the fence has come in, so nothing older is ever heard live;
                // a microphone that delivers nothing does not hold it up for long.
                if (followUpRequested && (primedFor == 0L || preRoll.pastFence || System.nanoTime() > primedFor + FENCE_WAIT_NS)) {
                    followUpRequested = false
                    // Not if a tap, Stop or typed text has moved on meanwhile.
                    if (phase == VoicePhase.SPEAKING) beginFollowUp()
                }
                val wakeOn = settings.value.wakeWordEnabled
                val teachingNow = teaching
                if (teachingNow != wasTeaching) {
                    wasTeaching = teachingNow
                    // Nothing heard while teaching may count towards a wake afterwards.
                    wake.reset()
                    catchUpLive = false
                    ring.clear()
                    tapTake.reset()
                    cuedTake.reset()
                    if (!teachingNow) {
                        taking?.complete(null)
                        taking = null
                    }
                }
                // While the tablet talks with "Let me interrupt it" on: for someone talking over it ("By speaking") and the
                // wake phrase at the stricter bar (when it is on), never for the recogniser.
                val bargeIn = phase == VoicePhase.SPEAKING && primedFor == 0L && !teachingNow && interruption.micNeeded(speaking = true, wakeOn = wakeOn)
                if (hearingSpeech && !bargeIn) {
                    hearingSpeech = false
                    // Numbers only: how loud the tablet's own voice came back, and what was heard over it.
                    Log.i(TAG, "While speaking: ${interruption.bargeIn.summary()}")
                }
                // Also once an answer has been said and its follow-up window is about to open.
                val needMic = phase == VoicePhase.LISTENING || (phase == VoicePhase.IDLE && (wakeOn || teachingNow)) ||
                    (phase == VoicePhase.SPEAKING && primedFor != 0L) || bargeIn
                if (needMic != recordingNow.get()) {
                    if (needMic) record.startRecording() else record.stop()
                    recordingNow.set(needMic)
                    if (needMic) {
                        wake.reset()
                        catchUpLive = false
                        ring.clear()
                        updateSilenced(audioManager.activeRecordingConfigurations, sessionId)
                    }
                    _state.update { it.copy(micActive = needMic) }
                }
                if (!recordingNow.get()) {
                    Thread.sleep(IDLE_POLL_MS)
                    continue
                }
                val n = record.read(pcm, 0, pcm.size)
                val readAt = System.nanoTime()
                if (n <= 0 || !r.current) continue
                val samples = FloatArray(n) { pcm[it] / 32768f }
                // Anything but waiting for the wake phrase uses the voice detection for itself (listening resets it).
                if (phase != VoicePhase.IDLE || teachingNow) catchUpLive = false

                when (phase) {
                    // Only between an answer and its follow-up window: kept for the window, nothing else is done with it.
                    VoicePhase.SPEAKING -> if (primedFor != 0L) {
                        preRoll.write(samples, readAt)
                        if (echoLevels.size < ECHO_LEVEL_SAMPLES) echoLevels += (rms(samples) * 1000).toInt()
                    } else if (bargeIn) {
                        // The tablet is talking: only the barge-in listeners hear this, never the recogniser. Each is made
                        // the first time it is wanted (also when the choice changes while it talks).
                        if (wakeOn) strictDetector()
                        if (interruption.listensForSpeech()) speechDetector()
                        if (!hearingSpeech) {
                            hearingSpeech = true
                            interruption.speakingStarted()
                        }
                        val heardBefore = interruption.bargeIn.heard
                        if (interruption.hear(samples, wakeOn)) {
                            hearingSpeech = false
                            val hit = interruption.last
                            val levels = "rms x1000 phrase ${((hit?.phrase ?: 0f) * 1000).toInt()}, echo ${((hit?.echo ?: 0f) * 1000).toInt()}"
                            // Numbers only: how long they had been talking, how loud, against the tablet's echo.
                            Log.i(TAG, if (hit?.bySpeech == true) "Barge-in: interrupted by speech (ms ${hit.ms}, $levels); ${interruption.bargeIn.summary()}"
                                else "Barge-in: interrupted by the wake phrase ($levels); ${interruption.bargeIn.summary()}")
                        } else if (interruption.bargeIn.heard != heardBefore) {
                            Log.i(TAG, "Barge-in: wake phrase heard while speaking, not taken; ${interruption.bargeIn.summary()}")
                        }
                    }
                    VoicePhase.IDLE -> if (teachingNow) {
                        if (taking == null) take?.let { wanted ->
                            taking = wanted
                            val cue = takeCue
                            cued = cue != null
                            if (cue != null) cuedTake.start(cueStartsAt = cue.first, notBefore = cue.second) else tapTake.start(System.currentTimeMillis())
                        }
                        val current = taking
                        if (current == null) {
                            // Waiting for the tap or the cue: only the pre-roll is kept.
                            tapTake.idle(samples)
                            cuedTake.idle(samples, readAt)
                        } else {
                            _state.update { it.copy(level = loudness(samples)) }
                            val finish = finishTakeWanted
                            if (finish) finishTakeWanted = false
                            val result = if (cued) cuedTake.accept(samples, readAt) else tapTake.accept(samples, System.currentTimeMillis(), finish)
                            when (result) {
                                ListenResult.Continue -> {}
                                ListenResult.NoSpeech -> current.complete(null)
                                is ListenResult.Utterance -> current.complete(result.audio)
                            }
                            if (current.isCompleted) {
                                taking = null
                                if (take === current) take = null
                                _state.update { it.copy(level = 0f) }
                            }
                        }
                    } else {
                        ring.write(samples)
                        if (!catchUpLive) {
                            catchUp.reset()
                            catchUpLive = true
                        }
                        val hit = wake.accept(samples)
                        if (hit != null) {
                            beginListening(WakeSeed.seed(ring, hit))
                        } else {
                            catchUp.accept(samples)?.let { seed ->
                                // Counts only: how often the second look saves a wake the spotter missed.
                                Log.i(TAG, "Wake: caught by the catch-up pass (${catchUp.caught} of ${catchUp.checks} second looks so far)")
                                beginListening(seed)
                            }
                        }
                    }
                    VoicePhase.LISTENING -> {
                        _state.update { it.copy(level = loudness(samples)) }
                        val c = cleanFor
                        if (c != null && readAt >= cleanUntil) cleanFor = null
                        val input = if (c != null && readAt < cleanUntil) interruption.bargeIn.clean(samples, c) else samples
                        when (val result = listen.accept(input, System.currentTimeMillis())) {
                            ListenResult.Continue -> {}
                            // Nobody spoke in a follow-up window: it simply closes.
                            ListenResult.NoSpeech -> if (inWindow) {
                                closeWindow("no speech")
                            } else {
                                // Shown, with the error tone; not said, since nothing was asked.
                                Log.i(TAG, "Turn: ended without speaking (no request after the ${if (heardWake) "wake phrase" else "tap or retry"}; notice shown)")
                                fail(VoiceNotice(Say.Voice.noSpeech(), VoiceNotice.Kind.NO_SPEECH))
                            }
                            is ListenResult.Utterance -> {
                                // A second, softer tone: "got it, stop talking".
                                speaker.heard()
                                val window = inWindow
                                inWindow = false
                                // In a window the answer on screen gives way to "One moment…" while it is recognised.
                                val shown = _state.value
                                _state.update { if (window) it.copy(notice = null, level = 0f, heard = "") else it.copy(notice = null, level = 0f) }
                                val turn = epoch
                                if (!setPhaseIfCurrent(r, VoicePhase.THINKING)) continue
                                // Recognition runs here, on the microphone thread, never on the main thread.
                                val t = try {
                                    val started = System.nanoTime()
                                    // Android's recogniser answers on the main thread; this thread waits for it.
                                    runBlocking { router.transcribe(result.audio) }.also { t ->
                                        // Engine, counts and time only: diagnostics must not carry what was said.
                                        Log.i(TAG, "Recognised by ${t.model ?: t.engine.key} in ${nanosToMillis(System.nanoTime() - started)} ms, ${t.alternatives.size} alternatives")
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Transcription failed: ${e.javaClass.name}")
                                    Transcript("", SpeechEngine.MOONSHINE)
                                }
                                val raw = t.text
                                // Cancelled, restarted or interrupted by a tap while recognising: drop the result.
                                if (!r.current || epoch != turn || phase != VoicePhase.THINKING) {
                                    // Anything else that moved the phase on without a new epoch is a fault to look into.
                                    val why = if (!r.current) "voice restarted" else if (epoch != turn) "cancelled" else "phase ${phase.name.lowercase()}"
                                    Log.i(TAG, "Turn: dropped after recognition ($why)")
                                    continue
                                }
                                if (window) {
                                    when (val heard = FollowUp.read(raw, wakePhrase)) {
                                        // Background noise, or nothing the recogniser could make out: close quietly.
                                        FollowUp.Heard.Nothing -> {
                                            _state.update { it.copy(heard = shown.heard) }
                                            closeWindow("empty transcript")
                                        }
                                        // The wake phrase alone: an ordinary new request, with its tone.
                                        FollowUp.Heard.WakeOnly -> {
                                            Log.i(TAG, "Follow-up: only the wake phrase; listening for the request")
                                            beginListening(null)
                                            heardWake = true
                                        }
                                        is FollowUp.Heard.Request -> {
                                            if (heard.woke) conversation.begin(enabled = settings.value.followUpEnabled)
                                            conversation.heard(woke = heard.woke)
                                            // Each alternative with the wake phrase removed, as the top was.
                                            val candidates = Alternatives.requests(t.alternatives) { WakeSeed.strip(it, wakePhrase) }
                                            work = scope.launch {
                                                if (epoch != turn) {
                                                    Log.i(TAG, "Follow-up: closed quietly (cancelled before it was answered)")
                                                    return@launch
                                                }
                                                // Without the wake phrase the words may not be meant for the tablet: choosing is stricter.
                                                val i = pick(candidates, addressed = heard.woke)
                                                respond(candidates[i].text, speak = true, Spoken(t, candidates, i, followUp = true), turn = turn)
                                            }
                                        }
                                    }
                                    continue
                                }
                                val seeded = wakeSeeded
                                val text = if (seeded) WakeSeed.strip(raw, wakePhrase) else raw
                                if (seeded && raw.isNotBlank() && text.isBlank()) {
                                    // Only the wake phrase was caught; the command is still to come.
                                    Log.i(TAG, "Turn: only the wake phrase; listening for the request")
                                    wakeSeeded = false
                                    session.resume()
                                    setPhaseIfCurrent(r, VoicePhase.LISTENING)
                                    continue
                                }
                                val candidates = Alternatives.requests(t.alternatives) { if (seeded) WakeSeed.strip(it, wakePhrase) else it }
                                work = scope.launch {
                                    if (epoch != turn) {
                                        Log.i(TAG, "Turn: ended without speaking (cancelled before it was answered)")
                                        return@launch
                                    }
                                    if (text.isBlank()) {
                                        // Shown, with the error tone; then the microphone reopens once by itself.
                                        Log.i(TAG, "Turn: ended without speaking (empty transcript; notice shown)")
                                        heardLog?.let { it.add(HeardLog.nothing(it.now, t.engine, t.androidError, followUp = false, model = t.model)) }
                                        fail(VoiceNotice(Say.Voice.mishear(), VoiceNotice.Kind.MISHEAR), listenAgain = true)
                                    } else {
                                        val i = pick(candidates, addressed = true)
                                        // "You said" shows the alternative acted on.
                                        respond(candidates[i].text, speak = true, Spoken(t, candidates, i, followUp = false), turn = turn)
                                    }
                                }
                            }
                        }
                    }
                    else -> {}
                }
            }
        } catch (t: Throwable) {
            // Only the type in the log; these come from the microphone and models, never from what was said.
            Log.e(TAG, "Voice loop stopped: ${t.javaClass.name}")
            if (r.current) {
                mic.stop()
                _state.update { it.copy(problem = context.getString(R.string.voicecontroller_stopped, t.message ?: t.javaClass.simpleName)) }
                setPhase(VoicePhase.OFF)
            }
        } finally {
            // A take in progress ends with the loop (stop, restart); the teaching screen asks again.
            take?.complete(null)
            silenceWatch?.let { cb -> runCatching { audioManager.unregisterAudioRecordingCallback(cb) } }
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { wake?.release() }
            strict?.let { mine -> if (strictWake.detector === mine) strictWake.detector = null }
            runCatching { strict?.release() }
            overVad?.let { mine -> if (speechOver.detector === mine) speechOver.detector = null }
            runCatching { overVad?.release() }
            runCatching { vad?.release() }
            runCatching { transcriber?.release() }
            // A newer loop may already own the screen state.
            val replaced = run.let { it != null && it !== r && it.current }
            if (!replaced) _state.update { it.copy(micActive = false, micSilenced = false) }
        }
    }

    /**
     * Starts teaching the wake phrase: the microphone loop runs (started if it was not) but the wake phrase is
     * not listened for until [endTeaching]. False when voice cannot run (no permission or models).
     */
    fun beginTeaching(): Boolean {
        teaching = true
        if (!running) start()
        if (!running) teaching = false
        return running
    }

    /** True while teaching and the loop that records the takes is running. */
    val recordingTakes: Boolean get() = teaching && running

    fun endTeaching() {
        teaching = false
        take?.complete(null)
        take = null
    }

    /**
     * Records one take while teaching, from now (the tap) with a short pre-roll ([TapTake]) until the speaker pauses or
     * [finishTake], cut with a little room either side, as listening does. Null when nothing was said in time or
     * teaching ended. The audio stays in memory; the caller decides whether anything is kept.
     */
    suspend fun recordTake(): FloatArray? = takeFrom(null)

    /**
     * Records one take while teaching from where you stand ([CuedTake]): room sound from before [cueStartsAt], then the
     * window from [notBefore] (System.nanoTime, after the cue tone and its echo) until the speaker pauses, with nothing
     * heard in 3 s, or at 3.5 s. Cut as [recordTake]'s are; null when nothing was said or teaching ended.
     */
    suspend fun recordCuedTake(cueStartsAt: Long, notBefore: Long): FloatArray? = takeFrom(cueStartsAt to notBefore)

    private suspend fun takeFrom(cue: Pair<Long, Long>?): FloatArray? {
        if (!teaching || !running) return null
        finishTakeWanted = false
        val wanted = CompletableDeferred<FloatArray?>()
        take?.complete(null)
        takeCue = cue
        take = wanted
        return wanted.await()
    }

    /** The second tap: the take being recorded ends now with what was said ([recordTake] returns it). */
    fun finishTake() {
        if (take != null) finishTakeWanted = true
    }

    /** Ends the take being recorded, if any: [recordTake] returns null (the screen asked to say one again or skip). */
    fun cancelTake() {
        take?.complete(null)
    }

    companion object {
        private const val TAG = "Voice"

        // ---- The microphone loop

        private const val CHUNK = 1600 // 100 ms

        /** How long the loop sleeps between checks while the microphone is off. */
        private const val IDLE_POLL_MS = 40L

        /** How many 100 ms levels after an answer the follow-up window's log line gives (2 s). */
        private const val ECHO_LEVEL_SAMPLES = 20

        /** How long after the fence a follow-up window waits for audio from after it before opening anyway. */
        private const val FENCE_WAIT_NS = 700_000_000L

        // ---- Listening for a request, and takes for teaching

        private const val NO_SPEECH_MS = 6000L
        private const val MAX_UTTERANCE_MS = 15000L
        private const val TAKE_NO_SPEECH_MS = 8000L
        private const val TAKE_MAX_MS = 10_000L

        // ---- The answer on screen

        private const val SLOW_MS = 3000L
        private const val CLEAR_MS = 12_000L

        /** Reading speed allowed for an answer on screen: slow, for older readers glancing over from the hob. */
        private const val MILLIS_PER_WORD = 400L

        /**
         * How long an answer stays on the bar. A spoken one was heard, so a short one soon goes back to the
         * wake prompt (the microphone already listens again; "OK" was only ever a way to clear it early).
         * A typed one is read, so it stays longer. Either way a long answer stays long enough to read at
         * [MILLIS_PER_WORD], and [recommended] (Android's accessibility timeout) can lengthen it further.
         */
        fun answerClearMillis(spoken: Boolean, text: String = "", recommended: (Long) -> Long = { it }): Long {
            val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
            val base = if (spoken) 4_000L else CLEAR_MS
            return recommended(maxOf(base, 3_000L + words * MILLIS_PER_WORD))
        }

        // ---- Levels

        /** Speech at arm's length is roughly 0.02–0.2 RMS; this scales that range to 0–1 for the screen. */
        fun loudness(samples: FloatArray): Float = (rms(samples) * 6f).coerceIn(0f, 1f)

        // One 100 ms chunk, Float sums: only the level bar and the echo levels in the log read it, and no threshold
        // is set on it. WakeSeed and BargeIn have their own, each matching what its thresholds were measured with.
        private fun rms(samples: FloatArray): Float {
            if (samples.isEmpty()) return 0f
            var sum = 0f
            for (v in samples) sum += v * v
            return kotlin.math.sqrt(sum / samples.size)
        }
    }
}
