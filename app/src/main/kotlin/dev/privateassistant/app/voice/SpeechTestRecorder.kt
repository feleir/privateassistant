package dev.privateassistant.app.voice

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What "Record a speech test" shows. */
data class SpeechTestUi(
    val stage: Stage = Stage.INTRO,
    /** The command to say now. */
    val prompt: String = "",
    /** 1-based position of [prompt] among [total]. */
    val step: Int = 0,
    val total: Int = 0,
    /** A take is being recorded: from the tap until the pause or a second tap. */
    val listening: Boolean = false,
    /** Nothing was heard on the last take, so it is asked again. */
    val nothingHeard: Boolean = false,
    /** Why recording could not start or stopped. */
    val problem: String? = null,
    /** Takes saved, shown at the end. */
    val saved: Int = 0,
) {
    enum class Stage { INTRO, RECORDING, DONE }
}

/**
 * Settings → Tablet & privacy → Advanced → Record a speech test: the owner reads [SpeechTestPrompts] aloud, one at a
 * time, tap then say, as in "Teach it your voice" (the same microphone and voice detection,
 * [VoiceController.recordTake], so a take sounds exactly like a request). Each take is saved at once in [store]
 * (no_backup), so stopping halfway keeps what was said. Nothing is sent anywhere; SpeechBenchmark runs every
 * recogniser on the takes (`-e voices owner`, docs/TESTING.md).
 */
class SpeechTestRecorder(
    private val voice: VoiceController,
    private val store: SpeechTestStore,
    private val scope: CoroutineScope,
    /** The prompts for this home, built when recording starts (the home may have changed since). */
    private val prompts: () -> List<String>,
) {
    private val _ui = MutableStateFlow(SpeechTestUi())
    val ui: StateFlow<SpeechTestUi> = _ui.asStateFlow()

    private val _saved = MutableStateFlow(0)

    /** How many takes are kept on the tablet. */
    val saved: StateFlow<Int> = _saved.asStateFlow()

    private var job: Job? = null
    private val taps = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var action: Action? = null

    private enum class Action { REDO, SKIP }

    fun refresh() {
        scope.launch(Dispatchers.IO) { _saved.value = store.count }
    }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            val list = prompts()
            if (!voice.beginTeaching()) {
                _ui.value = SpeechTestUi(problem = voice.state.value.problem ?: dev.privateassistant.core.i18n.Say.Voice.unavailable())
                return@launch
            }
            var i = 0
            var nothing = false
            try {
                while (i < list.size) {
                    taps.tryReceive()
                    _ui.value = SpeechTestUi(SpeechTestUi.Stage.RECORDING, list[i], i + 1, list.size, nothingHeard = nothing)
                    taps.receive()
                    val audio = if (action == null) {
                        _ui.value = _ui.value.copy(listening = true, nothingHeard = false)
                        voice.recordTake()
                    } else {
                        null
                    }
                    if (audio == null && action == null && !voice.recordingTakes) {
                        _ui.value = SpeechTestUi(problem = voice.state.value.problem ?: dev.privateassistant.core.i18n.Say.Voice.unavailable())
                        return@launch
                    }
                    when (action) {
                        Action.REDO -> i = maxOf(0, i - 1)
                        Action.SKIP -> i++
                        null -> if (audio == null) {
                            nothing = true
                            continue
                        } else {
                            withContext(Dispatchers.IO) { store.save(i, list[i], audio) }
                            // Counts and length only: what was said stays in the file.
                            Log.i(TAG, "Speech test: take ${i + 1} of ${list.size} kept, ${audio.size * 1000 / dev.privateassistant.app.voice.pipeline.SAMPLE_RATE} ms")
                            i++
                        }
                    }
                    nothing = false
                    action = null
                }
            } finally {
                voice.endTeaching()
                action = null
            }
            val count = withContext(Dispatchers.IO) { store.count }
            _saved.value = count
            _ui.value = SpeechTestUi(SpeechTestUi.Stage.DONE, saved = count)
        }
    }

    /** The big button: the first tap starts the take, a second one while it records ends it. */
    fun tap() {
        if (_ui.value.listening) voice.finishTake() else taps.trySend(Unit)
    }

    /** Back to the previous command, to say it again. */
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

    /** Stops; the takes said so far are kept. */
    fun stop() {
        job?.cancel()
        job = null
        voice.endTeaching()
        _ui.value = SpeechTestUi()
        refresh()
    }

    fun close() {
        if (_ui.value.stage == SpeechTestUi.Stage.DONE) _ui.value = SpeechTestUi()
    }

    fun deleteAll() {
        scope.launch(Dispatchers.IO) {
            store.deleteAll()
            _saved.value = 0
        }
    }

    /** For previews and screenshot tests only. */
    fun showForPreview(ui: SpeechTestUi, saved: Int = 0) {
        _ui.value = ui
        _saved.value = saved
    }

    private companion object {
        const val TAG = "SpeechTest"
    }
}
