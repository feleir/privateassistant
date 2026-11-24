package dev.privateassistant.llmeval

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.HomeConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A home described in JSON, mirroring [Device] and [HomeConfig]:
 * `{"config": {...HomeConfig...}, "devices": [{"id", "name", "kind", "capabilities", "room", "state": {...}, "memberIds"}]}`.
 * Lets the same harness run on homes other than the built-in sample one.
 */
object HomeFile {
    @Serializable
    private data class StateJson(
        val online: Boolean = true,
        val on: Boolean? = null,
        val level: Float? = null,
        val colorTempK: Int? = null,
        val rgb: Int? = null,
        val currentApp: String? = null,
        val volume: Float? = null,
        val muted: Boolean? = null,
    )

    @Serializable
    private data class DeviceJson(
        val id: String,
        val name: String,
        val kind: DeviceKind,
        val capabilities: Set<Capability> = emptySet(),
        val room: String? = null,
        val state: StateJson = StateJson(),
        val memberIds: List<String> = emptyList(),
        val colorTempMinK: Int? = null,
        val colorTempMaxK: Int? = null,
    )

    @Serializable
    private data class HomeJson(val config: HomeConfig = HomeConfig(), val devices: List<DeviceJson>)

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): Pair<List<Device>, HomeConfig> {
        val home = json.decodeFromString<HomeJson>(text)
        val devices = home.devices.map { d ->
            val s = d.state
            Device(
                d.id, d.name, d.kind, d.capabilities,
                DeviceState(s.online, s.on, s.level, s.colorTempK, s.rgb, s.currentApp, s.volume, s.muted),
                room = d.room,
                colorTempRangeK = if (Capability.COLOR_TEMP in d.capabilities) (d.colorTempMinK ?: 2200)..(d.colorTempMaxK ?: 6000) else null,
                memberIds = d.memberIds,
            )
        }
        return devices to home.config
    }
}
