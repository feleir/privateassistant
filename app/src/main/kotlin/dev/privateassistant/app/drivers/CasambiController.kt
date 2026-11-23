package dev.privateassistant.app.drivers

import android.content.Context
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DriverStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class FoundNetwork(val name: String, val address: String)

// STUB — replaced once the protocol module is finished.
class CasambiController(context: Context, store: FileKeyValueStore, settings: SettingsStore, scope: CoroutineScope) : DeviceDriver {
    override val id = "casambi"
    override val devices: StateFlow<List<Device>> = MutableStateFlow(emptyList())
    override val status: StateFlow<DriverStatus> = MutableStateFlow(DriverStatus.NOT_CONFIGURED)
    val error: StateFlow<String?> = MutableStateFlow(null)
    val found: StateFlow<List<FoundNetwork>> = MutableStateFlow(emptyList())
    val scanning: StateFlow<Boolean> = MutableStateFlow(false)
    fun hasPermission() = true
    fun start() {}
    fun reconnect() {}
    fun forget() {}
    fun startScan() {}
    fun stopScan() {}
    suspend fun setup(address: String, name: String, password: String): String? = "stub"
    override suspend fun execute(deviceId: String, command: Command) {}
}
