package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Locale

private fun ZonedDateTime.millis() = toInstant().toEpochMilli()

/** "7:00 tomorrow", "6:30 on weekdays", "7:10, snoozed". */
fun Agenda.describe(alarm: Alarm): String {
    val at = ZonedDateTime.ofInstant(Instant.ofEpochMilli(alarm.atMillis), now().zone)
    return when {
        alarm.repeating -> Say.Alarm.describeRepeating(ClockWords.hm(alarm.hour, alarm.minute), ClockWords.describeDays(alarm.repeatDays))
        alarm.snooze -> Say.Alarm.describeSnoozed(ClockWords.hm(at))
        else -> Say.Alarm.describeOnce(ClockWords.hm(at), ClockWords.dayPhrase(at.toLocalDate(), now().toLocalDate()))
    }
}

/** "at 17:00", "tomorrow at 9:00", "on Friday at 8:30". */
fun Agenda.whenPhrase(millis: Long): String {
    val at = ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), now().zone)
    val today = now().toLocalDate()
    return if (at.toLocalDate() == today) Say.When.at(ClockWords.hm(at)) else Say.When.dayAt(ClockWords.dayPhrase(at.toLocalDate(), today), ClockWords.hm(at))
}

/** Wake-up alarms, and stopping or snoozing whatever is ringing. */
class AlarmTool(private val agenda: Agenda) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Set, cancel or list alarms on this tablet, or stop or snooze an alarm, timer or reminder that is ringing.",
        schema {
            string("action", "What to do.", required = true, enum = listOf("set", "cancel", "cancel_all", "list", "stop", "snooze"))
            string("time", "Clock time as said, e.g. \"7\", \"6:30 am\", \"19:00\", \"half past six\". For set, and for cancel to pick one alarm.")
            string("day", "\"today\", \"tomorrow\" or a day name such as \"friday\". Leave out for the next time the clock shows that time.")
            string("repeat", "Only for a repeating alarm: \"daily\", \"weekdays\", \"weekends\" or day names such as \"monday, thursday\".")
            string("label", "Optional name, e.g. gym.")
            integer("minutes", "For snooze: how many minutes. Default 10.")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult = when (args.str("action")?.lowercase(Locale.ROOT) ?: "set") {
        "list" -> list()
        "stop" -> if (agenda.stopRinging()) ToolResult(true, Say.Alarm.stopDone()) else ToolResult(true, Say.Alarm.nothingRinging())
        "snooze" -> {
            val at = agenda.snooze(args.int("minutes")?.coerceIn(1, 60) ?: Agenda.SNOOZE_MINUTES)
            if (at == null) ToolResult(false, Say.Alarm.noneRinging()) else ToolResult(true, Say.Alarm.snoozed(ClockWords.hm(at)))
        }
        "cancel" -> cancel(args)
        "cancel_all" -> {
            val all = agenda.alarms.value
            agenda.stopRinging()
            all.forEach { agenda.cancelAlarm(it.id) }
            when (all.size) {
                0 -> ToolResult(true, Say.Alarm.none())
                1 -> ToolResult(true, Say.Alarm.cancelled(agenda.describe(all[0])))
                else -> ToolResult(true, Say.Alarm.allCancelled(all.size))
            }
        }
        else -> set(args)
    }

    private fun set(args: JsonObject): ToolResult {
        val time = args.str("time")?.let { ClockWords.parseTime(it) } ?: return ToolResult(false, Say.Alarm.whatTime())
        val days = ClockWords.parseDays(args.str("repeat")).orEmpty()
        val day = args.str("day")
        val at = ClockWords.resolve(time, if (days.isEmpty()) day else null, agenda.now(), ClockWords.Prefer.MORNING)
            ?: return ToolResult(false, if (ClockWords.saysToday(day)) Say.When.passedToday() else Say.When.unclear())
        // A label that only says it is an alarm ("wake up") is no label: the pack's `reminders.generic_alarm_labels`.
        val label = args.str("label")?.takeIf { it.lowercase(Locale.ROOT) !in Words.current.values.reminders.genericAlarmLabels }
        agenda.alarms.value.firstOrNull { it.atMillis == at.millis() && it.repeatDays == days }?.let {
            return ToolResult(true, Say.Alarm.already(agenda.describe(it)))
        }
        val alarm = agenda.addAlarm(at, days, label)
        return ToolResult(true, Say.Alarm.set(agenda.describe(alarm)))
    }

    private fun list(): ToolResult {
        val all = agenda.alarms.value
        return when (all.size) {
            0 -> ToolResult(true, Say.Alarm.noneSet())
            1 -> ToolResult(true, Say.Alarm.one(agenda.describe(all[0])))
            else -> ToolResult(true, Say.Alarm.list(all.size, ClockWords.joinWords(all.map { agenda.describe(it) })))
        }
    }

    private fun cancel(args: JsonObject): ToolResult {
        val all = agenda.alarms.value
        val time = args.str("time")?.let { ClockWords.parseTime(it) }
        if (time == null) {
            if (agenda.ringing.value.any { it.kind == RingKind.ALARM } && agenda.stopRinging()) return ToolResult(true, Say.Alarm.ringStopped())
            return when (all.size) {
                0 -> ToolResult(true, Say.Alarm.none())
                1 -> {
                    agenda.cancelAlarm(all[0].id)
                    ToolResult(true, Say.Alarm.cancelled(agenda.describe(all[0])))
                }
                else -> ToolResult(false, Say.Alarm.which(all.size, ClockWords.joinWords(all.map { agenda.describe(it) })))
            }
        }
        val hours = when {
            time.pm == true -> setOf(if (time.hour == 12) 12 else time.hour % 12 + 12)
            time.pm == false -> setOf(time.hour % 12)
            time.ambiguous -> setOf(time.hour % 12, time.hour % 12 + 12)
            else -> setOf(time.hour)
        }
        val hits = all.filter { it.hour in hours && it.minute == time.minute }
        if (hits.isEmpty()) return ToolResult(false, Say.Alarm.noneAt(ClockWords.hm(time.hour, time.minute)))
        hits.forEach { agenda.cancelAlarm(it.id) }
        return ToolResult(true, if (hits.size == 1) Say.Alarm.cancelled(agenda.describe(hits[0])) else Say.Alarm.cancelledAt(hits.size, ClockWords.hm(hits[0].hour, hits[0].minute)))
    }

    companion object {
        const val NAME = "alarm"
    }
}

/** Spoken and on-screen reminders at a time of day or after a while. */
class ReminderTool(private val agenda: Agenda) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Add, list or cancel reminders. At the time the tablet chimes, says the reminder and shows it until dismissed.",
        schema {
            string("action", "What to do.", required = true, enum = listOf("add", "list", "cancel", "cancel_all"))
            string("text", "For add: what to remind about, e.g. \"call mum\".")
            string("time", "For add: clock time as said, e.g. \"5\", \"9:30 am\", \"17:00\". Use either time or in.")
            string("day", "For add: \"today\", \"tomorrow\" or a day name such as \"friday\". Leave out for the next time the clock shows that time.")
            string("in", "For add: how long from now, e.g. \"20 minutes\", \"an hour and a half\".")
            string("about", "For cancel: words from the reminder to cancel, e.g. \"mum\".")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult = when (args.str("action")?.lowercase(Locale.ROOT) ?: "add") {
        "list" -> list()
        "cancel" -> cancel(args.str("about"))
        "cancel_all" -> {
            val n = agenda.reminders.value.size
            agenda.reminders.value.forEach { agenda.cancelReminder(it.id) }
            ToolResult(true, if (n == 0) Say.Reminder.none() else if (n == 1) Say.Reminder.cancelledOnly() else Say.Reminder.allCancelled(n))
        }
        else -> add(args)
    }

    private fun add(args: JsonObject): ToolResult {
        val text = args.str("text")?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: return ToolResult(false, Say.Reminder.what())
        val now = agenda.now()
        args.str("in")?.let { ClockWords.parseDurationSeconds(it) }?.let { seconds ->
            if (seconds > 30L * 24 * 3600) return ToolResult(false, Say.Reminder.tooFar())
            agenda.addReminder(text, now.plusSeconds(seconds).millis())
            return ToolResult(true, Say.Reminder.inDuration(TimerManager.speakDuration(seconds), spoken(text)))
        }
        val time = args.str("time")?.let { ClockWords.parseTime(it) } ?: return ToolResult(false, Say.Reminder.whenAsk())
        val day = args.str("day")
        val at = ClockWords.resolve(time, day, now, ClockWords.Prefer.NEXT)
            ?: return ToolResult(false, if (ClockWords.saysToday(day)) Say.When.passedToday() else Say.When.unclear())
        val r = agenda.addReminder(text, at.millis())
        return ToolResult(true, Say.Reminder.at(agenda.whenPhrase(r.atMillis), spoken(text)))
    }

    private fun list(): ToolResult {
        val all = agenda.reminders.value
        fun one(r: Reminder) = Say.Reminder.item(spoken(r.text), agenda.whenPhrase(r.atMillis))
        return when (all.size) {
            0 -> ToolResult(true, Say.Reminder.noneSet())
            1 -> ToolResult(true, Say.Reminder.one(one(all[0])))
            else -> {
                val first = ClockWords.joinWords(all.take(5).map(::one))
                ToolResult(true, if (all.size > 5) Say.Reminder.listMore(all.size, first, all.size - 5) else Say.Reminder.list(all.size, first))
            }
        }
    }

    private fun cancel(about: String?): ToolResult {
        val all = agenda.reminders.value
        if (about == null) {
            if (agenda.ringing.value.any { it.kind == RingKind.REMINDER } && agenda.stopRinging()) return ToolResult(true, Say.Reminder.dismissed())
            return when (all.size) {
                0 -> ToolResult(true, Say.Reminder.none())
                1 -> {
                    agenda.cancelReminder(all[0].id)
                    ToolResult(true, Say.Reminder.cancelled(spoken(all[0].text)))
                }
                else -> ToolResult(false, Say.Reminder.which(all.size))
            }
        }
        val words = words(about)
        val hits = all.filter { r -> words.isNotEmpty() && words(r.text).containsAll(words) }
            .ifEmpty { all.filter { r -> words(r.text).any { it in words } } }
        if (hits.isEmpty()) return ToolResult(false, Say.Reminder.notFound(spoken(cleanText(about))))
        hits.forEach { agenda.cancelReminder(it.id) }
        return ToolResult(true, if (hits.size == 1) Say.Reminder.cancelled(spoken(hits[0].text)) else Say.Reminder.cancelledAbout(hits.size, cleanText(about)))
    }

    companion object {
        const val NAME = "reminder"
        /** The words of the language pack's `values.json` `reminders` table ([Words]). */
        private val table get() = Words.current.values.reminders

        private fun words(s: String): Set<String> {
            val stop = table.stop
            return Text.fold(s).replace(Regex("[^\\p{L}0-9 ]"), " ").split(' ').filter { it.isNotEmpty() && it !in stop }.toSet()
        }

        /** "to call mum." → "call mum". */
        fun cleanText(s: String): String =
            s.trim().trimEnd('.', '!').replace(Regex("^(?:${Words.alternatives(table.leadIns)})\\s+", RegexOption.IGNORE_CASE), "").trim()

        /** Said back to the person: "call my mum" → "call your mum". */
        fun spoken(text: String): String {
            val swap = table.swap
            return text.split(' ').joinToString(" ") { w -> swap[w.lowercase(Locale.ROOT)] ?: w }
        }
    }
}

/** The shopping list and the to-do list kept on the tablet. */
class ListTool(private val lists: ListBook) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Add to, remove from, read or clear the shopping list or the to-do list kept on this tablet.",
        schema {
            string("action", "What to do.", required = true, enum = listOf("add", "remove", "read", "clear"))
            string("list", "Which list. Default shopping.", enum = listOf("shopping", "todo"))
            string("items", "For add and remove: the items as said, e.g. \"eggs and bread\" or \"call the plumber\".")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val list = ListBook.listKey(args.str("list"))
        val name = ListBook.spokenName(list)
        val items = args.str("items")?.let { ListBook.splitItems(it, list) }.orEmpty()
        return when (args.str("action")?.lowercase(Locale.ROOT) ?: "read") {
            "add" -> {
                if (items.isEmpty()) return ToolResult(false, Say.ShoppingLists.addWhat(name))
                val (added, already) = lists.add(list, items)
                val sentences = listOfNotNull(
                    added.takeIf { it.isNotEmpty() }?.let { Say.ShoppingLists.added(ClockWords.joinWords(it), name) },
                    already.takeIf { it.isNotEmpty() }?.let {
                        val those = cap(ClockWords.joinWords(it))
                        if (added.isEmpty()) Say.ShoppingLists.alreadyOn(it.size, those, name) else Say.ShoppingLists.alreadyOnIt(it.size, those)
                    },
                )
                ToolResult(true, sentences.joinToString(" "))
            }
            "remove" -> {
                if (items.isEmpty()) return ToolResult(false, Say.ShoppingLists.removeWhat(name))
                // No list named and nothing found on the shopping list: "tick off fix the gate" means the to-do list.
                if (args.str("list") == null) {
                    val other = if (list == ListBook.TODO) ListBook.SHOPPING else ListBook.TODO
                    val otherItems = args.str("items")?.let { ListBook.splitItems(it, other) }.orEmpty()
                    if (lists.items(list).none { have -> items.any { ListBook.same(have.text, it) } } &&
                        lists.items(other).any { have -> otherItems.any { ListBook.same(have.text, it) } }
                    ) {
                        return invoke(JsonObject(args + ("list" to JsonPrimitive(other))))
                    }
                }
                val (removed, missing) = lists.remove(list, items)
                val sentences = listOfNotNull(
                    removed.takeIf { it.isNotEmpty() }?.let { Say.ShoppingLists.removed(ClockWords.joinWords(it), name) },
                    missing.takeIf { it.isNotEmpty() }?.let { Say.ShoppingLists.notOn(it.size, cap(ClockWords.joinWords(it)), name) },
                )
                ToolResult(removed.isNotEmpty(), sentences.joinToString(" "))
            }
            "clear" -> {
                val n = lists.clear(list)
                ToolResult(true, if (n == 0) Say.ShoppingLists.alreadyEmpty(name) else Say.ShoppingLists.cleared(name))
            }
            else -> {
                val all = lists.items(list).map { it.text }
                when {
                    all.isEmpty() -> ToolResult(true, Say.ShoppingLists.empty(name))
                    all.size <= MAX_READ -> ToolResult(true, Say.ShoppingLists.items(name, ClockWords.joinWords(all)))
                    else -> ToolResult(true, Say.ShoppingLists.itemsMore(name, all.take(MAX_READ).joinToString(", "), all.size - MAX_READ))
                }
            }
        }
    }

    private fun cap(s: String) = s.replaceFirstChar { it.titlecase(Locale.ROOT) }

    companion object {
        const val NAME = "lists"
        private const val MAX_READ = 12
    }
}
