package dev.privateassistant.app.voice.wake

import android.content.Context
import android.util.Log
import dev.privateassistant.app.R
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.models.LanguageModels
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.app.voice.CueTones
import dev.privateassistant.app.voice.CuedRecorder
import dev.privateassistant.app.voice.Speaker
import dev.privateassistant.app.voice.VoiceController
import dev.privateassistant.core.WakePhraseTokenizer
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What "Teach it your voice" shows. */
data class TeachUi(
    val stage: Stage = Stage.INTRO,
    val prompt: String = "",
    /** "3 of 6" during the takes of the phrase. */
    val progress: String = "",
    val step: Int = 0,
    val steps: Int = 0,
    /** Why the last recording must be said again, or why teaching could not start. */
    val notice: String? = null,
    val canRedo: Boolean = false,
    val skippable: Boolean = false,
    /** The big button that starts the take ("Tap, then say “Hey computer”"). */
    val tap: String = "",
    /** A take is being recorded: from the tap until the pause or a second tap. */
    val listening: Boolean = false,
    /** 0–1 while working out how the takes sound. */
    val working: Float = 0f,
    val result: String? = null,
    val improved: Boolean = false,
    /** Teaching from where you stand: where the session is ([CuedRecorder]). Null when each take is started by a tap. */
    val away: CuedRecorder.Phase? = null,
    /** During the countdown: the seconds left to walk to where they usually stand. */
    val secondsLeft: Int = 0,
    /** On the result after teaching from where you stand: of the [asked] takes of the phrase, how many had speech in them. */
    val heard: Int = 0,
    val asked: Int = 0,
) {
    enum class Stage { INTRO, RECORDING, WORKING, RESULT }
}

/**
 * Settings → Voice → Teach it your voice. Records the takes through the voice loop's own microphone and voice
 * detection ([VoiceController.recordTake] after a tap, [VoiceController.recordCuedTake] after a cue tone when teaching
 * from where you stand, so the takes sound exactly like what the detector hears), works out the personal spellings and
 * bars with the wake model ([WakeTraining.analyse]) and saves them; the voice loop then listens with them. Audio stays
 * in memory unless [SettingsStore]'s keepWakeRecordings is on, and then only in Android's no-backup folder ([store]),
 * deleted by [deleteRecordings] or [reset].
 */
class WakeTeacher(
    private val context: Context,
    private val settings: SettingsStore,
    private val models: ModelManager,
    private val voice: VoiceController,
    /** Its natural voice makes the carrier sentences ([WakeCarriers]), and says the hints when teaching from afar. */
    private val speaker: Speaker,
    private val scope: CoroutineScope,
    /** In Android's no-backup folder (AppGraph), shared with the voice loop that listens with it. */
    private val store: PersonalWakeStore,
    /** The language's wake-word model, whose tokens the taught phrase is spelled in. */
    private val languageModels: LanguageModels = LanguageModels.current,
    /** The countdown's ticks and the cue before each take, when teaching from where you stand. */
    private val tones: CueTones = CueTones(),
) {
    private val _ui = MutableStateFlow(TeachUi())
    val ui: StateFlow<TeachUi> = _ui.asStateFlow()

    private val _profile = MutableStateFlow<PersonalWake?>(null)

    /** The saved profile for the current wake phrase, null when it listens for the standard spelling only. */
    val profile: StateFlow<PersonalWake?> = _profile.asStateFlow()

    private val _hasRecordings = MutableStateFlow(false)
    val hasRecordings: StateFlow<Boolean> = _hasRecordings.asStateFlow()

    private val _handsFree = MutableStateFlow(true)

    /**
     * How the takes are recorded: true (the default) from where the owner usually stands, one tap on Start and a cue
     * tone before each take ([CuedRecorder]); false at the tablet, a tap before each one (TapTake). Takes from across the
     * kitchen are the ones that sound like the phrase in use.
     */
    val handsFree: StateFlow<Boolean> = _handsFree.asStateFlow()

    fun chooseHandsFree(on: Boolean) {
        if (job?.isActive != true) _handsFree.value = on
    }

    init {
        refresh()
    }

    private var job: Job? = null
    private var flow: TeachFlow? = null
    @Volatile private var action: Action? = null

    // The hands-free session while it runs: a tap anywhere pauses it.
    @Volatile private var recorder: CuedRecorder? = null

    // Wakes the flow waiting for a tap: a tap on the big button, or Redo or Skip before any take was started.
    private val taps = Channel<Unit>(Channel.CONFLATED)

    private enum class Action { REDO, SKIP }

    private enum class Ended { DONE, STOPPED, VOICE_STOPPED }

    fun refresh() {
        _profile.value = store.load()?.takeIf { it.phrase == settings.value.wakePhrase }
        _hasRecordings.value = store.hasRecordings
    }

    fun start() {
        if (job?.isActive == true) return
        val phrase = settings.value.wakePhrase
        val away = _handsFree.value
        job = scope.launch {
            if (!voice.beginTeaching()) {
                _ui.value = TeachUi(notice = voice.state.value.problem ?: Say.Voice.unavailable())
                return@launch
            }
            val f = TeachFlow(phrase, if (away) WakeTraining.TAKES_HANDS_FREE else WakeTraining.TAKES).also { flow = it }
            var notice: String? = null
            // For the clips that must not be the phrase ("Computer", the sentence, talk): the wake model as a recogniser,
            // loaded at the first of them (about 20 MB) and released before the analysis loads its own.
            var checker: Pair<SherpaWakeModel, String>? = null
            suspend fun heardAsPhrase(audio: FloatArray): Boolean = withContext(Dispatchers.Default) {
                runCatching {
                    val c = checker ?: run {
                        val dir = models.path(languageModels.wake)
                        val tokens = WakePhraseTokenizer.load(File(dir, "bpe.model").readBytes()).tokenize(phrase) ?: return@runCatching false
                        (SherpaWakeModel(dir, File(context.cacheDir, "wake")) to tokens).also { checker = it }
                    }
                    WakeTraining.heardAsPhrase(c.first, audio, c.second)
                }.getOrDefault(false)
            }
            fun stoppedByVoice() {
                // The voice loop stopped (switched off, or the microphone failed): nothing more can be recorded.
                _ui.value = TeachUi(notice = voice.state.value.problem ?: context.getString(R.string.waketeacher_stopped))
            }
            try {
                if (away) {
                    val asPhrase: suspend (FloatArray) -> Boolean = { audio ->
                        heardAsPhrase(audio).also {
                            // Counts only: how often a clip meant to be something else was the phrase.
                            if (it) Log.i(TAG, "Teaching hands-free: a clip for step ${f.steps.indexOf(f.current) + 1} sounded like the phrase; asked again")
                        }
                    }
                    when (fromWhereYouStand(f, asPhrase)) {
                        Ended.DONE -> {}
                        Ended.STOPPED -> {
                            _ui.value = TeachUi()
                            return@launch
                        }
                        Ended.VOICE_STOPPED -> {
                            stoppedByVoice()
                            return@launch
                        }
                    }
                } else {
                    while (!f.done) {
                        // Each take starts with a tap (TapTake): nothing is recorded while the owner reads the prompt.
                        // A tap left over from Redo or Skip during the last take is not a tap for this one.
                        taps.tryReceive()
                        publish(f, notice)
                        taps.receive()
                        val audio = if (action == null) {
                            publish(f, null, listening = true)
                            voice.recordTake()
                        } else {
                            null
                        }
                        if (audio == null && action == null && !voice.recordingTakes) {
                            stoppedByVoice()
                            return@launch
                        }
                        when (action) {
                            Action.REDO -> { f.redoLast(); notice = null }
                            Action.SKIP -> { f.skip(); notice = null }
                            null -> {
                                val asPhrase = audio != null && f.wantsOtherThanPhrase && heardAsPhrase(audio)
                                // Counts only: how often a clip meant to be something else was the phrase.
                                if (asPhrase) Log.i(TAG, "Teaching: a clip for step ${f.steps.indexOf(f.current) + 1} sounded like the phrase; asked again")
                                notice = f.record(audio, asPhrase)
                            }
                        }
                        action = null
                    }
                }
            } finally {
                voice.endTeaching()
                flow = null
                checker?.first?.release()
            }
            // Both ways end here, with the same lists: scoring cannot tell how a take was started.
            analyse(phrase, f.takes(), f.others(), heard = if (away) f.takesHeard to f.takesWanted else null)
        }
    }

    /**
     * Teaching from where you stand: [CuedRecorder] runs [f]'s steps hands-free through [CuedTeachScript], recording with
     * [VoiceController.recordCuedTake] (the same microphone, echo canceller and voice detection as a tap's take).
     */
    private suspend fun fromWhereYouStand(f: TeachFlow, heardAsPhrase: suspend (FloatArray) -> Boolean): Ended {
        var voiceStopped = false
        lateinit var session: CuedRecorder
        val cues = object : CuedRecorder.Cues {
            override suspend fun tick() = tones.tick()

            override suspend fun cue() = tones.cue()

            override suspend fun record(cueStartsAt: Long, notBefore: Long): FloatArray? {
                val audio = try {
                    voice.recordCuedTake(cueStartsAt, notBefore)
                } catch (e: CancellationException) {
                    // Paused or stopped: the take in progress is dropped.
                    voice.cancelTake()
                    throw e
                }
                if (audio == null && !voice.recordingTakes) {
                    voiceStopped = true
                    session.stop()
                }
                return audio
            }

            override suspend fun hint(text: String) {
                try {
                    speaker.speak(text)
                } catch (e: CancellationException) {
                    speaker.stop()
                    throw e
                }
            }
        }
        session = CuedRecorder(cues, onState = { publishAway(f, it) })
        recorder = session
        val summary = try {
            session.run(CuedTeachScript(f, heardAsPhrase))
        } finally {
            recorder = null
        }
        // Counts only: how many takes had speech in them, and how many steps were given up.
        Log.i(TAG, "Teaching hands-free: ${f.takesHeard} of ${f.takesWanted} takes heard, ${summary.givenUp} steps given up${if (summary.stopped) ", stopped" else ""}")
        return when {
            voiceStopped -> Ended.VOICE_STOPPED
            summary.stopped -> Ended.STOPPED
            else -> {
                // They are across the room: it says that it is over, as well as showing it.
                speaker.speak(Say.Teach.allDone())
                Ended.DONE
            }
        }
    }

    private fun publishAway(f: TeachFlow, s: CuedRecorder.State) {
        if (s.phase == CuedRecorder.Phase.DONE || s.phase == CuedRecorder.Phase.STOPPED) return
        val step = f.current ?: return
        _ui.value = TeachUi(
            stage = TeachUi.Stage.RECORDING,
            prompt = step.prompt,
            progress = f.progress,
            step = f.steps.indexOf(step) + 1,
            steps = f.steps.size,
            notice = s.notice,
            listening = s.phase == CuedRecorder.Phase.LISTENING,
            away = s.phase,
            secondsLeft = s.secondsLeft,
        )
    }

    private fun publish(f: TeachFlow, notice: String?, listening: Boolean = false) {
        val step = f.current ?: return
        _ui.value = TeachUi(
            stage = TeachUi.Stage.RECORDING,
            prompt = step.prompt,
            progress = f.progress,
            step = f.steps.indexOf(step) + 1,
            steps = f.steps.size,
            notice = notice,
            canRedo = f.canRedo,
            skippable = step.skippable,
            tap = step.tap,
            listening = listening,
        )
    }

    /**
     * The big button: the first tap starts the take, a second one while it records ends it with what was said. From
     * where you stand, a tap anywhere on the screen: it pauses the session.
     */
    fun tap() {
        val session = recorder
        if (session != null) session.tap() else if (_ui.value.listening) voice.finishTake() else taps.trySend(Unit)
    }

    /** From where you stand, after a pause: it counts down again, then asks for the take it was on. */
    fun resume() {
        recorder?.resume()
    }

    /** Says the previous recording again. */
    fun redo() {
        action = Action.REDO
        voice.cancelTake()
        taps.trySend(Unit)
    }

    fun skip() {
        action = Action.SKIP
        voice.cancelTake()
        taps.trySend(Unit)
    }

    /** Stops teaching without changing anything. */
    fun cancel() {
        recorder?.stop()
        job?.cancel()
        job = null
        voice.endTeaching()
        _ui.value = TeachUi()
    }

    /** Back from the result to the page. */
    fun close() {
        if (_ui.value.stage == TeachUi.Stage.RESULT) _ui.value = TeachUi()
    }

    /** [heard]: from where you stand, how many takes of the phrase had speech in them, of how many asked for. */
    private suspend fun analyse(phrase: String, newTakes: List<FloatArray>, newOthers: List<FloatArray>, heard: Pair<Int, Int>? = null) {
        _ui.value = TeachUi(stage = TeachUi.Stage.WORKING)
        val keep = settings.value.keepWakeRecordings
        // With recordings kept, earlier sessions count too (also one that made no profile): teaching it again adds to
        // what it knows.
        val earlier = keep && withContext(Dispatchers.IO) { store.recordingsPhrase() } == phrase
        val (oldTakes, oldOthers) = if (earlier) withContext(Dispatchers.IO) { store.recordings() } else emptyList<FloatArray>() to emptyList()
        val takes = (oldTakes + newTakes).takeLast(MAX_TAKES)
        val others = (oldOthers + newOthers).takeLast(MAX_OTHERS)
        // The tablet's own voice saying the phrase's last word in ordinary sentences: negatives the user need not say.
        val carriers = try {
            WakeCarriers.sentences(phrase).flatMap { text ->
                listOf(0.9f, 1.1f).mapNotNull { speed -> speaker.synthesize(text, speed)?.let { (audio, rate) -> WakeCarriers.resample(audio, rate) } }
            }
        } finally {
            // The bundled voice, when it was only borrowed for these examples (a tablet voice answers), is not kept.
            withContext(NonCancellable) { speaker.releaseBorrowedVoice() }
        }
        val outcome = withContext(Dispatchers.Default) {
            val dir = models.path(languageModels.wake)
            val tokens = WakePhraseTokenizer.load(File(dir, "bpe.model").readBytes()).tokenize(phrase)
                ?: return@withContext null
            val model = SherpaWakeModel(dir, File(context.cacheDir, "wake"))
            try {
                val started = System.nanoTime()
                WakeTraining.analyse(model, phrase, tokens, takes, others + carriers, System.currentTimeMillis()) { done ->
                    _ui.update { it.copy(working = done) }
                }.also {
                    // Counts and time only, never audio or what was said.
                    Log.i(TAG, "Taught: ${it.caught} of ${it.takes} caught, ${it.profile?.spellings ?: 0} spellings, ${(System.nanoTime() - started) / 1_000_000} ms")
                    // Stage by stage, so a low count shows where the takes were lost; and how many were kept from before.
                    Log.i(TAG, "Taught stages: ${it.stages.summary()}; ${oldTakes.size} takes and ${oldOthers.size} other clips from before, ${carriers.size} carriers")
                }
            } finally {
                model.release()
            }
        }
        if (outcome == null) {
            _ui.value = TeachUi(stage = TeachUi.Stage.RESULT, result = context.getString(R.string.waketeacher_bad_phrase, phrase))
            return
        }
        withContext(Dispatchers.IO) {
            outcome.profile?.let { store.save(it) }
            // Kept whether or not a profile came of it: a poor result can then be added to, and looked into.
            if (keep) store.keepRecordings(phrase, takes, others) else store.deleteRecordings()
        }
        refresh()
        if (outcome.profile != null) voice.restart()
        _ui.value = TeachUi(
            stage = TeachUi.Stage.RESULT,
            result = outcome.message,
            improved = outcome.profile != null,
            heard = heard?.first ?: 0,
            asked = heard?.second ?: 0,
        )
    }

    /** "Reset to standard": the personal spellings and any recordings are deleted. */
    fun reset() {
        store.reset()
        refresh()
        voice.restart()
    }

    /** Deletes the recordings; what was learnt from them stays. */
    fun deleteRecordings() {
        store.deleteRecordings()
        refresh()
    }

    /** For previews and screenshot tests only. */
    fun showForPreview(ui: TeachUi, profile: PersonalWake? = null, recordings: Boolean = false, handsFree: Boolean = true) {
        _ui.value = ui
        _profile.value = profile
        _hasRecordings.value = recordings
        _handsFree.value = handsFree
    }

    private companion object {
        const val TAG = "WakeTeach"
        const val MAX_TAKES = 18
        const val MAX_OTHERS = 9
    }
}
