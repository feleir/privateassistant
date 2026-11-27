package dev.privateassistant.samsungtv

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** What UPnP RenderingControl reports: the volume on the TV's 0..100 scale and whether it is muted. */
data class SoundReading(val volume: Int, val muted: Boolean)

/**
 * Whether UPnP's reading moves when the remote's keys are pressed. With a soundbar on ARC the keys go to the
 * soundbar, and a TV may report either the soundbar's level or its own unused speaker's. Null until seen.
 */
data class SoundTracking(val volumeFollowsKeys: Boolean? = null, val muteFollowsKeys: Boolean? = null)

/** What to show and decide on: [volume] 0..1, null where the reading is not what the room hears (or unknown). */
data class SoundShown(val volume: Float?, val muted: Boolean?)

object SoundRules {
    /**
     * Whether a reading that went from [before] to [after] across [steps] key presses followed them. Null when the
     * keys could not have moved it (no steps, or already at the end they push towards).
     */
    fun followed(before: Int, after: Int, steps: Int): Boolean? = when {
        steps == 0 -> null
        steps > 0 && before >= RenderingControl.MAX_VOLUME -> null
        steps < 0 && before <= 0 -> null
        steps > 0 -> after > before
        else -> after < before
    }

    /** The reading, without the parts that were seen not to follow the keys. */
    fun shown(reading: SoundReading?, tracking: SoundTracking): SoundShown = SoundShown(
        volume = reading?.volume?.takeIf { tracking.volumeFollowsKeys != false }?.let { it.toFloat() / RenderingControl.MAX_VOLUME },
        muted = reading?.muted?.takeIf { tracking.muteFollowsKeys != false },
    )
}

/**
 * The Samsung TV's sound: keys over the remote channel ([SamsungTvRemote]), the reading over UPnP
 * ([RenderingControl]). After each key burst the reading is taken again, which shows whether UPnP sees what the keys
 * change ([tracking]); [onTracking] is called when that is learnt, to keep it across restarts.
 */
class SamsungSound(
    private val remote: SamsungTvRemote,
    private val upnp: RenderingControl,
    tracking: SoundTracking = SoundTracking(),
    private val onTracking: (SoundTracking) -> Unit = {},
    /** How long after the last key the TV's reading is taken again. */
    private val settleMillis: Long = 700,
) {
    private val _reading = MutableStateFlow<SoundReading?>(null)
    private val _reachable = MutableStateFlow(false)
    private val _allowed = MutableStateFlow(true)
    private val _tracking = MutableStateFlow(tracking)
    private val commands = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** The latest reading; null while the TV does not answer. */
    val reading: StateFlow<SoundReading?> = _reading.asStateFlow()

    /** The last UPnP read worked. */
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    /** False after the TV refused the token (it asks again on screen): pair again. */
    val allowed: StateFlow<Boolean> = _allowed.asStateFlow()

    val tracking: StateFlow<SoundTracking> = _tracking.asStateFlow()

    val host: String get() = remote.host

    /** Reads volume and mute. Never throws: a TV that does not answer is [reachable] false. */
    suspend fun refresh(): SoundReading? {
        val reading = try {
            SoundReading(upnp.volume(), upnp.muted())
        } catch (e: SamsungTvException) {
            null
        }
        _reading.value = reading
        _reachable.value = reading != null
        return reading
    }

    /** [steps] presses of volume up (positive) or down (negative), then a fresh reading. */
    suspend fun adjust(steps: Int) {
        if (steps == 0) return
        commands.withLock {
            val before = refresh()
            send(List(abs(steps)) { if (steps > 0) SamsungKey.VOLUME_UP else SamsungKey.VOLUME_DOWN })
            val after = settle(before) { SoundRules.followed(before!!.volume, it.volume, steps) }
            if (before != null && after != null) {
                SoundRules.followed(before.volume, after.volume, steps)?.let { learn(_tracking.value.copy(volumeFollowsKeys = it)) }
            }
        }
    }

    /** The mute key, which toggles; then a fresh reading. */
    suspend fun pressMute() = commands.withLock {
        val before = refresh()
        send(listOf(SamsungKey.MUTE))
        val after = settle(before) { it.muted != before!!.muted }
        if (before != null && after != null) learn(_tracking.value.copy(muteFollowsKeys = after.muted != before.muted))
    }

    /**
     * Sets [level] (0..100) over UPnP. False, without sending anything, once UPnP was seen not to follow the keys:
     * then it sets a speaker nobody hears.
     */
    suspend fun setVolume(level: Int): Boolean = commands.withLock {
        if (_tracking.value.volumeFollowsKeys == false) return@withLock false
        upnp.setVolume(level.coerceIn(0, RenderingControl.MAX_VOLUME))
        refresh()
        true
    }

    /** Reads every [fastMillis] while [fast], every [slowMillis] otherwise, and at once when [fast] turns true or on [wake]. */
    suspend fun poll(fast: StateFlow<Boolean>, fastMillis: Long = 2_500, slowMillis: Long = 30_000) = coroutineScope {
        // Taken before the watcher starts, so a switch to fast while it subscribes still wakes the loop.
        var was = fast.value
        launch {
            fast.collect { now ->
                if (now && !was) wake.trySend(Unit)
                was = now
            }
        }
        while (isActive) {
            refresh()
            withTimeoutOrNull(if (fast.value) fastMillis else slowMillis) { wake.receive() }
        }
    }

    /** Read now (e.g. the assistant started listening and "mute the TV" may follow). */
    fun wake() {
        wake.trySend(Unit)
    }

    private suspend fun send(keys: List<SamsungKey>) {
        try {
            remote.sendKeys(keys)
            _allowed.value = true
        } catch (e: SamsungNotAllowedException) {
            _allowed.value = false
            throw e
        } catch (e: SamsungUnreachableException) {
            _reachable.value = false
            throw e
        }
    }

    /** The reading after the keys; read once more if it has not moved yet, before concluding that it does not. */
    private suspend fun settle(before: SoundReading?, followed: (SoundReading) -> Boolean?): SoundReading? {
        delay(settleMillis)
        val after = refresh()
        if (before == null || after == null || followed(after) != false) return after
        delay(settleMillis)
        return refresh()
    }

    private fun learn(next: SoundTracking) {
        if (next == _tracking.value) return
        _tracking.value = next
        onTracking(next)
    }
}
