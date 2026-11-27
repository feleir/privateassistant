package dev.privateassistant.app.drivers

import android.util.Log
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.CommandException
import dev.privateassistant.samsungtv.FileTokenStore
import dev.privateassistant.samsungtv.PairResult
import dev.privateassistant.samsungtv.RenderingControl
import dev.privateassistant.samsungtv.SamsungNotAllowedException
import dev.privateassistant.samsungtv.SamsungProtocolException
import dev.privateassistant.samsungtv.SamsungSound
import dev.privateassistant.samsungtv.SamsungTvConfig
import dev.privateassistant.samsungtv.SamsungTvException
import dev.privateassistant.samsungtv.SamsungTvInfo
import dev.privateassistant.samsungtv.SamsungTvRemote
import dev.privateassistant.samsungtv.SamsungUnreachableException
import dev.privateassistant.samsungtv.SoundRules
import dev.privateassistant.samsungtv.SoundShown
import dev.privateassistant.samsungtv.SoundTracking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** What Settings → TV → "TV sound" says about the Samsung. */
enum class SamsungLinkStatus {
    /** Never paired: volume goes to the box. */
    NOT_SET_UP,
    /** Connect pressed, or the app just started: looking for the TV. */
    CHECKING,
    /** The TV shows its Allow prompt. */
    WAITING_FOR_APPROVAL,
    /** Volume and mute go to the Samsung. */
    CONNECTED,
    /** Paired, but the TV does not answer (off, or a new address): the box takes volume meanwhile. */
    NOT_ANSWERING,
    /** The TV no longer accepts the token and asks again: press Connect. */
    ASKS_AGAIN,
    /** Deny was chosen on the TV. */
    REFUSED,
    /** Nobody answered the prompt in time. */
    TIMED_OUT,
    /** Nothing, or something other than a Samsung TV, answered at the address. */
    NOT_FOUND,
}

/**
 * The Samsung TV behind the box: pairing (Settings → TV → TV sound → Connect, Allow on the TV), the token in
 * `files/drivers/samsung/token` beside the box's certificate in `files/drivers/tv/`, and its volume and mute while it
 * is paired and answering. Its reading is taken every few seconds while someone may be looking ([fast]) and every
 * 30 s otherwise.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SamsungSoundController(
    dir: File,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val fast: StateFlow<Boolean>,
    private val config: SamsungTvConfig = SamsungTvConfig(),
) {
    private val tokens = FileTokenStore(File(dir, "token"))
    private val attempt = MutableStateFlow<SamsungLinkStatus?>(null)
    private val sound = MutableStateFlow<SamsungSound?>(null)
    private val checked = MutableStateFlow(false)
    private val _problem = MutableStateFlow<String?>(null)
    private var polling: Job? = null
    private var connecting: Job? = null

    /** Why the last Connect did not work, in the household's words; null when it did or none was tried. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val live = sound.flatMapLatest { s ->
        if (s == null) flowOf(Live(null, null, allowed = true, SoundTracking()))
        else combine(s.reading, s.reachable, s.allowed, s.tracking, checked) { reading, reachable, allowed, tracking, done ->
            Live(reading?.let { SoundRules.shown(it, tracking) }, if (done) reachable else null, allowed, tracking)
        }
    }

    private data class Live(val shown: SoundShown?, val reachable: Boolean?, val allowed: Boolean, val tracking: SoundTracking)

    private val paired = settings.settings.map { it.samsungPaired && it.samsungHost != null }

    val status: StateFlow<SamsungLinkStatus> = combine(paired, attempt, live) { p, a, l ->
        TvRules.samsungStatus(p, a, l.reachable, l.allowed)
    }.stateIn(scope, SharingStarted.Eagerly, SamsungLinkStatus.NOT_SET_UP)

    /** The Samsung's volume and mute while it is the route, else null (the box's are shown). */
    val shown: StateFlow<SoundShown?> = combine(paired, live) { p, l ->
        if (TvRules.samsungIsTheRoute(p, l.reachable == true, l.allowed)) l.shown ?: SoundShown(null, null) else null
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Where volume and mute go now, or null for the box. */
    fun target(): SoundTarget? {
        val s = sound.value ?: return null
        val p = settings.value.let { it.samsungPaired && it.samsungHost != null }
        if (!TvRules.samsungIsTheRoute(p, s.reachable.value, s.allowed.value)) return null
        return SoundTarget { op -> run(s, op) }
    }

    /** Starts reading the paired TV, if there is one. Call again after its settings changed. */
    @Synchronized
    fun start() {
        polling?.cancel()
        sound.value = null
        checked.value = false
        val s = settings.value
        val host = s.samsungHost
        if (!s.samsungPaired || host == null || tokens.load() == null) return
        val tv = SamsungSound(
            SamsungTvRemote(host, tokens, CLIENT_NAME, config),
            RenderingControl(host, config),
            tracking = SoundTracking(s.samsungVolumeFollowsKeys, s.samsungMuteFollowsKeys),
            onTracking = { t ->
                Log.i(TAG, "Learnt: UPnP volume follows the keys=${t.volumeFollowsKeys}, mute=${t.muteFollowsKeys}")
                settings.update { it.copy(samsungVolumeFollowsKeys = t.volumeFollowsKeys, samsungMuteFollowsKeys = t.muteFollowsKeys) }
            },
        )
        sound.value = tv
        polling = scope.launch {
            tv.refresh()
            checked.value = true
            tv.poll(fast)
        }
    }

    /** Settings → Connect: checks [address] is a Samsung TV, then waits for Allow on its screen. */
    fun connect(address: String) {
        val host = address.trim()
        if (host.isEmpty()) return
        connecting?.cancel()
        connecting = scope.launch {
            _problem.value = null
            attempt.value = SamsungLinkStatus.CHECKING
            val info = try {
                SamsungTvInfo.fetch(host, config)
            } catch (e: SamsungUnreachableException) {
                fail(SamsungLinkStatus.NOT_FOUND, "Nothing answered at $host. Check the address, and that the TV is on.")
                return@launch
            } catch (e: SamsungTvException) {
                fail(SamsungLinkStatus.NOT_FOUND, "$host doesn't answer like a Samsung TV.")
                return@launch
            }
            // A token belongs to one TV.
            if (settings.value.samsungHost != host) tokens.save(null)
            attempt.value = SamsungLinkStatus.WAITING_FOR_APPROVAL
            val result = try {
                SamsungTvRemote(host, tokens, CLIENT_NAME, config).pair(PAIR_WAIT_MILLIS)
            } catch (e: SamsungTvException) {
                fail(null, "The TV closed the connection while asking. Try again.")
                return@launch
            }
            when (result) {
                PairResult.ALLOWED -> {
                    settings.update {
                        val sameTv = it.samsungHost == host
                        it.copy(
                            samsungHost = host, samsungName = info.displayName, samsungPaired = true,
                            samsungVolumeFollowsKeys = if (sameTv) it.samsungVolumeFollowsKeys else null,
                            samsungMuteFollowsKeys = if (sameTv) it.samsungMuteFollowsKeys else null,
                        )
                    }
                    attempt.value = null
                    start()
                }
                PairResult.DENIED -> fail(SamsungLinkStatus.REFUSED, null)
                PairResult.TIMED_OUT -> fail(SamsungLinkStatus.TIMED_OUT, null)
            }
        }
    }

    private fun fail(status: SamsungLinkStatus?, message: String?) {
        attempt.value = status
        _problem.value = message
    }

    /** Forgets the token: volume goes back to the box. The address stays filled in for the next Connect. */
    @Synchronized
    fun forget() {
        connecting?.cancel()
        polling?.cancel()
        sound.value = null
        tokens.save(null)
        attempt.value = null
        _problem.value = null
        settings.update { it.copy(samsungPaired = false, samsungName = null, samsungVolumeFollowsKeys = null, samsungMuteFollowsKeys = null) }
    }

    /** Read now: "mute the TV" may follow. */
    fun wake() {
        sound.value?.wake()
    }

    private suspend fun run(s: SamsungSound, op: SoundOp) {
        try {
            when (op) {
                is SoundOp.Adjust -> s.adjust(op.steps)
                SoundOp.Mute -> s.pressMute()
                is SoundOp.SetLevel ->
                    if (!s.setVolume(Math.round(op.fraction * RenderingControl.MAX_VOLUME))) {
                        throw CommandException("The TV can only turn the sound up or down, not to a number.")
                    }
            }
        } catch (e: SamsungUnreachableException) {
            throw SoundUnavailable("The Samsung TV isn't answering", e)
        } catch (e: SamsungNotAllowedException) {
            throw SoundUnavailable("The Samsung TV no longer allows this tablet", e)
        } catch (e: SamsungProtocolException) {
            throw CommandException("The TV didn't respond.", e)
        }
    }

    private companion object {
        const val TAG = "SamsungSound"
        /** Shown in the TV's prompt and its list of connected devices, as the box shows the remote's name. */
        const val CLIENT_NAME = "Home tablet"
        /** Time to find the TV's remote and choose Allow; the TV may end its prompt sooner (it then says so). */
        const val PAIR_WAIT_MILLIS = 45_000L
    }
}
