package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig

private const val HIDDEN = "\u0000hidden"
private const val ADD = "\u0000add"

/**
 * Settings → Rooms. Each room is a card on Home; tick the lights that belong in it. Starts as Casambi has
 * it (one room per group, the rest under Other lights) and stores only what the owner changes, in [HomeConfig].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoomsPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val reported by graph.home.reported.collectAsStateWithLifecycle()
    val cfg = settings.home
    // Lights as Casambi reports them, in Casambi's order.
    val lights = reported.filter { it.kind == DeviceKind.LIGHT && it.id !in cfg.hiddenDeviceIds }
    if (lights.isEmpty()) {
        Note("No lights yet. Once the lights are set up, their Casambi groups appear here as rooms.")
        return
    }
    fun edit(transform: (HomeConfig) -> HomeConfig) = graph.settings.update { it.copy(home = transform(it.home)) }

    val pending = remember { mutableStateListOf<String>() }
    val existing = roomsOf(cfg.applyTo(lights)).map { it.name }
    val names = existing + pending.filterNot { it in existing }
    var selected by remember { mutableStateOf(names.first()) }
    if (selected != HIDDEN && selected != ADD && selected !in names) selected = names.first()

    Note("Each room is a card on Home. Tick the lights that belong in a room; a light is in one room at a time. Saying a room's name works it too.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (name in names) ChoiceChip(name, selected == name, { selected = name })
        ChoiceChip("Hidden from Home", selected == HIDDEN, { selected = HIDDEN }, icon = Icons.Default.VisibilityOff)
        ChoiceChip("Add room", selected == ADD, { selected = ADD }, icon = Icons.Default.Add)
    }
    HorizontalDivider(color = Ink.Hairline)

    when (selected) {
        ADD -> AddRoom(lights, names) { name, light ->
            if (light != null) edit { RoomEdits.move(it, light, name) } else if (name !in names) pending += name
            selected = name
        }
        HIDDEN -> {
            Text("Hidden from Home", style = MaterialTheme.typography.headlineSmall)
            Note("Ticked lights are not shown on Home or the idle screen. They still answer to voice and routines, and “All lights off” still turns them off.")
            for (light in ticksFirst(HIDDEN, lights) { it.id in cfg.hiddenOnHome }) {
                CheckRow(light.name, "In ${RoomEdits.roomName(cfg, light)}", light.id in cfg.hiddenOnHome) { hide ->
                    edit { RoomEdits.setHidden(it, listOf(light.id), hide) }
                }
            }
        }
        else -> RoomDetail(
            room = selected,
            cfg = cfg,
            lights = lights,
            onEdit = ::edit,
            onRenamed = { from, to ->
                pending.remove(from)
                if (lights.none { RoomEdits.roomName(cfg, it) == from }) pending += to
                selected = to
            },
            onDeleted = { pending.remove(it); selected = existing.first() },
        )
    }
}

@Composable
private fun RoomDetail(
    room: String,
    cfg: HomeConfig,
    lights: List<Device>,
    onEdit: ((HomeConfig) -> HomeConfig) -> Unit,
    onRenamed: (String, String) -> Unit,
    onDeleted: (String) -> Unit,
) {
    val members = lights.filter { RoomEdits.roomName(cfg, it) == room }
    val hiddenCount = members.count { it.id in cfg.hiddenOnHome }
    val own = RoomEdits.isOwnRoom(cfg, lights, room)
    var renaming by remember(room) { mutableStateOf(false) }
    var newName by remember(room) { mutableStateOf(room) }

    Text(room, style = MaterialTheme.typography.headlineSmall)
    Note(
        when {
            members.isEmpty() -> "No lights yet. Tick the ones that belong here; a room with no lights is not shown."
            hiddenCount == members.size -> "Hidden from Home."
            hiddenCount > 0 -> "${members.size} lights, $hiddenCount hidden from Home."
            members.size == 1 -> "1 light, shown on Home."
            else -> "${members.size} lights, shown on Home."
        },
    )
    BackHandler(enabled = renaming) { renaming = false; newName = room }
    if (renaming) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Room name") }, singleLine = true, modifier = Modifier.weight(1f))
            BigButton("Save", enabled = newName.isNotBlank()) {
                val to = newName.trim()
                onEdit { RoomEdits.rename(it, lights, room, to) }
                renaming = false
                onRenamed(room, to)
            }
            QuietButton("Cancel") { renaming = false; newName = room }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            QuietButton("Rename") { renaming = true }
            if (members.isNotEmpty()) {
                val hidden = hiddenCount == members.size
                QuietButton(if (hidden) "Show on Home" else "Hide from Home") { onEdit { RoomEdits.setHidden(it, members.map { m -> m.id }, !hidden) } }
            }
            if (own || members.isEmpty()) {
                ConfirmButton("Delete room", "Delete $room? Its lights go back to their Casambi groups.", "Delete") {
                    onEdit { RoomEdits.delete(it, room) }
                    onDeleted(room)
                }
            }
        }
    }
    Text("Lights in $room", style = MaterialTheme.typography.titleMedium)
    for (light in ticksFirst(room, lights) { RoomEdits.roomName(cfg, it) == room }) {
        val inRoom = RoomEdits.roomName(cfg, light) == room
        val where = "In ${RoomEdits.roomName(cfg, light)}" + if (light.id in cfg.hiddenOnHome) " · Hidden from Home" else ""
        val canLeave = !inRoom || RoomEdits.canTakeOut(cfg, light, room)
        CheckRow(light.name, if (canLeave) where else "$where · In no Casambi group: tick it in another room to move it", inRoom, enabled = canLeave) { tick ->
            onEdit { if (tick) RoomEdits.move(it, light, room) else RoomEdits.takeOut(it, light, room) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRoom(lights: List<Device>, names: List<String>, onAdd: (String, Device?) -> Unit) {
    var name by remember { mutableStateOf("") }
    Text("Add a room", style = MaterialTheme.typography.headlineSmall)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Room name") }, singleLine = true, modifier = Modifier.weight(1f))
        BigButton("Add", enabled = name.isNotBlank()) { onAdd(name.trim(), null) }
    }
    Note("Then tick the lights that belong in it.")
    HorizontalDivider(color = Ink.Hairline)
    Text("Or give one light a card of its own", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (light in lights.filter { it.name !in names }) ChoiceChip(light.name, false, { onAdd(light.name, light) })
    }
}

/** Ticked lights first, in the order they had when the pane was opened: rows never jump under a finger while being ticked. */
@Composable
private fun ticksFirst(pane: String, lights: List<Device>, ticked: (Device) -> Boolean): List<Device> {
    val order = remember(pane) { lights.sortedBy { if (ticked(it)) 0 else 1 }.map { it.id } }
    return lights.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
}

/** A light as a large tick row: ticked is filled with the text colour and carries a tick, as everywhere else. */
@Composable
private fun CheckRow(name: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val box = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(32.dp).clip(box).background(if (checked) Ink.Text else Color.Transparent).border(2.dp, if (checked) Ink.Text else Ink.Outline, box),
            contentAlignment = Alignment.Center,
        ) { if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = Ink.Background, modifier = Modifier.size(24.dp)) }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
