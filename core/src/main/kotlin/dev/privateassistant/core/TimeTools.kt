package dev.privateassistant.core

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
        alarm.repeating -> "${ClockWords.hm(alarm.hour, alarm.minute)} ${ClockWords.describeDays(alarm.repeatDays)}"
        alarm.snooze -> "${ClockWords.hm(at)}, snoozed"
        else -> "${ClockWords.hm(at)} ${ClockWords.dayPhrase(at.toLocalDate(), now().toLocalDate())}"
    }
}

/** "at 17:00", "tomorrow at 9:00", "on Friday at 8:30". */
fun Agenda.whenPhrase(millis: Long): String {
    val at = ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), now().zone)
    val day = ClockWords.dayPhrase(at.toLocalDate(), now().toLocalDate())
    return if (day == "today") "at ${ClockWords.hm(at)}" else "$day at ${ClockWords.hm(at)}"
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
        "stop" -> if (agenda.stopRinging()) ToolResult(true, "Stopped.") else ToolResult(true, "Nothing is ringing.")
        "snooze" -> {
            val at = agenda.snooze(args.int("minutes")?.coerceIn(1, 60) ?: Agenda.SNOOZE_MINUTES)
            if (at == null) ToolResult(false, "No alarm is ringing.") else ToolResult(true, "Snoozed until ${ClockWords.hm(at)}.")
        }
        "cancel" -> cancel(args)
        "cancel_all" -> {
            val all = agenda.alarms.value
            agenda.stopRinging()
            all.forEach { agenda.cancelAlarm(it.id) }
            when (all.size) {
                0 -> ToolResult(true, "You don't have any alarms.")
                1 -> ToolResult(true, "Your alarm for ${agenda.describe(all[0])} is cancelled.")
                else -> ToolResult(true, "All ${all.size} alarms are cancelled.")
            }
        }
        else -> set(args)
    }

    private fun set(args: JsonObject): ToolResult {
        val time = args.str("time")?.let { ClockWords.parseTime(it) } ?: return ToolResult(false, "What time should the alarm be?")
        val days = ClockWords.parseDays(args.str("repeat")).orEmpty()
        val day = args.str("day")
        val at = ClockWords.resolve(time, if (days.isEmpty()) day else null, agenda.now(), ClockWords.Prefer.MORNING)
            ?: return ToolResult(false, if (day != null && "today" in day.lowercase()) "That time has already passed today." else "I couldn't work out when that is.")
        val label = args.str("label")?.takeIf { it.lowercase(Locale.ROOT) !in setOf("alarm", "wake up", "wake-up") }
        agenda.alarms.value.firstOrNull { it.atMillis == at.millis() && it.repeatDays == days }?.let {
            return ToolResult(true, "You already have an alarm at ${agenda.describe(it)}.")
        }
        val alarm = agenda.addAlarm(at, days, label)
        return ToolResult(true, "Alarm set for ${agenda.describe(alarm)}.")
    }

    private fun list(): ToolResult {
        val all = agenda.alarms.value
        return when (all.size) {
            0 -> ToolResult(true, "You have no alarms set.")
            1 -> ToolResult(true, "You have one alarm, at ${agenda.describe(all[0])}.")
            else -> ToolResult(true, "You have ${all.size} alarms: ${ClockWords.joinWords(all.map { agenda.describe(it) })}.")
        }
    }

    private fun cancel(args: JsonObject): ToolResult {
        val all = agenda.alarms.value
        val time = args.str("time")?.let { ClockWords.parseTime(it) }
        if (time == null) {
            if (agenda.ringing.value.any { it.kind == RingKind.ALARM } && agenda.stopRinging()) return ToolResult(true, "Alarm stopped.")
            return when (all.size) {
                0 -> ToolResult(true, "You don't have any alarms.")
                1 -> {
                    agenda.cancelAlarm(all[0].id)
                    ToolResult(true, "Your alarm for ${agenda.describe(all[0])} is cancelled.")
                }
                else -> ToolResult(false, "You have ${all.size} alarms, ${ClockWords.joinWords(all.map { agenda.describe(it) })}. Which one should I cancel?")
            }
        }
        val hours = when {
            time.pm == true -> setOf(if (time.hour == 12) 12 else time.hour % 12 + 12)
            time.pm == false -> setOf(time.hour % 12)
            time.ambiguous -> setOf(time.hour % 12, time.hour % 12 + 12)
            else -> setOf(time.hour)
        }
        val hits = all.filter { it.hour in hours && it.minute == time.minute }
        if (hits.isEmpty()) return ToolResult(false, "You don't have an alarm at ${ClockWords.hm(time.hour, time.minute)}.")
        hits.forEach { agenda.cancelAlarm(it.id) }
        return ToolResult(true, if (hits.size == 1) "Your alarm for ${agenda.describe(hits[0])} is cancelled." else "Your ${hits.size} alarms at ${ClockWords.hm(hits[0].hour, hits[0].minute)} are cancelled.")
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
            ToolResult(true, if (n == 0) "You don't have any reminders." else if (n == 1) "Your reminder is cancelled." else "All $n reminders are cancelled.")
        }
        else -> add(args)
    }

    private fun add(args: JsonObject): ToolResult {
        val text = args.str("text")?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: return ToolResult(false, "What should I remind you about?")
        val now = agenda.now()
        args.str("in")?.let { ClockWords.parseDurationSeconds(it) }?.let { seconds ->
            if (seconds > 30L * 24 * 3600) return ToolResult(false, "That's too far ahead for a reminder.")
            agenda.addReminder(text, now.plusSeconds(seconds).millis())
            return ToolResult(true, "OK, I'll remind you in ${TimerManager.speakDuration(seconds)} to ${spoken(text)}.")
        }
        val time = args.str("time")?.let { ClockWords.parseTime(it) } ?: return ToolResult(false, "When should I remind you?")
        val day = args.str("day")
        val at = ClockWords.resolve(time, day, now, ClockWords.Prefer.NEXT)
            ?: return ToolResult(false, if (day != null && "today" in day.lowercase()) "That time has already passed today." else "I couldn't work out when that is.")
        val r = agenda.addReminder(text, at.millis())
        return ToolResult(true, "OK, I'll remind you ${agenda.whenPhrase(r.atMillis)} to ${spoken(text)}.")
    }

    private fun list(): ToolResult {
        val all = agenda.reminders.value
        fun one(r: Reminder) = "${spoken(r.text)} ${agenda.whenPhrase(r.atMillis)}"
        return when (all.size) {
            0 -> ToolResult(true, "You have no reminders.")
            1 -> ToolResult(true, "You have one reminder: ${one(all[0])}.")
            else -> ToolResult(true, "You have ${all.size} reminders: ${ClockWords.joinWords(all.take(5).map(::one))}" + (if (all.size > 5) ", and ${all.size - 5} more." else "."))
        }
    }

    private fun cancel(about: String?): ToolResult {
        val all = agenda.reminders.value
        if (about == null) {
            if (agenda.ringing.value.any { it.kind == RingKind.REMINDER } && agenda.stopRinging()) return ToolResult(true, "Reminder dismissed.")
            return when (all.size) {
                0 -> ToolResult(true, "You don't have any reminders.")
                1 -> {
                    agenda.cancelReminder(all[0].id)
                    ToolResult(true, "Your reminder to ${spoken(all[0].text)} is cancelled.")
                }
                else -> ToolResult(false, "You have ${all.size} reminders. Which one should I cancel?")
            }
        }
        val words = words(about)
        val hits = all.filter { r -> words.isNotEmpty() && words(r.text).containsAll(words) }
            .ifEmpty { all.filter { r -> words(r.text).any { it in words } } }
        if (hits.isEmpty()) return ToolResult(false, "I couldn't find a reminder about ${spoken(cleanText(about))}.")
        hits.forEach { agenda.cancelReminder(it.id) }
        return ToolResult(true, if (hits.size == 1) "Your reminder to ${spoken(hits[0].text)} is cancelled." else "${hits.size} reminders about ${cleanText(about)} are cancelled.")
    }

    companion object {
        const val NAME = "reminder"
        private val stop = setOf("the", "a", "an", "to", "my", "me", "about", "reminder", "for", "of", "your")

        private fun words(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9 ]"), " ").split(' ').filter { it.isNotEmpty() && it !in stop }.toSet()

        /** "to call mum." → "call mum". */
        fun cleanText(s: String): String = s.trim().trimEnd('.', '!').replace(Regex("^(?:to|that|about|i need to|i have to|i should)\\s+", RegexOption.IGNORE_CASE), "").trim()

        /** Said back to the person: "call my mum" → "call your mum". */
        fun spoken(text: String): String = text.split(' ').joinToString(" ") { w ->
            when (w.lowercase(Locale.ROOT)) {
                "my" -> "your"
                "me" -> "you"
                "i" -> "you"
                "mine" -> "yours"
                "myself" -> "yourself"
                else -> w
            }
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
                if (items.isEmpty()) return ToolResult(false, "What should I add to the $name?")
                val (added, already) = lists.add(list, items)
                val sentences = listOfNotNull(
                    added.takeIf { it.isNotEmpty() }?.let { "I've added ${ClockWords.joinWords(it)} to the $name." },
                    already.takeIf { it.isNotEmpty() }?.let { cap(ClockWords.joinWords(it)) + (if (it.size == 1) " is" else " are") + (if (added.isEmpty()) " already on the $name." else " already on it.") },
                )
                ToolResult(true, sentences.joinToString(" "))
            }
            "remove" -> {
                if (items.isEmpty()) return ToolResult(false, "What should I take off the $name?")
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
                    removed.takeIf { it.isNotEmpty() }?.let { "I've taken ${ClockWords.joinWords(it)} off the $name." },
                    missing.takeIf { it.isNotEmpty() }?.let { cap(ClockWords.joinWords(it)) + (if (it.size == 1) " isn't" else " aren't") + " on the $name." },
                )
                ToolResult(removed.isNotEmpty(), sentences.joinToString(" "))
            }
            "clear" -> {
                val n = lists.clear(list)
                ToolResult(true, if (n == 0) "The $name is already empty." else "I've cleared the $name.")
            }
            else -> {
                val all = lists.items(list).map { it.text }
                when {
                    all.isEmpty() -> ToolResult(true, "The $name is empty.")
                    all.size <= MAX_READ -> ToolResult(true, "On the $name: ${ClockWords.joinWords(all)}.")
                    else -> ToolResult(true, "On the $name: ${all.take(MAX_READ).joinToString(", ")}, and ${all.size - MAX_READ} more.")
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
