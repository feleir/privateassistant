@file:OptIn(ExperimentalSerializationApi::class)

package dev.privateassistant.core.i18n

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import java.time.DayOfWeek
import java.util.concurrent.ConcurrentHashMap

/**
 * A language's word tables (docs/ADDING-A-LANGUAGE.md §2.1, phase 0.6): the words that turn a value a model has already picked
 * out into data, the guards' words, the lookups' words and the speech words, read from the pack's JSON files
 * ([PackFile.VALUES], [PackFile.GUARDS], [PackFile.LOOKUP], [PackFile.SPEECH]). The classes below are those files'
 * shapes: each property is a key, in snake_case (`every_day` for [DayWords.everyDay]). A file with a key missing, an
 * unknown key or a value of the wrong kind does not load ([load] says where), and `LanguagePackTest` loads every pack.
 *
 * The code that owns each table keeps its algorithm and reads the words from [current], the household's pack (English
 * until [Languages.use], and in tests). None of these lists decides what a request means: they validate, normalise and
 * format values, and they don't grow into rules.
 *
 * Conventions for whoever writes a pack:
 * - text is compared after the owner's own cleaning, mostly lower case with accents folded ([dev.privateassistant.core.Text.fold]);
 * - a list of words is matched as whole words, each as written (a phrase may have spaces), in the order given;
 * - a property named `…Pattern` is a Java regular expression, matched as it is;
 * - a map's keys are words or phrases and its values what they stand for: a number, or a key the code knows
 *   (a unit, a food, a day).
 */
class Words private constructor(
    val pack: LanguagePack,
    /** `values.json`. */
    val values: ValueWords,
    /** `guards.json`. */
    val guards: GuardWords,
    /** `lookup.json`. */
    val lookup: LookupWords,
    /** `speech.json`. */
    val speech: SpeechWords,
) {
    override fun toString(): String = "Words(${pack.tag})"

    companion object {
        private val json = Json { namingStrategy = JsonNamingStrategy.SnakeCase }
        private val loaded = ConcurrentHashMap<String, Words>()

        /** English, the default pack's words. */
        val DEFAULT: Words by lazy { load(Languages.DEFAULT) }

        /** The words of the household's language ([Languages.current]). */
        val current: Words get() = of(Languages.current)

        /** A registered pack's words, read once. */
        fun of(pack: LanguagePack): Words =
            if (pack.tag == Languages.DEFAULT_TAG) DEFAULT else loaded.getOrPut(pack.tag) { load(pack) }

        /**
         * Reads and checks [pack]'s four files. Throws [IllegalArgumentException] naming the file and the problem when one
         * is missing or does not have the shape below.
         */
        fun load(pack: LanguagePack): Words = Words(
            pack,
            read(pack, PackFile.VALUES, ValueWords.serializer()),
            read(pack, PackFile.GUARDS, GuardWords.serializer()),
            read(pack, PackFile.LOOKUP, LookupWords.serializer()),
            read(pack, PackFile.SPEECH, SpeechWords.serializer()),
        )

        private fun <T> read(pack: LanguagePack, file: PackFile, shape: DeserializationStrategy<T>): T {
            val where = "${pack.folder}/${file.fileName}"
            val text = pack.text(file) ?: throw IllegalArgumentException("No $where")
            return try {
                json.decodeFromString(shape, text)
            } catch (e: SerializationException) {
                throw IllegalArgumentException("$where: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$where: ${e.message}", e)
            }
        }

        /** [words] as one regular-expression alternative each, in order ("a|b c|d"), each matched as written. */
        fun alternatives(words: Collection<String>): String = words.joinToString("|") { Regex.escape(it) }
    }
}

// ---- values.json -----------------------------------------------------------------------------------------------

/** `values.json`: one table per property. */
@Serializable
class ValueWords(
    val numbers: NumberWords,
    val clock: ClockTimeWords,
    val durations: DurationWords,
    val days: DayWords,
    val dates: DatePatterns,
    val slots: SlotWords,
    val names: NameWords,
    val kitchen: KitchenWords,
    val reminders: ReminderWords,
    val watch: WatchWords,
)

/** Numbers in words (`Numbers`, `ClockWords`, `Amounts`, `ReplyGuard`). */
@Serializable
class NumberWords(
    /** The numbers that are one word below the tens: "zero" to "nineteen" in English. */
    val units: Map<String, Int>,
    /** The tens, each followed by a unit for 21 to 99 ("twenty five"). */
    val tens: Map<String, Int>,
    /** The word for a hundred after a number ("two hundred"). */
    val hundred: List<String>,
    /** Words that mean one before a hundred or a unit of time ("a hundred", "an hour"). */
    val one: List<String>,
    /** The word joining a whole number and a fraction ("one and a half", "an hour and a half"). */
    val and: List<String>,
)

/** Clock times as said (`ClockWords.normalize`, `ClockWords.parseTime`). */
@Serializable
class ClockTimeWords(
    /** Removed from a time ("seven o'clock"). */
    val oclock: List<String>,
    /** The am and pm markers, split from digits ("7am" is "7 am"). */
    val markers: List<String>,
    /** Words for a zero before a single digit of the minutes ("six oh five" is 6:05). */
    val zero: List<String>,
    /** Say the time is before noon ("in the morning"). */
    val am: List<String>,
    /** Say the time is after noon ("in the evening"). */
    val pm: List<String>,
    /** Words around a time that are not part of it ("at", "around"). */
    val fillers: List<String>,
    /** 12:00; after the number words became digits ("12 noon"). */
    val noon: List<String>,
    /** 0:00. */
    val midnight: List<String>,
    /** Thirty minutes, in "half past six". */
    val half: List<String>,
    /** Fifteen minutes, in "quarter to eight". */
    val quarter: List<String>,
    /** "minutes", which may follow the minutes ("ten minutes past six"). */
    val minute: List<String>,
    /** Minutes after the hour ("past", "after"). */
    val past: List<String>,
    /** Minutes before the hour ("to"). */
    val to: List<String>,
)

/** Durations (`ClockWords.parseDurationSeconds`, `SlotValues.seconds`). */
@Serializable
class DurationWords(
    /** A unit of time and its seconds: "hours" 3600, "min" 60. */
    val units: Map<String, Int>,
    /**
     * Rewrites before the units are read, in order: each is a `[pattern, replacement]` pair, a Java regular expression
     * and its replacement (`$1` is its first group), applied to the cleaned text with a space at each end. They turn a
     * language's phrases into numbers and units: "half an hour" is "0.5 hour".
     */
    val rewrites: List<List<String>>,
) {
    init {
        require(rewrites.all { it.size == 2 }) { "durations.rewrites: each rewrite is [pattern, replacement]" }
    }
}

/** Days as said (`ClockWords.parseDays`, `ClockWords.resolve`, `SlotValues`). */
@Serializable
class DayWords(
    /** Each day, by its key (`monday` … `sunday`), and the words for it: its name, plural, short forms. */
    val names: Map<String, List<String>>,
    /** A repeat that is no repeat: "once", "never". */
    val none: List<String>,
    /** Every day: "daily", "every day". */
    val everyDay: List<String>,
    /** Monday to Friday, a regular expression: "weekdays", "monday to friday". */
    val weekdaysPattern: String,
    /** Saturday and Sunday: "weekends". */
    val weekends: List<String>,
    /** A day word that makes an unclear hour the morning ("tomorrow morning"). */
    val morning: List<String>,
    /** A day word that makes an unclear hour the afternoon or evening ("tonight"). */
    val evening: List<String>,
    /** Today: "today", "tonight", "this". */
    val today: List<String>,
    /** Tomorrow. */
    val tomorrow: List<String>,
    /** A day said with one of these was today, for "That time has already passed today." */
    val saidToday: List<String>,
) {
    init {
        val keys = DayOfWeek.entries.map { it.name.lowercase() }
        require(names.keys.all { it in keys }) { "days.names: keys are ${keys.joinToString()}" }
    }

    /** Every word for a day, and its day. */
    val byWord: Map<String, DayOfWeek> by lazy {
        names.flatMap { (key, words) -> words.map { it to DayOfWeek.valueOf(key.uppercase()) } }.toMap()
    }
}

/**
 * Date patterns ([java.time.format.DateTimeFormatter.ofPattern] letters, written in the pack's locale), for
 * `ClockFormat`, the one place dates are written.
 */
@Serializable
class DatePatterns(
    /** The date on Home and the ambient screen: "Saturday 28 November". */
    val long: String,
    /** A recent day on Home ("as of 27 Nov 18:00"). */
    val short: String,
    /** The date said by "what's the date": "November 28" (after the weekday). */
    val monthDay: String,
    /** A weekday before a time: "Mon 07:00". */
    val weekdayShort: String,
    /** A short date before a time: "Mon 23 Nov, 07:00". */
    val weekdayDate: String,
)

/** Slot values the command model picked out (`SlotValues`). */
@Serializable
class SlotWords(
    /** Full brightness or volume: "max". */
    val full: List<String>,
    /** Phrases anywhere in the value that mean full: "as bright". */
    val fullPhrases: List<String>,
    /** Low (10 percent): "dimmest". */
    val low: List<String>,
    /** A small change: "a bit". */
    val small: List<String>,
    /** A large change: "a lot". */
    val large: List<String>,
    /** A half (50 percent; half of a unit of time). */
    val half: List<String>,
    /** A quarter of a unit of time. */
    val quarter: List<String>,
    /** Quarters of a level: "three quarters". */
    val quarters: List<String>,
    /** Thirds of a level: "two thirds". */
    val thirds: List<String>,
    /** A rough count and its number: "couple" 2, "few" 3. */
    val counts: Map<String, Int>,
    /** The article before a rough count ("a few minutes"). */
    val countArticle: List<String>,
    /** A day the weather tool reads as today: "tonight", "now". */
    val weatherToday: List<String>,
    /** Replaced, in order, before a clock time is read: "o'clock" by a space, "a.m." by " am ". */
    val clockRewrites: Map<String, String>,
    /** In a clock time, after noon. */
    val clockPm: List<String>,
    /** In a clock time, before noon. */
    val clockAm: List<String>,
    /** In a clock time, not part of it. */
    val clockFillers: List<String>,
    /** Minutes after the hour. */
    val clockPast: List<String>,
    /** Minutes before the hour. */
    val clockTo: List<String>,
    /** Around a white tone, not part of it: "light", "tone". */
    val whiteFillers: List<String>,
    /** A white tone's comparative and its tone: "warmer" warm. */
    val comparatives: Map<String, String>,
    /** Around a colour, not part of it. */
    val colorFillers: List<String>,
    /** Around a list's name, not part of it: "the", "list". */
    val listFillers: List<String>,
    /** Names of the shopping list ("groceries"); "list" alone is the shopping list too. */
    val shoppingLists: List<String>,
    /**
     * How the to-do list's names start, folded and with only their letters ("todo" for "To-do list", "task" for
     * "tasks"); a list name starting with none of them is the shopping list (`ListBook.listKey`).
     */
    val todoLists: List<String>,
    /** Words between two shopping-list items, which split them: "eggs and milk" (`ListBook.splitItems`). */
    val itemJoins: List<String>,
    /** One of these is dropped from the start of a list item, case-blind: "some milk" is "milk" (`ListBook`). */
    val itemArticles: List<String>,
    /**
     * How a word of a list item is made singular, so "Tomatoes" matches "a tomato" (`ListBook.same`): `[pattern,
     * replacement]` pairs, a Java regular expression matched against the whole word and its replacement (`$1` is its
     * first group), tried in order; the first that matches is used, and a word none matches is kept.
     */
    val itemPlurals: List<List<String>>,
    /** Each colour's word and its key (`Colors.rgb`): "violet" purple. Words are lower case. */
    val colors: Map<String, String>,
    /** Each white tone's word and its key (`Colors.kelvin`): "warm white" warm, "candle" candle. Words are lower case. */
    val whites: Map<String, String>,
    /** The word a white tone may end in ("warm white"): a tone not found with it is looked up without it (`SlotValues`). */
    val white: List<String>,
    /** Days that repeat, which no single day can stand for: "every", "daily". */
    val repeating: List<String>,
    /** The start of a word that repeats or is too vague for a day: "week" ("weekdays", "next week"). */
    val repeatingPrefixes: List<String>,
) {
    init {
        require(itemPlurals.all { it.size == 2 }) { "slots.item_plurals: each rule is [pattern, replacement]" }
    }

    /** [itemPlurals] as regular expressions, in order. */
    val itemPluralRules: List<Pair<Regex, String>> by lazy { itemPlurals.map { (pattern, to) -> Regex(pattern) to to } }
}

/** Matching spoken names to the home's lights, scenes and TVs (`EntityResolver`, `LightsTool`). */
@Serializable
class NameWords(
    /** Not part of a light's name: "the", "lamp", "room". */
    val filler: List<String>,
    /** Not part of a scene's name: "scene", "mode". */
    val sceneFiller: List<String>,
    /** Every light: "everything", "whole house". */
    val all: List<String>,
    /** The tablet's own room: "here", "this room". */
    val here: List<String>,
    /** Words that make a reference plural, so not one light: "lamps", "both". */
    val plural: List<String>,
    /** The TV: "telly", "the tv box". */
    val tv: List<String>,
    /** A light word, singular ("the lamp" is one of several). */
    val light: List<String>,
    /** The words before a name that is only light words ("The Lamp"). */
    val determiners: List<String>,
    /** A light's label ending in one of these is plural in a reply: "All lights are already on." */
    val pluralEndings: List<String>,
    /** Not part of a routine's name when it is said with only some of its words: "the", "routine" (`RoutineDirectory`). */
    val routineFiller: List<String>,
    /** Said before a routine's name: the first of these that starts the name as said, with a space after it, is dropped ("the"). */
    val routineBefore: List<String>,
    /** Said after a routine's name: the first of these that ends the name as said, with a space before it, is dropped ("routine"). */
    val routineAfter: List<String>,
    /** Not part of a TV app's name: "the", "app", "please" (`TvApps.words`). */
    val tvAppFiller: List<String>,
)

/** The kitchen tools' words (`KitchenUnits`, `Ingredients`, `Amounts`, `CookingTimes`, `FoodSafety`). */
@Serializable
class KitchenWords(
    /** Each unit's key (`KitchenUnits.keys`) and its other names: "tbsp", "°c". */
    val units: Map<String, List<String>>,
    /** Each ingredient's key (`Ingredients.keys`) and its other names: "plain flour". */
    val ingredients: Map<String, List<String>>,
    /** Fractions in an amount: "half" 0.5. Whole numbers are [NumberWords.units] up to twelve. */
    val fractions: Map<String, Double>,
    /** Each food's key (`CookingTimes.keys`) and its other names; a food with none is left out. */
    val cooking: Map<String, List<String>>,
    /** Each food's other words for a style and the style's key: egg "runny" soft; a food with none is left out. */
    val cookingStyles: Map<String, Map<String, String>>,
    /** Each food's key (`FoodSafety.keys`) and its other names. */
    val safety: Map<String, List<String>>,
    /** Other words for a food-safety question and its key (`FoodSafety.QUESTIONS`): "refrigerator" fridge. */
    val safetyQuestions: Map<String, String>,
)

/** Reminders (`ReminderTool`) and alarms (`AlarmTool`). */
@Serializable
class ReminderWords(
    /** Words said back from the listener's side: "call my mum" is "call your mum". */
    val swap: Map<String, String>,
    /** Words that don't pick a reminder to cancel: "the", "reminder". */
    val stop: List<String>,
    /** Words before what to be reminded of, dropped: "to", "i need to". */
    val leadIns: List<String>,
    /** An alarm label that only says it is an alarm ("wake up"): the alarm is set without a label. Lower case. */
    val genericAlarmLabels: List<String>,
)

/** Choosing a film, series or streaming service by voice (`WatchVoiceChoice`, docs/TV.md). */
@Serializable
class WatchWords(
    /** Spoken ordinals (lower case) to 1-based position: "first" 1, "2nd" 2. */
    val ordinals: Map<String, Int>,
    /** Words and short phrases that confirm the suggested choice: "yes", "play it", "open it". Lower case. */
    val yes: List<String>,
    /** Words and short phrases that cancel or close the choices: "no", "cancel", "never mind". Lower case. */
    val no: List<String>,
    /** Words around a number or service name that are not part of it: "the", "number", "option", "play". Lower case. */
    val fillers: List<String>,
)

// ---- guards.json -----------------------------------------------------------------------------------------------

/** `guards.json`: the checks on what a model wrote or chose. */
@Serializable
class GuardWords(
    val reply: ReplyGuardWords,
    val lookup: LookupGuardWords,
    val veto: VetoWords,
)

/** `ReplyGuard`: the talker's reply checked against the results. */
@Serializable
class ReplyGuardWords(
    /** Number words beyond [NumberWords.units] and [NumberWords.tens]: "twice" 2, "dozen" 12. */
    val numbers: Map<String, Int>,
    /** Words for a time that state a number: "noon" 12. */
    val timeNumbers: Map<String, Int>,
    /** Words that say something failed or is not so: "not", "sorry". */
    val negative: List<String>,
    /** Word endings that do the same: "n't". */
    val negativeEndings: List<String>,
    /** A word that states a fact of its own, and the words in the input that allow it: "lamps" light, lamp. */
    val kinds: Map<String, List<String>>,
    /** Question words, which a question asked back must keep. */
    val questions: List<String>,
    /** Words after which [on] is a preposition, not a state: "on the list", "on Friday". */
    val onFollowers: List<String>,
    /** Common words that may start a sentence with a capital without being a name. */
    val common: List<String>,
    /** Words too common to show that a reply mentioned a result. */
    val stop: List<String>,
    /** The state words of the tools' short confirmations ("Kitchen off."). */
    val on: String,
    val off: String,
    /** The speaker's own word, capitalised mid-sentence without being a name ("I", "I'll"). */
    val self: List<String>,
    /** Words that join two parts of a sentence, each part checked for its state. */
    val joins: List<String>,
) {
    /** [negative] and [negativeEndings] as one case-blind regular expression. */
    val negativePattern: Regex by lazy {
        Regex("(?i)\\b(${Words.alternatives(negative)})\\b|(?:${Words.alternatives(negativeEndings)})\\b")
    }
}

/** `LookupGuard`: a looked-up answer checked against its text. */
@Serializable
class LookupGuardWords(
    /** Capitalised words that are not names ("I"). */
    val capitalised: List<String>,
    /** Words shorter than this are not content words, and are compared whole. */
    val minLetters: Int,
    /** Two longer words that start with this many of the same letters are one ("characterized", "characteristic"). */
    val samePrefix: Int,
)

/** `ActionVeto`: a light or scene call runs only if its target was said. */
@Serializable
class VetoWords(
    /** Not a word of a target: "the", "lights", "on". */
    val filler: List<String>,
    /** A target for everything, which the user must have said too. */
    val all: List<String>,
    /** The tablet's own room (an empty target is too). */
    val here: List<String>,
)

// ---- lookup.json -----------------------------------------------------------------------------------------------

/** `lookup.json`: general questions looked up online. */
@Serializable
class LookupWords(
    val ranking: RankingWords,
    val summary: SummaryWords,
)

/** `LookupRanking` (as `LookupLanguage`): which of the top hits holds the question's content. */
@Serializable
class RankingWords(
    /** Words that carry no subject: "what", "does", "the", "many". */
    val functionWords: List<String>,
    /** Endings set aside before two words are compared ("boiled", "boil"), tried in this order. */
    val endings: List<String>,
    /** The fewest letters a word keeps once an ending is set aside. */
    val minStem: Int,
    /** Two longer words that start with this many of the same letters are one ("Australian", "Australia"). */
    val samePrefix: Int,
)

/** `SpokenSummary`: an article's summary trimmed for the voice. */
@Serializable
class SummaryWords(
    /** Abbreviations whose stop does not end a sentence: "dr", "etc". */
    val abbreviations: List<String>,
    /** Phrases of a page that only lists meanings ("Mercury may refer to:"), which answers nothing. */
    val meanings: List<String>,
)

// ---- speech.json -----------------------------------------------------------------------------------------------

/** `speech.json`: words for the recogniser and the wake word. */
@Serializable
class SpeechWords(
    /** Command words the recogniser should expect (`SpeechHints`), after the home's own names. */
    val hints: List<String>,
    /**
     * Sentences for the wake word's generated negatives (`WakeCarriers`): `{w}` is the wake phrase's last word, after
     * the short words that most often come before a noun ("a new {w}").
     */
    val wakeCarriers: List<String>,
)
