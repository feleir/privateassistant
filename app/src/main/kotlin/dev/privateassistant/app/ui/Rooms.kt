package dev.privateassistant.app.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.LightActivity
import dev.privateassistant.app.LightFailure
import dev.privateassistant.app.R
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig
import kotlin.math.roundToInt

/**
 * The card for lights that are in no room, as a key: what they are grouped under, what a room icon chosen for that
 * card is saved under ([HomeConfig.roomIcons]) and what the room editor compares names with. It is never shown:
 * [roomTitle] shows it as rooms_other_lights. Kept as these words, so icons saved before step 0.3 still match.
 */
const val OTHER_LIGHTS = "Other lights"

/** A room's name as shown: the household's (or Casambi's) name as it is, and [OTHER_LIGHTS] in words. */
fun roomTitle(context: Context, name: String): String = if (name == OTHER_LIGHTS) context.getString(R.string.rooms_other_lights) else name

/** [roomTitle] in a composable. */
@Composable
fun roomTitle(name: String): String = if (name == OTHER_LIGHTS) stringResource(R.string.rooms_other_lights) else name

/** The room's name as shown ([roomTitle]); [Room.name] stays the key. */
val Room.title: String
    @Composable get() = roomTitle(name)

/** The lowest brightness Home sends: below it a light looks off, and "off" is the switch's job. */
const val MIN_LEVEL = 0.05f

/** Lights that belong together. This, not the single fixture, is what people switch. */
class Room(val name: String, val lights: List<Device>, private val group: Device?) {
    /** The lights that report. One that doesn't (wall switch off) is a Settings matter; the card describes the rest. */
    private val answering: List<Device> get() = lights.filter { it.state.online }
    /** Lit lights that report: a silent light's last-known "on" doesn't count. */
    val lit: List<Device> get() = answering.filter { it.state.on == true }
    val anyOn: Boolean get() = lit.isNotEmpty()
    val allSilent: Boolean get() = answering.isEmpty()
    val canDim: Boolean get() = lights.any { it.can(Capability.DIM) }
    val level: Float get() = lit.mapNotNull { it.state.level }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: if (anyOn) 1f else 0f

    /** True when the status word already carries the brightness ("On 80%"), so the bar need not repeat it. */
    val statusShowsLevel: Boolean get() = anyOn && lit.size == answering.size && canDim

    /** The room in words, always shown: "Off", "On 80%", "1 of 2 on", "No signal". */
    fun summary(context: Context): String = when {
        allSilent -> context.getString(R.string.rooms_no_signal)
        !anyOn -> context.getString(R.string.rooms_off)
        lit.size == answering.size -> if (canDim) context.getString(R.string.rooms_on_percent, (level * 100).roundToInt()) else context.getString(R.string.rooms_on)
        else -> context.getString(R.string.rooms_some_on, lit.size, answering.size)
    }

    /** What a command to the whole room goes to: the Casambi group when it is exactly this room's lights, otherwise each light. */
    val targets: List<String> get() = group?.let { listOf(it.id) } ?: lights.map { it.id }

    /**
     * What a brightness change goes to. In a partly lit room only the lit lights: a level sent to a
     * light that is off turns it on, so dimming "1 of 2 on" must not light the other one
     * (docs/UX.md). The group is used only when every light is lit (or none is).
     */
    val levelTargets: List<String> get() = if (lit.isEmpty() || lit.size == lights.size) targets else lit.map { it.id }

    /** The lights a command to [target] changes: the group stands for every light on this card. */
    fun lightsOf(target: String): Set<String> = if (target == group?.id) lights.map { it.id }.toSet() else setOf(target)

    /** The room's lights, by id: what a failure or a pending command on this card is looked up by. */
    val lightIds: Set<String> get() = lights.map { it.id }.toSet()

    /** Sends [command] to the room through [send]; the card shows it at once and the lights confirm it ([dev.privateassistant.app.LightRequests]). */
    fun send(command: Command, send: SendToLights) {
        for (id in targets) send(id, command, lightsOf(id), name)
    }

    /** Sets the room's brightness on [levelTargets] through [send], never below the lowest level a light stays on at. */
    fun sendLevel(level: Float, send: SendToLights) {
        val command = Command.SetLevel(level.coerceIn(MIN_LEVEL, 1f))
        for (id in levelTargets) send(id, command, lightsOf(id), name)
    }
}

/**
 * How Home's cards, rows, tiles and light rows send a command: to [target] (a light or a group) on behalf of [lights],
 * named [label] if it fails. In the app it is [dev.privateassistant.app.AppGraph.sendToLights], so the composables never
 * hold the graph and a test can pass a list to collect into.
 */
typealias SendToLights = (target: String, command: Command, lights: Collection<String>, label: String) -> Unit

/**
 * A room as Home can switch it, the same in every layout: [switchable] unless the lights are out as a whole ([linkDown])
 * or none of the room's lights answers; [on] only while switchable; [failed] the command that didn't take, shown only
 * while the room can be switched again. Each layout keeps its own click model (Classic's card and a Bands tile are the
 * switch, a Clock-first row opens the room); the rule for TalkBack is the same in all three: a node carries a
 * toggleable state only while a tap on it switches the room.
 */
data class RoomSwitchState(val switchable: Boolean, val on: Boolean, val failed: LightActivity.Failed?)

/** [RoomSwitchState] for [room], given what was last asked of its lights ([activity]) and whether the link is down. */
fun roomSwitchState(room: Room, activity: LightActivity, linkDown: Boolean): RoomSwitchState {
    val switchable = !linkDown && !room.allSilent
    return RoomSwitchState(
        switchable = switchable,
        on = room.anyOn && switchable,
        failed = (activity as? LightActivity.Failed)?.takeIf { switchable },
    )
}

/**
 * A card's or a light row's status while a command is on its way: "Turning on…" / "Turning off…" for a
 * switch, otherwise [summary] ("On 60%"), which already shows the brightness or tone just asked for.
 * After a failure it is the reported state again; "Didn't respond" is said beside it ([lightStateDescription]).
 */
fun lightStatus(context: Context, summary: String, activity: LightActivity): String = when ((activity as? LightActivity.Pending)?.turningOn) {
    true -> context.getString(R.string.rooms_turning_on)
    false -> context.getString(R.string.rooms_turning_off)
    null -> summary
}

/** What TalkBack reads as the state: the status, led by the failure when a command didn't take ("Didn't respond. Still off"). */
fun lightStateDescription(context: Context, status: String, failed: Boolean): String =
    if (failed) context.getString(R.string.rooms_didnt_respond_still, status.replaceFirstChar { it.lowercase() }) else status

/**
 * Whether a failed light command also needs a snackbar: only when no Home card shows it, because
 * Home is not on screen ([homeShown] false) or every light it was for is hidden from Home.
 */
fun needsMessage(failure: LightFailure, homeShown: Boolean, hiddenOnHome: Set<String>): Boolean =
    !homeShown || failure.lights.all { it in hiddenOnHome }

/** The snackbar's words for [failure], naming the room or light: "Kitchen didn't respond". */
fun failureMessage(context: Context, failure: LightFailure): String = context.getString(R.string.rooms_didnt_respond, roomTitle(context, failure.label))

/**
 * Home's cards: lights grouped by their room (the driver's, or the owner's from [HomeConfig.rooms]),
 * lights in none under [OTHER_LIGHTS], and [hiddenOnHome] left out.
 *
 * A room is switched through a group only when the group holds exactly the room's lights. Once the
 * owner moves a light in or out, or hides one, a group command would also switch a light that is not
 * on this card, so the room falls back to one command per light.
 */
fun roomsOf(devices: List<Device>, hiddenOnHome: Set<String> = emptySet()): List<Room> {
    val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP }
    return devices.filter { it.kind == DeviceKind.LIGHT && it.id !in hiddenOnHome }
        .groupBy { it.room ?: OTHER_LIGHTS }
        .map { (name, lights) ->
            val ids = lights.map { it.id }.toSet()
            // A group whose members the driver did not report is trusted by its name, as before.
            val group = groups.firstOrNull { it.memberIds.isNotEmpty() && it.memberIds.toSet() == ids }
                ?: groups.firstOrNull { it.memberIds.isEmpty() && it.name == name }
            Room(name, lights, group)
        }
}

/**
 * The room editor's changes, as pure functions on [HomeConfig]. Every `light` is the device as its
 * driver reports it ([dev.privateassistant.core.Home.reported]); rooms are named as Home shows them,
 * with [OTHER_LIGHTS] for "in no room".
 *
 * Only differences from Casambi are stored: a light put back in its own group's room has no entry,
 * so later changes made in the Casambi app still come through.
 */
object RoomEdits {
    private fun key(room: String): String? = room.trim().takeIf { it.isNotEmpty() && it != OTHER_LIGHTS }

    /** The room [light] is shown in. */
    fun roomName(cfg: HomeConfig, light: Device): String = cfg.roomOf(light) ?: OTHER_LIGHTS

    /** Puts [light] in [room]; a light is in one room at a time. */
    fun move(cfg: HomeConfig, light: Device, room: String): HomeConfig {
        val target = key(room)
        val rooms = if (target == light.room) cfg.rooms - light.id else cfg.rooms + (light.id to (target ?: ""))
        return cfg.copy(rooms = rooms)
    }

    /** Where [light] goes when taken out of [room]: its Casambi group's room, or Other lights when that is [room] itself. */
    private fun home(light: Device, room: String): String = light.room?.takeIf { it != key(room) } ?: OTHER_LIGHTS

    fun canTakeOut(cfg: HomeConfig, light: Device, room: String): Boolean =
        roomName(cfg, light) == room && home(light, room) != room

    fun takeOut(cfg: HomeConfig, light: Device, room: String): HomeConfig =
        if (canTakeOut(cfg, light, room)) move(cfg, light, home(light, room)) else cfg

    /** Renames [from] by moving every light in it to [to]; its picture and "this tablet is in" follow. */
    fun rename(cfg: HomeConfig, lights: List<Device>, from: String, to: String): HomeConfig {
        val name = to.trim()
        if (name.isEmpty() || name == from) return cfg
        val moved = lights.filter { it.kind == DeviceKind.LIGHT && roomName(cfg, it) == from }.fold(cfg) { c, d -> move(c, d, name) }
        val icon = cfg.roomIcons[from]
        return moved.copy(
            roomIcons = if (icon == null) moved.roomIcons else moved.roomIcons - from + (name to icon),
            defaultRoom = if (cfg.defaultRoom == from) key(name) else cfg.defaultRoom,
        )
    }

    /** True for a room the owner made (or renamed): every light in it is there by the owner's choice, so it can be deleted. */
    fun isOwnRoom(cfg: HomeConfig, lights: List<Device>, room: String): Boolean {
        val name = key(room) ?: return false
        val members = lights.filter { it.kind == DeviceKind.LIGHT && cfg.roomOf(it) == name }
        return members.isNotEmpty() && members.all { cfg.rooms[it.id] == name }
    }

    /** Removes the owner's room: its lights go back to their Casambi group, or to Other lights. */
    fun delete(cfg: HomeConfig, room: String): HomeConfig = cfg.copy(
        rooms = cfg.rooms.filterValues { it != room },
        roomIcons = cfg.roomIcons - room,
        defaultRoom = cfg.defaultRoom.takeIf { it != room },
    )

    /** Leaves lights off the Home cards, or brings them back. */
    fun setHidden(cfg: HomeConfig, ids: Collection<String>, hidden: Boolean): HomeConfig =
        cfg.copy(hiddenOnHome = if (hidden) cfg.hiddenOnHome + ids else cfg.hiddenOnHome - ids.toSet())
}

/**
 * The lights are out as a whole: Home has rooms and not one light in any of them answers. Whatever the
 * driver says (it can report "connected" while the Bluetooth link keeps dropping), that is an outage for
 * Home to show, unlike a light or two at a wall switch, which is a Settings matter.
 */
fun lightsDown(rooms: List<Room>): Boolean = rooms.isNotEmpty() && rooms.all { it.allSilent }
