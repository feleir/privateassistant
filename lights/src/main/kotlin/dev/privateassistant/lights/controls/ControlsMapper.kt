package dev.privateassistant.lights.controls

import android.app.PendingIntent
import android.content.Context
import android.service.controls.Control
import android.service.controls.DeviceTypes
import android.service.controls.actions.BooleanAction
import android.service.controls.actions.CommandAction
import android.service.controls.actions.ControlAction
import android.service.controls.actions.FloatAction
import android.service.controls.templates.ControlButton
import android.service.controls.templates.ControlTemplate
import android.service.controls.templates.RangeTemplate
import android.service.controls.templates.StatelessTemplate
import android.service.controls.templates.ToggleRangeTemplate
import android.service.controls.templates.ToggleTemplate
import dev.privateassistant.lights.R
import dev.privateassistant.lights.casambi.ConnectionPhase
import dev.privateassistant.lights.casambi.LightsSnapshot
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import kotlin.math.roundToInt

/** Parsed identifier for an Android Device Control tile. */
sealed interface ControlTarget {
    data class Group(val id: Int) : ControlTarget
    data class Unit(val id: Int) : ControlTarget
    data class Scene(val id: Int) : ControlTarget
    data object AllOff : ControlTarget
}

/** Command surface invoked when SystemUI dispatches a [ControlAction]. */
interface ControlCommandExecutor {
    suspend fun setAllOff()
    suspend fun setGroupOn(groupId: Int, on: Boolean)
    suspend fun setGroupLevel(groupId: Int, level: Int)
    suspend fun setUnitOn(unitId: Int, on: Boolean)
    suspend fun setUnitLevel(unitId: Int, level: Int)
    suspend fun activateScene(sceneId: Int)
}

class ManagerControlExecutor(private val manager: PhoneCasambiManager) : ControlCommandExecutor {
    override suspend fun setAllOff() = manager.setAllOff()
    override suspend fun setGroupOn(groupId: Int, on: Boolean) = manager.setGroupOn(groupId, on)
    override suspend fun setGroupLevel(groupId: Int, level: Int) = manager.setGroupLevel(groupId, level)
    override suspend fun setUnitOn(unitId: Int, on: Boolean) = manager.setUnitOn(unitId, on)
    override suspend fun setUnitLevel(unitId: Int, level: Int) = manager.setUnitLevel(unitId, level)
    override suspend fun activateScene(sceneId: Int) = manager.activateScene(sceneId)
}

data class ControlLabels(
    val appName: String = "Lights",
    val allOffTitle: String = "All lights off",
    val allOffSubtitle: String = "Turn off every light",
    val scenesZone: String = "Scenes",
    val sceneSubtitle: String = "Scene",
    val groupSubtitle: String = "Room",
    val lightSubtitle: String = "Light",
    val stateOn: String = "On",
    val stateOff: String = "Off",
    val tapToRun: String = "Tap to run",
    val connecting: String = "Connecting…",
) {
    companion object {
        fun from(context: Context) = ControlLabels(
            appName = context.getString(R.string.app_name),
            allOffTitle = context.getString(R.string.controls_all_off_title),
            allOffSubtitle = context.getString(R.string.controls_all_off_subtitle),
            scenesZone = context.getString(R.string.controls_scenes_zone),
            sceneSubtitle = context.getString(R.string.controls_scene_subtitle),
            groupSubtitle = context.getString(R.string.controls_group_subtitle),
            lightSubtitle = context.getString(R.string.controls_light_subtitle),
            stateOn = context.getString(R.string.widget_state_on),
            stateOff = context.getString(R.string.widget_state_off),
            tapToRun = context.getString(R.string.controls_tap_to_run),
            connecting = context.getString(R.string.controls_connecting),
        )
    }
}

/**
 * Pure mapping between [LightsSnapshot] and Android Device Controls (`Control`, `ControlTemplate`,
 * and `ControlAction`).
 */
object ControlsMapper {
    const val ALL_OFF_ID = "all:off"

    fun formatId(target: ControlTarget): String = when (target) {
        is ControlTarget.Group -> "group:${target.id}"
        is ControlTarget.Unit -> "unit:${target.id}"
        is ControlTarget.Scene -> "scene:${target.id}"
        ControlTarget.AllOff -> ALL_OFF_ID
    }

    fun parseId(controlId: String): ControlTarget? {
        if (controlId == ALL_OFF_ID) return ControlTarget.AllOff
        val parts = controlId.split(':')
        if (parts.size != 2) return null
        val id = parts[1].toIntOrNull() ?: return null
        return when (parts[0]) {
            "group" -> ControlTarget.Group(id)
            "unit" -> ControlTarget.Unit(id)
            "scene" -> ControlTarget.Scene(id)
            else -> null
        }
    }

    fun levelToPercent(level: Int): Float =
        ((level.coerceIn(0, 255) / 255f) * 100f).roundToInt().toFloat()

    fun percentToLevel(percent: Float): Int =
        ((percent.coerceIn(0f, 100f) / 100f) * 255f).roundToInt()

    fun buildStatelessControls(
        snapshot: LightsSnapshot,
        pendingIntent: PendingIntent,
        labels: ControlLabels = ControlLabels(),
    ): List<Control> {
        if (!snapshot.isConfigured) return emptyList()
        val structure = snapshot.networkName?.takeIf { it.isNotBlank() } ?: labels.appName
        val groupNameById = snapshot.groups.associate { it.id to it.name }
        val out = ArrayList<Control>()

        out += Control.StatelessBuilder(ALL_OFF_ID, pendingIntent)
            .setTitle(labels.allOffTitle)
            .setSubtitle(labels.allOffSubtitle)
            .setStructure(structure)
            .setDeviceType(DeviceTypes.TYPE_LIGHT)
            .build()

        for (group in snapshot.groups) {
            out += Control.StatelessBuilder(formatId(ControlTarget.Group(group.id)), pendingIntent)
                .setTitle(group.name)
                .setSubtitle(labels.groupSubtitle)
                .setStructure(structure)
                .setZone(group.name)
                .setDeviceType(DeviceTypes.TYPE_LIGHT)
                .build()
        }

        for (unit in snapshot.units) {
            val builder = Control.StatelessBuilder(formatId(ControlTarget.Unit(unit.id)), pendingIntent)
                .setTitle(unit.name)
                .setSubtitle(labels.lightSubtitle)
                .setStructure(structure)
                .setDeviceType(DeviceTypes.TYPE_LIGHT)
            unit.groupId?.let { groupNameById[it] }?.let { builder.setZone(it) }
            out += builder.build()
        }

        for (scene in snapshot.scenes) {
            out += Control.StatelessBuilder(formatId(ControlTarget.Scene(scene.id)), pendingIntent)
                .setTitle(scene.name)
                .setSubtitle(labels.sceneSubtitle)
                .setStructure(structure)
                .setZone(labels.scenesZone)
                .setDeviceType(DeviceTypes.TYPE_ROUTINE)
                .build()
        }
        return out
    }

    fun buildStatefulControl(
        controlId: String,
        snapshot: LightsSnapshot,
        phase: ConnectionPhase,
        pendingIntent: PendingIntent,
        labels: ControlLabels = ControlLabels(),
    ): Control {
        val structure = snapshot.networkName?.takeIf { it.isNotBlank() } ?: labels.appName
        if (!snapshot.isConfigured) {
            return Control.StatefulBuilder(controlId, pendingIntent)
                .setTitle(labels.appName)
                .setDeviceType(DeviceTypes.TYPE_LIGHT)
                .setStatus(Control.STATUS_NOT_FOUND)
                .setControlTemplate(ControlTemplate.getNoTemplateObject())
                .build()
        }

        val target = parseId(controlId) ?: return notFound(controlId, structure, pendingIntent, labels)
        return when (target) {
            ControlTarget.AllOff -> Control.StatefulBuilder(controlId, pendingIntent)
                .setTitle(labels.allOffTitle)
                .setSubtitle(labels.allOffSubtitle)
                .setStructure(structure)
                .setDeviceType(DeviceTypes.TYPE_LIGHT)
                .setStatus(Control.STATUS_OK)
                .setStatusText(if (phase == ConnectionPhase.CONNECTING) labels.connecting else labels.tapToRun)
                .setControlTemplate(StatelessTemplate(controlId))
                .build()

            is ControlTarget.Scene -> {
                val scene = snapshot.scenes.firstOrNull { it.id == target.id }
                    ?: return notFound(controlId, structure, pendingIntent, labels)
                Control.StatefulBuilder(controlId, pendingIntent)
                    .setTitle(scene.name)
                    .setSubtitle(labels.sceneSubtitle)
                    .setStructure(structure)
                    .setZone(labels.scenesZone)
                    .setDeviceType(DeviceTypes.TYPE_ROUTINE)
                    .setStatus(Control.STATUS_OK)
                    .setStatusText(if (phase == ConnectionPhase.CONNECTING) labels.connecting else labels.tapToRun)
                    .setControlTemplate(StatelessTemplate(controlId))
                    .build()
            }

            is ControlTarget.Group -> {
                val group = snapshot.groups.firstOrNull { it.id == target.id }
                    ?: return notFound(controlId, structure, pendingIntent, labels)
                val template = buildLightTemplate(
                    controlId = controlId,
                    isOn = group.isOn,
                    level = group.level,
                    supportsDimmer = group.supportsDimmer,
                    actionDescription = group.name,
                )
                Control.StatefulBuilder(controlId, pendingIntent)
                    .setTitle(group.name)
                    .setSubtitle(labels.groupSubtitle)
                    .setStructure(structure)
                    .setZone(group.name)
                    .setDeviceType(DeviceTypes.TYPE_LIGHT)
                    .setStatus(Control.STATUS_OK)
                    .setStatusText(lightStatusText(group.isOn, group.level, group.supportsDimmer, phase, labels))
                    .setControlTemplate(template)
                    .build()
            }

            is ControlTarget.Unit -> {
                val unit = snapshot.units.firstOrNull { it.id == target.id }
                    ?: return notFound(controlId, structure, pendingIntent, labels)
                val zone = unit.groupId?.let { gid -> snapshot.groups.firstOrNull { it.id == gid }?.name }
                val template = buildLightTemplate(
                    controlId = controlId,
                    isOn = unit.isOn,
                    level = unit.level,
                    supportsDimmer = unit.supportsDimmer,
                    actionDescription = unit.name,
                )
                val builder = Control.StatefulBuilder(controlId, pendingIntent)
                    .setTitle(unit.name)
                    .setSubtitle(labels.lightSubtitle)
                    .setStructure(structure)
                    .setDeviceType(DeviceTypes.TYPE_LIGHT)
                    .setStatus(Control.STATUS_OK)
                    .setStatusText(lightStatusText(unit.isOn, unit.level, unit.supportsDimmer, phase, labels))
                    .setControlTemplate(template)
                if (zone != null) builder.setZone(zone)
                builder.build()
            }
        }
    }

    fun buildLightTemplate(
        controlId: String,
        isOn: Boolean,
        level: Int,
        supportsDimmer: Boolean,
        actionDescription: String,
    ): ControlTemplate {
        val button = ControlButton(isOn, actionDescription)
        return if (supportsDimmer) {
            val pct = if (isOn) levelToPercent(level) else 0f
            val range = RangeTemplate("$controlId:range", 0f, 100f, pct, 5f, "%.0f%%")
            ToggleRangeTemplate(controlId, button, range)
        } else {
            ToggleTemplate(controlId, button)
        }
    }

    private fun lightStatusText(
        isOn: Boolean,
        level: Int,
        supportsDimmer: Boolean,
        phase: ConnectionPhase,
        labels: ControlLabels,
    ): String {
        if (phase == ConnectionPhase.CONNECTING) return labels.connecting
        if (!isOn) return labels.stateOff
        return if (supportsDimmer) "${levelToPercent(level).toInt()}%" else labels.stateOn
    }

    private fun notFound(
        controlId: String,
        structure: String,
        pendingIntent: PendingIntent,
        labels: ControlLabels,
    ): Control = Control.StatefulBuilder(controlId, pendingIntent)
        .setTitle(labels.appName)
        .setStructure(structure)
        .setDeviceType(DeviceTypes.TYPE_LIGHT)
        .setStatus(Control.STATUS_NOT_FOUND)
        .setControlTemplate(ControlTemplate.getNoTemplateObject())
        .build()

    /**
     * Dispatches a SystemUI [ControlAction] to [executor].
     * @return `true` if handled successfully (`RESPONSE_OK`), `false` if unsupported or failed.
     */
    suspend fun dispatchAction(
        controlId: String,
        action: ControlAction,
        executor: ControlCommandExecutor,
    ): Boolean {
        val target = parseId(controlId) ?: return false
        return when (target) {
            ControlTarget.AllOff -> when (action) {
                is CommandAction -> {
                    executor.setAllOff()
                    true
                }
                else -> false
            }
            is ControlTarget.Scene -> when (action) {
                is CommandAction -> {
                    executor.activateScene(target.id)
                    true
                }
                else -> false
            }
            is ControlTarget.Group -> when (action) {
                is BooleanAction -> {
                    executor.setGroupOn(target.id, action.newState)
                    true
                }
                is FloatAction -> {
                    executor.setGroupLevel(target.id, percentToLevel(action.newValue))
                    true
                }
                else -> false
            }
            is ControlTarget.Unit -> when (action) {
                is BooleanAction -> {
                    executor.setUnitOn(target.id, action.newState)
                    true
                }
                is FloatAction -> {
                    executor.setUnitLevel(target.id, percentToLevel(action.newValue))
                    true
                }
                else -> false
            }
        }
    }
}
