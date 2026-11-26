package dev.privateassistant.app.drivers

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.privateassistant.androidtv.AndroidTvException
import dev.privateassistant.androidtv.AndroidTvRemote
import dev.privateassistant.androidtv.ConnectionState
import dev.privateassistant.androidtv.FileCertificateStore
import dev.privateassistant.androidtv.InvalidAuthException
import dev.privateassistant.androidtv.KeyCode
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** A TV found on the network. [name] is its network service name. */
data class FoundTv(val name: String, val host: String)

/** Pure decisions of [TvController], kept apart so they can be tested without Android. */
object TvRules {
    /** Mute when ducking only a TV that is on and reported as not muted: the mute key toggles. */
    fun shouldMuteForDuck(isOn: Boolean?, muted: Boolean?): Boolean = isOn == true && muted == false

    /** Unmute after ducking only if we muted it and nobody has unmuted it since. */
    fun shouldUnmuteAfterDuck(mutedByUs: Boolean, muted: Boolean?): Boolean = mutedByUs && muted != false

    /**
     * The address of the paired TV among [found]: matched by its saved service name, else by its
     * name. Null if it is not there or the match is ambiguous.
     */
    fun rediscoveredHost(found: List<FoundTv>, serviceName: String?, tvName: String?): String? {
        for (wanted in listOfNotNull(serviceName, tvName)) {
            val hosts = found.filter { it.name == wanted }.map { it.host }.distinct()
            if (hosts.size == 1) return hosts.single()
            if (hosts.size > 1) return null
        }
        return null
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
}

/** Adapts the Android TV remote protocol to the home model and handles discovery and pairing. */
class TvController(
    private val context: Context,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) : DeviceDriver {
    override val id = "androidtv"

    private val certificates = FileCertificateStore(File(context.filesDir, "drivers/tv").apply { mkdirs() })
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _status = MutableStateFlow(DriverStatus.NOT_CONFIGURED)
    private val _error = MutableStateFlow<String?>(null)
    private val _found = MutableStateFlow<List<FoundTv>>(emptyList())

    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val status: StateFlow<DriverStatus> = _status.asStateFlow()
    val error: StateFlow<String?> = _error.asStateFlow()
    val found: StateFlow<List<FoundTv>> = _found.asStateFlow()

    private var remote: AndroidTvRemote? = null
    private var session: Job? = null
    private var pairing: AndroidTvRemote? = null
    private var pairingName: String? = null
    private var pairingServiceName: String? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    private val duckLock = Mutex()
    @Volatile private var duckWanted = false
    private var mutedByUs = false

    /** Whether a pairing is open and waiting for the code. False after the TV rejected a code: start again. */
    val isPairing: Boolean get() = pairing?.isPairing == true

    /** Connects to the paired TV, if there is one, and keeps reconnecting. */
    @Synchronized
    fun start() {
        val s = settings.value
        val host = s.tvHost
        if (!s.tvPaired || host == null) {
            _status.value = DriverStatus.NOT_CONFIGURED
            _devices.value = emptyList()
            return
        }
        stopSession()
        val r = AndroidTvRemote(host, certificates, clientName = "Home tablet")
        remote = r
        val name = s.tvName ?: "TV"
        session = scope.launch {
            launch {
                combine(r.connectionState, r.isOn, r.currentApp, r.volumeInfo, settings.settings.map { it.home.tvApps }.distinctUntilChanged()) { conn, on, app, volume, apps ->
                    _status.value = when (conn) {
                        ConnectionState.CONNECTED -> DriverStatus.CONNECTED
                        ConnectionState.CONNECTING -> DriverStatus.CONNECTING
                        ConnectionState.DISCONNECTED -> DriverStatus.DISCONNECTED
                        ConnectionState.PAIRING_REQUIRED -> DriverStatus.ERROR
                    }
                    val connected = conn == ConnectionState.CONNECTED
                    Device(
                        DEVICE_ID, name, DeviceKind.TV,
                        setOf(Capability.ON_OFF, Capability.MEDIA_REMOTE, Capability.VOLUME, Capability.APP_LAUNCH, Capability.TEXT_INPUT),
                        DeviceState(
                            online = connected,
                            on = if (connected) on else null,
                            currentApp = TvRules.currentAppName(app, apps),
                            volume = volume?.takeIf { it.max > 0 }?.let { it.level.toFloat() / it.max },
                            muted = volume?.muted,
                        ),
                    )
                }.collect { _devices.value = listOf(it) }
            }
            // Every app the TV shows becomes one of the household's TV apps (Settings → Your home → TV apps).
            launch { r.currentApp.collect { pkg -> learn(pkg) } }
            // If the TV stops answering, it may have a new address: look for it by name.
            launch {
                r.connectionState.collectLatest { state ->
                    if (state == ConnectionState.CONNECTED || state == ConnectionState.PAIRING_REQUIRED) return@collectLatest
                    var wait = REDISCOVER_AFTER_MS
                    while (true) {
                        delay(wait)
                        if (rediscover(host)) return@collectLatest
                        wait = (wait * 2).coerceAtMost(REDISCOVER_MAX_MS)
                    }
                }
            }
            r.keepConnected(this) {
                _error.value = "The TV no longer accepts this tablet. Remove it and pair again."
                _status.value = DriverStatus.ERROR
            }
        }
    }

    /**
     * Searches the network for the paired TV by its service name. If it answers at another
     * address, the stored address is updated and the connection restarted.
     * @return true if the TV was found at a new address.
     */
    private suspend fun rediscover(oldHost: String): Boolean {
        val s = settings.value
        if (!s.tvPaired || s.tvHost != oldHost) return false
        if (s.tvServiceName == null && s.tvName == null) return false
        val found = discoverOnce(REDISCOVER_SCAN_MS)
        val host = TvRules.rediscoveredHost(found, s.tvServiceName, s.tvName) ?: return false
        if (host == oldHost) return false
        Log.i(TAG, "The TV moved to a new address")
        val serviceName = s.tvServiceName ?: found.firstOrNull { it.host == host }?.name
        settings.update { if (it.tvHost == oldHost) it.copy(tvHost = host, tvServiceName = serviceName) else it }
        // Restarting cancels this session, so it runs outside it.
        scope.launch { start() }
        return true
    }

    /** Runs one network search for [millis] and returns every TV that could be resolved. */
    private suspend fun discoverOnce(millis: Long): List<FoundTv> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val results = java.util.concurrent.CopyOnWriteArrayList<FoundTv>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                resolve(nsd, service) { results.add(it) }
            }
        }
        if (runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) return emptyList()
        try {
            delay(millis)
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return results.toList()
    }

    private fun resolve(nsd: NsdManager, service: NsdServiceInfo, onResolved: (FoundTv) -> Unit) {
        @Suppress("DEPRECATION")
        runCatching {
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress ?: return
                    onResolved(FoundTv(info.serviceName, host))
                }
            })
        }
    }

    /**
     * Turns the TV's sound off while the assistant listens. With [ducked] true, a TV that is on
     * and not muted is muted and remembered as muted by us; with false it is unmuted only if we
     * muted it and it is still muted. Only the latest call counts; safe to call from any thread.
     */
    fun setDucked(ducked: Boolean) {
        duckWanted = ducked
        scope.launch {
            duckLock.withLock {
                if (duckWanted != ducked) return@withLock
                val r = remote?.takeIf { it.isConnected }
                try {
                    if (ducked) {
                        if (!mutedByUs && r != null && TvRules.shouldMuteForDuck(r.isOn.value, r.volumeInfo.value?.muted)) {
                            r.sendKey(KeyCode.VOLUME_MUTE)
                            mutedByUs = true
                        }
                    } else if (mutedByUs) {
                        mutedByUs = false
                        if (r != null && TvRules.shouldUnmuteAfterDuck(true, r.volumeInfo.value?.muted)) r.sendKey(KeyCode.VOLUME_MUTE)
                    }
                } catch (e: AndroidTvException) {
                    Log.w(TAG, "Could not change the TV's mute for listening", e)
                }
            }
        }
    }

    private fun stopSession() {
        session?.cancel()
        session = null
        remote?.close()
        remote = null
    }

    @Synchronized
    fun forget() {
        stopSession()
        settings.update { it.copy(tvHost = null, tvName = null, tvPaired = false, tvServiceName = null) }
        mutedByUs = false
        _error.value = null
        _devices.value = emptyList()
        _status.value = DriverStatus.NOT_CONFIGURED
    }

    /** Asks the TV to show a pairing code. Returns an error message, or null on success. */
    suspend fun startPairing(host: String, name: String?): String? {
        cancelPairing()
        val r = AndroidTvRemote(host, certificates, clientName = "Home tablet")
        return try {
            r.startPairing()
            // Only now does a client certificate exist on a first pairing; the TV's name comes from its certificate.
            pairingName = r.pairingTvIdentity?.name?.takeIf { it.isNotBlank() } ?: name
            pairingServiceName = _found.value.firstOrNull { it.host == host }?.name ?: name
            pairing = r
            null
        } catch (e: AndroidTvException) {
            r.close()
            "Couldn't reach the TV at $host. Check it is on and on the same network."
        }
    }

    /** Completes pairing with the code from the TV screen. Returns an error message, or null on success. */
    suspend fun finishPairing(code: String): String? {
        val r = pairing ?: return "Pairing was not started."
        return try {
            r.finishPairing(code)
            val host = r.host
            r.close()
            pairing = null
            settings.update { it.copy(tvHost = host, tvName = pairingName ?: "TV", tvPaired = true, tvServiceName = pairingServiceName) }
            _error.value = null
            start()
            null
        } catch (e: InvalidAuthException) {
            if (r.isPairing) {
                // Caught on the tablet (a typo): the TV still shows the code.
                "That code doesn't match the one on the TV. Check it and try again."
            } else {
                // The TV refused it and closed the pairing; any retry would fail.
                cancelPairing()
                "The TV didn't accept that code. Start pairing again to get a new code."
            }
        } catch (e: AndroidTvException) {
            cancelPairing()
            "The TV closed the pairing. Start again."
        }
    }

    fun cancelPairing() {
        pairing?.close()
        pairing = null
        pairingServiceName = null
    }

    override suspend fun execute(deviceId: String, command: Command) {
        val r = remote?.takeIf { it.isConnected } ?: throw CommandException("The TV isn't reachable.")
        try {
            when (command) {
                is Command.SetPower -> if (r.isOn.value != command.on) r.sendKey(KeyCode.POWER)
                Command.Toggle -> r.sendKey(KeyCode.POWER)
                is Command.PressKey -> if (command.longPress) r.longPress(key(command.key)) else r.sendKey(key(command.key))
                is Command.AdjustVolume -> repeat(kotlin.math.abs(command.steps).coerceAtMost(20)) {
                    r.sendKey(if (command.steps > 0) KeyCode.VOLUME_UP else KeyCode.VOLUME_DOWN)
                    delay(120)
                }
                is Command.SetVolume -> {
                    val max = r.volumeInfo.value?.max?.takeIf { it > 0 } ?: throw CommandException("The TV doesn't report its volume.")
                    if (!r.setVolume(Math.round(command.level.coerceIn(0f, 1f) * max))) throw CommandException("The TV volume didn't change.")
                }
                is Command.LaunchApp -> {
                    val launch = TvRules.launch(command.app, settings.value.home.tvApps)
                        ?: throw CommandException("I don't see ${command.app} on the TV. Say the app's name as it appears, or add it in Settings under TV.")
                    // Not learned here: only once the TV reports it as its current app is it known to be
                    // installed under that package (a catalog package can be wrong for this TV).
                    val already = launch.packageName != null && r.currentApp.value == launch.packageName
                    r.launchApp(launch.target)
                    if (!already) checkLaunch(r, launch)
                }
                is Command.TypeText -> r.sendText(command.text)
                else -> throw CommandException("The TV can't do that.")
            }
        } catch (e: AndroidTvException) {
            throw CommandException("The TV didn't respond.", e)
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
        settings.update { s -> TvRules.learnCurrentApp(s.home, packageName, System.currentTimeMillis()).let { if (it == s.home) s else s.copy(home = it) } }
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

    /** Looks for TVs announcing the remote service on the local network. */
    @Synchronized
    fun startDiscovery() {
        if (discovery != null) return
        val nsd = context.getSystemService(NsdManager::class.java) ?: return
        _found.value = emptyList()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "TV discovery failed: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                resolve(nsd, service) { tv ->
                    _found.update { list -> (list.filterNot { it.host == tv.host } + tv).sortedBy { it.name } }
                }
            }
        }
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { discovery = listener }
    }

    @Synchronized
    fun stopDiscovery() {
        val listener = discovery ?: return
        discovery = null
        runCatching { context.getSystemService(NsdManager::class.java)?.stopServiceDiscovery(listener) }
    }

    companion object {
        private const val TAG = "TvController"

        /** Netflix and YouTube came up within 3 s of a launch on the household's TV. */
        private const val LAUNCH_CHECK_MILLIS = 5_000L
        private const val SERVICE_TYPE = "_androidtvremote2._tcp"
        const val DEVICE_ID = "androidtv:main"
        private const val REDISCOVER_AFTER_MS = 30_000L
        private const val REDISCOVER_MAX_MS = 10 * 60_000L
        private const val REDISCOVER_SCAN_MS = 8_000L
    }
}
