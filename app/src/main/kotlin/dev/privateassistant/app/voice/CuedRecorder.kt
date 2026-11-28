package dev.privateassistant.app.voice

import dev.privateassistant.app.voice.pipeline.CuedTake
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * Recording a series of takes hands-free, from across the room: one tap on Start, then
 *
 * 1. a **countdown** of [Timing.countdown] seconds with a soft tick each second, to walk to where they usually stand;
 * 2. for each take, a short distinct **cue** tone, then a **listening window** that opens [Timing.guardMs] after the
 *    tone has finished ([CuedTake]: the tone and its echo are never in the take) and ends at the pause;
 * 3. a **pause** of [Timing.betweenMs], then the next take.
 *
 * A take with nothing in it (or one the [Script] turns down) is asked for once more after a [Cues.hint], then given up.
 * [tap] (anywhere on the screen) pauses at once: the take in progress is dropped, and [resume] counts down again
 * before asking for it. [stop] ends the session.
 *
 * Nothing here knows what is being recorded: the [Script] says what each take is for and judges it, and [Cues] plays
 * the sounds and records. "Teach it your voice" uses it (WakeTeacher, CuedTeachScript), and so can any screen that
 * records spoken samples. Runs on any dispatcher; the JVM tests run it on virtual time.
 */
class CuedRecorder(
    private val cues: Cues,
    private val timing: Timing = Timing(),
    /** Every change of [state], at once and in order, on the session's own coroutine. */
    private val onState: (State) -> Unit = {},
) {
    interface Cues {
        /** A soft tick, one each second of the countdown. */
        suspend fun tick()

        /** Plays the cue tone; returns once it has played, with when it began and when it ended. */
        suspend fun cue(): CuedTake.Cue

        /**
         * One take: room sound from before [cueStartsAt], then the window from [notBefore] (both System.nanoTime).
         * Null when the voice detection heard no speech. Cancelled when the session is paused or stopped.
         */
        suspend fun record(cueStartsAt: Long, notBefore: Long): FloatArray?

        /** Says why the take is asked for again, from across the room. */
        suspend fun hint(text: String)
    }

    /** What the takes are: the current one's prompt, and what is made of each recording. */
    interface Script {
        /** False once every take has been kept or given up. */
        val hasNext: Boolean

        /** The current take's recording (null: nothing heard). Null when it is kept and the script has moved on, else why it is asked for again. */
        suspend fun take(audio: FloatArray?): String?

        /** The current take was asked for again and still not kept: the script moves on without it. */
        fun giveUp()
    }

    /**
     * [countdown] in seconds; [guardMs] between the end of the cue tone and the window, for its echo in the room and the
     * microphone's own delay; [betweenMs] from one take to the next cue.
     */
    data class Timing(val countdown: Int = 8, val guardMs: Long = 150, val betweenMs: Long = 1_200)

    enum class Phase { READY, COUNTDOWN, CUE, LISTENING, HINT, BETWEEN, PAUSED, STOPPED, DONE }

    /** [notice]: why the current take is asked for again; [retry]: it is that second asking. */
    data class State(val phase: Phase = Phase.READY, val secondsLeft: Int = 0, val notice: String? = null, val retry: Boolean = false)

    /** [kept] takes the script took, [givenUp] after their second asking; [stopped] before the end. */
    data class Summary(val kept: Int, val givenUp: Int, val stopped: Boolean)

    private enum class Control { RUN, PAUSED, STOPPED }

    private val control = MutableStateFlow(Control.RUN)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** A tap anywhere: pauses a running session. While paused it does nothing; [resume] and [stop] are buttons. */
    fun tap() = pause()

    fun pause() {
        control.compareAndSet(Control.RUN, Control.PAUSED)
    }

    fun resume() {
        control.compareAndSet(Control.PAUSED, Control.RUN)
    }

    fun stop() {
        control.value = Control.STOPPED
    }

    suspend fun run(script: Script): Summary {
        var kept = 0
        var givenUp = 0
        var countdown = true
        var notice: String? = null
        var retry = false

        // After a pause: false when stopped, else the countdown starts again (they walked to the tablet to tap).
        suspend fun paused(): Boolean {
            if (control.value == Control.PAUSED) set(State(Phase.PAUSED, notice = notice, retry = retry))
            val c = control.first { it != Control.PAUSED }
            countdown = true
            return c == Control.RUN
        }

        while (script.hasNext) {
            if (control.value == Control.STOPPED) break
            val heard = interruptible {
                if (countdown) {
                    for (s in timing.countdown downTo 1) {
                        set(State(Phase.COUNTDOWN, secondsLeft = s, notice = notice, retry = retry))
                        coroutineScope {
                            launch { cues.tick() }
                            delay(1_000)
                        }
                    }
                    countdown = false
                }
                set(State(Phase.CUE, notice = notice, retry = retry))
                val cue = cues.cue()
                set(State(Phase.LISTENING, notice = notice, retry = retry))
                cues.record(cue.startsAt, cue.endsAt + timing.guardMs * 1_000_000L)
            }
            if (heard == null) {
                if (paused()) continue else break
            }
            if (control.value == Control.STOPPED) break
            val why = script.take(heard.value)
            when {
                why == null -> {
                    kept++
                    notice = null
                    retry = false
                }
                !retry -> {
                    notice = why
                    retry = true
                    if (interruptible { set(State(Phase.HINT, notice = why, retry = true)); cues.hint(why) } == null) {
                        if (paused()) continue else break
                    }
                }
                else -> {
                    script.giveUp()
                    givenUp++
                    notice = null
                    retry = false
                }
            }
            if (script.hasNext && interruptible { set(State(Phase.BETWEEN, notice = notice, retry = retry)); delay(timing.betweenMs) } == null) {
                if (!paused()) break
            }
        }
        val stopped = script.hasNext
        set(State(if (stopped) Phase.STOPPED else Phase.DONE))
        return Summary(kept, givenUp, stopped)
    }

    private class Done<T>(val value: T)

    /** Runs [block] unless or until the session is paused or stopped; null when it was. */
    private suspend fun <T> interruptible(block: suspend () -> T): Done<T>? = coroutineScope {
        if (control.value != Control.RUN) return@coroutineScope null
        val work = async { block() }
        val interrupted = async { control.first { it != Control.RUN } }
        select<Done<T>?> {
            work.onAwait { interrupted.cancel(); Done(it) }
            interrupted.onAwait { work.cancel(); null }
        }
    }

    private fun set(s: State) {
        _state.value = s
        onState(s)
    }
}
