package dev.privateassistant.app.voice

import dev.privateassistant.app.voice.pipeline.CuedTake
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * [CuedRecorder.Cues] for the JVM tests, on the test's virtual clock ([now], in ms): a 150 ms cue tone, a take that
 * takes [listenMs] and gives the next of [takes] (null: the voice detection heard nothing), a hint that takes 1.5 s.
 * [log] says what was done, in order; "record 300" is a take whose window opened 300 ms after the cue started.
 */
internal class FakeCues(takes: List<FloatArray?>, private val now: () -> Long, private val listenMs: Long = 2_000) : CuedRecorder.Cues {
    private val pending = ArrayDeque(takes)
    val log = mutableListOf<String>()
    var cancelledTakes = 0
        private set

    override suspend fun tick() {
        log += "tick"
    }

    override suspend fun cue(): CuedTake.Cue {
        val at = now()
        delay(150)
        log += "cue"
        return CuedTake.Cue(startsAt = at * MS, endsAt = (at + 150) * MS)
    }

    override suspend fun record(cueStartsAt: Long, notBefore: Long): FloatArray? {
        log += "record ${(notBefore - cueStartsAt) / MS}"
        try {
            delay(listenMs)
        } catch (e: CancellationException) {
            cancelledTakes++
            throw e
        }
        return pending.removeFirst()
    }

    override suspend fun hint(text: String) {
        log += "hint $text"
        delay(1_500)
    }

    private companion object {
        const val MS = 1_000_000L
    }
}

/** [count] prompts; nothing heard is asked for again with [why]; every recording is kept as given, in [received]. */
internal class FakeScript(private val count: Int, private val why: String = "I didn't hear anything.") : CuedRecorder.Script {
    val received = mutableListOf<FloatArray>()
    var givenUp = 0
        private set
    private var done = 0
    override val hasNext: Boolean get() = done < count

    override suspend fun take(audio: FloatArray?): String? {
        if (audio == null) return why
        received += audio
        done++
        return null
    }

    override fun giveUp() {
        givenUp++
        done++
    }
}
