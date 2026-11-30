package dev.privateassistant.llmeval

import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.core.Device
import dev.privateassistant.core.ToolCall
import kotlin.random.Random

/**
 * The generator's random source, shared with its phrase set: a phrase set draws from it (a [pick], a [lc] while a list
 * is built), so the data for a seed depends only on the generator and the phrase set, never on which of them drew.
 */
class Draw(val random: Random) {
    fun <T> pick(list: List<T>): T = list.random(random)

    /** A name as the request writes it: as the home spells it one time in three, lower case otherwise. */
    fun lc(s: String) = if (random.nextInt(3) == 0) s else s.lowercase()
}

/** A kitchen unit: its key in the `convert_units` tool, its name for one, and its names for several, the usual one first. */
class SaidUnit(val key: String, val one: String, val many: List<String>)

/**
 * The words of [TrainingData] in one language (docs/I18N-PLAN.md, phase 0.7): the names of generated homes, the
 * wordings of every request, and the answers spoken in the native format. [TrainingData] is the language-neutral
 * generator: it decides what each example asks for, which tool calls answer it (or `none`, `ask(...)`, `chat`,
 * `reply`), how often, and in which homes; a phrase set says how a speaker of its language asks it. English is
 * [PhrasesEn]; a language adds its own subclass and passes it to [TrainingData] (`TrainingData(random, ::PhrasesEs)`).
 *
 * Conventions:
 * - A function that takes slots returns the wordings for those slots; the generator picks one (or several) of them. A
 *   wording may use [lc] and [pick] itself: the draws are part of the seed's sequence.
 * - Tool values (`"on"`, `"off"`, a colour, a white tone, a TV action) are passed as the tools take them; English
 *   says most of them as they are, another language says them in its own words. Arguments the tools read as said
 *   (clock times, days, durations, reminder texts, list items) are the language's own words.
 * - Spoken answers are what the app would say; the compact format's `ask(...)` sentences are questions back.
 * - Every list must be non-empty.
 *
 * The prompts are not phrases: the generator renders them through the app's own code ([Assistant.systemPrompt],
 * [CompactFormat.shortPrompt], [Assistant.timePreamble], [LlmPrompt.firstTurn]), in the language pack that `--language`
 * chooses (`lang/<tag>/prompts.properties`, phase 0.6b).
 */
abstract class Phrases(protected val draw: Draw) {
    protected val random: Random get() = draw.random
    protected fun <T> List<T>.pick(): T = draw.pick(this)
    protected fun lc(s: String) = draw.lc(s)

    // ---- names: the generated homes ------------------------------------------------------------

    /** Room names; [reserved] are left out of every home. */
    abstract val roomPool: List<String>
    /** A light's main word ("Lamp", "Ceiling"), and the words before it ("Big", "Window"; "" for none). */
    abstract val lightHeads: List<String>
    abstract val lightPrefixes: List<String>
    abstract val groupNames: List<String>
    abstract val sceneNames: List<String>
    /** TV apps a home may have besides the catalog's (`TvAppCatalog`). */
    abstract val apps: List<String>
    /** Cities the weather is asked for. */
    abstract val cities: List<String>
    /** What a timer is for ("pasta"): a timer's `label`. */
    abstract val timerLabels: List<String>
    /** The routines the app creates, in this language, and routines owners add. */
    abstract val builtInRoutines: List<String>
    abstract val ownRoutines: List<String>
    /** The built-in bedtime and morning routines' names: bedtime and morning greetings run them. */
    abstract val nightRoutine: String
    abstract val morningRoutine: String
    /** Scene names that bedtime and morning greetings activate when the home has no such routine. */
    abstract val nightScenes: Set<String>
    abstract val morningScenes: Set<String>
    /** Names never generated, lower case: the evaluation's sample home. */
    abstract val reserved: Set<String>
    /** Names of the lights group named like the TV ("TV", "Telly"), and of its lights. */
    abstract val tvGroupNames: List<String>
    abstract fun tvLightName(group: String, i: Int): String
    /** A light named after its room ("Kitchen Ceiling"), and one named by its words ("Window Lamp"; [prefix] may be ""). */
    abstract fun roomLightName(room: String, head: String): String
    abstract fun lightName(prefix: String, head: String): String
    /** Whether a light's name says its room, as [roomLightName] makes it. */
    abstract fun isNamedAfterRoom(name: String, room: String): Boolean
    /** A light name's main word ("lamp" of "window lamp") and its first word ("window"): two lights sharing one are asked about. */
    abstract fun head(name: String): String
    abstract fun modifier(name: String): String
    /** Main words too general to tell two lights apart ("lights"). */
    abstract val genericHeads: Set<String>

    // ---- numbers ------------------------------------------------------------------------------

    /** A brightness as said ("40 percent", "40%", "forty percent"). */
    abstract fun percent(n: Int): String
    /** A number of minutes as said ("10 minutes", "ten minutes"). */
    abstract fun minutes(m: Int): String

    // ---- spoken answers and questions back ------------------------------------------------------

    abstract val okay: String
    abstract val leaveIt: String
    abstract val leaveThem: String
    /** The native format's answer for a general question (the app looks it up). */
    abstract val lookUp: String
    abstract val welcome: String
    abstract val didntCatch: String
    abstract val whichLight: String
    abstract val whichLights: String
    abstract val whichRoom: String
    abstract val whichScene: String
    abstract val whichApp: String
    /** The compact format's question for an unclear request that has no answer of its own. */
    abstract val whichOneVague: String
    abstract val nothingToUndo: String
    abstract val noTvAnswer: String
    abstract val goodNight: String
    abstract val goodMorning: String
    /** "Which one: the Window Lamp or the Desk Lamp?" */
    abstract fun whichOne(names: List<String>): String
    /** What the app cannot control, and what it can. */
    abstract fun cannotControl(thing: String): String
    /** The spoken reply when a tool failed with [message]. */
    abstract fun sorry(message: String): String

    // ---- lights -------------------------------------------------------------------------------

    /** A room, a light and a group as targets ("the kitchen lights", "the desk lamp"). */
    abstract fun roomTarget(room: String): List<String>
    abstract fun lightTarget(name: String): List<String>
    abstract fun groupTarget(group: String): List<String>
    abstract fun turnOn(said: String): List<String>
    abstract fun turnOff(said: String): List<String>
    /** On and off for a room said bare ([r] is already as written). */
    abstract fun roomOn(r: String): List<String>
    abstract fun roomOff(r: String): List<String>
    abstract val allOn: List<String>
    abstract val allOff: List<String>
    /** Every light to a brightness. */
    abstract val allLevels: List<Pair<Int, String>>
    /** A target to a brightness said as [text] ([percent]); and brightnesses said in words ("at half"). */
    abstract fun setLevel(said: String, text: String): List<String>
    abstract fun levelWords(said: String): List<Pair<Int, String>>
    /** Brighter and dimmer, each with its `brightness_change`. */
    abstract fun brighter(said: String): List<Pair<Int, String>>
    abstract fun dimmer(said: String): List<Pair<Int, String>>
    /** White tones (the tool's `white`) for a light said as [n]; kelvin; white tones for a room. */
    abstract fun whiteTones(n: String): List<Pair<String, String>>
    abstract fun kelvin(n: String, k: Int): List<String>
    abstract fun roomWhite(room: String): List<Pair<String, String>>
    /** The tool's colours, and a colour for a light said as [n]. */
    abstract val colours: List<String>
    abstract fun colour(n: String, c: String): List<String>
    /** Two rooms with the same action ([word], the tool's "on" or "off"), and with opposite ones. */
    abstract fun twoRooms(a: String, b: String, word: String): List<String>
    abstract fun twoRoomsMixed(a: String, b: String, word: String, other: String): List<String>
    /** Complaints and what the user is doing in a room, each with the change it asks for. */
    abstract fun indirect(r: String): List<Pair<Map<String, Any>, String>>
    /** Requests for the tablet's own room ("here"), one wording drawn for each change. */
    abstract fun here(): List<Pair<Map<String, Any>, String>>
    abstract fun scene(n: String): List<String>

    // ---- TV -------------------------------------------------------------------------------------

    /** TV actions, the wording, and an amount when the wording says one. */
    abstract val tvCommands: List<Triple<String, String, Int?>>
    /** TV requests in a home with no TV. */
    abstract val noTv: List<String>
    abstract fun openApp(a: String): List<String>
    abstract fun missingApp(app: String): List<String>
    abstract fun appNotOnTv(app: String): String
    abstract fun askMissingApp(app: String): String
    /** Mentions of an app that ask for nothing. */
    abstract fun appMention(a: String): List<String>

    // ---- timers and information --------------------------------------------------------------

    /** Timers in seconds. */
    abstract val timers: List<Pair<Int, String>>
    abstract fun labelTimer(m: Int, label: String): List<String>
    abstract val cancelTimer: List<String>
    abstract val timerStatus: List<String>
    /** Time, date, weather, news and status questions, each with its call (one city drawn for each weather question that names one). */
    abstract fun info(): List<Pair<ToolCall, String>>
    abstract fun lightStatus(l: String): List<String>

    // ---- nothing to do ------------------------------------------------------------------------

    /** General questions and the native format's answers to them. */
    abstract val knowledge: List<Pair<String, String>>
    /** Chat and its answers; [morningChat] is left out when the home has a [morningRoutine]. */
    abstract val chat: List<Pair<String, String>>
    abstract val morningChat: Pair<String, String>
    abstract val dismiss: List<String>
    abstract fun missingRoom(missing: String): List<String>
    abstract fun noLightsIn(missing: String): String
    abstract fun askMissingRoom(missing: String): String
    /** Things the home does not have, and a request for each. */
    abstract val unsupported: List<Pair<String, String>>
    abstract fun dont(said: String): List<String>
    /** A follow-up with nothing before it ("switch that off"), and "undo" with nothing done. */
    abstract val noContext: List<String>
    abstract val undoNothing: List<String>
    abstract fun ambiguousHead(head: String): List<String>
    /** Sounds the recogniser hears that are no request. */
    abstract val ignoredAudio: List<String>

    // ---- follow-ups -----------------------------------------------------------------------------

    /** An earlier exchange about a light, three ways (the light's own reply as the app says it). */
    abstract fun lightEarlier(l: String): List<LlmExchange>
    /** Follow-ups to a light command, one wording drawn for each change; and one for white and one for colour. */
    abstract fun followups(): MutableList<Pair<Map<String, Any>, String>>
    abstract fun followupWhite(): Pair<Map<String, Any>, String>
    abstract fun followupColour(): Pair<Map<String, Any>, String>
    abstract fun sameFor(b: String): List<String>
    /** "Turn the kitchen on" and its reply ([word]: "on" or "off"). */
    abstract fun turnRoom(a: String, word: String): LlmExchange
    abstract fun lightEarlierShort(l: String): List<LlmExchange>
    /** A new request after a light command: its calls, the wording, and the compact answer when there are no calls. */
    abstract fun newRequests(): List<Triple<List<ToolCall>, String, String?>>
    /** An earlier TV command, the action that follows it, and the follow-up's wording. */
    abstract fun tvFollowups(): List<Triple<LlmExchange, String, String>>

    // ---- hard negatives: a device named, nothing to do -----------------------------------------

    abstract val people: List<String>
    abstract fun negation(said: String): List<String>
    abstract fun reported(said: String): List<String>
    abstract fun someoneElse(who: String, said: String): List<String>
    abstract fun roomDescription(r: String): List<String>
    abstract val otherDescription: List<String>
    abstract fun lightDescription(said: String): List<String>
    abstract fun hypothetical(said: String): List<String>
    abstract fun sceneNegation(sc: String): List<String>
    abstract val tvNegation: List<String>
    abstract val otherNegation: List<String>

    // ---- names the home does not have, and status ---------------------------------------------

    abstract val oddLights: List<String>
    abstract fun missingLight(m: String): List<String>
    abstract fun unknownLight(m: String): String
    abstract fun askMissingLight(m: String): String
    abstract val oddScenes: List<String>
    abstract fun missingScene(sc: String): List<String>
    abstract fun noScene(sc: String): String
    abstract fun askMissingScene(sc: String): String
    abstract fun roomStatus(r: String): List<String>
    abstract fun lightStatusMore(l: String): List<String>
    abstract val tvStatus: List<String>
    abstract val allStatus: List<String>

    // ---- alarms (times and days are passed to the tool as said) -------------------------------

    abstract val clockTimes: List<String>
    abstract val days: List<String>
    abstract fun alarmAt(t: String): List<String>
    abstract fun alarmOnDay(t: String, d: String): List<String>
    /** The tool's `repeat` values, and how each is said. */
    abstract val alarmRepeats: List<Pair<String, String>>
    abstract fun alarmRepeat(t: String, said: String): List<String>
    abstract val alarmLabels: List<String>
    abstract fun alarmLabel(l: String, t: String): List<String>
    abstract fun alarmCancelAt(t: String): List<String>
    abstract val alarmCancel: List<String>
    abstract val alarmCancelAll: List<String>
    abstract fun alarmList(t: String): List<String>
    abstract val alarmStop: List<String>
    abstract val alarmSnooze: List<String>
    abstract fun alarmSnoozeFor(m: Int): List<String>

    // ---- reminders --------------------------------------------------------------------------------

    abstract val reminderTimes: List<String>
    abstract val durations: List<String>
    abstract val reminderTexts: List<String>
    abstract fun remindAt(text: String, t: String): List<String>
    abstract fun remindIn(text: String, d: String): List<String>
    abstract fun remindOnDay(text: String, t: String, d: String): List<String>
    /** A telling word of a reminder's text ("bins"), as a cancel's `about`. */
    abstract fun reminderTopic(text: String): String
    abstract fun reminderList(about: String, text: String): List<String>
    abstract fun reminderCancelAbout(about: String): List<String>
    abstract fun reminderCancelText(text: String): List<String>
    abstract val reminderCancelAll: List<String>

    // ---- lists ------------------------------------------------------------------------------------

    abstract val shoppingItems: List<String>
    abstract val todoItems: List<String>
    /** Other words for the shopping and to-do lists, and lists the tool does not have. */
    abstract val shoppingWords: List<String>
    abstract val todoWords: List<String>
    abstract val otherLists: List<String>
    abstract fun addShopping(item: String): List<String>
    abstract fun addDefault(item: String): List<String>
    abstract fun addShop(item: String, shop: String): List<String>
    abstract fun addTodo(task: String): List<String>
    abstract fun addTodoWord(task: String, todo: String): List<String>
    abstract fun removeShopping(item: String): List<String>
    abstract fun removeDefault(item: String): List<String>
    abstract fun removeTodo(task: String): List<String>
    abstract fun tickOff(task: String): List<String>
    abstract fun readShopping(shop: String): List<String>
    abstract val readDefault: List<String>
    abstract fun readTodo(todo: String): List<String>
    abstract fun clearShopping(shop: String): List<String>
    abstract val clearDefault: List<String>
    abstract fun clearTodo(todo: String): List<String>
    abstract fun missingList(item: String, other: String): List<String>
    abstract val onlyTwoLists: String
    abstract val askWhichList: String

    // ---- routines -----------------------------------------------------------------------------------

    /** Shorter names people use for a built-in routine, unless a scene's name ([sceneKeys]) would clash; null for none. */
    abstract fun routineAliases(name: String, sceneKeys: List<String>): List<String>?
    abstract fun runRoutine(said: String): List<String>
    abstract val bedtime: List<String>
    abstract val morningGreetings: List<String>
    /** Routine names no home has. */
    abstract val oddRoutines: List<String>
    abstract fun missingRoutine(m: String): List<String>
    abstract fun noRoutine(m: String): String
    abstract fun askMissingRoutine(m: String): String

    // ---- corrections ------------------------------------------------------------------------------

    abstract fun correction(a: String, b: String): List<String>
    abstract val undo: List<String>
    /** Earlier exchanges that "undo" reverses. */
    abstract fun switched(l: String, word: String): LlmExchange
    abstract fun theRoom(r: String): String
    abstract fun dimmed(said: String, t: String): LlmExchange
    abstract fun brightened(said: String, t: String): LlmExchange
    abstract fun twoRoomsEarlier(a: String, b: String, word: String): LlmExchange

    // ---- data v3: the other lights and "everything except" -----------------------------------------

    abstract val otherRooms: List<String>
    /** Rooms said in a list ("the kitchen, the hall and the den"). */
    abstract fun spokenRooms(rooms: List<String>): String
    abstract fun roomsEarlier(said: String, word: String, rooms: List<String>): LlmExchange
    abstract fun lightInRoomEarlier(name: String, room: String, word: String): LlmExchange
    abstract fun lightEarlierWord(name: String, word: String): LlmExchange
    abstract fun restOfRoom(room: String): List<String>
    abstract val restOfThatRoom: List<String>
    abstract val otherLightsVague: List<String>
    /** Everything except the rooms said as [k] ([spokenRooms]): off, on, dimmer, brighter, to a brightness. */
    abstract fun exceptOff(k: String): List<String>
    abstract fun exceptOn(k: String): List<String>
    abstract fun exceptDim(k: String): List<String>
    abstract fun exceptBrighten(k: String): List<String>
    abstract fun exceptLevel(k: String, nText: String): List<String>

    // ---- data v5 ----------------------------------------------------------------------------------------

    /** Words of the routines that ask for no routine: remarks, alarm questions, "I'm up", general questions. */
    abstract val routineRemarks: List<String>
    abstract val wakeQuestions: List<String>
    abstract val imUp: List<String>
    abstract val sleepQuestions: List<String>
    /** Timer, reminder, alarm and routine requests at the edge of the tools' schemas, and the questions back. */
    abstract fun stopTimer(label: String): List<String>
    abstract fun labelTimerStatus(label: String): List<String>
    abstract fun resetTimer(mins: String, m: Int): List<String>
    abstract fun pauseTimer(label: String): List<String>
    abstract val cantPauseTimer: String
    abstract fun extendTimer(label: String, mins: String): List<String>
    abstract val cantChangeTimer: String
    abstract val remindersWhen: List<String>
    abstract val moveReminder: List<String>
    abstract val cantMoveReminder: String
    abstract val snoozeReminder: List<String>
    abstract val cantSnoozeReminder: String
    abstract val alarmsWhen: List<String>
    abstract fun routineLater(r: String): List<String>
    abstract fun onlyNow(name: String): String
    /** A number for a device the home does not have, and the device. */
    abstract val deviceNumbers: List<Pair<String, String>>
    /** Remarks and refused or reported wishes. */
    abstract val remarkPeople: List<String>
    abstract val remarkColours: List<String>
    abstract fun roomRemarks(room: String, who: String, c: String): List<String>
    abstract fun lightRemarks(light: String, who: String, c: String): List<String>
    abstract fun tvRemarks(who: String): List<String>
    abstract fun deviceRemarks(who: String): List<String>
    /** Lights, a scene and the TV named alike ([n] is the group's name as written). */
    abstract fun tvLightsOn(n: String): List<String>
    abstract fun tvLightsOff(n: String): List<String>
    abstract fun tvLightsLevel(n: String): List<Pair<Map<String, Any>, String>>
    abstract val tvItself: List<Pair<String, String>>
    abstract fun tvScene(n: String): List<String>
    abstract fun tvLightsLeave(n: String): List<String>

    // ---- data v6 ----------------------------------------------------------------------------------------

    /**
     * Scene names that share a word with the bedtime and morning greetings ("Film Night", "Morning Coffee"), none of them
     * in [nightScenes] or [morningScenes]: a greeting never activates them.
     */
    abstract val greetingWordScenes: List<String>
    /** More bedtime and morning greetings, beside [bedtime] and [morningGreetings]: the routine's, never a scene's. */
    abstract val bedtimeMore: List<String>
    abstract val morningMore: List<String>
    /** "The TV" alone, in a home with a light group named like the TV: a `control_tv` action and the request. */
    abstract val tvAlone: List<Pair<String, String>>
    /**
     * A light ([light], [other]) or room ([room], [room2]) compared with another or with how it used to be: a remark, so
     * nothing. [other] and [room2] may be null (a home with one light or one room).
     */
    abstract fun comparisons(light: String, other: String?, room: String?, room2: String?): List<String>
    abstract val tvComparisons: List<String>

    // ---- data v3: do nothing, cut off, vague ----------------------------------------------------------

    abstract val remarks: List<String>
    abstract val kitchenRemarks: List<String>
    abstract val fragments: List<String>
    abstract val howLongTimer: String
    abstract val whatTimeAlarm: String
    abstract val whatRemind: String
    abstract val whatAdd: String
    abstract val whatVolume: String
    /** Requests cut off before the one thing the tool needs. */
    abstract val cutLight: List<String>
    abstract val cutTimer: List<String>
    abstract val cutAlarm: List<String>
    abstract val cutReminder: List<String>
    abstract val cutList: List<String>
    abstract val cutVolume: List<String>
    abstract val cutLightNoTv: List<String>
    abstract val cutScene: List<String>
    abstract val cutLightNoScene: List<String>
    /** Requests missing their one argument. */
    abstract val vagueTimer: List<String>
    abstract val vagueAlarm: List<String>
    abstract val vagueReminder: List<String>
    abstract val vagueApp: List<String>
    abstract val vagueTimerNoTv: List<String>
    abstract val vagueColour: List<String>
    abstract val vagueLevel: List<String>
    abstract val vagueScene: List<String>
    abstract val vagueAlarmNoScene: List<String>
    abstract fun ambiguousPrefix(p: String): List<String>

    // ---- kitchen --------------------------------------------------------------------------------------

    abstract val volumeUnits: List<SaidUnit>
    abstract val weightUnits: List<SaidUnit>
    /** An amount ("1", "1/2", "1.5", "250") of a unit as said ("half a cup"). */
    abstract fun amount(amount: String, unit: SaidUnit): String
    /** A conversion of [a] (an amount as said) to the unit [t]. */
    abstract fun convert(a: String, t: String): List<String>
    abstract fun amountOf(a: String, said: String): String
    /** The tool's ingredients (`Ingredients.keys`) and how each is said. */
    abstract val ingredientWords: Map<String, List<String>>
    abstract fun weigh(one: String, said: String): List<String>
    abstract val celsiusWords: List<String>
    abstract val fahrenheitWords: List<String>
    abstract fun celsiusToFahrenheit(c: String, cWord: String): List<String>
    abstract fun fahrenheitToCelsius(f: String, fWord: String): List<String>
    abstract fun gasMarkToCelsius(g: String): List<String>
    abstract fun gasMarkToFahrenheit(g: String): List<String>
    abstract fun celsiusToGasMark(c: String, cWord: String): List<String>
    abstract fun fahrenheitToGasMark(f: String, fWord: String): List<String>
    /** Conversions with no unit to convert to. */
    abstract fun bareFahrenheit(f: String): List<String>
    abstract fun bareCelsius(c: String): List<String>
    abstract fun bareGasMark(g: String): List<String>
    abstract fun bareAmount(a: String): List<String>
    /** The question back for weight and volume with no ingredient, those requests with their calls (amount, from, to), and the answers. */
    abstract val whichIngredient: String
    abstract val weightVolumeAsks: List<Pair<String, Triple<String, String, String>>>
    abstract fun ingredientAnswer(said: String): List<String>
    abstract val unknownIngredients: List<String>
    abstract fun missingIngredient(ing: String): List<String>
    abstract val missingIngredientAnswer: String
    /** Foods for `cooking_time`: the table's key, a style when the words say one, and how it is said. */
    abstract val cookingFoods: List<Triple<String, String?, String>>
    abstract fun cookingTime(said: String): List<String>
    abstract val cookingQuestions: List<Triple<String, String?, String>>
    abstract val unknownFoods: List<String>
    abstract fun missingFood(food: String): List<String>
    abstract val missingFoodAnswer: String

    // ---- data v5: food safety -------------------------------------------------------------------------

    /** Foods for `food_safety`: the table's key (`FoodSafety`) and how people say it. */
    abstract val safetyFoods: List<Pair<String, List<String>>>
    /**
     * Questions about [f] (a food as said) on [about] (`temperature`, `fridge`, `freezer`, `left_out`, or null for
     * advice in general). [cooked]: reheating, not cooking; [canBePink]: meat people ask about being pink;
     * [keptInTheFridge]: "how long does it keep" with no place means the fridge.
     */
    abstract fun foodSafety(f: String, about: String?, cooked: Boolean, canBePink: Boolean, keptInTheFridge: Boolean): List<String>
    abstract val everydaySafety: List<Triple<String, String, String>>
    abstract val unknownSafety: List<String>
    abstract val missingSafety: String
    abstract val fridgeRemarks: List<String>

    // ---- general questions ----------------------------------------------------------------------------

    abstract val general: List<String>
    /** General questions that use the tools' words; still `chat`. */
    abstract val generalToolWords: List<String>
    abstract val recipes: List<String>

    // ---- data v4: acknowledgements ------------------------------------------------------------------

    /** One acknowledgement ("thanks", "lovely, thank you"). */
    abstract fun thanks(): String
    /** Earlier exchanges an acknowledgement may follow. */
    abstract fun ackEarlier(lights: List<Device>, rooms: List<String>, hasTv: Boolean): List<LlmExchange>
    abstract val noThanks: List<String>
    /** Thanks, then a request. */
    abstract val thanksOpeners: List<String>
    abstract fun thenRoomOff(r: String): List<String>
    abstract val thenTimer: List<String>
    abstract val thenWeather: List<String>
    abstract val thenBread: List<String>
    abstract val timeQuestion: String
    abstract fun thanksThen(opener: String, rest: String): String

    // ---- data v7: search on the TV, what's on it ------------------------------------------------------

    /** What is searched for on the TV: titles, names and topics, as said (lower case); `search_tv`'s `query`. */
    abstract val tvQueries: List<String>
    /** A search of the whole TV for [q] (the query as said). */
    abstract fun searchWholeTv(q: String): List<String>
    /** A search in the app [app] (as said) for [q]. */
    abstract fun searchInApp(app: String, q: String): List<String>
    /** A search with no words, of the whole TV, and of [app] (as said): asked back with [tvSearchWhat]. */
    abstract val searchNoWords: List<String>
    abstract fun searchAppNoWords(app: String): List<String>
    /** `search_tv`'s own question for a search with no words (`tv_search.what`). */
    abstract val tvSearchWhat: String
    /** A search in an app the home does not have. */
    abstract fun searchMissingApp(app: String, q: String): List<String>
    /** What the TV is doing: `tv_status`, never a key. */
    abstract val tvStatusQuestions: List<String>
    /** An earlier search, as the app passes it: the request and the tool's sentence. [app] null: the whole TV. */
    abstract fun searchEarlier(q: String, app: String?): LlmExchange
    /** After a search: the TV key ([dev.privateassistant.core.TvTool]'s action) and the request. "Play it" is OK. */
    abstract val afterSearchKeys: List<Pair<String, String>>
    /** After a search: the same words in another app ([app] as said), and a new search ([q]) in the same place. */
    abstract fun searchInstead(app: String): List<String>
    abstract fun searchAgain(q: String): List<String>
    /** An earlier "what's on the TV" and what it said ([app] is the app showing). */
    abstract fun statusEarlier(app: String): LlmExchange
    /** After a status question: a TV action and the request ("pause it"). */
    abstract val afterStatusKeys: List<Pair<String, String>>
    /** Near misses: a list read ("shopping" or "todo") and the request; an app opened ([app] as said). */
    abstract val listNearMisses: List<Pair<String?, String>>
    abstract fun openAppNearMisses(app: String): List<String>
    /** Searches that are not on the TV: the web (`chat`), and things in the house or on a phone (`none`). */
    abstract fun webSearches(q: String): List<String>
    abstract val houseSearches: List<String>
    /** Talk about searching or watching that asks for nothing. */
    abstract fun searchRemarks(q: String, app: String): List<String>
    /** A wish someone else had, with a white tone or a colour, that the speaker turned down: nothing. */
    abstract fun refusedTone(target: String, who: String): List<String>
    /** "Undo" with nothing before it. */
    abstract val undoAlone: List<String>

    // ---- data v8: what to watch, streaming search phrasings -------------------------------------------

    /** Film and series titles for What-to-watch streaming searches ("where can I watch …", "is … on Netflix"). */
    abstract val watchTitles: List<String>
    /** Cross-service streaming search phrasings for [title]: `search_tv query=<title>`. */
    abstract fun watchWhereToWatch(title: String): List<String>
    /** In-app streaming availability phrasings for [title] on [app] (as said): `search_tv query=<title> app=<app>`. */
    abstract fun watchIsOnApp(app: String, title: String): List<String>
    /** YouTube-style topics for explicit YouTube searches (`app=YouTube`). */
    abstract val youtubeQueries: List<String>
    /** `what_to_watch show=popular` (no app). */
    abstract val watchPopular: List<String>
    /** `what_to_watch show=new` (no app). */
    abstract val watchNew: List<String>
    /** `what_to_watch show=new app=<app>` ([app] as said). */
    abstract fun watchNewOnApp(app: String): List<String>
    /** `what_to_watch show=both` (no app). */
    abstract val watchBoth: List<String>
    /** `what_to_watch show=popular app=<app>` ([app] as said). */
    abstract fun watchPopularOnApp(app: String): List<String>
    /** `what_to_watch show=both app=<app>` ([app] as said). */
    abstract fun watchBothOnApp(app: String): List<String>
    /** Near misses for `what_to_watch`: news (`get_news`), remarks (`none`), and non-TV recommendations/lookups (`chat`). */
    abstract val watchNewsNearMisses: List<String>
    abstract fun watchRemarksNearMisses(app: String, title: String): List<String>
    abstract val watchChatNearMisses: List<String>
}
