package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.app.routines.AndroidDnd
import dev.privateassistant.app.routines.ButtonBinding
import dev.privateassistant.app.routines.PressClassifier
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineStep
import dev.privateassistant.core.RoutineSteps
import dev.privateassistant.core.RoutineText
import dev.privateassistant.core.RoutineTrigger
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SunEvent
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.except
import dev.privateassistant.core.int
import dev.privateassistant.core.str
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Settings → Routines: the list, or the editor for one routine. */
@Composable
fun RoutinesPage(graph: AppGraph) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val routines by graph.routines.store.routines.collectAsStateWithLifecycle()
    val id = editing
    // Back leaves the editor for the list, as its close button does.
    BackHandler(enabled = id != null) { editing = null }
    if (id == null) {
        RoutineList(graph, routines) { editing = it }
    } else {
        val routine = routines.firstOrNull { it.id == id } ?: Routine(id, "New routine")
        RoutineEditor(graph, routine, isNew = routines.none { it.id == id }) { editing = null }
    }
}

@Composable
private fun RoutineList(graph: AppGraph, routines: List<Routine>, onEdit: (String) -> Unit) {
    val next by graph.routines.nextRun.collectAsStateWithLifecycle()
    Note("A routine does several things at once: by voice, at a time, at sunrise or sunset, or from a button on a wall switch.")
    DndAccessRow(graph)
    for (r in routines) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised)
                .clickable(onClickLabel = "Change ${r.name}") { onEdit(r.id) }.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(r.name, style = MaterialTheme.typography.titleMedium)
                Text(RoutineText.triggers(r), style = MaterialTheme.typography.bodyMedium)
                val say = r.phrases.take(2).joinToString(" or ") { "“$it”" }
                Note(listOfNotNull(say.takeIf { it.isNotEmpty() }?.let { "Say $it" }, r.steps.joinToString(", ") { RoutineText.step(it) }.ifEmpty { "No steps yet" }).joinToString(" · "))
            }
            // Its own touch target, so turning a routine off never opens the editor by mistake.
            Box(
                Modifier.size(width = 88.dp, height = Dim.Touch).toggleable(value = r.enabled, role = Role.Switch) { on -> graph.routines.store.put(r.copy(enabled = on)) },
                contentAlignment = Alignment.Center,
            ) { Switch(checked = r.enabled, onCheckedChange = null) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BigButton("Add a routine") { onEdit("r-" + UUID.randomUUID().toString().take(8)) }
        next?.let { Note("Next automatic run: " + DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH).format(it.atZone(ZoneId.systemDefault()))) }
    }
    if (!graph.routines.exactAlarmsAllowed && routines.any { r -> r.enabled && r.triggers.any { it !is RoutineTrigger.WallSwitch } }) {
        Problem("Android is not letting this app set exact alarms, so timed routines may start several minutes late while the tablet sleeps.")
    }
    Problem(graph.routines.store.problem)
}

private enum class StepKind(val label: String) {
    ALL_OFF("All lights off"), ROOM("A room"), SCENE("A scene"), TV_OFF("TV off"), FADE("Fade a room"),
    DND_ON("Do Not Disturb until…"), DND_OFF("Turn off Do Not Disturb"),
}
/** The target of "All lights except…". */
private const val ALL = "all"

private enum class TriggerKind(val label: String) { VOICE("Voice only"), TIME("At a time"), SUNRISE("At sunrise"), SUNSET("At sunset"), SWITCH("Wall switch") }

private fun kindOf(t: RoutineTrigger?) = when (t) {
    null -> TriggerKind.VOICE
    is RoutineTrigger.AtTime -> TriggerKind.TIME
    is RoutineTrigger.Sun -> if (t.event == SunEvent.SUNRISE) TriggerKind.SUNRISE else TriggerKind.SUNSET
    is RoutineTrigger.WallSwitch -> TriggerKind.SWITCH
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutineEditor(graph: AppGraph, original: Routine, isNew: Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    // Rooms as Home has them (the owner's own included), and every light on its own: LightsTool takes either name.
    val rooms = remember(devices) { devices.filter { it.kind == DeviceKind.LIGHT }.mapNotNull { it.room }.distinct() }
    val lights = remember(devices) { devices.filter { it.kind == DeviceKind.LIGHT }.map { it.name }.distinct() }
    val scenes = remember(devices) { devices.filter { it.kind == DeviceKind.SCENE }.map { it.name } }
    var draft by remember(original.id) { mutableStateOf(original) }
    var newPhrase by remember { mutableStateOf("") }
    var editingStep by remember { mutableStateOf<Int?>(null) } // index, or steps.size for a new one
    var ranSummary by remember { mutableStateOf<String?>(null) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton("‹ All routines") { graph.routines.stopListening(); onClose() }
        Text(if (isNew) "New routine" else original.name, style = MaterialTheme.typography.headlineSmall)
    }
    OutlinedTextField(value = draft.name, onValueChange = { draft = draft.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

    SubHeading("Say")
    if (draft.phrases.isEmpty()) Note("No words yet. It can still be run by name: “run the ${draft.name.lowercase()} routine”.")
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (p in draft.phrases) RemovableChip("“$p”", "Remove $p") { draft = draft.copy(phrases = draft.phrases - p) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(value = newPhrase, onValueChange = { newPhrase = it }, label = { Text("Add words to say") }, singleLine = true, modifier = Modifier.weight(1f))
        QuietButton("Add", enabled = newPhrase.isNotBlank()) {
            draft = draft.copy(phrases = (draft.phrases + newPhrase.trim().lowercase()).distinct())
            newPhrase = ""
        }
    }
    Note("Exactly these words run it. Words that already work a light, a scene or the TV keep doing that.")

    HorizontalDivider(color = Ink.Hairline)
    SubHeading("Steps, in order")
    draft.steps.forEachIndexed { i, step ->
        if (editingStep == i) {
            StepPicker(step, rooms, lights, scenes, dndAccess = { DndAccessRow(graph, always = true) }, onDone = { s -> draft = draft.copy(steps = draft.steps.toMutableList().also { it[i] = s }); editingStep = null }, onCancel = { editingStep = null })
        } else {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${i + 1}.  ${RoutineText.step(step)}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                TextButton(onClick = { editingStep = i }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text("Change") }
                TextButton(onClick = { draft = draft.copy(steps = draft.steps.filterIndexed { j, _ -> j != i }) }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text("Remove") }
            }
        }
    }
    if (editingStep == draft.steps.size) {
        StepPicker(null, rooms, lights, scenes, dndAccess = { DndAccessRow(graph, always = true) }, onDone = { s -> draft = draft.copy(steps = draft.steps + s); editingStep = null }, onCancel = { editingStep = null })
    } else if (editingStep == null) {
        QuietButton("Add a step") { editingStep = draft.steps.size }
    }

    HorizontalDivider(color = Ink.Hairline)
    SubHeading("When")
    TriggerPicker(graph, draft) { draft = it }

    HorizontalDivider(color = Ink.Hairline)
    ToggleRow("On", draft.enabled, "When off, it runs only if asked for by name (“run the ${draft.name.lowercase()} routine”) or with Run now.") { draft = draft.copy(enabled = it) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BigButton("Save", enabled = draft.name.isNotBlank()) {
            graph.routines.store.put(draft.copy(name = draft.name.trim()))
            graph.routines.stopListening()
            onClose()
        }
        QuietButton("Run now", enabled = draft.steps.isNotEmpty()) { scope.launch { ranSummary = graph.routines.runNow(draft).summary } }
        QuietButton("Cancel") { graph.routines.stopListening(); onClose() }
        if (!isNew) ConfirmButton("Delete", "Delete ${original.name}?", "Delete") { graph.routines.store.remove(original.id); onClose() }
    }
    ranSummary?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
}

@Composable
private fun RemovableChip(label: String, removeLabel: String, onRemove: () -> Unit) {
    val shape = RoundedCornerShape(Dim.ControlRadius)
    Row(
        Modifier.heightIn(min = Dim.Touch).clip(shape).background(Ink.Card).border(1.dp, Ink.Outline, shape).padding(start = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onRemove, modifier = Modifier.heightIn(min = Dim.Touch)) { Text("✕", style = MaterialTheme.typography.titleMedium) }
    }
}

/** A value with − and + either side, for brightness, minutes and times: no keyboard, no tiny slider. */
@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusEnabled: Boolean = true, plusEnabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(120.dp))
        StepButton("−", "Less $label", onMinus, enabled = minusEnabled)
        Text(value, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.widthIn(min = 120.dp).padding(horizontal = 8.dp))
        StepButton("+", "More $label", onPlus, enabled = plusEnabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepPicker(
    initial: RoutineStep?, rooms: List<String>, lights: List<String>, scenes: List<String>,
    dndAccess: @Composable () -> Unit, onDone: (RoutineStep) -> Unit, onCancel: () -> Unit,
) {
    val tool = initial as? RoutineStep.Tool
    val fade = initial as? RoutineStep.Fade
    val dnd = initial as? RoutineStep.DoNotDisturb
    val lightsTool = tool?.tool == LightsTool.NAME
    val startKind = when {
        fade != null -> StepKind.FADE
        dnd != null -> if (dnd.on) StepKind.DND_ON else StepKind.DND_OFF
        tool?.tool == SceneTool.NAME -> StepKind.SCENE
        tool?.tool == TvTool.NAME -> StepKind.TV_OFF
        lightsTool && tool.args.str("target") == "all" && tool.args.str("action") == "off" && tool.except().isEmpty() -> StepKind.ALL_OFF
        lightsTool -> StepKind.ROOM
        else -> StepKind.ALL_OFF
    }
    var kind by remember { mutableStateOf(startKind) }
    // "all" with [except] is "All lights except…"; null is this room.
    var room by remember { mutableStateOf(fade?.target ?: tool?.args?.str("target")?.takeIf { lightsTool && (it != "all" || tool.except().isNotEmpty()) }) }
    var except by remember { mutableStateOf(fade?.except ?: tool?.takeIf { lightsTool }?.except().orEmpty()) }
    var on by remember { mutableStateOf(tool?.args?.str("action") != "off") }
    var brightness by remember { mutableStateOf(tool?.args?.int("brightness")) }
    var white by remember { mutableStateOf(tool?.args?.str("white")) }
    var scene by remember { mutableStateOf(tool?.args?.str("scene") ?: scenes.firstOrNull()) }
    // A new fade is a fade-out from where the lights are: "slowly turn off the rest".
    var fromCurrent by remember { mutableStateOf(if (fade != null) fade.fromPercent == null else true) }
    var from by remember { mutableStateOf(fade?.fromPercent ?: 1) }
    var to by remember { mutableStateOf(fade?.toPercent ?: 0) }
    var minutes by remember { mutableStateOf(fade?.minutes ?: 5) }
    var dndHour by remember { mutableStateOf(dnd?.takeIf { it.on }?.hour ?: 7) }
    var dndMinute by remember { mutableStateOf(dnd?.takeIf { it.on }?.minute ?: 0) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).border(2.dp, Ink.Outline, RoundedCornerShape(Dim.ControlRadius)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (k in StepKind.entries) ChoiceChip(k.label, kind == k, { kind = k })
        }
        @Composable
        fun roomChips() {
            val allBut = room == ALL
            Text("Which lights", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ChoiceChip("This room", room == null, { room = null; except = emptyList() })
                ChoiceChip("All lights except…", allBut, { room = ALL })
                for (r in (rooms + listOfNotNull(room?.takeIf { it !in lights && it != ALL })).distinct()) ChoiceChip(r, room == r, { room = r; except = emptyList() })
            }
            if (allBut) {
                // Several rooms may be left out: each chip turns on and off on its own.
                Text("Leave out", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (r in (rooms + except).distinct()) ChoiceChip(r, r in except, { except = if (r in except) except - r else except + r })
                }
                Note(if (except.isEmpty()) "Nothing left out yet: every light." else "Every light except ${except.joinToString(" and ")}.")
            } else if (lights.isNotEmpty()) {
                Text("Or one light", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (l in lights.filterNot { it in rooms }) ChoiceChip(l, room == l, { room = l; except = emptyList() })
                }
            }
        }
        when (kind) {
            StepKind.ROOM -> {
                roomChips()
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChip("On", on, { on = true })
                    ChoiceChip("Off", !on, { on = false })
                }
                if (on) {
                    Stepper("Brightness", brightness?.let { "$it%" } ?: "As it was",
                        onMinus = { brightness = brightness?.let { if (it <= 10) null else it - 10 } },
                        onPlus = { brightness = ((brightness ?: 0) + 10).coerceAtMost(100) },
                        minusEnabled = brightness != null, plusEnabled = (brightness ?: 0) < 100)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for ((key, label) in listOf(null to "Tone as it was", "warm" to "Warm", "neutral" to "Neutral", "cool" to "Cool", "daylight" to "Daylight")) {
                            ChoiceChip(label, white == key, { white = key })
                        }
                    }
                }
            }
            StepKind.SCENE -> {
                if (scenes.isEmpty() && scene == null) Note("No scenes have been found in the lights yet.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (s in (scenes + listOfNotNull(scene)).distinct()) ChoiceChip(s, scene == s, { scene = s })
                }
            }
            StepKind.FADE -> {
                roomChips()
                Text("Start from", style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChip("Current level", fromCurrent, { fromCurrent = true })
                    ChoiceChip("A set level", !fromCurrent, { fromCurrent = false })
                }
                if (fromCurrent) Note("Each light fades from where it is now. Lights that are off stay off.")
                else Stepper("From", "$from%", { from = if (from <= 10) 1 else from - 10 }, { from = if (from == 1) 10 else (from + 10).coerceAtMost(100) }, from > 1, from < 100)
                Stepper("To", if (to == 0) "Off" else "$to%", { to = (to - 10).coerceAtLeast(0) }, { to = (to + 10).coerceAtMost(100) }, to > 0, to < 100)
                Stepper("Over", "$minutes min", { minutes = if (minutes <= 5) (minutes - 1).coerceAtLeast(1) else minutes - 5 }, { minutes = if (minutes < 5) minutes + 1 else (minutes + 5).coerceAtMost(120) }, minutes > 1, minutes < 120)
            }
            StepKind.DND_ON -> {
                Stepper("Hour", "%02d".format(dndHour), { dndHour = (dndHour + 23) % 24 }, { dndHour = (dndHour + 1) % 24 })
                Stepper("Minute", "%02d".format(dndMinute), { dndMinute = (dndMinute + 55) % 60 / 5 * 5 }, { dndMinute = (dndMinute / 5 * 5 + 5) % 60 })
                Note("The tablet stays quiet until ${RoutineText.clock(dndHour, dndMinute)}. Alarms and timers still ring. It ends earlier when an alarm rings or a routine turns it off.")
                dndAccess()
            }
            StepKind.DND_OFF -> Note("Ends the Do Not Disturb a routine turned on. If someone turned it on by hand, it stays on.")
            StepKind.ALL_OFF, StepKind.TV_OFF -> {}
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val ready = kind != StepKind.SCENE || scene != null
            BigButton(if (initial == null) "Add this step" else "Keep this step", enabled = ready) {
                val leftOut = if (room == ALL) except else emptyList()
                onDone(
                    when (kind) {
                        StepKind.ALL_OFF -> RoutineSteps.allLightsOff()
                        StepKind.TV_OFF -> RoutineSteps.tvOff()
                        StepKind.SCENE -> RoutineSteps.scene(scene!!)
                        StepKind.ROOM -> RoutineSteps.lights(room, on, brightness, white, leftOut)
                        StepKind.FADE -> RoutineStep.Fade(room, if (fromCurrent) null else from, to, minutes, leftOut)
                        StepKind.DND_ON -> RoutineSteps.doNotDisturb(dndHour, dndMinute)
                        StepKind.DND_OFF -> RoutineSteps.doNotDisturbOff()
                    },
                )
            }
            QuietButton("Cancel", onClick = onCancel)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggerPicker(graph: AppGraph, draft: Routine, onChange: (Routine) -> Unit) {
    val trigger = draft.triggers.firstOrNull()
    // Choosing "Wall switch" has no trigger to save until a button has been heard.
    var choosingSwitch by remember { mutableStateOf(false) }
    fun set(t: RoutineTrigger?) = onChange(draft.copy(triggers = listOfNotNull(t)))
    val kind = if (trigger == null && choosingSwitch) TriggerKind.SWITCH else kindOf(trigger)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (k in TriggerKind.entries) ChoiceChip(k.label, kind == k, {
            if (k != kind) {
                if (kind == TriggerKind.SWITCH) graph.routines.stopListening()
                choosingSwitch = k == TriggerKind.SWITCH
                set(
                    when (k) {
                        TriggerKind.VOICE -> null
                        TriggerKind.TIME -> RoutineTrigger.AtTime(7, 0)
                        TriggerKind.SUNRISE -> RoutineTrigger.Sun(SunEvent.SUNRISE, 0, (trigger as? RoutineTrigger.Sun)?.days ?: RoutineTrigger.EVERY_DAY)
                        TriggerKind.SUNSET -> RoutineTrigger.Sun(SunEvent.SUNSET, 0, (trigger as? RoutineTrigger.Sun)?.days ?: RoutineTrigger.EVERY_DAY)
                        TriggerKind.SWITCH -> null.also { graph.routines.listenForButton() }
                    },
                )
            }
        })
    }
    when (trigger) {
        null -> if (kind == TriggerKind.SWITCH) SwitchBinder(graph, null) { set(it) }
        else Note("Runs only when you say one of its phrases or ask for it by name.")
        is RoutineTrigger.AtTime -> {
            Stepper("Hour", "%02d".format(trigger.hour), { set(trigger.copy(hour = (trigger.hour + 23) % 24)) }, { set(trigger.copy(hour = (trigger.hour + 1) % 24)) })
            Stepper("Minute", "%02d".format(trigger.minute), { set(trigger.copy(minute = (trigger.minute + 55) % 60 / 5 * 5)) }, { set(trigger.copy(minute = (trigger.minute / 5 * 5 + 5) % 60)) })
            DayChips(trigger.days) { set(trigger.copy(days = it)) }
        }
        is RoutineTrigger.Sun -> {
            Stepper("Offset", RoutineText.offset(trigger.event, trigger.offsetMinutes),
                { set(trigger.copy(offsetMinutes = (trigger.offsetMinutes - 5).coerceAtLeast(-180))) },
                { set(trigger.copy(offsetMinutes = (trigger.offsetMinutes + 5).coerceAtMost(180))) })
            DayChips(trigger.days) { set(trigger.copy(days = it)) }
            val location = graph.settings.settings.collectAsStateWithLifecycle().value.home.latitude
            if (location == null) Problem("Sunrise and sunset need the weather location (This tablet → Weather).")
        }
        is RoutineTrigger.WallSwitch -> SwitchBinder(graph, trigger) { set(it) }
    }
    if (draft.steps.any { it is RoutineStep.Fade } && (trigger is RoutineTrigger.AtTime || trigger is RoutineTrigger.Sun)) {
        ToggleRow("Finish the fade at this time", draft.fadeEndsAtTrigger, if (draft.fadeEndsAtTrigger) "It starts ${draft.leadMinutes} minutes earlier, so the light is fully up on time." else "The fade starts at this time.") {
            onChange(draft.copy(fadeEndsAtTrigger = it))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayChips(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (d in 1..7) ChoiceChip(RoutineText.dayName(d), d in days, { onChange(if (d in days) days - d else days + d) })
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, set) in listOf("Every day" to RoutineTrigger.EVERY_DAY, "Weekdays" to RoutineTrigger.WEEKDAYS, "Weekends" to RoutineTrigger.WEEKENDS)) {
            ChoiceChip(label, days == set, { onChange(set) })
        }
    }
}

/** "Press the button now": listens for the next press for 30 seconds and shows what it heard. */
@Composable
private fun SwitchBinder(graph: AppGraph, bound: RoutineTrigger.WallSwitch?, onBind: (RoutineTrigger.WallSwitch) -> Unit) {
    val binding by graph.routines.binding.collectAsStateWithLifecycle()
    LaunchedEffect(binding) { (binding as? ButtonBinding.Heard)?.let { onBind(it.trigger) } }
    when (val b = binding) {
        is ButtonBinding.Listening -> {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.ListeningFill).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Press the button on the wall switch now", style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
                Text("Listening for ${b.secondsLeft} more seconds. A short press and holding the button are told apart.", style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
                LinearProgressIndicator(progress = { b.secondsLeft / 30f }, modifier = Modifier.fillMaxWidth(), color = Ink.Assistant)
                QuietButton("Stop listening") { graph.routines.stopListening() }
            }
        }
        else -> {
            if (bound != null) {
                Text("Heard: ${bound.unitName}, button ${bound.button}", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChip("Short press", bound.action == RoutineTrigger.SHORT_PRESS, { onBind(bound.copy(action = RoutineTrigger.SHORT_PRESS)) })
                    ChoiceChip("Hold", bound.action == RoutineTrigger.LONG_PRESS, { onBind(bound.copy(action = RoutineTrigger.LONG_PRESS)) })
                }
            }
            if (b == ButtonBinding.NothingHeard) Problem("No button press reached the tablet in 30 seconds. Check that the lights are connected; Settings → Your home → Lights lists every press that arrives.")
            QuietButton(if (bound == null) "Press the button now" else "Choose another button") { graph.routines.listenForButton() }
            Note("The button keeps doing whatever it does in the Casambi app as well.")
        }
    }
}

/**
 * "Allow Do Not Disturb access", on the routine list and in the Do Not Disturb step (Overview has it as an action card):
 * shown while a routine that is on turns Do Not Disturb on (or [always]) and Android has not allowed
 * it. Not a fault of the home, so Home never mentions it. Checked again on coming back from Android's settings.
 */
@Composable
fun DndAccessRow(graph: AppGraph, always: Boolean = false) {
    val context = LocalContext.current
    val routines by graph.routines.store.routines.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(graph.routines.dndAccessGranted) }
    LifecycleResumeEffect(Unit) {
        granted = graph.routines.dndAccessGranted
        onPauseOrDispose {}
    }
    if (granted || !(always || graph.routines.usesDoNotDisturb(routines))) return
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Allow Do Not Disturb access", style = MaterialTheme.typography.titleMedium)
            val who = if (always) "This step" else routines.firstOrNull { graph.routines.usesDoNotDisturb(listOf(it)) }?.name ?: "A routine"
            Note("$who turns on Do Not Disturb, so only alarms and timers make a sound until the morning. Android needs your permission once: find this app in the list and switch it on.")
        }
        BigButton("Allow") { AndroidDnd.openAccessSettings(context) }
    }
}

/**
 * The routine that needs Do Not Disturb access while Android has not given it, for Overview's action card;
 * null when none does or access is given. Checked again on coming back from Android's settings.
 */
@Composable
fun rememberDndRequest(graph: AppGraph): String? {
    val routines by graph.routines.store.routines.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(graph.routines.dndAccessGranted) }
    LifecycleResumeEffect(Unit) {
        granted = graph.routines.dndAccessGranted
        onPauseOrDispose {}
    }
    if (granted || !graph.routines.usesDoNotDisturb(routines)) return null
    return routines.firstOrNull { graph.routines.usesDoNotDisturb(listOf(it)) }?.name ?: "A routine"
}

/** Settings → Tablet & privacy: Do Not Disturb access as a value, or the button that asks for it. */
@Composable
fun DndAccessValueRow(graph: AppGraph) {
    val context = LocalContext.current
    val routines by graph.routines.store.routines.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(graph.routines.dndAccessGranted) }
    LifecycleResumeEffect(Unit) {
        granted = graph.routines.dndAccessGranted
        onPauseOrDispose {}
    }
    val needed = graph.routines.usesDoNotDisturb(routines)
    when {
        granted -> ValueRow("Do Not Disturb access", "Allowed", "Lets routines silence the tablet overnight.")
        needed -> ValueRow("Do Not Disturb access", null, "A routine silences the tablet overnight.") { BigButton("Allow") { AndroidDnd.openAccessSettings(context) } }
        else -> ValueRow("Do Not Disturb access", null, "Not needed by any routine yet.") { QuietButton("Allow") { AndroidDnd.openAccessSettings(context) } }
    }
}

/** Settings → Your home → Lights: the last wall-switch presses heard, to prove they reach the tablet at all. */
@Composable
fun SwitchPressesSection(graph: AppGraph) {
    val presses by graph.routines.recentPresses.collectAsStateWithLifecycle()
    HorizontalDivider(color = Ink.Hairline)
    SubHeading("Wall switches")
    if (presses.isEmpty()) {
        Note("No button presses have reached this tablet yet. Press one on a Casambi wall switch to check.")
        MoreInfo("A press should appear here within a second. Presses arrive only while the tablet is connected to the lights, and only from Evolution networks.")
        return
    }
    val time = remember { SimpleDateFormat("HH:mm:ss", Locale.ENGLISH) }
    for (p in presses) PressRow(p, time.format(Date(p.atMillis)))
}

@Composable
private fun PressRow(p: SwitchPress, at: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(Ink.Text))
        Text("${p.unitName}, button ${p.button}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(PressClassifier.describe(p.action), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
        Text(at, style = MaterialTheme.typography.bodyMedium)
    }
}
