package dev.privateassistant.app.drivers

import dev.privateassistant.core.Playback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * What the play/pause buttons show right after a tap: the state the tap should lead to, until the TV's next reading
 * changes ([reported]) or [holdMillis] pass without one (the TV ignored the key, so its real state shows again). One
 * for the whole app, so the Home card and the remote panel agree.
 */
class PlaybackGuess(private val scope: CoroutineScope, reported: Flow<Playback?>, private val holdMillis: Long = HOLD_MILLIS) {
    private val _guess = MutableStateFlow<Playback?>(null)
    val guess: StateFlow<Playback?> = _guess.asStateFlow()
    private var timer: Job? = null

    init {
        scope.launch { reported.distinctUntilChanged().drop(1).collect { clear() } }
    }

    /** A tap sent the key that should lead to [playback]; null (the toggle) guesses nothing. */
    fun expect(playback: Playback?) {
        timer?.cancel()
        _guess.value = playback
        if (playback != null) timer = scope.launch {
            delay(holdMillis)
            _guess.value = null
        }
    }

    /** The state to show, given what the TV last reported. */
    fun shown(reported: Playback?): Playback? = _guess.value ?: reported

    private fun clear() {
        timer?.cancel()
        _guess.value = null
    }

    companion object {
        /** A little over a poll and a read. */
        const val HOLD_MILLIS = 4_000L
    }
}
