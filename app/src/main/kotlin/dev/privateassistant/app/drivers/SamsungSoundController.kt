package dev.privateassistant.app.drivers

import android.util.Log
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.samsungtv.FileTokenStore
import dev.privateassistant.samsungtv.FoundSamsungTv
import dev.privateassistant.samsungtv.PairResult
import dev.privateassistant.samsungtv.PairedTv
import dev.privateassistant.samsungtv.RenderingControl
import dev.privateassistant.samsungtv.SamsungNetwork
import dev.privateassistant.samsungtv.SamsungNotAllowedException
import dev.privateassistant.samsungtv.SamsungProtocolException
import dev.privateassistant.samsungtv.SamsungSound
import dev.privateassistant.samsungtv.SamsungTvConfig
import dev.privateassistant.samsungtv.SamsungTvException
import dev.privateassistant.samsungtv.SamsungTvFinder
import dev.privateassistant.samsungtv.SamsungTvFollower
import dev.privateassistant.samsungtv.SamsungTvInfo
import dev.privateassistant.samsungtv.SamsungTvRemote
import dev.privateassistant.samsungtv.SamsungUnreachableException
import dev.privateassistant.samsungtv.SoundRules
import dev.privateassistant.samsungtv.SoundShown
import dev.privateassistant.samsungtv.SoundTracking
import dev.privateassistant.samsungtv.Whereabouts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    /** Connect pressed, the app just started, or a search for the TV is under way. */
    CHECKING,
    /** The TV shows its Allow prompt. */
    WAITING_FOR_APPROVAL,
    /** Volume and mute go to the Samsung. */
    CONNECTED,
    /** Paired, but the TV does not answer and was not found elsewhere: the box takes volume meanwhile. */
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
 * The Samsung TV behind the box: finding it (an SSDP search lists the Samsung TVs on the network), pairing
 * (Settings → TV → TV sound, Allow on the TV), the token in `files/drivers/samsung/token` beside the box's
 * certificate in `files/drivers/tv/`, and its volume and mute while it is paired, answering and confirmed to be the
 * paired TV. Its id is kept, so a new address is found and kept without asking ([SamsungTvFollower]). Its reading is
 * taken every few seconds while someone may be looking ([fast]) and every 30 s otherwise.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SamsungSoundController(
    dir: File,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val fast: StateFlow<Boolean>,
    private val network: SamsungNetwork,
    private val config: SamsungTvConfig = SamsungTvConfig(),
) {
    private val tokens = FileTokenStore(File(dir, "token"))

    // i18n 0.3: left literal. The messages below are shown in Settings → TV sound (TvSoundSection) or said as a tool's
    // result, but this driver has no Android context and TvSoundTest runs it as a plain JVM test; they move with the
    // driver errors to the replies catalogue (0.4).
    private val attempt = MutableStateFlow<SamsungLinkStatus?>(null)
    private val sound = MutableStateFlow<SamsungSound?>(null)
    private val follower = MutableStateFlow<SamsungTvFollower?>(null)
    private val checked = MutableStateFlow(false)
    private val _problem = MutableStateFlow<String?>(null)
    private val _found = MutableStateFlow<List<FoundSamsungTv>>(emptyList())
    private val _searching = MutableStateFlow(false)
    private var link: Job? = null
    private var connecting: Job? = null
    private var listing: Job? = null
    private var listedAt: Long? = null
    private var foundPreview = false

    /** Why the last Connect did not work, in the household's words; null when it did or none was tried. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /** The Samsung TVs the last search found, by name (Settings lists them to connect to). */
    val found: StateFlow<List<FoundSamsungTv>> = _found.asStateFlow()

    /** A search for [found] is under way. */
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private val live = sound.flatMapLatest { s ->
        if (s == null) flowOf(Live(null, null, allowed = true, SoundTracking()))
        else combine(s.reading, s.reachable, s.allowed, s.tracking, checked) { reading, reachable, allowed, tracking, done ->
            Live(reading?.let { SoundRules.shown(it, tracking) }, if (done) reachable else null, allowed, tracking, s.host)
        }
    }

    private data class Live(
        val shown: SoundShown?,
        val reachable: Boolean?,
        val allowed: Boolean,
        val tracking: SoundTracking,
        val host: String? = null,
    )

    /** Where the paired TV is; null when not paired. Only for the address being read ([Live.host]). */
    private val where = follower.flatMapLatest { f -> f?.state ?: flowOf(null) }

    private val paired = settings.settings.map { it.samsungPaired && it.samsungHost != null }

    val status: StateFlow<SamsungLinkStatus> = combine(paired, attempt, live, where) { p, a, l, w ->
        TvRules.samsungStatus(p, a, l.reachable, l.allowed, w)
    }.stateIn(scope, SharingStarted.Eagerly, SamsungLinkStatus.NOT_SET_UP)

    /** The Samsung's volume and mute while it is the route, else null (the box's are shown). */
    val shown: StateFlow<SoundShown?> = combine(paired, live, where) { p, l, w ->
        if (TvRules.samsungIsTheRoute(p, l.reachable == true, l.allowed, w?.takeIf { it.host == l.host })) l.shown ?: SoundShown(null, null) else null
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Where volume and mute go now, or null for the box. A request while the TV is away looks for it (rarely). */
    fun target(): SoundTarget? {
        val p = settings.value.let { it.samsungPaired && it.samsungHost != null }
        val f = follower.value
        val s = sound.value
        val w = f?.state?.value?.takeIf { s != null && it.host == s.host }
        if (s == null || !TvRules.samsungIsTheRoute(p, s.reachable.value, s.allowed.value, w)) {
            if (p) f?.wanted()
            return null
        }
        return SoundTarget { op -> run(s, op) }
    }

    /** Starts following and reading the paired TV, if there is one. Call again after its pairing changed. */
    @Synchronized
    fun start() {
        link?.cancel()
        sound.value = null
        follower.value = null
        checked.value = false
        val s = settings.value
        val host = s.samsungHost
        if (!s.samsungPaired || host == null || tokens.load() == null) return
        val f = SamsungTvFollower(
            PairedTv(host, s.samsungId, s.samsungName, s.samsungModel),
            network,
            tokenWorks = { h ->
                try {
                    SamsungTvRemote(h, tokens, CLIENT_NAME, config).check()
                } catch (e: SamsungTvException) {
                    null
                }
            },
            onLearnt = ::learnt,
            log = { Log.i(TAG, it) },
        )
        follower.value = f
        link = scope.launch {
            launch { f.run() }
            // One reader per address: a move starts reading the new one.
            f.state.map { it.host }.distinctUntilChanged().collectLatest { h -> read(f, h) }
        }
    }

    /** Reads the TV at [host] until it moves; failures and recoveries tell [f], which checks it is still the TV. */
    private suspend fun read(f: SamsungTvFollower, host: String) = coroutineScope {
        val s = settings.value
        val tv = SamsungSound(
            SamsungTvRemote(host, tokens, CLIENT_NAME, config),
            RenderingControl(host, config),
            tracking = SoundTracking(s.samsungVolumeFollowsKeys, s.samsungMuteFollowsKeys),
            onTracking = { t ->
                Log.i(TAG, "Learnt: UPnP volume follows the keys=${t.volumeFollowsKeys}, mute=${t.muteFollowsKeys}")
                settings.update { it.copy(samsungVolumeFollowsKeys = t.volumeFollowsKeys, samsungMuteFollowsKeys = t.muteFollowsKeys) }
            },
        )
        checked.value = false
        sound.value = tv
        val first = tv.refresh() != null
        checked.value = true
        if (!first) f.failed()
        launch {
            var was = first
            tv.reachable.collect { now ->
                if (now != was) {
                    was = now
                    if (now) f.recovered() else f.failed()
                }
            }
        }
        tv.poll(fast)
    }

    /** The follower learnt the TV's id, name or model, or found it at a new address: kept without asking. */
    private fun learnt(tv: PairedTv) {
        if (settings.value.samsungHost != tv.host) Log.i(TAG, "The Samsung TV moved to a new address; kept")
        settings.update {
            if (!it.samsungPaired) it
            else it.copy(samsungHost = tv.host, samsungId = tv.id ?: it.samsungId, samsungName = tv.name ?: it.samsungName, samsungModel = tv.model ?: it.samsungModel)
        }
    }

    /**
     * Settings → TV opened: lists the Samsung TVs on the network while one is to be connected ([needsConnect]), and
     * looks for the paired one if it is not where it was.
     */
    fun settingsOpened(needsConnect: Boolean) {
        if (needsConnect) lookForTvs()
        follower.value?.look()
    }

    /** One search for [found]: not again within [LIST_GAP_MILLIS] unless [again] (Settings → Look again). */
    fun lookForTvs(again: Boolean = false) {
        if (foundPreview || listing?.isActive == true) return
        val now = System.currentTimeMillis()
        if (!again && listedAt?.let { now - it < LIST_GAP_MILLIS } == true) return
        listedAt = now
        _searching.value = true
        listing = scope.launch {
            try {
                _found.value = SamsungTvFinder(network).find()
            } finally {
                _searching.value = false
            }
        }
    }

    /** For screenshots: shows [tvs] as found, and stops searches from replacing them. */
    fun showFoundForPreview(tvs: List<FoundSamsungTv>) {
        foundPreview = true
        listing?.cancel()
        _found.value = tvs
        _searching.value = false
    }

    /** Settings → Connect (a TV found, or a typed address): checks it is a Samsung TV, then waits for Allow on its screen. */
    fun connect(address: String) {
        val host = address.trim()
        if (host.isEmpty()) return
        TvRules.samsungAddressProblem(host)?.let {
            fail(null, it)
            return
        }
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
            // A token belongs to one TV: kept for the same TV at a new address, deleted for another TV.
            val sameTv = settings.value.let { TvRules.samsungKeepsToken(it.samsungId, it.samsungHost, host, info) }
            if (!sameTv) tokens.save(null)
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
                        it.copy(
                            samsungHost = host, samsungName = info.displayName, samsungPaired = true,
                            samsungId = info.id, samsungModel = info.model,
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
        link?.cancel()
        sound.value = null
        follower.value = null
        tokens.save(null)
        attempt.value = null
        _problem.value = null
        settings.update {
            it.copy(samsungPaired = false, samsungName = null, samsungId = null, samsungModel = null, samsungVolumeFollowsKeys = null, samsungMuteFollowsKeys = null)
        }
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
                        throw CommandException(Say.Driver.tvSoundSteps())
                    }
            }
        } catch (e: SamsungUnreachableException) {
            throw SoundUnavailable("The Samsung TV isn't answering", e)
        } catch (e: SamsungNotAllowedException) {
            throw SoundUnavailable("The Samsung TV no longer allows this tablet", e)
        } catch (e: SamsungProtocolException) {
            throw CommandException(Say.Driver.tvNoResponse(), e)
        }
    }

    private companion object {
        const val TAG = "SamsungSound"
        /** Shown in the TV's prompt and its list of connected devices, as the box shows the remote's name. */
        const val CLIENT_NAME = "Home tablet"
        /** Time to find the TV's remote and choose Allow; the TV may end its prompt sooner (it then says so). */
        const val PAIR_WAIT_MILLIS = 45_000L
        /** Settings opened again soon after: the list from the last search stands. */
        const val LIST_GAP_MILLIS = 10_000L
    }
}
