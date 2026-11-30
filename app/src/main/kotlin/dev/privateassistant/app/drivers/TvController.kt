package dev.privateassistant.app.drivers

import android.content.Context
import android.util.Log
import dev.privateassistant.androidtv.AndroidTvException
import dev.privateassistant.androidtv.AndroidTvRemote
import dev.privateassistant.androidtv.ConnectionState
import dev.privateassistant.androidtv.FileCertificateStore
import dev.privateassistant.androidtv.InvalidAuthException
import dev.privateassistant.androidtv.KeyCode
import dev.privateassistant.androidtv.VolumeInfo
import dev.privateassistant.androidtv.playback.AdbKeyFiles
import dev.privateassistant.androidtv.playback.DadbTvShell
import dev.privateassistant.androidtv.playback.LinkConditions
import dev.privateassistant.androidtv.playback.MediaPlayback
import dev.privateassistant.androidtv.playback.MediaSessions
import dev.privateassistant.androidtv.playback.PlaybackLink
import dev.privateassistant.androidtv.playback.PlaybackLinkStatus
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.R
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.Playback
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.TvApps
import dev.privateassistant.core.TvKey
import dev.privateassistant.samsungtv.Lan
import dev.privateassistant.samsungtv.SamsungTvInfo
import dev.privateassistant.samsungtv.SoundShown
import dev.privateassistant.samsungtv.Whereabouts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import dev.privateassistant.core.Text

/** A TV found on the network. [name] is its network service name. */
data class FoundTv(val name: String, val host: String)

/** Pure decisions of [TvController], kept apart so they can be tested without Android. */
object TvRules {
    /** Mute when ducking only a TV that is on and reported as not muted: the mute key toggles. */
    fun shouldMuteForDuck(isOn: Boolean?, muted: Boolean?): Boolean = isOn == true && muted == false

    /** Unmute after ducking only if we muted it and nobody has unmuted it since. */
    fun shouldUnmuteAfterDuck(mutedByUs: Boolean, muted: Boolean?): Boolean = mutedByUs && muted != false

    /**
     * Listening lowers the box's volume to this share of its level. 15 → 9 was the owner's test on the box with
     * Netflix (26 November 2026): clearly quieter, still there. A share rather than fixed steps keeps a quiet TV from
     * going silent and a loud one from staying loud.
     */
    const val DUCK_FRACTION = 0.6

    /** At least this many steps down, so a low level still ducks audibly (3 → 1, not 3 → 2). */
    const val DUCK_MIN_STEPS = 2

    /** The level ducking lowers [level] to. */
    fun duckLevel(level: Int): Int = minOf(Math.round(level * DUCK_FRACTION).toInt(), level - DUCK_MIN_STEPS).coerceAtLeast(0)

    /** What listening does to the box. */
    sealed interface DuckPlan {
        data class Lower(val from: Int, val to: Int) : DuckPlan
        /** The box reports whether it is muted but no usable level. */
        data object Mute : DuckPlan
        /** Off, not known, or already silent: nothing to do that could be undone. */
        data object Leave : DuckPlan
    }

    fun duckPlan(isOn: Boolean?, volume: VolumeInfo?): DuckPlan = when {
        isOn != true || volume == null || volume.muted -> DuckPlan.Leave
        volume.max <= 0 -> DuckPlan.Mute
        volume.level <= 0 -> DuckPlan.Leave
        else -> DuckPlan.Lower(volume.level, duckLevel(volume.level))
    }

    /**
     * Whether to put the level back after listening: only from where ducking left it. Someone who changed it
     * meanwhile keeps theirs. While not [TvDuckMemory.settled] (a crash on the way), anywhere on the way counts.
     */
    fun shouldRestore(level: Int, memory: TvDuckMemory): Boolean {
        val before = memory.before ?: return false
        val to = memory.loweredTo ?: return false
        return if (memory.settled) level == to else level != before && level in minOf(to, before)..before
    }

    /** The volume and mute requests among the TV's commands; everything else stays with the box. */
    fun soundOp(command: Command): SoundOp? = when (command) {
        is Command.AdjustVolume -> SoundOp.Adjust(command.steps.coerceIn(-MAX_VOLUME_STEPS, MAX_VOLUME_STEPS), requested = true)
        is Command.SetVolume -> SoundOp.SetLevel(command.level.coerceIn(0f, 1f))
        is Command.PressKey -> if (command.longPress) null else when (command.key) {
            TvKey.VOLUME_UP -> SoundOp.Adjust(1)
            TvKey.VOLUME_DOWN -> SoundOp.Adjust(-1)
            TvKey.MUTE -> SoundOp.Mute
            else -> null
        }
        else -> null
    }

    const val MAX_VOLUME_STEPS = 20

    /**
     * Samsung key presses for a requested step. Requests count steps on the box's 15-step scale (a default "up" is 3,
     * a fifth of it); one press is 1 of the Samsung's 100, so 3 requested steps were 3 of 100 and could not be heard.
     */
    const val SAMSUNG_PRESSES_PER_REQUESTED_STEP = 3

    /** How many Samsung volume keys [op] presses: three per requested step, one per remote-panel tap. */
    fun samsungKeyPresses(op: SoundOp.Adjust): Int =
        if (op.requested) op.steps * SAMSUNG_PRESSES_PER_REQUESTED_STEP else op.steps

    /** The TV's volume (0..1) and mute as Home and the assistant see them. */
    data class Sound(val volume: Float?, val muted: Boolean?)

    /** The Samsung's reading while it is the route ([samsung] not null), else the box's. */
    fun sound(box: VolumeInfo?, samsung: SoundShown?): Sound =
        if (samsung != null) Sound(samsung.volume, samsung.muted)
        else Sound(box?.takeIf { it.max > 0 }?.let { it.level.toFloat() / it.max }, box?.muted)

    /**
     * Volume and mute go to the Samsung only while it is paired, answering and still allows this tablet, and the
     * device at its address was confirmed to be it ([where]: its id from `/api/v2/`), so no keys go to a device that
     * took its old address.
     */
    fun samsungIsTheRoute(paired: Boolean, reachable: Boolean, allowed: Boolean, where: Whereabouts?): Boolean =
        paired && reachable && allowed && where?.identified == true && !where.tokenRejected

    /**
     * What Settings → TV → "TV sound" says. [attempt] is a Connect under way or how the last one ended, until the
     * next; [reachable] is null before the first reading; [where] is where the paired TV was found.
     */
    fun samsungStatus(paired: Boolean, attempt: SamsungLinkStatus?, reachable: Boolean?, allowed: Boolean, where: Whereabouts?): SamsungLinkStatus = when {
        attempt != null -> attempt
        !paired -> SamsungLinkStatus.NOT_SET_UP
        !allowed || where?.tokenRejected == true -> SamsungLinkStatus.ASKS_AGAIN
        where == null || where.identified == null || where.searching -> SamsungLinkStatus.CHECKING
        where.identified == false -> SamsungLinkStatus.NOT_ANSWERING
        reachable == null -> SamsungLinkStatus.CHECKING
        !reachable -> SamsungLinkStatus.NOT_ANSWERING
        else -> SamsungLinkStatus.CONNECTED
    }

    /**
     * Whether Connect keeps the token: the same TV ([savedId], at any address) keeps it; another TV does not, since a
     * token belongs to one TV. A pairing from before ids were kept goes by address, as it did.
     */
    fun samsungKeepsToken(savedId: String?, savedHost: String?, host: String, info: SamsungTvInfo): Boolean =
        if (savedId != null) info.isTv(savedId) else savedHost == host

    /** Why a typed address is not used, or null: only an address on the home network is contacted. */
    fun samsungAddressProblem(address: String): String? =
        if (Lan.isLocal(address.trim())) null else Say.Driver.samsungAddress()

    /**
     * The address of the paired TV among [found] by name alone: matched by its saved service name, else by its
     * name. Null if it is not there or the match is ambiguous. A look stops listening once this is known
     * ([TvLocator.look]); the box there is still checked before it is followed.
     */
    fun rediscoveredHost(found: List<FoundTv>, serviceName: String?, tvName: String?): String? {
        for (wanted in listOfNotNull(serviceName, tvName)) {
            val hosts = found.filter { it.name == wanted }.map { it.host }.distinct()
            if (hosts.size == 1) return hosts.single()
            if (hosts.size > 1) return null
        }
        return null
    }

    /**
     * The services among [found] that may be the paired box, best first: its saved service name, then the TV's name,
     * then either as mDNS renames a second box that announced a name already taken ("Xiaomi TV Box (2)"). Which of
     * them is the paired box is for its certificate check to say ([TvLocator]).
     */
    fun pairedCandidates(found: List<FoundTv>, serviceName: String?, tvName: String?): List<FoundTv> {
        val names = listOfNotNull(serviceName, tvName).distinct()
        val exact = names.flatMap { n -> found.filter { it.name == n } }
        val renamed = names.flatMap { n -> found.filter { isRenamed(it.name, n) } }
        return (exact + renamed).distinct()
    }

    /** "Xiaomi TV Box (2)" for [name] "Xiaomi TV Box": the name mDNS gives a box whose name another already had. */
    fun isRenamed(candidate: String, name: String): Boolean {
        if (!candidate.startsWith("$name (") || !candidate.endsWith(")")) return false
        val number = candidate.substring(name.length + 2, candidate.length - 1)
        return number.isNotEmpty() && number.all { it.isDigit() }
    }

    /** An address for the log: "…58" for 192.168.68.58, the end of anything else. The full address stays out of logs. */
    fun shortHost(host: String?): String = when {
        host.isNullOrEmpty() -> "none"
        '.' in host && ':' !in host -> "…" + host.substringAfterLast('.')
        else -> "…" + host.takeLast(4)
    }

    /** The session's state as finding the box needs it: connecting and disconnected are both "away". */
    fun reach(state: ConnectionState): Reach = when (state) {
        ConnectionState.CONNECTED -> Reach.CONNECTED
        ConnectionState.PAIRING_REQUIRED -> Reach.REFUSED
        ConnectionState.CONNECTING, ConnectionState.DISCONNECTED -> Reach.AWAY
    }

    /** The household's apps after the TV reported [packageName] as its current app [at] (epoch millis). */
    fun learnCurrentApp(home: HomeConfig, packageName: String?, at: Long): HomeConfig {
        if (packageName.isNullOrBlank()) return home
        val apps = TvApps.learn(home.tvApps, packageName, at)
        return if (apps == home.tvApps) home else home.copy(tvApps = apps)
    }

    /** What Home shows as on the TV: the household's name for the app, else the catalog's or one made from the package. */
    fun currentAppName(packageName: String?, apps: List<TvApp>): String? =
        packageName?.takeIf { it.isNotBlank() }?.let { TvApps.displayName(it, apps) }

    /**
     * What to send to the TV, the package it opens when known, and what to send instead if the TV
     * has not switched to that package soon after (another way to open it, or none).
     */
    data class Launch(val target: String, val packageName: String?, val fallback: String? = null)

    /**
     * How to open [app]: a package (what the tool and the remote send) by [TvAppCatalog.launchTarget],
     * a deep link as given, and an app's name through [TvApps.resolve]. Null for a name of no app.
     */
    fun launch(app: String, apps: List<TvApp>, order: List<TvAppCatalog.Launch> = TvAppCatalog.LAUNCH_ORDER): Launch? {
        val text = app.trim()
        val pkg = when {
            TvApps.looksLikePackage(text) -> text
            ':' in text -> return Launch(text, null)
            else -> TvApps.resolve(text, apps)?.packageName ?: return null
        }
        val ways = TvAppCatalog.launchTargets(pkg, order)
        return Launch(ways.first(), pkg, ways.getOrNull(1))
    }

    /** What the TV's state says plays: [app] is the household's name for the app it is about. */
    data class Playing(val playback: Playback, val title: String?, val app: String?, val canStop: Boolean? = null)

    /**
     * The playback link's reading for the TV's state, with [currentApp] the package the remote protocol reports in
     * front. Null when nothing was read or no session matters: the state is then not known.
     */
    fun playing(sessions: MediaSessions?, currentApp: String?, apps: List<TvApp>): Playing? {
        val now = sessions?.nowPlaying(currentApp) ?: return null
        val playback = when (now.playback) {
            MediaPlayback.PLAYING -> Playback.PLAYING
            MediaPlayback.PAUSED -> Playback.PAUSED
            MediaPlayback.BUFFERING -> Playback.BUFFERING
            MediaPlayback.STOPPED, MediaPlayback.NONE -> Playback.STOPPED
        }
        val app = currentAppName(now.packageName, apps)
        // A stopped app's title is what played last; and some apps (Prime Video) name only themselves.
        val title = now.title?.trim()?.takeIf { it.isNotEmpty() && playback != Playback.STOPPED && !namesTheApp(it, app) }
        return Playing(playback, title, app, now.canStop)
    }

    /** "PrimeVideo" for "Prime Video": a title that is only the app's name, ignoring case, spaces and punctuation. */
    fun namesTheApp(title: String, app: String?): Boolean {
        fun key(s: String) = Text.fold(s).filter { it.isLetterOrDigit() }
        return app != null && key(title) == key(app)
    }
}

/**
 * Adapts the Android TV remote protocol to the home model and handles discovery and pairing. The box is known by who
 * it is (its service name and the certificate its pairing accepted), its address only a hint ([TvLocator]; docs/TV.md,
 * "Finding the box"). [networkBack] signals when the tablet's network comes back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TvController(
    private val context: Context,
    private val settings: SettingsStore,
    driverStore: FileKeyValueStore,
    private val scope: CoroutineScope,
    private val networkBack: Flow<Unit> = emptyFlow(),
) : DeviceDriver {
    override val id = "androidtv"

    private val certificates = FileCertificateStore(File(context.filesDir, "drivers/tv").apply { mkdirs() })
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _status = MutableStateFlow(DriverStatus.NOT_CONFIGURED)
    private val _error = MutableStateFlow<String?>(null)

    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val status: StateFlow<DriverStatus> = _status.asStateFlow()
    val error: StateFlow<String?> = _error.asStateFlow()

    @Volatile private var remote: AndroidTvRemote? = null

    /** [remote] as a flow, for the finder: each session's connection state in turn. */
    private val remoteNow = MutableStateFlow<AndroidTvRemote?>(null)

    /** The paired box's remote session, for the on-device search probe only (androidTest TvSearchProbe, docs/TV.md). */
    internal val remoteForProbe: AndroidTvRemote? get() = remote
    private var session: Job? = null
    private var pairing: AndroidTvRemote? = null
    private var pairingName: String? = null
    private var pairingServiceName: String? = null

    /** DNS-SD for the box and, in the Samsung's search, for `_samsungmsf._tcp`: the app's one NsdManager user. */
    private val mdns = AndroidMdns(context)

    /** Finds the paired box by its name and certificate, wherever its address went. */
    private val locator = TvLocator(
        browser = mdns,
        paired = {
            val s = settings.value
            val host = s.tvHost
            if (s.tvPaired && host != null) PairedBox(host, s.tvServiceName, s.tvName) else null
        },
        accepts = ::accepts,
        follow = ::moveTo,
        learnName = { name -> settings.update { if (it.tvPaired && it.tvServiceName != name) it.copy(tvServiceName = name) else it } },
        connectedHost = { remote?.takeIf { it.isConnected }?.host },
        refusedAtSaved = { remote?.connectionState?.value == ConnectionState.PAIRING_REQUIRED },
        log = { Log.i(TAG, it) },
    )

    /** The boxes announcing the remote service on the network, by name (Setup lists them to pair with). */
    val found: StateFlow<List<FoundTv>> = locator.found

    /** How the last look for the paired box ended while it was away ([Lookup.NotFound]: not on the network). */
    val lastLook: StateFlow<Lookup?> = locator.lastLook

    /** The session's state as the finder reads it, across sessions. */
    private val reach: Flow<Reach> =
        remoteNow.flatMapLatest { r -> r?.connectionState ?: flowOf(ConnectionState.DISCONNECTED) }.map { TvRules.reach(it) }

    /** The browse: while a TV is paired, or Setup lists TVs ([listing]). */
    private var watching: Job? = null

    /** Looking for the paired box while it is away: while a TV is paired. */
    private var looking: Job? = null
    private var listing = false

    /** Where the volume from before listening is kept until it is put back: the drivers' store, not the settings. */
    private val duckMemory = TvDuckStore(driverStore, settings, log = { message, e -> Log.w(TAG, message, e) })

    /** True while the box's volume is lowered for listening, or a restore waits for the box (the diagnostics report). */
    val ducked: Boolean get() = duckMemory.load() != null

    /** Listening lowers the box's own volume and puts it back (TvDuck, docs/TV.md "Ducking"). */
    private val duck = TvDuck(
        scope,
        box = ::duckBox,
        load = duckMemory::load,
        save = duckMemory::save,
        log = { message, e -> Log.w(TAG, message, e) },
        context = kotlinx.coroutines.Dispatchers.IO,
    )

    // ---- what's playing: the TV's debugging link, read-only (docs/TV.md) ----
    private val linkKeys = AdbKeyFiles(File(context.filesDir, "drivers/tv-link").apply { mkdirs() })
    private val link = PlaybackLink(
        openShell = { host, handshakeTimeoutMs -> DadbTvShell(host, linkKeys, handshakeTimeoutMs) },
        onApproved = { allowed -> settings.update { if (it.tvPlaybackLinkApproved == allowed) it else it.copy(tvPlaybackLinkApproved = allowed) } },
    )
    private val foreground = MutableStateFlow(false)
    private val listening = MutableStateFlow(false)
    /** Read every few seconds while someone may be looking at the TV controls or talking to the tablet. */
    private val lookedAt = MutableStateFlow(false)
    /** The Samsung TV behind the box: "TV volume" and mute go to it while it is paired and answering (docs/TV.md). */
    val sound = SamsungSoundController(File(context.filesDir, "drivers/samsung").apply { mkdirs() }, settings, scope, lookedAt, AndroidSamsungNetwork(context, mdns = mdns))

    private val router = TvSoundRouter(
        samsung = { sound.target() },
        box = { op -> boxSound(op) },
        log = { message, e -> Log.i(TAG, "$message: ${e?.message}") },
    )
    private val _linkStatus = MutableStateFlow(PlaybackLinkStatus.OFF)
    /** Settings → TV → "What's playing". */
    val linkStatus: StateFlow<PlaybackLinkStatus> = _linkStatus.asStateFlow()

    // ---- What to watch (docs/TV.md): read only, nothing here sends anything ----

    /**
     * The package the box reports in front on the current connection (null without one). What to watch watches it for a
     * few seconds after "Try on TV" to see whether the app opened; learning stays [learn]'s, as for every app in front.
     */
    val currentPackage: StateFlow<String?> get() = remote?.currentApp ?: MutableStateFlow<String?>(null).asStateFlow()

    /** The app's screen is in front (MainActivity started) or not. */
    fun setForeground(inFront: Boolean) {
        foreground.value = inFront
        lookedAt.value = foreground.value || listening.value
    }

    /** The assistant is listening: "pause the TV" may follow. */
    fun setListening(on: Boolean) {
        listening.value = on
        lookedAt.value = foreground.value || listening.value
        // "Mute the TV" may follow: the Samsung's mute state should be fresh by then.
        if (on) sound.wake()
    }

    /** Settings → "What's playing" switch. Off closes the link; the TV's approval is kept. */
    fun setPlaybackLink(on: Boolean) {
        settings.update { it.copy(tvPlaybackLink = on) }
    }

    /** Connect: switch the link on and open it, waiting for Allow on the TV. */
    fun connectPlaybackLink() {
        if (!settings.value.tvPlaybackLink) settings.update { it.copy(tvPlaybackLink = true) }
        link.connect()
    }

    /** Disconnect and forget this tablet's key: the TV will ask again on the next Connect. */
    fun forgetPlaybackLink() {
        settings.update { it.copy(tvPlaybackLink = false, tvPlaybackLinkApproved = false) }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // The switch closes the link first; then the key goes.
            delay(500)
            linkKeys.forget()
        }
    }

    /** For screenshots: shows [status] in Settings without a TV. */
    fun showLinkForPreview(status: PlaybackLinkStatus) {
        _linkStatus.value = status
    }

    /** Whether a pairing is open and waiting for the code. False after the TV rejected a code: start again. */
    val isPairing: Boolean get() = pairing?.isPairing == true

    /**
     * Connects to the paired TV, if there is one, and keeps reconnecting; keeps a browse running and looks for the box
     * while it is away, so a new address is followed ([TvLocator]).
     */
    @Synchronized
    fun start() {
        val s = settings.value
        val host = s.tvHost
        if (!s.tvPaired || host == null) {
            _status.value = DriverStatus.NOT_CONFIGURED
            _devices.value = emptyList()
            stopFinding()
            return
        }
        stopSession()
        val r = AndroidTvRemote(host, certificates, clientName = CLIENT_NAME)
        remote = r
        remoteNow.value = r
        keepFinding()
        val name = s.tvName ?: context.getString(R.string.tvcontroller_default_name)
        session = scope.launch {
            // The app in front and what the playback link last read, as one input.
            val appAndMedia = combine(r.currentApp, link.sessions) { app, sessions -> app to sessions }
            launch {
                // Volume and mute: the Samsung's while it is the route, else the box's.
                val soundState = combine(r.volumeInfo, sound.shown) { box, samsung -> TvRules.sound(box, samsung) }
                combine(r.connectionState, r.isOn, appAndMedia, soundState, settings.settings.map { it.home.tvApps }.distinctUntilChanged()) { conn, on, (app, sessions), volume, apps ->
                    _status.value = when (conn) {
                        ConnectionState.CONNECTED -> DriverStatus.CONNECTED
                        ConnectionState.CONNECTING -> DriverStatus.CONNECTING
                        ConnectionState.DISCONNECTED -> DriverStatus.DISCONNECTED
                        ConnectionState.PAIRING_REQUIRED -> DriverStatus.ERROR
                    }
                    val connected = conn == ConnectionState.CONNECTED
                    val playing = if (connected && on == true) TvRules.playing(sessions, app, apps) else null
                    Device(
                        DEVICE_ID, name, DeviceKind.TV,
                        setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
                        DeviceState(
                            online = connected,
                            on = if (connected) on else null,
                            currentApp = TvRules.currentAppName(app, apps),
                            volume = volume.volume,
                            muted = volume.muted,
                            playback = playing?.playback,
                            mediaTitle = playing?.title,
                            mediaApp = playing?.app,
                            mediaCanStop = playing?.canStop,
                        ),
                    )
                }.collect { _devices.value = listOf(it) }
            }
            // What's playing, read over the TV's debugging link while the TV is on (docs/TV.md).
            launch {
                val conditions = combine(r.connectionState, r.isOn, settings.settings) { conn, on, s ->
                    LinkConditions(
                        enabled = s.tvPlaybackLink,
                        approved = s.tvPlaybackLinkApproved,
                        host = host,
                        tvOn = conn == ConnectionState.CONNECTED && on == true,
                    )
                }
                launch { link.status.collect { _linkStatus.value = it } }
                link.run(conditions, lookedAt)
            }
            // Connected, on and its volume reported: put back a level that listening lowered before a crash or a drop.
            // Also each time it is muted or unmuted: a level kept while it was muted goes back once it is unmuted,
            // whoever unmuted it (the TV's own remote too).
            launch {
                combine(r.connectionState, r.isOn, r.volumeInfo) { conn, on, volume ->
                    if (conn == ConnectionState.CONNECTED && on == true) volume?.muted else null
                }
                    .distinctUntilChanged()
                    .filter { it != null }
                    .collect { duck.resume() }
            }
            // Every app the TV shows becomes one of the household's TV apps (Settings → Your home → TV apps).
            launch { r.currentApp.collect { pkg -> learn(pkg) } }
            // A new address is found by the finder (keepFinding), not here: this session is for one address.
            r.keepConnected(this) {
                _error.value = context.getString(R.string.tvcontroller_no_longer_accepted)
                _status.value = DriverStatus.ERROR
            }
        }
    }

    /**
     * Under the lock: the browse ([TvLocator.watch]) and the looks while the box is away ([TvLocator.keepLooking]) run
     * while a TV is paired, across sessions. The Samsung behind the box is looked for too when the box answers again
     * (the TV likely woke with it) and when the network comes back, if it is not answering where it was.
     */
    private fun keepFinding() {
        updateWatch()
        if (looking != null) return
        looking = scope.launch {
            launch { locator.keepLooking(reach, networkBack) }
            launch { networkBack.collect { sound.lookAgain() } }
            reach.distinctUntilChanged().filter { it == Reach.CONNECTED }.collect { sound.lookAgain() }
        }
    }

    /** Under the lock: no TV paired any more. */
    private fun stopFinding() {
        looking?.cancel()
        looking = null
        updateWatch()
    }

    /** Under the lock: the browse runs while a TV is paired or Setup lists TVs. */
    private fun updateWatch() {
        val wanted = listing || settings.value.let { it.tvPaired && it.tvHost != null }
        if (wanted && watching == null) {
            watching = scope.launch { locator.watch(networkBack) }
        } else if (!wanted) {
            watching?.cancel()
            watching = null
        }
    }

    /** The finder found the paired box at [host] and it accepted this tablet there: kept, and the session moves. */
    private fun moveTo(host: String, serviceName: String) {
        val before = settings.value
        if (!before.tvPaired) return
        Log.i(TAG, "The TV moved to a new address (${TvRules.shortHost(before.tvHost)} → ${TvRules.shortHost(host)}); kept")
        settings.update { if (it.tvPaired) it.copy(tvHost = host, tvServiceName = serviceName) else it }
        _error.value = null
        start()
        // A new lease for the box: the Samsung's may have changed too.
        sound.lookAgain()
    }

    /**
     * Whether the box at [host] accepts this tablet's certificate: one remote connection, closed again, with nothing
     * sent. Only boxes announcing the paired box's name are asked ([TvLocator]).
     */
    private suspend fun accepts(host: String): Attempt {
        val probe = AndroidTvRemote(host, certificates, clientName = CLIENT_NAME)
        return try {
            withTimeoutOrNull(CHECK_MILLIS) {
                probe.connect()
                Attempt.CONNECTED
            } ?: Attempt.NO_ANSWER
        } catch (e: InvalidAuthException) {
            Attempt.REFUSED
        } catch (e: AndroidTvException) {
            Attempt.NO_ANSWER
        } finally {
            probe.close()
        }
    }

    /** The session, connected now if it can be: the reconnect loop's wait (up to 30 s) is skipped. */
    private val sessionLink = object : TvLink {
        override val isConnected: Boolean get() = remote?.isConnected == true

        override suspend fun connectNow(): Attempt {
            val r = remote ?: return Attempt.NO_ANSWER
            when (r.connectionState.value) {
                ConnectionState.CONNECTED -> return Attempt.CONNECTED
                ConnectionState.PAIRING_REQUIRED -> return Attempt.REFUSED
                else -> {}
            }
            r.retryNow()
            var tried = false
            val end = withTimeoutOrNull(CONNECT_WAIT_MILLIS) {
                r.connectionState.first { state ->
                    if (state == ConnectionState.CONNECTING) tried = true
                    state == ConnectionState.CONNECTED || state == ConnectionState.PAIRING_REQUIRED || (tried && state == ConnectionState.DISCONNECTED)
                }
            }
            return when (end) {
                ConnectionState.CONNECTED -> Attempt.CONNECTED
                ConnectionState.PAIRING_REQUIRED -> Attempt.REFUSED
                else -> Attempt.NO_ANSWER
            }
        }
    }

    /**
     * The connected session for a command. While not connected, the TV is looked up first (≤ [TvLocator.LOOK_MILLIS],
     * beside an attempt at its address), so a TV that moved or just woke is reached; only then is the command refused,
     * saying plainly whether the TV is on the network at all.
     */
    private suspend fun connectedRemote(): AndroidTvRemote {
        remote?.takeIf { it.isConnected }?.let { return it }
        // Not started (no TV paired, or the JVM tests): nothing to look for.
        if (remote == null) throw CommandException(Say.Driver.tvUnreachable())
        val check = locator.beforeSend(sessionLink)
        remote?.takeIf { it.isConnected }?.let { return it }
        throw CommandException(
            when (check) {
                SendCheck.NOT_FOUND -> Say.Driver.tvNotFound()
                SendCheck.REFUSED -> Say.Driver.tvRefused()
                SendCheck.READY, SendCheck.NOT_ANSWERING -> Say.Driver.tvUnreachable()
            },
        )
    }

    /**
     * Lowers the box's own volume while the assistant listens (to [TvRules.DUCK_FRACTION] of it), and puts back exactly
     * what it was unless someone changed it meanwhile; mutes instead only when the level is not usable. The level
     * from before is kept in the drivers' store until restored, so a restart mid-duck restores it on the next connect.
     * The box's own volume commands meanwhile count from the level from before ([TvDuck.command]). Only the latest
     * call counts; safe to call from any thread.
     */
    fun setDucked(ducked: Boolean) {
        duck.set(ducked)
    }

    private fun duckBox(): DuckBox? {
        val r = remote?.takeIf { it.isConnected } ?: return null
        return object : DuckBox {
            override val isOn get() = r.isOn.value
            override val volume: VolumeInfo? get() = r.volumeInfo.value
            override suspend fun stepTo(level: Int, keepGoing: () -> Boolean) = r.setVolume(level, keepGoing = keepGoing)
            override suspend fun pressMute() = r.sendKey(KeyCode.VOLUME_MUTE)
        }
    }

    /**
     * Volume and mute on the box itself: its own music volume. Waits for a duck or restore under way; while the box is
     * lowered for listening, [TvDuck.command] counts the change from the level from before (docs/TV.md "Ducking").
     */
    private suspend fun boxSound(op: SoundOp) {
        val r = connectedRemote()
        try {
            duck.command(op) {
                when (op) {
                    is SoundOp.Adjust -> repeat(kotlin.math.abs(op.steps)) {
                        r.sendKey(if (op.steps > 0) KeyCode.VOLUME_UP else KeyCode.VOLUME_DOWN)
                        delay(120)
                    }
                    SoundOp.Mute -> r.sendKey(KeyCode.VOLUME_MUTE)
                    is SoundOp.SetLevel -> {
                        val max = r.volumeInfo.value?.max?.takeIf { it > 0 } ?: throw CommandException(Say.Driver.tvNoVolume())
                        if (!r.setVolume(Math.round(op.fraction * max))) throw CommandException(Say.Driver.tvVolumeUnchanged())
                    }
                }
            }
        } catch (e: AndroidTvException) {
            throw CommandException(Say.Driver.tvNoResponse(), e)
        }
    }

    private fun stopSession() {
        session?.cancel()
        session = null
        remote?.close()
        remote = null
        remoteNow.value = null
    }

    @Synchronized
    fun forget() {
        stopSession()
        // Another TV paired later has not allowed this tablet's key: the link waits for Connect again.
        settings.update { it.copy(tvHost = null, tvName = null, tvPaired = false, tvServiceName = null, tvPlaybackLinkApproved = false) }
        stopFinding()
        locator.forget()
        duckMemory.save(null)
        _error.value = null
        _linkStatus.value = PlaybackLinkStatus.OFF
        _devices.value = emptyList()
        _status.value = DriverStatus.NOT_CONFIGURED
    }

    /** Asks the TV to show a pairing code. Returns an error message, or null on success. */
    suspend fun startPairing(host: String, name: String?): String? {
        cancelPairing()
        val r = AndroidTvRemote(host, certificates, clientName = CLIENT_NAME)
        return try {
            r.startPairing()
            // Only now does a client certificate exist on a first pairing; the TV's name comes from its certificate.
            pairingName = r.pairingTvIdentity?.name?.takeIf { it.isNotBlank() } ?: name
            // Its service name is what finds it again after its address changes (docs/TV.md, "Finding the box").
            pairingServiceName = found.value.firstOrNull { it.host == host }?.name ?: name
            pairing = r
            null
        } catch (e: AndroidTvException) {
            r.close()
            context.getString(R.string.tvcontroller_unreachable, host)
        }
    }

    /** Completes pairing with the code from the TV screen. Returns an error message, or null on success. */
    suspend fun finishPairing(code: String): String? {
        val r = pairing ?: return context.getString(R.string.tvcontroller_not_started)
        return try {
            r.finishPairing(code)
            val host = r.host
            r.close()
            pairing = null
            // A typed address: the box may have been found meanwhile; if not, the browse learns its name once connected.
            val serviceName = pairingServiceName ?: found.value.firstOrNull { it.host == host }?.name
            settings.update { it.copy(tvHost = host, tvName = pairingName ?: context.getString(R.string.tvcontroller_default_name), tvPaired = true, tvServiceName = serviceName) }
            _error.value = null
            start()
            null
        } catch (e: InvalidAuthException) {
            if (r.isPairing) {
                // Caught on the tablet (a typo): the TV still shows the code.
                context.getString(R.string.tvcontroller_code_mismatch)
            } else {
                // The TV refused it and closed the pairing; any retry would fail.
                cancelPairing()
                context.getString(R.string.tvcontroller_code_refused)
            }
        } catch (e: AndroidTvException) {
            cancelPairing()
            context.getString(R.string.tvcontroller_pairing_closed)
        }
    }

    fun cancelPairing() {
        pairing?.close()
        pairing = null
        pairingServiceName = null
    }

    override suspend fun execute(deviceId: String, command: Command) {
        // Volume and mute: the Samsung while it is paired and answering, else the box (docs/TV.md).
        TvRules.soundOp(command)?.let { return router.run(it) }
        val r = connectedRemote()
        try {
            when (command) {
                is Command.SetPower -> if (r.isOn.value != command.on) r.sendKey(KeyCode.POWER)
                Command.Toggle -> r.sendKey(KeyCode.POWER)
                is Command.PressKey -> {
                    if (command.longPress) r.longPress(key(command.key)) else r.sendKey(key(command.key))
                    // Read often for a moment, so the button and the assistant see the change.
                    if (command.key in MEDIA_KEYS) link.burst()
                }
                is Command.LaunchApp -> {
                    val launch = TvRules.launch(command.app, settings.value.home.tvApps)
                        ?: throw CommandException(Say.TvApp.notFound(command.app))
                    // Not learned here: only once the TV reports it as its current app is it known to be
                    // installed under that package (a catalog package can be wrong for this TV).
                    val already = launch.packageName != null && r.currentApp.value == launch.packageName
                    r.launchApp(launch.target)
                    if (!already) checkLaunch(r, launch)
                }
                is Command.TypeText -> r.sendText(command.text)
                else -> throw CommandException(Say.Driver.tvCant())
            }
        } catch (e: AndroidTvException) {
            throw CommandException(Say.Driver.tvNoResponse(), e)
        }
    }

    /**
     * The protocol never says whether a launch worked, and TVs differ in which way they obey. So
     * after the reply has gone, watch the current app; if [launch] has not opened its package in
     * [LAUNCH_CHECK_MILLIS], send its other way once.
     */
    private fun checkLaunch(r: AndroidTvRemote, launch: TvRules.Launch) {
        val pkg = launch.packageName ?: return
        val fallback = launch.fallback ?: return
        scope.launch {
            val opened = withTimeoutOrNull(LAUNCH_CHECK_MILLIS) { r.currentApp.first { it == pkg } } != null
            if (opened || !r.isConnected) return@launch
            Log.i(TAG, "$pkg did not open by ${launch.target}; trying $fallback")
            try {
                r.launchApp(fallback)
            } catch (e: AndroidTvException) {
                Log.w(TAG, "Could not send the second way to open $pkg", e)
            }
        }
    }

    private fun learn(packageName: String?) {
        settings.update { s -> TvRules.learnCurrentApp(s.home, packageName, AppClock.millis()).let { if (it == s.home) s else s.copy(home = it) } }
    }

    private fun key(key: TvKey): KeyCode = when (key) {
        TvKey.UP -> KeyCode.DPAD_UP
        TvKey.DOWN -> KeyCode.DPAD_DOWN
        TvKey.LEFT -> KeyCode.DPAD_LEFT
        TvKey.RIGHT -> KeyCode.DPAD_RIGHT
        TvKey.OK -> KeyCode.DPAD_CENTER
        TvKey.BACK -> KeyCode.BACK
        TvKey.HOME -> KeyCode.HOME
        TvKey.MENU -> KeyCode.MENU
        TvKey.POWER -> KeyCode.POWER
        TvKey.SETTINGS -> KeyCode.SETTINGS
        TvKey.SEARCH -> KeyCode.SEARCH
        TvKey.VOLUME_UP -> KeyCode.VOLUME_UP
        TvKey.VOLUME_DOWN -> KeyCode.VOLUME_DOWN
        TvKey.MUTE -> KeyCode.VOLUME_MUTE
        TvKey.PLAY_PAUSE -> KeyCode.MEDIA_PLAY_PAUSE
        TvKey.PLAY -> KeyCode.MEDIA_PLAY
        TvKey.PAUSE -> KeyCode.MEDIA_PAUSE
        TvKey.STOP -> KeyCode.MEDIA_STOP
        TvKey.NEXT -> KeyCode.MEDIA_NEXT
        TvKey.PREVIOUS -> KeyCode.MEDIA_PREVIOUS
        TvKey.REWIND -> KeyCode.MEDIA_REWIND
        TvKey.FAST_FORWARD -> KeyCode.MEDIA_FAST_FORWARD
        TvKey.CHANNEL_UP -> KeyCode.CHANNEL_UP
        TvKey.CHANNEL_DOWN -> KeyCode.CHANNEL_DOWN
    }

    // ---- discovery ----------------------------------------------------------

    /** Setup lists the boxes announcing the remote service ([found]) until [stopDiscovery]. */
    @Synchronized
    fun startDiscovery() {
        listing = true
        updateWatch()
    }

    /** Setup closed: the browse goes on only while a TV is paired. */
    @Synchronized
    fun stopDiscovery() {
        listing = false
        updateWatch()
    }

    companion object {
        private const val TAG = "TvController"

        /** Netflix and YouTube came up within 3 s of a launch on the household's TV. */
        private const val LAUNCH_CHECK_MILLIS = 5_000L
        const val DEVICE_ID = "androidtv:main"

        /** A command waits this long for the session to connect: one attempt (5 s to connect and shake hands) and a little. */
        private const val CONNECT_WAIT_MILLIS = 6_000L

        /** Whether a box accepts this tablet ([accepts]): one connection, given up after this. */
        private const val CHECK_MILLIS = 8_000L
        private val MEDIA_KEYS = setOf(TvKey.PLAY, TvKey.PAUSE, TvKey.PLAY_PAUSE, TvKey.STOP, TvKey.NEXT, TvKey.PREVIOUS)
    }
}
