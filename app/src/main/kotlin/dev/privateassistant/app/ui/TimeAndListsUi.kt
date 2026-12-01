package dev.privateassistant.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.Alarm
import dev.privateassistant.core.ClockWords
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListItem
import dev.privateassistant.core.RingKind
import dev.privateassistant.core.describe
import dev.privateassistant.core.whenPhrase
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.LocalDateTime

private const val UNDO_MILLIS = 6_000L

/** What can be undone after an item is ticked off. */
private data class Ticked(val list: String, val item: ListItem, val index: Int)

/** An alarm or reminder just deleted, kept for [UNDO_MILLIS] so a mis-tap on a shared tablet can be put right. */
private sealed interface Deleted {
    val index: Int
    data class AlarmGone(val alarm: Alarm, override val index: Int) : Deleted
    data class ReminderGone(val reminder: dev.privateassistant.core.Reminder, override val index: Int) : Deleted
}

/** How far ahead Home and the idle clock look for an alarm or reminder. */
const val SOON_MILLIS = 12 * 60 * 60_000L

/**
 * "Alarm 7:00 tomorrow", "Alarm 6:30 today · Gym": the next alarm, if it rings within 12 hours. The day ("today",
 * "tomorrow") is core's [ClockWords.dayPhrase], shared with what is spoken.
 */
fun nextAlarmSoon(context: Context, agenda: dev.privateassistant.core.Agenda, alarms: List<Alarm>): String? {
    val now = agenda.now()
    val nowMillis = now.toInstant().toEpochMilli()
    val next = alarms.filter { it.atMillis >= nowMillis && it.atMillis - nowMillis <= SOON_MILLIS }.minByOrNull { it.atMillis } ?: return null
    val at = java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(next.atMillis), now.zone)
    val day = ClockWords.dayPhrase(at.toLocalDate(), now.toLocalDate())
    val label = next.label?.replaceFirstChar { c -> c.uppercase() }
    return if (label == null) context.getString(R.string.timelists_next_alarm, ClockWords.hm(at), day)
    else context.getString(R.string.timelists_next_alarm_label, ClockWords.hm(at), day, label)
}

/** [nextAlarmSoon] in the words of the screen's own context. */
@Composable
fun nextAlarmSoon(agenda: dev.privateassistant.core.Agenda, alarms: List<Alarm>): String? = nextAlarmSoon(LocalContext.current, agenda, alarms)

/**
 * How many rows [TimeAndListsPane] shows besides its quiet link: notices (at most two), an alarm and a
 * reminder due within 12 hours, and the shopping list when it has items. 0 means only the link.
 */
@Composable
fun rememberTodayCount(graph: AppGraph): Int {
    val agenda = graph.timeAndLists.agenda
    val alarms by agenda.alarms.collectAsStateWithLifecycle()
    val reminders by agenda.reminders.collectAsStateWithLifecycle()
    val notices by agenda.notices.collectAsStateWithLifecycle()
    val lists by graph.timeAndLists.lists.lists.collectAsStateWithLifecycle()
    val nowMillis = agenda.now().toInstant().toEpochMilli()
    val reminder = reminders.any { it.atMillis >= nowMillis && it.atMillis - nowMillis <= SOON_MILLIS }
    return notices.takeLast(2).size + (if (nextAlarmSoon(agenda, alarms) != null) 1 else 0) + (if (reminder) 1 else 0) +
        (if (lists[ListBook.SHOPPING].orEmpty().isNotEmpty()) 1 else 0)
}

/**
 * Home's left pane, under the weather, showing only what is happening: things missed while the tablet
 * was off, an alarm or reminder due within 12 hours, and the shopping list as one compact row with a
 * large Add. With none of those it is a single quiet link to alarms and lists.
 *
 * [horizontal] lays the same rows side by side, sharing the width, for a Home layout with a "today" band.
 */
@Composable
fun TimeAndListsPane(graph: AppGraph, modifier: Modifier = Modifier, horizontal: Boolean = false, onOpen: () -> Unit) {
    val agenda = graph.timeAndLists.agenda
    val book = graph.timeAndLists.lists
    val alarms by agenda.alarms.collectAsStateWithLifecycle()
    val reminders by agenda.reminders.collectAsStateWithLifecycle()
    val notices by agenda.notices.collectAsStateWithLifecycle()
    val lists by book.lists.collectAsStateWithLifecycle()
    val shopping = lists[ListBook.SHOPPING].orEmpty()
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val nowMillis = agenda.now().toInstant().toEpochMilli()
    val alarm = nextAlarmSoon(agenda, alarms)
    val reminder = reminders.filter { it.atMillis >= nowMillis && it.atMillis - nowMillis <= SOON_MILLIS }.minByOrNull { it.atMillis }

    PaneLayout(horizontal, modifier) { item ->
        for (notice in notices.takeLast(2)) {
            Row(
                item.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(28.dp))
                Text(notice.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { agenda.dismissNotice(notice.id) }, modifier = Modifier.height(Dim.Touch)) { Text(stringResource(R.string.timelists_ok)) }
            }
        }
        if (alarm != null) PaneRow(Icons.Default.Alarm, alarm, item, onOpen)
        if (reminder != null) {
            PaneRow(Icons.Default.NotificationsActive, "${agenda.at(reminder.atMillis)} · ${reminder.text.replaceFirstChar { it.uppercase() }}", item, onOpen)
        }
        if (shopping.isNotEmpty() || adding) {
            // One row, never a clipped list: the count, and Add. Tapping the row opens the whole list.
            Row(
                item.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 72.dp).clickable(role = Role.Button, onClickLabel = stringResource(R.string.timelists_open_shopping), onClick = onOpen).padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Default.ShoppingCart, contentDescription = null, tint = Ink.Text, modifier = Modifier.size(26.dp))
                    Text(
                        pluralStringResource(R.plurals.timelists_shopping_items, shopping.size, shopping.size),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!adding) {
                    Button(onClick = { adding = true }, modifier = Modifier.padding(end = 8.dp).height(Dim.Touch)) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.timelists_add))
                    }
                }
            }
        }
        if (adding) {
            fun save() {
                if (draft.isNotBlank()) book.add(ListBook.SHOPPING, ListBook.splitItems(draft.trim(), ListBook.SHOPPING))
                draft = ""
                adding = false
            }
            Row(item.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    draft, { draft = it },
                    modifier = Modifier.weight(1f).heightIn(min = Dim.Touch),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.timelists_shopping_placeholder)) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
                Button(onClick = { save() }, modifier = Modifier.height(Dim.Touch)) { Text(stringResource(if (draft.isBlank()) R.string.timelists_close else R.string.timelists_add)) }
            }
        }
        if (alarm == null && reminder == null && shopping.isEmpty() && !adding) {
            // Nothing is happening: one quiet way in, so alarms and lists are still reachable by touch.
            Row(
                Modifier.heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Default.Alarm, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(24.dp))
                Text(stringResource(R.string.timelists_alarms_and_lists), style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
            }
        }
    }
}

/** A column of rows, or (when [horizontal]) the same rows side by side, each given an equal share through `item`. */
@Composable
private fun PaneLayout(horizontal: Boolean, modifier: Modifier, content: @Composable (item: Modifier) -> Unit) {
    if (horizontal) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalAlignment = Alignment.CenterVertically) {
            content(Modifier.weight(1f))
        }
    } else {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { content(Modifier) }
    }
}

@Composable
private fun PaneRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, modifier: Modifier, onOpen: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.timelists_alarms_and_lists), onClick = onOpen).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(26.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A list with a tick per item, an undo after ticking, and a typed "Add". */
@Composable
private fun ListSection(
    title: String,
    list: String,
    items: List<ListItem>,
    ticked: Ticked?,
    onTick: (Int) -> Unit,
    onUndo: (Ticked) -> Unit,
    onAdd: (String) -> Unit,
    onClear: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val undo = ticked?.takeIf { it.list == list }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = Ink.TextSecondary,
                modifier = Modifier.weight(1f),
            )
            if (undo != null) {
                OutlinedButton(onClick = { onUndo(undo) }, modifier = Modifier.heightIn(min = Dim.Touch)) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.timelists_undo), maxLines = 1)
                }
            } else if (!adding) {
                if (onClear != null && items.isNotEmpty()) {
                    OutlinedButton(onClick = onClear, modifier = Modifier.heightIn(min = Dim.Touch)) {
                        Text(stringResource(R.string.timelists_clear_list))
                    }
                }
                OutlinedButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = Dim.Touch)) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.timelists_add))
                }
            }
        }
        if (adding) {
            fun commit() {
                if (draft.isNotBlank()) onAdd(draft.trim())
                draft = ""
                adding = false
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    draft, { draft = it },
                    modifier = Modifier.weight(1f).heightIn(min = Dim.Touch),
                    singleLine = true,
                    placeholder = { Text(stringResource(if (list == ListBook.TODO) R.string.timelists_todo_placeholder else R.string.timelists_shopping_placeholder)) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commit() }),
                )
                Button(onClick = { commit() }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(stringResource(if (draft.isBlank()) R.string.timelists_close else R.string.timelists_add)) }
            }
        }
        if (items.isEmpty() && undo == null && !adding) {
            Text(
                stringResource(R.string.timelists_list_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.TextSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        } else {
            for (item in items) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clickable(role = Role.Checkbox, onClickLabel = stringResource(R.string.timelists_tick_off)) { onTick(item.id) }.padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(Icons.Outlined.RadioButtonUnchecked, contentDescription = null, tint = Ink.Outline, modifier = Modifier.size(26.dp))
                    Text(ListBook.display(item.text), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Alarms (with repeat days), quick timers, reminders and lists, one tap from Home. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgendaPanel(graph: AppGraph, onClose: () -> Unit) {
    val agenda = graph.timeAndLists.agenda
    val book = graph.timeAndLists.lists
    val alarms by agenda.alarms.collectAsStateWithLifecycle()
    val reminders by agenda.reminders.collectAsStateWithLifecycle()
    val lists by book.lists.collectAsStateWithLifecycle()
    var ticked by remember { mutableStateOf<Ticked?>(null) }
    // Undo lasts as long as the household's accessibility timeout asks for, if that is longer (WCAG 2.2.1).
    val undoMillis = recommendedTimeout(UNDO_MILLIS)
    LaunchedEffect(ticked) {
        if (ticked != null) {
            delay(undoMillis)
            ticked = null
        }
    }
    // Deleting is one tap, as ticking off is, and is undone the same way: a few seconds of Undo in its place.
    var deleted by remember { mutableStateOf<Deleted?>(null) }
    LaunchedEffect(deleted) {
        if (deleted != null) {
            delay(undoMillis)
            deleted = null
        }
    }
    SidePanel(stringResource(R.string.timelists_alarms_and_lists), onClose) {
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 52.dp), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            SectionTitle(stringResource(R.string.timelists_alarms))
            val goneAlarm = deleted as? Deleted.AlarmGone
            if (alarms.isEmpty() && goneAlarm == null) Text(stringResource(R.string.timelists_no_alarms), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            val undoAlarm: @Composable (Deleted.AlarmGone) -> Unit = { gone ->
                UndoRow(stringResource(R.string.timelists_alarm_deleted, ClockWords.hm(gone.alarm.hour, gone.alarm.minute))) { agenda.restoreAlarm(gone.alarm); deleted = null }
            }
            for ((i, alarm) in alarms.withIndex()) {
                if (goneAlarm != null && goneAlarm.index == i) undoAlarm(goneAlarm)
                AlarmRow(alarm, agenda.describe(alarm), onDays = { agenda.setAlarmDays(alarm.id, it) }) {
                    if (agenda.cancelAlarm(alarm.id)) deleted = Deleted.AlarmGone(alarm, i)
                }
            }
            if (goneAlarm != null && goneAlarm.index >= alarms.size) undoAlarm(goneAlarm)
            NewAlarm { h, m -> agenda.addAlarm(ClockWords.nextOccurrence(h, m, emptySet(), agenda.now())) }

            SectionTitle(stringResource(R.string.timelists_reminders))
            val goneReminder = deleted as? Deleted.ReminderGone
            if (reminders.isEmpty() && goneReminder == null) Text(stringResource(R.string.timelists_no_reminders), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            val undoReminder: @Composable (Deleted.ReminderGone) -> Unit = { gone ->
                UndoRow(stringResource(R.string.timelists_reminder_deleted, gone.reminder.text)) { agenda.restoreReminder(gone.reminder); deleted = null }
            }
            for ((i, r) in reminders.withIndex()) {
                if (goneReminder != null && goneReminder.index == i) undoReminder(goneReminder)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(28.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.text.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                        Text(agenda.whenPhrase(r.atMillis).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    OutlinedButton(onClick = { if (agenda.cancelReminder(r.id)) deleted = Deleted.ReminderGone(r, i) }, modifier = Modifier.heightIn(min = Dim.Touch)) { Text(stringResource(R.string.timelists_delete)) }
                }
            }
            if (goneReminder != null && goneReminder.index >= reminders.size) undoReminder(goneReminder)

            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hairline))
            SectionTitle(stringResource(R.string.timelists_timers))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (minutes in listOf(1, 5, 10, 15, 30)) {
                    OutlinedButton(
                        onClick = { graph.timers.start(minutes * 60L); onClose() },
                        modifier = Modifier.heightIn(min = Dim.Touch),
                    ) {
                        Icon(Icons.Default.Timer, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.timelists_timer_preset, minutes))
                    }
                }
            }

            for ((key, title) in listOf(ListBook.TODO to stringResource(R.string.timelists_todo_list), ListBook.SHOPPING to stringResource(R.string.timelists_shopping_list))) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hairline))
                ListSection(
                    title = title,
                    list = key,
                    items = lists[key].orEmpty(),
                    ticked = ticked,
                    onTick = { id -> book.removeId(key, id)?.let { (item, index) -> ticked = Ticked(key, item, index) } },
                    onUndo = { t -> book.restore(t.list, t.item, t.index); ticked = null },
                    onAdd = { text -> book.add(key, ListBook.splitItems(text, key)) },
                    onClear = { book.clear(key) },
                )
            }
        }
        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter), surface = Ink.Card)
        }
    }
}

/** Where a deleted alarm or reminder was: what went, and Undo, announced politely to TalkBack. */
@Composable
private fun UndoRow(text: String, onUndo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).offOutline(Dim.ControlRadius).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        OutlinedButton(onClick = onUndo, modifier = Modifier.height(Dim.Touch)) {
            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.timelists_undo), maxLines = 1)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
}

@Composable
private fun AlarmRow(alarm: Alarm, description: String, onDays: (Set<DayOfWeek>) -> Unit, onDelete: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Alarm, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(32.dp))
            Column(Modifier.weight(1f)) {
                val time = ClockWords.hm(alarm.hour, alarm.minute)
                Text(time, style = MaterialTheme.typography.headlineLarge)
                // The description after its time ("7:00 AM on weekdays" → "on weekdays", "7:10, snoozed" → "snoozed"): core's words.
                Text(listOfNotNull(alarm.label, description.removePrefix(time).trimStart(',', ' ').ifEmpty { null }).joinToString(" · ").replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
            }
            OutlinedButton(onClick = onDelete, modifier = Modifier.height(Dim.Touch)) { Text(stringResource(R.string.timelists_delete)) }
        }
        if (!alarm.snooze) {
            // Tap days to make it repeat; with none chosen it rings once. The day names are the household's language's.
            val names = LocalClockFormat.current
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (day in DayOfWeek.entries) {
                    val on = day in alarm.repeatDays
                    val shape = RoundedCornerShape(Dim.ControlRadius)
                    Box(
                        Modifier.size(width = 64.dp, height = Dim.Touch).clip(shape).background(if (on) Ink.Text else Ink.Card).offOutline(Dim.ControlRadius)
                            .clickable(role = Role.Checkbox, onClickLabel = names.weekday(day)) {
                                onDays(if (on) alarm.repeatDays - day else alarm.repeatDays + day)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(names.weekday(day, short = true), style = MaterialTheme.typography.labelLarge, color = if (on) Ink.Background else Ink.Text)
                    }
                }
            }
        }
    }
}

@Composable
private fun NewAlarm(onAdd: (Int, Int) -> Unit) {
    var hour by remember { mutableIntStateOf(7) }
    var minute by remember { mutableIntStateOf(0) }
    val clock = LocalClockFormat.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StepButton("−", stringResource(R.string.timelists_earlier_hour), { hour = (hour + 23) % 24 })
        // "07", or "7 AM" in 12-hour, which needs the room for its marker.
        Text(clock.hour(hour), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.width(if (clock.uses24Hour) 48.dp else 112.dp), textAlign = TextAlign.Center, maxLines = 1)
        StepButton("+", stringResource(R.string.timelists_later_hour), { hour = (hour + 1) % 24 })
        Text(":", style = MaterialTheme.typography.headlineLarge)
        StepButton("−", stringResource(R.string.timelists_five_earlier), { minute = (minute + 55) % 60 })
        Text(minute.toString().padStart(2, '0'), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.width(48.dp), textAlign = TextAlign.Center)
        StepButton("+", stringResource(R.string.timelists_five_later), { minute = (minute + 5) % 60 })
        Spacer(Modifier.weight(1f))
        Button(onClick = { onAdd(hour, minute) }, modifier = Modifier.height(Dim.Touch)) { Text(stringResource(R.string.timelists_add_alarm)) }
    }
}

/**
 * The whole screen while a timer or alarm rings, or a reminder is due. What is ringing ("Pasta timer",
 * "Gym", the reminder's words) is the largest thing on screen; the clock is small; one large Stop
 * (and Snooze for alarms). At night the Stop slab is warm rather than white so it does not glare.
 * Drawn over everything, the idle clock included.
 */
@Composable
fun RingingOverlay(graph: AppGraph, night: Boolean = isNight()) {
    val agenda = graph.timeAndLists.agenda
    val ringing by agenda.ringing.collectAsStateWithLifecycle()
    val first = ringing.firstOrNull() ?: return
    val now by produceState(dev.privateassistant.app.AppClock.now()) {
        while (true) {
            value = dev.privateassistant.app.AppClock.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    // The title and detail are core's words (a timer's name, an alarm's label, a reminder's text).
    val hero = when (first.kind) {
        RingKind.TIMER -> first.title
        RingKind.ALARM -> first.detail?.replaceFirstChar { it.uppercase() } ?: first.title
        RingKind.REMINDER -> first.detail?.replaceFirstChar { it.uppercase() } ?: first.title
    }
    val at = agenda.at(first.atMillis)
    val sub = when (first.kind) {
        RingKind.TIMER -> stringResource(R.string.timelists_ring_timer, at)
        RingKind.ALARM -> stringResource(if (first.detail != null) R.string.timelists_ring_alarm else R.string.timelists_ring_set_for, at)
        RingKind.REMINDER -> stringResource(R.string.timelists_ring_reminder, at)
    }
    // Warm slab with dark text at night (5:1); by day the theme's own solid button.
    val stopColors = if (night) {
        androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(Palettes.NIGHT_STOP), contentColor = Color(0xFF1A1206))
    } else androidx.compose.material3.ButtonDefaults.buttonColors()
    Box(
        Modifier.fillMaxSize().background(if (night) Color.Black else Ink.Background).clickable(enabled = false) {},
        contentAlignment = Alignment.Center,
    ) {
        val heroInk = if (night) Color(0xFFE0B27A) else Ink.Timer
        val softInk = if (night) Color(0xFFB8935F) else Ink.TextSecondary
        Text(
            LocalClockFormat.current.clock(now),
            style = MaterialTheme.typography.headlineMedium,
            color = softInk,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = Dim.Pad),
        )
        Column(Modifier.padding(Dim.Pad), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(
                    when (first.kind) {
                        RingKind.TIMER -> Icons.Default.Timer
                        RingKind.ALARM -> Icons.Default.Alarm
                        RingKind.REMINDER -> Icons.Default.NotificationsActive
                    },
                    contentDescription = null, tint = heroInk, modifier = Modifier.size(48.dp),
                )
                Text(sub, style = MaterialTheme.typography.headlineSmall, color = softInk)
            }
            Text(
                hero,
                style = MaterialTheme.typography.displayLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = heroInk,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (ringing.size > 1) Text(pluralStringResource(R.plurals.timelists_ring_and_more, ringing.size - 1, ringing.size - 1), style = MaterialTheme.typography.titleMedium, color = softInk)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
                if (first.kind == RingKind.ALARM) {
                    OutlinedButton(onClick = { agenda.snooze() }, modifier = Modifier.height(112.dp).width(300.dp), shape = RoundedCornerShape(Dim.CardRadius)) {
                        Icon(Icons.Default.Snooze, contentDescription = null, modifier = Modifier.size(36.dp), tint = if (night) softInk else Ink.Text)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.timelists_snooze), style = MaterialTheme.typography.headlineSmall, color = if (night) heroInk else Ink.Text)
                    }
                }
                Button(
                    onClick = { agenda.stopRinging() },
                    modifier = Modifier.height(112.dp).width(if (first.kind == RingKind.ALARM) 300.dp else 360.dp),
                    shape = RoundedCornerShape(Dim.CardRadius),
                    colors = stopColors,
                ) {
                    Text(stringResource(if (first.kind == RingKind.REMINDER) R.string.timelists_done else R.string.timelists_stop), style = MaterialTheme.typography.headlineLarge)
                }
            }
        }
    }
}
