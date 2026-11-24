package dev.privateassistant.assistant.eval

import dev.privateassistant.core.Agenda
import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.int
import dev.privateassistant.core.str
import kotlinx.coroutines.CoroutineScope
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Judges alarm, reminder and list calls by what they do, as lights are judged by what reaches the
 * devices: each call runs through the real tool on its own copy of a fixed agenda, at a fixed
 * clock, and the alarms, reminders and list items it leaves are compared. So "half past six" and
 * "6:30", or "4" with "this afternoon" and "4 pm" with "today", are the same answer, and a wrong
 * hour, day, text or list is not. Actions that change nothing here (list, stop, snooze, read) are
 * compared by action and, for snooze, the minutes.
 *
 * The clock is Wednesday 4 March 2026, 10:00 UTC. The agenda used for cancelling holds the alarms
 * and reminders the cases refer to, and the lists hold their items.
 */
internal class AgendaJudge(private val scope: CoroutineScope) {
    /** A comparable description of what [call] does. */
    suspend fun effect(call: ToolCall): String = runCatching {
        when (call.name) {
            AlarmTool.NAME -> alarm(call)
            ReminderTool.NAME -> reminder(call)
            ListTool.NAME -> lists(call)
            else -> "${call.name}${call.args}"
        }
    }.getOrElse { "failed: ${it.message}" }

    private fun agenda(seeded: Boolean): Agenda {
        val agenda = Agenda(scope, TimerManager(scope, clock = { NOW }), clock = { NOW }, zone = { ZoneOffset.UTC })
        if (seeded) {
            val today = agenda.now()
            agenda.addAlarm(today.plusDays(1).withHour(7).withMinute(0))
            agenda.addAlarm(today.plusDays(1).withHour(7).withMinute(15))
            agenda.addAlarm(today.plusDays(3).withHour(8).withMinute(0))
            agenda.addAlarm(today.withHour(6).withMinute(30), DayOfWeek.entries.take(5).toSet())
            REMINDERS.forEachIndexed { i, text -> agenda.addReminder(text, NOW + (i + 1) * 3_600_000L) }
        }
        return agenda
    }

    private suspend fun alarm(call: ToolCall): String {
        val action = call.args.str("action")?.lowercase() ?: "set"
        return when (action) {
            "set", "cancel", "cancel_all" -> {
                val agenda = agenda(seeded = action != "set")
                AlarmTool(agenda).invoke(call.args)
                "alarm $action: " + agenda.alarms.value.map { a ->
                    "${at(a.atMillis)}${if (a.days.isEmpty()) "" else " days ${a.days}"}${a.label?.let { " '${it.lowercase()}'" } ?: ""}"
                }.sorted()
            }
            "snooze" -> "alarm snooze ${call.args.int("minutes")?.coerceIn(1, 60) ?: Agenda.SNOOZE_MINUTES} minutes"
            else -> "alarm $action"
        }
    }

    private suspend fun reminder(call: ToolCall): String {
        val action = call.args.str("action")?.lowercase() ?: "add"
        return when (action) {
            "add", "cancel", "cancel_all" -> {
                val agenda = agenda(seeded = action != "add")
                ReminderTool(agenda).invoke(call.args)
                "reminder $action: " + agenda.reminders.value.map { "'${it.text.lowercase()}' ${at(it.atMillis)}" }.sorted()
            }
            else -> "reminder $action"
        }
    }

    private suspend fun lists(call: ToolCall): String {
        val action = call.args.str("action")?.lowercase() ?: "read"
        val list = ListBook.listKey(call.args.str("list"))
        return when (action) {
            "add", "remove" -> {
                val book = ListBook()
                if (action == "remove") LIST_ITEMS.forEach { (key, items) -> book.add(key, items) }
                ListTool(book).invoke(call.args)
                "lists $action: " + book.lists.value.toSortedMap().map { (key, items) -> "$key ${items.map { it.text.lowercase() }}" }
            }
            else -> "lists $action $list"
        }
    }

    private fun at(millis: Long) = ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC).toLocalDateTime().toString()

    companion object {
        val NOW: Long = ZonedDateTime.of(2026, 3, 4, 10, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        private val REMINDERS = listOf(
            "call mum", "book the dentist", "take the bins out", "call the bank", "check the oven", "water the plants",
            "pay the rent", "buy bread",
        )
        private val LIST_ITEMS = mapOf(
            ListBook.SHOPPING to listOf(
                "milk", "eggs", "bread", "batteries", "coffee", "butter", "cheese", "bananas", "toilet roll", "flour",
                "tomatoes", "olive oil",
            ),
            ListBook.TODO to listOf("call the plumber", "fix the gate", "gutters", "pay the bill", "mow the lawn"),
        )
    }
}
