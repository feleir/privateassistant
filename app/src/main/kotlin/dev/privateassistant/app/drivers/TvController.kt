package dev.privateassistant.app.drivers

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.privateassistant.androidtv.AndroidTvException
import dev.privateassistant.androidtv.AndroidTvRemote
import dev.privateassistant.androidtv.AppLinks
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
import dev.privateassistant.core.TvKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class FoundTv(val name: String, val host: String)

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
    private var discovery: NsdManager.DiscoveryListener? = null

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
                combine(r.connectionState, r.isOn, r.currentApp, r.volumeInfo) { conn, on, app, volume ->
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
                            currentApp = app?.let { pkg -> AppLinks.byPackage(pkg)?.name ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() } },
                            volume = volume?.takeIf { it.max > 0 }?.let { it.level.toFloat() / it.max },
                            muted = volume?.muted,
                        ),
                    )
                }.collect { _devices.value = listOf(it) }
            }
            r.keepConnected(this) {
                _error.value = "The TV no longer accepts this tablet. Remove it and pair again."
                _status.value = DriverStatus.ERROR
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
        settings.update { it.copy(tvHost = null, tvName = null, tvPaired = false) }
        _error.value = null
        _devices.value = emptyList()
        _status.value = DriverStatus.NOT_CONFIGURED
    }

    /** Asks the TV to show a pairing code. Returns an error message, or null on success. */
    suspend fun startPairing(host: String, name: String?): String? {
        cancelPairing()
        val r = AndroidTvRemote(host, certificates, clientName = "Home tablet")
        return try {
            pairingName = name ?: runCatching { r.getNameAndMac().name }.getOrNull()
            r.startPairing()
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
            settings.update { it.copy(tvHost = host, tvName = pairingName ?: "TV", tvPaired = true) }
            _error.value = null
            start()
            null
        } catch (e: InvalidAuthException) {
            "That code wasn't accepted. Check it and try again."
        } catch (e: AndroidTvException) {
            cancelPairing()
            "The TV closed the pairing. Start again."
        }
    }

    fun cancelPairing() {
        pairing?.close()
        pairing = null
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
                    val known = AppLinks.byName(command.app)
                    when {
                        known != null -> r.launchApp(known)
                        '.' in command.app || ':' in command.app -> r.launchApp(command.app)
                        else -> throw CommandException("I don't know how to open ${command.app} on the TV.")
                    }
                }
                is Command.TypeText -> r.sendText(command.text)
                else -> throw CommandException("The TV can't do that.")
            }
        } catch (e: AndroidTvException) {
            throw CommandException("The TV didn't respond.", e)
        }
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
                @Suppress("DEPRECATION")
                runCatching {
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host?.hostAddress ?: return
                            _found.update { list -> (list.filterNot { it.host == host } + FoundTv(info.serviceName, host)).sortedBy { it.name } }
                        }
                    })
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
        private const val SERVICE_TYPE = "_androidtvremote2._tcp"
        const val DEVICE_ID = "androidtv:main"
    }
}
