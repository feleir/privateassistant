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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.annotation.StringRes
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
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
import java.time.Instant
import java.time.ZoneId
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
        val routine = routines.firstOrNull { it.id == id } ?: Routine(id, stringResource(R.string.routinesscreen_new_routine))
        RoutineEditor(graph, routine, isNew = routines.none { it.id == id }) { editing = null }
    }
}

@Composable
private fun RoutineList(graph: AppGraph, routines: List<Routine>, onEdit: (String) -> Unit) {
    val next by graph.routines.nextRun.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var lastRan by remember { mutableStateOf<String?>(null) }
    Note(stringResource(R.string.routinesscreen_intro))
    DndAccessRow(graph)
    for (r in routines) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised)
                .clickable(onClickLabel = stringResource(R.string.routinesscreen_change_routine, r.name)) { onEdit(r.id) }.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(r.name, style = MaterialTheme.typography.titleMedium)
                Text(RoutineText.triggers(r), style = MaterialTheme.typography.bodyMedium)
                val say = when (r.phrases.size) {
                    0 -> null
                    1 -> stringResource(R.string.routinesscreen_say_one, r.phrases[0])
                    else -> stringResource(R.string.routinesscreen_say_two, r.phrases[0], r.phrases[1])
                }
                Note(listOfNotNull(say, r.steps.joinToString(", ") { RoutineText.step(it) }.ifEmpty { stringResource(R.string.routinesscreen_no_steps) }).joinToString(" · "))
            }
            if (r.steps.isNotEmpty()) {
                val runDesc = stringResource(R.string.routinesscreen_run_named, r.name)
                OutlinedButton(
                    onClick = { scope.launch { lastRan = graph.routines.runNow(r).summary } },
                    modifier = Modifier.heightIn(min = Dim.Touch).semantics { contentDescription = runDesc },
                ) { Text(stringResource(R.string.routinesscreen_run)) }
            }
            // Its own touch target, so turning a routine off never opens the editor by mistake.
            Box(
                Modifier.size(width = 88.dp, height = Dim.Touch).toggleable(value = r.enabled, role = Role.Switch) { on -> graph.routines.store.put(r.copy(enabled = on)) },
                contentAlignment = Alignment.Center,
            ) { Switch(checked = r.enabled, onCheckedChange = null) }
        }
    }
    lastRan?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BigButton(stringResource(R.string.routinesscreen_add_routine)) { onEdit("r-" + UUID.randomUUID().toString().take(8)) }
        next?.let { Note(stringResource(R.string.routinesscreen_next_run, LocalClockFormat.current.dayAndClock(it.atZone(ZoneId.systemDefault())))) }
    }
    if (!graph.routines.exactAlarmsAllowed && routines.any { r -> r.enabled && r.triggers.any { it !is RoutineTrigger.WallSwitch } }) {
        Problem(stringResource(R.string.routinesscreen_no_exact_alarms))
    }
    Problem(graph.routines.store.problem)
}

internal enum class StepKind(@StringRes val label: Int) {
    ALL_OFF(R.string.routinesscreen_step_all_off), ROOM(R.string.routinesscreen_step_room), SCENE(R.string.routinesscreen_step_scene),
    TV_OFF(R.string.routinesscreen_step_tv_off), FADE(R.string.routinesscreen_step_fade),
    DND_ON(R.string.routinesscreen_step_dnd_on), DND_OFF(R.string.routinesscreen_step_dnd_off),
}
/** The target of "All lights except…". */
private const val ALL = "all"

private enum class TriggerKind(@StringRes val label: Int) {
    VOICE(R.string.routinesscreen_trigger_voice), TIME(R.string.routinesscreen_trigger_time), SUNRISE(R.string.routinesscreen_trigger_sunrise),
    SUNSET(R.string.routinesscreen_trigger_sunset), SWITCH(R.string.routinesscreen_trigger_switch),
}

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
        QuietButton(stringResource(R.string.routinesscreen_all_routines)) { graph.routines.stopListening(); onClose() }
        Text(if (isNew) stringResource(R.string.routinesscreen_new_routine) else original.name, style = MaterialTheme.typography.headlineSmall)
    }
    OutlinedTextField(value = draft.name, onValueChange = { draft = draft.copy(name = it) }, label = { Text(stringResource(R.string.routinesscreen_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

    SubHeading(stringResource(R.string.routinesscreen_say))
    if (draft.phrases.isEmpty()) Note(stringResource(R.string.routinesscreen_no_words, draft.name.lowercase()))
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (p in draft.phrases) RemovableChip(stringResource(R.string.routinesscreen_quoted, p), stringResource(R.string.routinesscreen_remove_phrase, p)) { draft = draft.copy(phrases = draft.phrases - p) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(value = newPhrase, onValueChange = { newPhrase = it }, label = { Text(stringResource(R.string.routinesscreen_add_words)) }, singleLine = true, modifier = Modifier.weight(1f))
        QuietButton(stringResource(R.string.routinesscreen_add), enabled = newPhrase.isNotBlank()) {
            draft = draft.copy(phrases = (draft.phrases + newPhrase.trim().lowercase()).distinct())
            newPhrase = ""
        }
    }
    Note(stringResource(R.string.routinesscreen_words_note))

    HorizontalDivider(color = Ink.Hairline)
    SubHeading(stringResource(R.string.routinesscreen_steps))
    draft.steps.forEachIndexed { i, step ->
        if (editingStep == i) {
            StepPicker(step, rooms, lights, scenes, dndAccess = { DndAccessRow(graph, always = true) }, onDone = { s -> draft = draft.copy(steps = draft.steps.toMutableList().also { it[i] = s }); editingStep = null }, onCancel = { editingStep = null })
        } else {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.routinesscreen_numbered_step, i + 1, RoutineText.step(step)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                TextButton(onClick = { editingStep = i }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(stringResource(R.string.routinesscreen_change)) }
                TextButton(onClick = { draft = draft.copy(steps = draft.steps.filterIndexed { j, _ -> j != i }) }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(stringResource(R.string.routinesscreen_remove)) }
            }
        }
    }
    if (editingStep == draft.steps.size) {
        StepPicker(null, rooms, lights, scenes, dndAccess = { DndAccessRow(graph, always = true) }, onDone = { s -> draft = draft.copy(steps = draft.steps + s); editingStep = null }, onCancel = { editingStep = null })
    } else if (editingStep == null) {
        QuietButton(stringResource(R.string.routinesscreen_add_step)) { editingStep = draft.steps.size }
    }

    HorizontalDivider(color = Ink.Hairline)
    SubHeading(stringResource(R.string.routinesscreen_when))
    TriggerPicker(graph, draft) { draft = it }

    HorizontalDivider(color = Ink.Hairline)
    ToggleRow(stringResource(R.string.routinesscreen_on), draft.enabled, stringResource(R.string.routinesscreen_on_hint, draft.name.lowercase())) { draft = draft.copy(enabled = it) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BigButton(stringResource(R.string.routinesscreen_save), enabled = draft.name.isNotBlank()) {
            graph.routines.store.put(draft.copy(name = draft.name.trim()))
            graph.routines.stopListening()
            onClose()
        }
        QuietButton(stringResource(R.string.routinesscreen_run_now), enabled = draft.steps.isNotEmpty()) { scope.launch { ranSummary = graph.routines.runNow(draft).summary } }
        QuietButton(stringResource(R.string.routinesscreen_cancel)) { graph.routines.stopListening(); onClose() }
        if (!isNew) {
            val delete = stringResource(R.string.routinesscreen_delete)
            ConfirmButton(delete, stringResource(R.string.routinesscreen_delete_question, original.name), delete) { graph.routines.store.remove(original.id); onClose() }
        }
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
        TextButton(
            onClick = onRemove,
            modifier = Modifier.heightIn(min = Dim.Touch).semantics { contentDescription = removeLabel },
        ) { Text("✕", style = MaterialTheme.typography.titleMedium) }
    }
}

/** A value with − and + either side, for brightness, minutes and times: no keyboard, no tiny slider. */
@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusEnabled: Boolean = true, plusEnabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(120.dp))
        StepButton("−", stringResource(R.string.routinesscreen_less, label), onMinus, enabled = minusEnabled)
        Text(value, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.widthIn(min = 120.dp).padding(horizontal = 8.dp))
        StepButton("+", stringResource(R.string.routinesscreen_more, label), onPlus, enabled = plusEnabled)
    }
}

/** The minute five before [minute], round the hour: the − of a minute stepper. */
internal fun minuteDown5(minute: Int): Int = (minute + 55) % 60 / 5 * 5

/** The next whole five minutes after [minute], round the hour: the + of a minute stepper. */
internal fun minuteUp5(minute: Int): Int = (minute / 5 * 5 + 5) % 60

/**
 * Everything the step editor holds while one step is being changed. Fields of the other kinds keep their
 * values, so switching kind and back loses nothing. [of] reads a saved step (or none, for a new one) and
 * [toStep] writes the step the editor shows.
 */
internal data class StepDraft(
    val kind: StepKind,
    /** "all" with [except] is "All lights except…"; null is this room. */
    val room: String?,
    val except: List<String>,
    val on: Boolean,
    val brightness: Int?,
    val white: String?,
    val scene: String?,
    val fromCurrent: Boolean,
    val from: Int,
    val to: Int,
    val minutes: Int,
    val dndHour: Int,
    val dndMinute: Int,
) {
    /** A scene step needs a scene; every other kind can be kept as it is. */
    val ready: Boolean get() = kind != StepKind.SCENE || scene != null

    fun toStep(): RoutineStep {
        val leftOut = if (room == ALL) except else emptyList()
        return when (kind) {
            StepKind.ALL_OFF -> RoutineSteps.allLightsOff()
            StepKind.TV_OFF -> RoutineSteps.tvOff()
            StepKind.SCENE -> RoutineSteps.scene(scene!!)
            StepKind.ROOM -> RoutineSteps.lights(room, on, brightness, white, leftOut)
            StepKind.FADE -> RoutineStep.Fade(room, if (fromCurrent) null else from, to, minutes, leftOut)
            StepKind.DND_ON -> RoutineSteps.doNotDisturb(dndHour, dndMinute)
            StepKind.DND_OFF -> RoutineSteps.doNotDisturbOff()
        }
    }

    companion object {
        /** The draft for [initial], or for a new step when null; a scene step starts on the first of [scenes]. */
        fun of(initial: RoutineStep?, scenes: List<String>): StepDraft {
            val tool = initial as? RoutineStep.Tool
            val fade = initial as? RoutineStep.Fade
            val dnd = initial as? RoutineStep.DoNotDisturb
            val lightsTool = tool?.tool == LightsTool.NAME
            val kind = when {
                fade != null -> StepKind.FADE
                dnd != null -> if (dnd.on) StepKind.DND_ON else StepKind.DND_OFF
                tool?.tool == SceneTool.NAME -> StepKind.SCENE
                tool?.tool == TvTool.NAME -> StepKind.TV_OFF
                lightsTool && tool.args.str("target") == "all" && tool.args.str("action") == "off" && tool.except().isEmpty() -> StepKind.ALL_OFF
                lightsTool -> StepKind.ROOM
                else -> StepKind.ALL_OFF
            }
            return StepDraft(
                kind = kind,
                room = fade?.target ?: tool?.args?.str("target")?.takeIf { lightsTool && (it != "all" || tool.except().isNotEmpty()) },
                except = fade?.except ?: tool?.takeIf { lightsTool }?.except().orEmpty(),
                on = tool?.args?.str("action") != "off",
                brightness = tool?.args?.int("brightness"),
                white = tool?.args?.str("white"),
                scene = tool?.args?.str("scene") ?: scenes.firstOrNull(),
                // A new fade is a fade-out from where the lights are: "slowly turn off the rest".
                fromCurrent = if (fade != null) fade.fromPercent == null else true,
                from = fade?.fromPercent ?: 1,
                to = fade?.toPercent ?: 0,
                minutes = fade?.minutes ?: 5,
                dndHour = dnd?.takeIf { it.on }?.hour ?: 7,
                dndMinute = dnd?.takeIf { it.on }?.minute ?: 0,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepPicker(
    initial: RoutineStep?, rooms: List<String>, lights: List<String>, scenes: List<String>,
    dndAccess: @Composable () -> Unit, onDone: (RoutineStep) -> Unit, onCancel: () -> Unit,
) {
    var draft by remember { mutableStateOf(StepDraft.of(initial, scenes)) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).border(2.dp, Ink.Outline, RoundedCornerShape(Dim.ControlRadius)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (k in StepKind.entries) ChoiceChip(stringResource(k.label), draft.kind == k, { draft = draft.copy(kind = k) })
        }
        @Composable
        fun roomChips() {
            val room = draft.room
            val except = draft.except
            val allBut = room == ALL
            Text(stringResource(R.string.routinesscreen_which_lights), style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ChoiceChip(stringResource(R.string.routinesscreen_this_room), room == null, { draft = draft.copy(room = null, except = emptyList()) })
                ChoiceChip(stringResource(R.string.routinesscreen_all_except), allBut, { draft = draft.copy(room = ALL) })
                for (r in (rooms + listOfNotNull(room?.takeIf { it !in lights && it != ALL })).distinct()) ChoiceChip(r, room == r, { draft = draft.copy(room = r, except = emptyList()) })
            }
            if (allBut) {
                // Several rooms may be left out: each chip turns on and off on its own.
                Text(stringResource(R.string.routinesscreen_leave_out), style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (r in (rooms + except).distinct()) ChoiceChip(r, r in except, { draft = draft.copy(except = if (r in draft.except) draft.except - r else draft.except + r) })
                }
                Note(
                    if (except.isEmpty()) stringResource(R.string.routinesscreen_nothing_left_out)
                    else stringResource(R.string.routinesscreen_every_light_except, except.joinToString(stringResource(R.string.routinesscreen_and))),
                )
            } else if (lights.isNotEmpty()) {
                Text(stringResource(R.string.routinesscreen_or_one_light), style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (l in lights.filterNot { it in rooms }) ChoiceChip(l, room == l, { draft = draft.copy(room = l, except = emptyList()) })
                }
            }
        }
        when (draft.kind) {
            StepKind.ROOM -> {
                roomChips()
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChip(stringResource(R.string.routinesscreen_on), draft.on, { draft = draft.copy(on = true) })
                    ChoiceChip(stringResource(R.string.routinesscreen_off), !draft.on, { draft = draft.copy(on = false) })
                }
                if (draft.on) {
                    val brightness = draft.brightness
                    Stepper(stringResource(R.string.routinesscreen_brightness), brightness?.let { stringResource(R.string.routinesscreen_percent, it) } ?: stringResource(R.string.routinesscreen_as_it_was),
                        onMinus = { draft = draft.copy(brightness = draft.brightness?.let { if (it <= 10) null else it - 10 }) },
                        onPlus = { draft = draft.copy(brightness = ((draft.brightness ?: 0) + 10).coerceAtMost(100)) },
                        minusEnabled = brightness != null, plusEnabled = (brightness ?: 0) < 100)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for ((key, label) in listOf(
                            null to R.string.routinesscreen_tone_as_it_was, "warm" to R.string.routinesscreen_warm, "neutral" to R.string.routinesscreen_neutral,
                            "cool" to R.string.routinesscreen_cool, "daylight" to R.string.routinesscreen_daylight,
                        )) {
                            ChoiceChip(stringResource(label), draft.white == key, { draft = draft.copy(white = key) })
                        }
                    }
                }
            }
            StepKind.SCENE -> {
                val scene = draft.scene
                if (scenes.isEmpty() && scene == null) Note(stringResource(R.string.routinesscreen_no_scenes))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (s in (scenes + listOfNotNull(scene)).distinct()) ChoiceChip(s, scene == s, { draft = draft.copy(scene = s) })
                }
            }
            StepKind.FADE -> {
                roomChips()
                Text(stringResource(R.string.routinesscreen_start_from), style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChip(stringResource(R.string.routinesscreen_current_level), draft.fromCurrent, { draft = draft.copy(fromCurrent = true) })
                    ChoiceChip(stringResource(R.string.routinesscreen_set_level), !draft.fromCurrent, { draft = draft.copy(fromCurrent = false) })
                }
                val from = draft.from
                val to = draft.to
                val minutes = draft.minutes
                if (draft.fromCurrent) Note(stringResource(R.string.routinesscreen_fade_from_current))
                else Stepper(stringResource(R.string.routinesscreen_from), stringResource(R.string.routinesscreen_percent, from), { draft = draft.copy(from = draft.from.let { if (it <= 10) 1 else it - 10 }) }, { draft = draft.copy(from = draft.from.let { if (it == 1) 10 else (it + 10).coerceAtMost(100) }) }, from > 1, from < 100)
                Stepper(stringResource(R.string.routinesscreen_to), if (to == 0) stringResource(R.string.routinesscreen_off) else stringResource(R.string.routinesscreen_percent, to), { draft = draft.copy(to = (draft.to - 10).coerceAtLeast(0)) }, { draft = draft.copy(to = (draft.to + 10).coerceAtMost(100)) }, to > 0, to < 100)
                Stepper(stringResource(R.string.routinesscreen_over), pluralStringResource(R.plurals.routinesscreen_minutes_short, minutes, minutes), { draft = draft.copy(minutes = draft.minutes.let { if (it <= 5) (it - 1).coerceAtLeast(1) else it - 5 }) }, { draft = draft.copy(minutes = draft.minutes.let { if (it < 5) it + 1 else (it + 5).coerceAtMost(120) }) }, minutes > 1, minutes < 120)
            }
            StepKind.DND_ON -> {
                val dndHour = draft.dndHour
                val dndMinute = draft.dndMinute
                Stepper(stringResource(R.string.routinesscreen_hour), LocalClockFormat.current.hour(dndHour), { draft = draft.copy(dndHour = (draft.dndHour + 23) % 24) }, { draft = draft.copy(dndHour = (draft.dndHour + 1) % 24) })
                Stepper(stringResource(R.string.routinesscreen_minute), "%02d".format(dndMinute), { draft = draft.copy(dndMinute = minuteDown5(draft.dndMinute)) }, { draft = draft.copy(dndMinute = minuteUp5(draft.dndMinute)) })
                Note(stringResource(R.string.routinesscreen_dnd_note, RoutineText.clock(dndHour, dndMinute)))
                dndAccess()
            }
            StepKind.DND_OFF -> Note(stringResource(R.string.routinesscreen_dnd_off_note))
            StepKind.ALL_OFF, StepKind.TV_OFF -> {}
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigButton(stringResource(if (initial == null) R.string.routinesscreen_add_this_step else R.string.routinesscreen_keep_this_step), enabled = draft.ready) {
                onDone(draft.toStep())
            }
            QuietButton(stringResource(R.string.routinesscreen_cancel), onClick = onCancel)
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
        for (k in TriggerKind.entries) ChoiceChip(stringResource(k.label), kind == k, {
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
        else Note(stringResource(R.string.routinesscreen_voice_only_note))
        is RoutineTrigger.AtTime -> {
            Stepper(stringResource(R.string.routinesscreen_hour), LocalClockFormat.current.hour(trigger.hour), { set(trigger.copy(hour = (trigger.hour + 23) % 24)) }, { set(trigger.copy(hour = (trigger.hour + 1) % 24)) })
            Stepper(stringResource(R.string.routinesscreen_minute), "%02d".format(trigger.minute), { set(trigger.copy(minute = minuteDown5(trigger.minute))) }, { set(trigger.copy(minute = minuteUp5(trigger.minute))) })
            DayChips(trigger.days) { set(trigger.copy(days = it)) }
        }
        is RoutineTrigger.Sun -> {
            Stepper(stringResource(R.string.routinesscreen_offset), RoutineText.offset(trigger.event, trigger.offsetMinutes),
                { set(trigger.copy(offsetMinutes = (trigger.offsetMinutes - 5).coerceAtLeast(-180))) },
                { set(trigger.copy(offsetMinutes = (trigger.offsetMinutes + 5).coerceAtMost(180))) })
            DayChips(trigger.days) { set(trigger.copy(days = it)) }
            val location = graph.settings.settings.collectAsStateWithLifecycle().value.home.latitude
            if (location == null) Problem(stringResource(R.string.routinesscreen_needs_location))
        }
        is RoutineTrigger.WallSwitch -> SwitchBinder(graph, trigger) { set(it) }
    }
    if (draft.steps.any { it is RoutineStep.Fade } && (trigger is RoutineTrigger.AtTime || trigger is RoutineTrigger.Sun)) {
        ToggleRow(
            stringResource(R.string.routinesscreen_finish_fade),
            draft.fadeEndsAtTrigger,
            if (draft.fadeEndsAtTrigger) pluralStringResource(R.plurals.routinesscreen_starts_earlier, draft.leadMinutes, draft.leadMinutes) else stringResource(R.string.routinesscreen_fade_starts_now),
        ) {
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
        for ((label, set) in listOf(R.string.routinesscreen_every_day to RoutineTrigger.EVERY_DAY, R.string.routinesscreen_weekdays to RoutineTrigger.WEEKDAYS, R.string.routinesscreen_weekends to RoutineTrigger.WEEKENDS)) {
            ChoiceChip(stringResource(label), days == set, { onChange(set) })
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
                Text(stringResource(R.string.routinesscreen_press_now_title), style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
                Text(pluralStringResource(R.plurals.routinesscreen_listening_for, b.secondsLeft, b.secondsLeft), style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
                LinearProgressIndicator(progress = { b.secondsLeft / 30f }, modifier = Modifier.fillMaxWidth(), color = Ink.Assistant)
                QuietButton(stringResource(R.string.routinesscreen_stop_listening)) { graph.routines.stopListening() }
            }
        }
        else -> {
            if (bound != null) {
                Text(stringResource(R.string.routinesscreen_heard_button, bound.unitName, bound.button), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChip(stringResource(R.string.routinesscreen_short_press), bound.action == RoutineTrigger.SHORT_PRESS, { onBind(bound.copy(action = RoutineTrigger.SHORT_PRESS)) })
                    ChoiceChip(stringResource(R.string.routinesscreen_hold), bound.action == RoutineTrigger.LONG_PRESS, { onBind(bound.copy(action = RoutineTrigger.LONG_PRESS)) })
                }
            }
            if (b == ButtonBinding.NothingHeard) Problem(stringResource(R.string.routinesscreen_nothing_heard))
            QuietButton(stringResource(if (bound == null) R.string.routinesscreen_press_now else R.string.routinesscreen_choose_another)) { graph.routines.listenForButton() }
            Note(stringResource(R.string.routinesscreen_button_keeps_working))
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
            Text(stringResource(R.string.routinesscreen_allow_dnd), style = MaterialTheme.typography.titleMedium)
            val named = routines.firstOrNull { graph.routines.usesDoNotDisturb(listOf(it)) }?.name
            Note(
                when {
                    always -> stringResource(R.string.routinesscreen_dnd_why_step)
                    named != null -> stringResource(R.string.routinesscreen_dnd_why_named, named)
                    else -> stringResource(R.string.routinesscreen_dnd_why_a_routine)
                },
            )
        }
        BigButton(stringResource(R.string.routinesscreen_allow)) { AndroidDnd.openAccessSettings(context) }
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
    return routines.firstOrNull { graph.routines.usesDoNotDisturb(listOf(it)) }?.name ?: stringResource(R.string.routinesscreen_a_routine)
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
        granted -> ValueRow(stringResource(R.string.routinesscreen_dnd_access), stringResource(R.string.routinesscreen_allowed), stringResource(R.string.routinesscreen_dnd_allowed_hint))
        needed -> ValueRow(stringResource(R.string.routinesscreen_dnd_access), null, stringResource(R.string.routinesscreen_dnd_needed_hint)) { BigButton(stringResource(R.string.routinesscreen_allow)) { AndroidDnd.openAccessSettings(context) } }
        else -> ValueRow(stringResource(R.string.routinesscreen_dnd_access), null, stringResource(R.string.routinesscreen_dnd_not_needed_hint)) { QuietButton(stringResource(R.string.routinesscreen_allow)) { AndroidDnd.openAccessSettings(context) } }
    }
}

/** Settings → Your home → Lights: the last wall-switch presses heard, to prove they reach the tablet at all. */
@Composable
fun SwitchPressesSection(graph: AppGraph) {
    val presses by graph.routines.recentPresses.collectAsStateWithLifecycle()
    HorizontalDivider(color = Ink.Hairline)
    SubHeading(stringResource(R.string.routinesscreen_wall_switches))
    if (presses.isEmpty()) {
        Note(stringResource(R.string.routinesscreen_no_presses))
        MoreInfo(stringResource(R.string.routinesscreen_no_presses_more))
        return
    }
    val clock = LocalClockFormat.current
    for (p in presses) PressRow(p, clock.clockWithSeconds(Instant.ofEpochMilli(p.atMillis).atZone(ZoneId.systemDefault())))
}

@Composable
private fun PressRow(p: SwitchPress, at: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(Ink.Text))
        Text(stringResource(R.string.routinesscreen_unit_button, p.unitName, p.button), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(PressClassifier.describe(p.action), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
        Text(at, style = MaterialTheme.typography.bodyMedium)
    }
}
