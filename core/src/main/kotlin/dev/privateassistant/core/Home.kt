package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One integration (Casambi, Android TV, …). Implementations push state; they never block callers on I/O setup. */
interface DeviceDriver {
    /** Prefix of every device id this driver owns, e.g. `casambi`. */
    val id: String
    val devices: StateFlow<List<Device>>
    val status: StateFlow<DriverStatus>

    /** @throws CommandException when the command cannot be carried out. */
    suspend fun execute(deviceId: String, command: Command)
}

/** The single source of truth for devices: merges all drivers and applies the user's [HomeConfig]. */
class Home(private val scope: CoroutineScope, config: HomeConfig = HomeConfig()) {
    private val drivers = MutableStateFlow<List<DeviceDriver>>(emptyList())
    private val _config = MutableStateFlow(config)
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _reported = MutableStateFlow<List<Device>>(emptyList())
    private var collectJob: Job? = null

    val config: StateFlow<HomeConfig> = _config.asStateFlow()

    /** All visible devices with rooms from [HomeConfig] applied. */
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    /** Every device exactly as its driver reports it, before [HomeConfig] is applied; for the room editor. */
    val reported: StateFlow<List<Device>> = _reported.asStateFlow()

    fun updateConfig(transform: (HomeConfig) -> HomeConfig) {
        _config.update(transform)
    }

    fun addDriver(driver: DeviceDriver) {
        drivers.update { it.filterNot { d -> d.id == driver.id } + driver }
        resubscribe()
    }

    fun driver(id: String): DeviceDriver? = drivers.value.firstOrNull { it.id == id }

    fun device(id: String): Device? = _devices.value.firstOrNull { it.id == id }

    suspend fun execute(deviceId: String, command: Command) {
        val driver = drivers.value.firstOrNull { deviceId.startsWith(it.id + ":") }
            ?: throw CommandException(Say.Tool.noDriver(deviceId))
        driver.execute(deviceId, command)
    }

    private fun resubscribe() {
        collectJob?.cancel()
        val current = drivers.value
        collectJob = scope.launch {
            val flows = current.map { it.devices }
            if (flows.isEmpty()) {
                _devices.value = emptyList()
                _reported.value = emptyList()
                return@launch
            }
            combine(combine(flows) { lists -> lists.flatMap { it } }, _config) { all, cfg -> all to cfg.applyTo(all) }
                .collect { (all, visible) ->
                    _reported.value = all
                    _devices.value = visible
                }
        }
    }
}
