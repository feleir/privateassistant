package dev.privateassistant.app.ui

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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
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
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private const val UNDO_MILLIS = 6_000L

/** What can be undone after an item is ticked off. */
private data class Ticked(val list: String, val item: ListItem, val index: Int)

/**
 * Home's left pane, under the weather: things missed while the tablet was off, the next alarms and
 * reminders, and the shopping list. Shows nothing at all when all of those are empty.
 */
@Composable
fun TimeAndListsPane(graph: AppGraph, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val agenda = graph.timeAndLists.agenda
    val book = graph.timeAndLists.lists
    val alarms by agenda.alarms.collectAsStateWithLifecycle()
    val reminders by agenda.reminders.collectAsStateWithLifecycle()
    val notices by agenda.notices.collectAsStateWithLifecycle()
    val lists by book.lists.collectAsStateWithLifecycle()
    val shopping = lists[ListBook.SHOPPING].orEmpty()
    var ticked by remember { mutableStateOf<Ticked?>(null) }
    LaunchedEffect(ticked) {
        if (ticked != null) {
            delay(UNDO_MILLIS)
            ticked = null
        }
    }
    // The next things due, alarms and reminders together: two, or one beside a shopping list. The panel has the rest.
    val upcoming = (alarms.map { it.atMillis to it } + reminders.map { it.atMillis to it }).sortedBy { it.first }
        .take(if (shopping.isEmpty()) 2 else 1).map { it.second }

    if (notices.isEmpty() && upcoming.isEmpty() && shopping.isEmpty() && ticked == null) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (notice in notices.takeLast(2)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card).cardEdge(Dim.ControlRadius).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(28.dp))
                Text(notice.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { agenda.dismissNotice(notice.id) }, modifier = Modifier.height(Dim.Touch)) { Text("OK") }
            }
        }
        if (upcoming.isEmpty() && shopping.isEmpty() && ticked == null) return@Column
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(vertical = 8.dp)) {
            for (item in upcoming) {
                val (icon, time, what) = when (item) {
                    is Alarm -> Triple(Icons.Default.Alarm, agenda.describe(item), item.label ?: "Alarm")
                    else -> {
                        val r = item as dev.privateassistant.core.Reminder
                        Triple(Icons.Default.NotificationsActive, agenda.whenPhrase(r.atMillis).removePrefix("at "), r.text.replaceFirstChar { it.uppercase() })
                    }
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clickable(onClickLabel = "Alarms and lists", onClick = onOpen).padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(icon, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(24.dp))
                    Text(time, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    Text(what, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
            if (shopping.isNotEmpty() || ticked != null) {
                if (upcoming.isNotEmpty()) Box(Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth().height(1.dp).background(Ink.Hairline))
                ListSection(
                    modifier = Modifier.weight(1f, fill = false),
                    title = "Shopping list",
                    list = ListBook.SHOPPING,
                    items = shopping,
                    ticked = ticked,
                    onTick = { id -> book.removeId(ListBook.SHOPPING, id)?.let { (item, index) -> ticked = Ticked(ListBook.SHOPPING, item, index) } },
                    onUndo = { t -> book.restore(t.list, t.item, t.index); ticked = null },
                    onAdd = { text -> book.add(ListBook.SHOPPING, ListBook.splitItems(text, ListBook.SHOPPING)) },
                    scrollable = true,
                    onOpen = onOpen,
                )
            }
        }
    }
}

/** A list with a tick per item, an undo after ticking, and a typed "Add". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListSection(
    title: String,
    list: String,
    items: List<ListItem>,
    ticked: Ticked?,
    onTick: (Int) -> Unit,
    onUndo: (Ticked) -> Unit,
    onAdd: (String) -> Unit,
    scrollable: Boolean,
    onOpen: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val undo = ticked?.takeIf { it.list == list }
    Column(modifier.fillMaxWidth()) {
        if (scrollable) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary, modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 4.dp))
        } else Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = Ink.TextSecondary,
                modifier = Modifier.weight(1f).then(if (onOpen != null) Modifier.clickable(onClickLabel = "Alarms and lists", onClick = onOpen) else Modifier),
            )
            if (undo != null) {
                OutlinedButton(onClick = { onUndo(undo) }, modifier = Modifier.height(Dim.Touch)) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Undo", maxLines = 1)
                }
            } else if (!adding) {
                OutlinedButton(onClick = { adding = true }, modifier = Modifier.height(Dim.Touch)) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add")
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
                    placeholder = { Text(if (list == ListBook.TODO) "Something to do" else "Milk, eggs…") },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commit() }),
                )
                Button(onClick = { commit() }, modifier = Modifier.height(Dim.Touch)) { Text(if (draft.isBlank()) "Close" else "Add") }
            }
        }
        if (scrollable) {
            // On Home, items wrap as chips so a short list takes two or three lines, not one per item.
            FlowRow(
                Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The action comes first so it is never scrolled out of sight.
                if (undo != null) ActionChip(Icons.AutoMirrored.Filled.Undo, "Undo") { onUndo(undo) }
                else if (!adding) ActionChip(Icons.Default.Add, "Add") { adding = true }
                for (item in items) {
                    Row(
                        Modifier.heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised)
                            .clickable(role = Role.Checkbox, onClickLabel = "Tick off") { onTick(item.id) }.padding(start = 12.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.RadioButtonUnchecked, contentDescription = null, tint = Ink.Outline, modifier = Modifier.size(22.dp))
                        Text(ListBook.display(item.text), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            return@Column
        }
        run {
            for (item in items) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clickable(role = Role.Checkbox, onClickLabel = "Tick off") { onTick(item.id) }.padding(horizontal = 20.dp),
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

/** Alarms (with repeat days), reminders and the to-do list, one tap from Home. */
@Composable
fun AgendaPanel(graph: AppGraph, onClose: () -> Unit) {
    val agenda = graph.timeAndLists.agenda
    val book = graph.timeAndLists.lists
    val alarms by agenda.alarms.collectAsStateWithLifecycle()
    val reminders by agenda.reminders.collectAsStateWithLifecycle()
    val lists by book.lists.collectAsStateWithLifecycle()
    var ticked by remember { mutableStateOf<Ticked?>(null) }
    LaunchedEffect(ticked) {
        if (ticked != null) {
            delay(UNDO_MILLIS)
            ticked = null
        }
    }
    SidePanel("Alarms and lists", onClose) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            SectionTitle("Alarms")
            if (alarms.isEmpty()) Text("No alarms. Say “wake me up at 7”, or add one here.", style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            for (alarm in alarms) AlarmRow(alarm, agenda.describe(alarm), onDays = { agenda.setAlarmDays(alarm.id, it) }) { agenda.cancelAlarm(alarm.id) }
            NewAlarm { h, m -> agenda.addAlarm(ClockWords.nextOccurrence(h, m, emptySet(), agenda.now())) }

            SectionTitle("Reminders")
            if (reminders.isEmpty()) Text("No reminders. Say “remind me at 5 to call mum”.", style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            for (r in reminders) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(28.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.text.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                        Text(agenda.whenPhrase(r.atMillis).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    OutlinedButton(onClick = { agenda.cancelReminder(r.id) }, modifier = Modifier.height(Dim.Touch)) { Text("Delete") }
                }
            }

            for ((key, title) in listOf(ListBook.TODO to "To-do list", ListBook.SHOPPING to "Shopping list")) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hairline))
                ListSection(
                    title = title,
                    list = key,
                    items = lists[key].orEmpty(),
                    ticked = ticked,
                    onTick = { id -> book.removeId(key, id)?.let { (item, index) -> ticked = Ticked(key, item, index) } },
                    onUndo = { t -> book.restore(t.list, t.item, t.index); ticked = null },
                    onAdd = { text -> book.add(key, ListBook.splitItems(text, key)) },
                    scrollable = false,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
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
                Text(ClockWords.hm(alarm.hour, alarm.minute), style = MaterialTheme.typography.headlineLarge)
                Text(listOfNotNull(alarm.label, description.substringAfter(' ', "").ifEmpty { null }).joinToString(" · ").replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
            }
            OutlinedButton(onClick = onDelete, modifier = Modifier.height(Dim.Touch)) { Text("Delete") }
        }
        if (!alarm.snooze) {
            // Tap days to make it repeat; with none chosen it rings once.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (day in DayOfWeek.entries) {
                    val on = day in alarm.repeatDays
                    val shape = RoundedCornerShape(Dim.ControlRadius)
                    Box(
                        Modifier.size(width = 64.dp, height = Dim.Touch).clip(shape).background(if (on) Ink.Text else Ink.Card).offOutline(Dim.ControlRadius)
                            .clickable(role = Role.Checkbox, onClickLabel = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH)) {
                                onDays(if (on) alarm.repeatDays - day else alarm.repeatDays + day)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), style = MaterialTheme.typography.labelLarge, color = if (on) Ink.Background else Ink.Text)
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StepButton("−", "Earlier hour", { hour = (hour + 23) % 24 })
        Text("%02d".format(hour), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.width(48.dp), textAlign = TextAlign.Center)
        StepButton("+", "Later hour", { hour = (hour + 1) % 24 })
        Text(":", style = MaterialTheme.typography.headlineLarge)
        StepButton("−", "Five minutes earlier", { minute = (minute + 55) % 60 })
        Text("%02d".format(minute), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.width(48.dp), textAlign = TextAlign.Center)
        StepButton("+", "Five minutes later", { minute = (minute + 5) % 60 })
        Spacer(Modifier.weight(1f))
        Button(onClick = { onAdd(hour, minute) }, modifier = Modifier.height(Dim.Touch)) { Text("Add alarm") }
    }
}

/**
 * The whole screen while a timer or alarm rings, or a reminder is due: what it is, the time, and one
 * large Stop button (Snooze for alarms). Drawn over everything, the idle clock included.
 */
@Composable
fun RingingOverlay(graph: AppGraph) {
    val agenda = graph.timeAndLists.agenda
    val ringing by agenda.ringing.collectAsStateWithLifecycle()
    val first = ringing.firstOrNull() ?: return
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    Box(
        Modifier.fillMaxSize().background(Ink.Background).clickable(enabled = false) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.padding(Dim.Pad), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(
                    when (first.kind) {
                        RingKind.TIMER -> Icons.Default.Timer
                        RingKind.ALARM -> Icons.Default.Alarm
                        RingKind.REMINDER -> Icons.Default.NotificationsActive
                    },
                    contentDescription = null, tint = Ink.Timer, modifier = Modifier.size(64.dp),
                )
                Text(
                    when (first.kind) {
                        RingKind.TIMER -> "${first.title} is done"
                        else -> first.title
                    },
                    style = MaterialTheme.typography.displaySmall, color = Ink.Timer,
                )
            }
            if (first.kind == RingKind.REMINDER) {
                Text(first.detail?.replaceFirstChar { it.uppercase() } ?: "", style = MaterialTheme.typography.displayMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("Due at ${agenda.at(first.atMillis)}", style = MaterialTheme.typography.headlineSmall, color = Ink.TextSecondary)
            } else {
                Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), style = MaterialTheme.typography.displayLarge)
                first.detail?.let { Text(it.replaceFirstChar { c -> c.uppercase() }, style = MaterialTheme.typography.headlineMedium) }
                if (first.kind == RingKind.TIMER) Text("Finished at ${agenda.at(first.atMillis)}", style = MaterialTheme.typography.headlineSmall, color = Ink.TextSecondary)
            }
            if (ringing.size > 1) Text("and ${ringing.size - 1} more", style = MaterialTheme.typography.titleMedium, color = Ink.TextSecondary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
                if (first.kind == RingKind.ALARM) {
                    OutlinedButton(onClick = { agenda.snooze() }, modifier = Modifier.height(112.dp).width(300.dp), shape = RoundedCornerShape(Dim.CardRadius)) {
                        Icon(Icons.Default.Snooze, contentDescription = null, modifier = Modifier.size(36.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Snooze 10 min", style = MaterialTheme.typography.headlineSmall)
                    }
                }
                Button(onClick = { agenda.stopRinging() }, modifier = Modifier.height(112.dp).width(if (first.kind == RingKind.ALARM) 300.dp else 360.dp), shape = RoundedCornerShape(Dim.CardRadius)) {
                    Text(if (first.kind == RingKind.REMINDER) "Done" else "Stop", style = MaterialTheme.typography.headlineLarge)
                }
            }
        }
    }
}

@Composable
private fun ActionChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).offOutline(Dim.ControlRadius)
            .clickable(role = Role.Button, onClick = onClick).padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Ink.Text, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}
