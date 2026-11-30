package dev.privateassistant.core.i18n

/**
 * The typed keys of every reply in `lang/<tag>/replies.properties` (docs/ADDING-A-LANGUAGE.md §2.1), one group per prefix.
 * A key's type parameters are its placeholders' values, in the order its second and later names give them:
 * `Say.Lights.notFound("Lamp")` says "I couldn't find a light called Lamp." in [Replies.current].
 *
 * Adding a reply: a key here and its English text in `core/src/main/resources/lang/en/replies.properties`
 * (`RepliesTest` checks that both have it, with the same placeholders), then in every other pack (`LanguagePackTest`).
 * The English sentences are exactly what the tools said before the catalogue: the talker and FunctionGemma were
 * trained on them, so an English reply is never reworded here without retraining.
 */
object Say {
    /** Shared by several tools. */
    object Common : ReplyGroup("common") {
        val okay = key("okay")
    }

    /** The tool registry and the routine engine, for a tool that fails as a whole. */
    object Tool : ReplyGroup("tool") {
        val unknown = key<String>("unknown", "name")
        val didntWork = key("didnt_work")

        /** [detail] is the error's own text, or its class name. */
        val failed = key<String>("failed", "detail")
        val noDriver = key<String>("no_driver", "device")
    }

    /** Lists inside sentences ("milk, eggs and bread"). [items] is the list without its last item, joined by ", ". */
    object Lists : ReplyGroup("list") {
        val and = key<String, String>("and", "items", "last")
        val or = key<String, String>("or", "items", "last")
    }

    /** `control_lights`. [state] is `on` or `off`. */
    object Lights : ReplyGroup("lights") {
        val notFound = key<String>("not_found", "name")
        val notFoundThat = key("not_found_that")
        val noneLeft = key<String>("none_left", "label")
        val unsure = key<String>("unsure", "label")
        val cant = key<String>("cant", "label")
        val alreadyOne = key<String, String>("already_one", "state", "label")
        val alreadyThose = key<String>("already_those", "state")
        val alreadyPlural = key<String, String>("already_plural", "state", "label")
        val alreadyNamed = key<String, String>("already_named", "state", "label")
        val off = key<String>("off", "name")
        val level = key<String, Number>("level", "name", "level")
        val dimmed = key<String>("dimmed", "name")
        val brighter = key<String>("brighter", "name")
        val setTo = key<String, String>("set_to", "name", "value")
        val setToKelvin = key<String, Number>("set_to_kelvin", "name", "kelvin")
        val toggled = key<String>("toggled", "name")
        val on = key<String>("on", "name")

        /** The label of every light (`EntityResolver`), said in the sentences above as their {label} or {name}. */
        val labelAll = key("label_all")

        /** A label with lights left out: [names] are the rooms, groups or lights left out, joined by `list.and`. */
        val labelExcept = key<String, String>("label_except", "label", "names")
    }

    /** `activate_scene`. */
    object Scene : ReplyGroup("scene") {
        val which = key("which")
        val notFound = key<String>("not_found", "name")
        val on = key<String>("on", "name")
    }

    /** `control_tv`. [state] is `on` or `off`. */
    object Tv : ReplyGroup("tv") {
        val none = key("none")
        val what = key("what")
        val already = key<String>("already", "state")
        val power = key<String>("power", "state")
        val whatVolume = key("what_volume")
        val volume = key<Number>("volume", "percent")
        val alreadyMuted = key("already_muted")
        val notMuted = key("not_muted")
        val pressedMute = key("pressed_mute")
        val muted = key("muted")
        val unmuted = key("unmuted")
        val volumeUp = key("volume_up")
        val volumeDown = key("volume_down")
        val cant = key<String>("cant", "action")
        val playing = key("playing")
        val paused = key("paused")
        val stopped = key("stopped")
        val next = key("next")
        val previous = key("previous")
        val rewinding = key("rewinding")
        val fastForwarding = key("fast_forwarding")
        val alreadyPlaying = key("already_playing")
        val alreadyPaused = key("already_paused")
        val nothingPlaying = key("nothing_playing")
        val pausedCantStop = key<String>("paused_cant_stop", "app")
        val pausedCantStopThisApp = key("paused_cant_stop_this_app")

        /** [key] is `play`, `pause` or `stop`; [state] `playing`, `paused` or `stopped`. */
        val still = key<String, String>("still", "key", "state")
    }

    /** `open_tv_app`, and the TV driver when the TV does not have the app. */
    object TvApp : ReplyGroup("tv_app") {
        val which = key("which")
        val notFound = key<String>("not_found", "app")
        val opening = key<String>("opening", "app")
    }

    /** `search_tv` (docs/TV.md, "Search on the TV"): YouTube only. [query] is the words searched for. */
    object TvSearch : ReplyGroup("tv_search") {
        val what = key("what")
        val off = key("off")
        val youtube = key<String>("youtube", "query")

        /** Another app, or one nobody knows: nothing was sent. */
        val youtubeOnly = key<String>("youtube_only", "query")
    }

    /**
     * What to watch (docs/TV.md): the screen's fixed sentences for each `WatchProblem`, and "Play on TV". [title] is a
     * film's or series' name as Watchmode gives it, [app] the household's name for the TV app.
     */
    object Watch : ReplyGroup("watch") {
        val off = key("off")
        val noKey = key("no_key")
        val keyUnreadable = key("key_unreadable")
        val offline = key("offline")
        val badKey = key("bad_key")
        val quota = key("quota")
        val notAllowed = key("not_allowed")
        val unreachable = key("unreachable")
        val tvOff = key("tv_off")
        val opening = key<String, String>("opening", "title", "app")

        /** No link could be made: the app itself was opened. */
        val openedApp = key<String, String>("opened_app", "app", "title")

        /** "Try on TV": sent to an app the box has not reported yet; whether it opens is said next. */
        val trying = key<String, String>("trying", "title", "app")

        /** After [trying]: the box showed the app, which is now one of the household's TV apps. */
        val triedOpened = key<String>("tried_opened", "app")

        /** After [trying]: the box did not show the app in time. */
        val triedMissing = key<String>("tried_missing", "app")

        /** The panel's mic: nothing was recognised. */
        val dictationNothing = key("dictation_nothing")

        /** Voice search: Watchmode found no title for [query]. */
        val nothingFound = key<String>("nothing_found", "query")

        /** Voice search: several title matches ([count] shown on screen, [titles] the first few read aloud). */
        val foundTitles = key<Number, String>("found_titles", "count", "titles")

        /** One numbered title in [foundTitles]: "1, The Bear". */
        val titleItem = key<Number, String>("title_item", "number", "name")

        /** One numbered title with its year in [foundTitles]: "1, The Bear from 2022". */
        val titleItemYear = key<Number, String, Number>("title_item_year", "number", "name", "year")

        /** Voice search: single playable match on the TV's apps ("The Bear is on Disney+. Open it on the TV?"). */
        val confirmOne = key<String, String>("confirm_one", "title", "app")

        /** Voice search: single match on an app the TV has not shown yet ("Try it on the TV?"). */
        val confirmTry = key<String, String>("confirm_try", "title", "app")

        /** Voice search: user asked for [wanted], title is only on [app] instead. */
        val notOnAppOne = key<String, String, String>("not_on_app_one", "title", "wanted", "app")

        /** Voice search: user asked for [wanted], title is on [apps] (joined by `list.and`) instead. */
        val notOnAppMany = key<String, String, String>("not_on_app_many", "title", "wanted", "apps")

        /** Voice search: multiple TV apps have the title ([apps] joined by `list.and`). */
        val pickService = key<String, String>("pick_service", "title", "apps")

        /** Voice search: multiple catalog apps not yet seen on the TV ([apps] joined by `list.and`). */
        val pickTry = key<String, String>("pick_try", "title", "apps")

        /** Voice search: only on services with no known TV app in [country] ([services] joined by `list.and`). */
        val notOnTvElsewhere = key<String, String, String>("not_on_tv_elsewhere", "title", "country", "services")

        /** Voice search: Watchmode knows no source in [country]. */
        val nowhere = key<String, String>("nowhere", "title", "country")

        /** Voice choice out of range or ambiguous while titles are shown. */
        val whichNumber = key<Number>("which_number", "count")

        /** Voice choice ambiguous while multiple services are shown ([apps] joined by `list.or`). */
        val whichApp = key<String>("which_app", "apps")

        /** Voice choice cancelled ("no", "cancel"). */
        val cancelled = key("cancelled")

        /** Voice browse: popular titles in [country] ([titles] numbered 1..3). */
        val popular = key<String, String>("popular", "country", "titles")

        /** Voice browse: new streaming releases ([titles] numbered 1..3). */
        val newReleases = key<String>("new_releases", "titles")

        /** Voice browse: new releases on [app] ([titles] numbered 1..3). */
        val newOnApp = key<String, String>("new_on_app", "app", "titles")

        /** Voice browse: no recent releases on [app] in the kept list. */
        val noneNewOnApp = key<String>("none_new_on_app", "app")
    }

    /** `home_status`. [state] is `playing`, `paused` or `loading`. */
    object Status : ReplyGroup("status") {
        val noTv = key("no_tv")
        val notFound = key<String>("not_found", "target")
        val noLights = key("no_lights")
        val allOff = key("all_off")
        val off = key<String>("off", "target")
        val manyOn = key<Number>("many_on", "count")
        val lightLevel = key<String, Number>("light_level", "name", "percent")

        /** [lights] are the lights' names (with their levels), joined by ", ". */
        val on = key<Number, String>("on", "count", "lights")
        val tvOn = key("tv_on")
        val tvOnShowing = key<String>("tv_on_showing", "app")
        val nothingPlaying = key("nothing_playing")
        val muted = key("muted")
        val tvOff = key("tv_off")
        val tvUnreachable = key("tv_unreachable")
        val tvPlaying = key<String, String>("tv_playing", "title", "app")
        val titleOnApp = key<String, String, String>("title_on_app", "title", "state", "app")
        val titleOnTv = key<String, String>("title_on_tv", "title", "state")
        val appOnTv = key<String, String>("app_on_tv", "app", "state")
        val tvState = key<String>("tv_state", "state")
    }

    /** Durations, as timers and reminders say them ("1 hour 5 minutes"). */
    object Duration : ReplyGroup("duration") {
        val hours = key<Number>("hours", "count")
        val minutes = key<Number>("minutes", "count")
        val seconds = key<Number>("seconds", "count")
    }

    /** `timer`. */
    object Timer : ReplyGroup("timer") {
        val stopped = key("stopped")
        val cancelled = key("cancelled")
        val none = key("none")
        val left = key<String>("left", "duration")
        val leftNamed = key<String, String>("left_named", "duration", "label")
        val howLong = key("how_long")
        val set = key<String>("set", "duration")
    }

    /** Days in a sentence ("tomorrow", "on Friday", "on weekdays"). [weekday] and [month] are their names. */
    object Days : ReplyGroup("day") {
        val today = key("today")
        val tomorrow = key("tomorrow")
        val weekday = key<String>("weekday", "weekday")
        val date = key<Number, String>("date", "day", "month")
        val everyDay = key("every_day")
        val weekdays = key("weekdays")
        val weekends = key("weekends")

        /** [days] are the days' names in the plural ([plural]), as a list ([Lists.and]). */
        val some = key<String>("some", "days")
        val plural = key<String>("plural", "weekday")
    }

    /** When an alarm or a reminder rings, in a sentence. */
    object When : ReplyGroup("when") {
        val at = key<String>("at", "time")
        val dayAt = key<String, String>("day_at", "day", "time")
        val passedToday = key("passed_today")
        val unclear = key("unclear")
    }

    /** `alarm`. [alarm] is an alarm described ([describeOnce] and the others); [count] is 2 or more. */
    object Alarm : ReplyGroup("alarm") {
        val describeRepeating = key<String, String>("describe_repeating", "time", "days")
        val describeSnoozed = key<String>("describe_snoozed", "time")
        val describeOnce = key<String, String>("describe_once", "time", "day")
        val stopDone = key("stop_done")
        val nothingRinging = key("nothing_ringing")
        val noneRinging = key("none_ringing")
        val snoozed = key<String>("snoozed", "time")
        val none = key("none")
        val cancelled = key<String>("cancelled", "alarm")
        val allCancelled = key<Number>("all_cancelled", "count")
        val whatTime = key("what_time")
        val already = key<String>("already", "alarm")
        val set = key<String>("set", "alarm")
        val noneSet = key("none_set")
        val one = key<String>("one", "alarm")
        val list = key<Number, String>("list", "count", "alarms")
        val ringStopped = key("ring_stopped")
        val which = key<Number, String>("which", "count", "alarms")
        val noneAt = key<String>("none_at", "time")
        val cancelledAt = key<Number, String>("cancelled_at", "count", "time")
    }

    /** `reminder`. [text] is the reminder said back to the person ("call your mum"); [count] is 2 or more. */
    object Reminder : ReplyGroup("reminder") {
        val none = key("none")
        val cancelledOnly = key("cancelled_only")
        val allCancelled = key<Number>("all_cancelled", "count")
        val what = key("what")
        val tooFar = key("too_far")
        val inDuration = key<String, String>("in", "duration", "text")
        val whenAsk = key("when")
        val at = key<String, String>("at", "when", "text")
        val item = key<String, String>("item", "text", "when")
        val noneSet = key("none_set")
        val one = key<String>("one", "reminder")
        val list = key<Number, String>("list", "count", "reminders")
        val listMore = key<Number, String, Number>("list_more", "count", "reminders", "more")
        val dismissed = key("dismissed")
        val cancelled = key<String>("cancelled", "text")
        val which = key<Number>("which", "count")
        val notFound = key<String>("not_found", "about")
        val cancelledAbout = key<Number, String>("cancelled_about", "count", "about")
    }

    /** `lists`. [list] is a list's spoken name ([shopping], [todo]); [count] is how many [items] there are. */
    object ShoppingLists : ReplyGroup("lists") {
        val shopping = key("shopping")
        val todo = key("todo")
        val addWhat = key<String>("add_what", "list")
        val added = key<String, String>("added", "items", "list")
        val alreadyOn = key<Number, String, String>("already_on", "count", "items", "list")
        val alreadyOnIt = key<Number, String>("already_on_it", "count", "items")
        val removeWhat = key<String>("remove_what", "list")
        val removed = key<String, String>("removed", "items", "list")
        val notOn = key<Number, String, String>("not_on", "count", "items", "list")
        val alreadyEmpty = key<String>("already_empty", "list")
        val cleared = key<String>("cleared", "list")
        val empty = key<String>("empty", "list")
        val items = key<String, String>("items", "list", "items")
        val itemsMore = key<String, String, Number>("items_more", "list", "items", "more")
    }

    /** `get_weather`. [sky] is a [sky] word; temperatures are whole degrees. */
    object Weather : ReplyGroup("weather") {
        val notFound = key<String>("not_found", "place")
        val noLocation = key("no_location")
        val unreachable = key("unreachable")
        val noTomorrow = key("no_tomorrow")
        val tomorrow = key<String, Number, Number>("tomorrow", "sky", "min", "max")
        val tomorrowRain = key<String, Number, Number, Number>("tomorrow_rain", "sky", "min", "max", "rain")
        val tomorrowIn = key<String, String, Number, Number>("tomorrow_in", "place", "sky", "min", "max")
        val now = key<Number, String>("now", "temp", "sky")
        val nowIn = key<Number, String, String>("now_in", "temp", "sky", "place")
        val range = key<Number, Number>("range", "max", "min")
        val rain = key<Number>("rain", "rain")

        val tomorrowInRain = key<String, String, Number, Number, Number>("tomorrow_in_rain", "place", "sky", "min", "max", "rain")

        /** The sky in a WMO weather code's words, by [dev.privateassistant.core.WeatherProvider.describe]'s entry. */
        val sky = family("sky")
    }

    /**
     * `get_news`. [headlines] are the headlines, each with its full stop, joined by spaces. [headlinesFrom] names the
     * [publisher] (`NewsFeeds`' name for the feed); [headlines] alone is for a custom feed, which has no listed name.
     */
    object News : ReplyGroup("news") {
        val unreachable = key("unreachable")
        val headlines = key<String>("headlines", "headlines")
        val headlinesFrom = key<String, String>("headlines_from", "publisher", "headlines")
    }

    /** `get_time`. */
    object Time : ReplyGroup("time") {
        val date = key<String, String>("date", "weekday", "date")
        val now = key<String>("now", "time")
    }

    /** Do Not Disturb steps of routines. */
    object Dnd : ReplyGroup("dnd") {
        val until = key<String>("until", "time")
        val alreadyOn = key("already_on")
        val noAccess = key("no_access")
        val alreadyOff = key("already_off")
        val onByHand = key("on_by_hand")
        val off = key("off")
        val changedByHand = key("changed_by_hand")
    }

    /** Routines and their fades. [name] is what a fade dims ([theLights], a light's name …), [minutes] a [Duration.minutes]. */
    object Routine : ReplyGroup("routine") {
        val noNesting = key("no_nesting")
        val noDnd = key("no_dnd")
        val noLevels = key("no_levels")
        val alreadyOff = key<String>("already_off", "name")
        val stayOff = key<String>("stay_off", "name")
        val alreadyAt = key<String, Number>("already_at", "name", "percent")
        val fadeOff = key<String, String>("fade_off", "name", "minutes")
        val fadeUp = key<String, Number, String>("fade_up", "name", "percent", "minutes")
        val fadeDown = key<String, Number, String>("fade_down", "name", "percent", "minutes")
        val fadeTo = key<String, Number, String>("fade_to", "name", "percent", "minutes")
        val theLights = key("the_lights")
        val allLights = key("all_lights")
        val otherLights = key("other_lights")

        /** [names] joined by [Lists.and] without commas ("Bedroom and Hall"). */
        val except = key<String, String>("except", "name", "names")
        val noSteps = key<String>("no_steps", "routine")
        val done = key<String>("done", "routine")

        /** [steps] are the steps' sentences as clauses, joined by ", ". */
        val steps = key<String, String>("steps", "routine", "steps")
        val didntWork = key<String, String>("didnt_work", "routine", "failures")
        val doneExcept = key<String, String>("done_except", "routine", "failures")
        val which = key("which")
        val notFound = key<String>("not_found", "name")
    }

    /** What rings, and what was missed while the tablet was off. [time] is a clock time. */
    object Ring : ReplyGroup("ring") {
        val timerDone = key<String>("timer_done", "title")
        val alarmLabel = key<String>("alarm_label", "label")
        val reminder = key<String>("reminder", "text")
        val timerNamed = key<String>("timer_named", "label")
        val timer = key("timer")
        val aTimer = key("a_timer")
        val alarm = key("alarm")
        val reminderTitle = key("reminder_title")
        val finished = key<String, String>("finished", "title", "time")
        val alarmMissed = key<String>("alarm_missed", "time")
        val reminderFrom = key<String, String>("reminder_from", "time", "text")
        val alarmNow = key<String>("alarm_now", "time")
        val alarmNowLabel = key<String, String>("alarm_now_label", "time", "label")
    }

    /**
     * `convert_units`, `cooking_time` and `food_safety` (core/.../Kitchen.kt). Amounts are written by the tool
     * ([number] "1.5"); a unit's name is [unit] by its key, in the form for [count].
     */
    object Kitchen : ReplyGroup("kitchen") {
        val howMuch = key("how_much")
        val noAmount = key("no_amount")
        val negative = key("negative")
        val temperatureAndAmount = key("temperature_and_amount")
        val unknownUnit = key<String>("unknown_unit", "unit")
        val unknownUnitSaid = key("unknown_unit_said")
        val needIngredient = key("need_ingredient")
        val unknownIngredient = key<String>("unknown_ingredient", "ingredient")
        val gasRange = key("gas_range")
        val noGasMark = key<String>("no_gas_mark", "input")
        val exactly = key<String, String>("is", "input", "output")
        val about = key<String, String>("is_about", "input", "output")
        val of = key<String, String>("of", "amount", "ingredient")
        val amount = key<String, String>("amount", "number", "unit")
        val quarterOf = key<String>("quarter_of", "unit")
        val halfOf = key<String>("half_of", "unit")
        val threeQuartersOf = key<String>("three_quarters_of", "unit")
        val andAQuarter = key<Number, String>("and_quarter", "whole", "unit")
        val andAHalf = key<Number, String>("and_half", "whole", "unit")
        val andThreeQuarters = key<Number, String>("and_three_quarters", "whole", "unit")
        val gasMarkQuarter = key("gas_mark_quarter")
        val gasMarkHalf = key("gas_mark_half")
        val gasMark = key<String>("gas_mark", "mark")

        /** A unit's name by its key (`cup`, `fluid_ounce`), for [count] of it. */
        val unit = family("unit", "count")
        val whichFood = key("which_food")
        val noCookingTime = key<String>("no_cooking_time", "food")

        /** `<food>` (everything known) and `<food>.<style>`: [CookingTimes] sentences, each measure "[metric|US]". */
        val cooking = family("cooking")

        /** "[74 degrees Celsius|165 degrees Fahrenheit]", the safe temperatures' form. */
        val degrees = key<Number, Number>("degrees", "celsius", "fahrenheit")

        /**
         * `<food>.name`, `<food>.temperature`, `<food>.fridge`, `<food>.freezer` and `<food>.left_out`: food safety
         * ([FoodSafety]). A sentence the table does not have is not there. Temperatures are [degrees], passed by name.
         */
        val safety = family("safety", "poultry", "whole_cut", "minced", "reheat", "warm", "inspected")
        val twoHours = key<String, String>("two_hours", "name", "warm")
        val noTemperature = key<String>("no_temperature", "name")
        val noFridge = key<String>("no_fridge", "name")
        val noFreezer = key<String>("no_freezer", "name")
        val noLeftOut = key<String>("no_left_out", "name")
        val unknownFood = key<String>("unknown_food", "food")
    }

    /** The assistant's own sentences (assistant/.../Assistant.kt, CompactEngine.kt, ReplyWriter.kt). */
    object Assistant : ReplyGroup("assistant") {
        val didntCatch = key("didnt_catch")
        val tooLong = key("too_long")
        val modelFailed = key("model_failed")
        val whichTarget = key("which_target")
        val notSure = key("not_sure")
        val nothingToUndo = key("nothing_to_undo")
        val undoFailed = key("undo_failed")
        val undoPartly = key("undo_partly")
        val undone = key("undone")
        val didntUnderstand = key("didnt_understand")
        val welcome = key("welcome")
        val leaveIt = key("leave_it")
        val whichOne = key("which_one")
        val noChat = key("no_chat")
        val noQuestions = key("no_questions")
    }

    /** Questions back and refusals of the command model's planner (assistant/.../CommandPlanner.kt, intents.json). */
    object Planner : ReplyGroup("planner") {
        val decline = key("decline")
        val vague = key("vague")
        val which = key("which")
        val whichLights = key("which_lights")
        val whatWith = key<String>("what_with", "target")
        val unknownLight = key<String>("unknown_light", "target")

        /** [names] joined by [Lists.or]. */
        val whichOf = key<String>("which_of", "names")
        val whichOfExample = key<String>("which_of_example", "names")
    }

    /** General questions looked up on Wikipedia (assistant/.../GeneralQuestions.kt, LookupAnswers.kt). */
    object Lookup : ReplyGroup("lookup") {
        val noInternet = key("no_internet")
        val switchedOff = key("switched_off")
        val notFound = key("not_found")
        val failed = key("failed")

        /** What the talker is told to say when the text does not answer; [LookupGuard] knows it by this key. */
        val decline = key("decline")

        /** How every looked-up answer begins. */
        val source = key("source")
    }

    /** The voice loop's notices, shown and some spoken (app/.../voice/VoiceController.kt). */
    object Voice : ReplyGroup("voice") {
        val noMic = key("no_mic")
        val gettingReady = key("getting_ready")
        val downloading = key("downloading")
        val needsModels = key("needs_models")
        val unavailable = key("unavailable")
        val wentWrong = key("went_wrong")

        /** Nothing was said: a mishear (`VoiceNotice.Kind.NO_SPEECH`), not a problem. */
        val noSpeech = key("no_speech")

        /** Nothing was understood: a mishear (`VoiceNotice.Kind.MISHEAR`), not a problem. */
        val mishear = key("mishear")
        val sample = key("sample")
    }

    /**
     * Why the settings were not loaded from their file, or why a save failed (app/.../data/Settings.kt,
     * `SettingsStore.loadProblem`), for diagnostics. Fixed sentences: never the exception's message, which can quote
     * the file or name its path. [kept] names the copy the damaged file was kept as (`settings.json.corrupt`).
     */
    object Settings : ReplyGroup("settings") {
        val restored = key("restored")
        val repaired = key("repaired")
        val kept = key<String>("kept", "name")
        val notSaved = key("not_saved")
    }

    /**
     * Why the routines were not loaded from their file, or why a save failed (app/.../routines/RoutineStore.kt,
     * `RoutineStore.problem`), shown on the Routines page. [kept] names the copy the damaged file was kept as
     * (`routines.json.corrupt`). Fixed sentences, as [Settings]': never the exception's message, which can name the
     * file's path.
     */
    object SavedRoutines : ReplyGroup("saved_routines") {
        val restored = key("restored")
        val kept = key<String>("kept", "name")
        val notSaved = key("not_saved")
    }

    /**
     * Text the app shows outside a composable (app/.../AppGraph.kt and LocationPolicy.kt): [locationUnknown] when
     * "Use this tablet's location" finds nothing; [aLight] names a light that is no longer known in a card's "didn't
     * respond". [onNow] is the screen saver's line of what is on (app/.../ui/AmbientScreen.kt, `onLine`): [names] are
     * the rooms with a light on and, if it is on, [tv], joined by commas.
     */
    object Shown : ReplyGroup("shown") {
        val locationUnknown = key("location_unknown")
        val aLight = key("a_light")
        val onNow = key<String>("on_now", "names")
        val tv = key("tv")
    }

    /**
     * Errors of the device drivers (`CommandException`, app/.../drivers/), spoken as a tool's result; the `samsung`
     * ones are shown in Settings → TV sound instead ([host] is the address typed or found).
     */
    object Driver : ReplyGroup("driver") {
        val tvUnreachable = key("tv_unreachable")

        /** A command while the TV is away, and a short look found it nowhere on the network. */
        val tvNotFound = key("tv_not_found")

        /** The box at the TV's address refuses this tablet's pairing, and the paired box is nowhere else. */
        val tvRefused = key("tv_refused")
        val tvNoVolume = key("tv_no_volume")
        val tvVolumeUnchanged = key("tv_volume_unchanged")
        val tvNoResponse = key("tv_no_response")
        val tvCant = key("tv_cant")
        val tvSoundSteps = key("tv_sound_steps")
        val lightsUnreachable = key("lights_unreachable")
        val unknownLight = key<String>("unknown_light", "device")
        val sceneOnly = key("scene_only")
        val lightsCant = key("lights_cant")
        val lightsNoResponse = key("lights_no_response")
        val samsungAddress = key("samsung_address")
        val samsungNoAnswer = key<String>("samsung_no_answer", "host")
        val samsungNotSamsung = key<String>("samsung_not_samsung", "host")
        val samsungClosed = key("samsung_closed")
    }

    /**
     * "Teach it your voice" (app/.../voice/wake/TeachFlow.kt): the steps' prompts and retry notices, shown on the
     * teach screen. [phrase] is the wake phrase as shown ("Hey computer"), [word] its last word ("Computer" on its own,
     * "computer" in the sentence), [sentence] the sentence to say ([sentence] itself).
     */
    object Teach : ReplyGroup("teach") {
        val sayPhrase = key<String>("say_phrase", "phrase")
        val tapPhrase = key<String>("tap_phrase", "phrase")
        val sayWord = key<String>("say_word", "word")
        val tapWord = key<String>("tap_word", "word")

        /** The sentence with the last word in it, said in the user's own voice and recorded as a negative. */
        val sentence = key<String>("sentence", "word")
        val saySentence = key<String>("say_sentence", "sentence")
        val tapSentence = key<String>("tap_sentence", "sentence")
        val sayAnything = key("say_anything")
        val tapAnything = key("tap_anything")
        val progress = key<Number, Number>("progress", "take", "takes")
        val almostDone = key("almost_done")
        val nothingHeard = key("nothing_heard")
        val tooLong = key<String>("too_long", "phrase")
        val againWord = key<String>("again_word", "word")
        val againSentence = key<String>("again_sentence", "sentence")
        val againAnything = key("again_anything")
        val soundedLike = key<String, String>("sounded_like", "phrase", "again")

        /** Teaching from where you stand: said aloud, after a take with no speech in it, before it is asked for once more. */
        val nothingHeardAway = key("nothing_heard_away")

        /** Teaching from where you stand: said aloud when the last take is in. */
        val allDone = key("all_done")

        /**
         * What was learnt, at the top of the teach page (app/.../ui/TeachWake.kt, `taughtSummary`): [taught] with the
         * takes it caught and the [spellings] it also listens for; [taughtBefore] for a voice taught before the wider
         * search, which is not listened with.
         */
        val taught = key<Number, Number, Number>("taught", "caught", "takes", "spellings")
        val taughtBefore = key("taught_before")
    }

    /**
     * The Routines screen's descriptions of triggers and steps (`RoutineText`, core/.../Routines.kt): shown, never
     * said. Built in core, where Android resources are not available, like [Teach]. [time] is a clock on screen
     * (`ClockFormat.clock`); [days] is [everyDay], [weekdays], [weekends], [never] or the days' short names (the
     * pack's locale, `ClockFormat.weekday`) joined by spaces; [event] is [sunrise] or [sunset]. A target is a light's
     * name, [thisRoom], or [Lights.labelAll] and [Lights.labelExcept] as the lights tool says them.
     */
    object RoutineScreen : ReplyGroup("routine_screen") {
        val everyDay = key("every_day")
        val weekdays = key("weekdays")
        val weekends = key("weekends")
        val never = key("never")
        val voiceOnly = key("voice_only")
        val atTime = key<String, String>("at_time", "days", "time")

        /** [trigger] is [atTime]; [time] is when the routine starts, early by its longest fade. */
        val startsEarly = key<String, String>("starts_early", "trigger", "time")
        val sunrise = key("sunrise")
        val sunset = key("sunset")
        val atSun = key<String>("at_sun", "event")
        val beforeSun = key<Number, String>("before_sun", "minutes", "event")
        val afterSun = key<Number, String>("after_sun", "minutes", "event")

        /** [sun] is [atSun], [beforeSun] or [afterSun] with a lower-case first letter. */
        val sunOnDays = key<String, String>("sun_on_days", "days", "sun")

        /** [unit] is the switch's name as the lights report it; [press] is [shortPress] … [anyInput]. */
        val wallSwitch = key<String, Number, String>("wall_switch", "unit", "button", "press")
        val shortPress = key("short_press")
        val hold = key("hold")
        val press = key("press")
        val letGo = key("let_go")
        val anyInput = key("any_input")
        val thisRoom = key("this_room")

        /** [from] is [currentLevel] or a [percent]; [to] is [off] or a [percent]. */
        val fade = key<String, String, String, Number>("fade", "target", "from", "to", "minutes")
        val currentLevel = key("current_level")
        val percent = key<Number>("percent", "percent")
        val on = key("on")
        val off = key("off")
        /** A label with the screen's clock; [Dnd.until] is the sentence said when the step runs, with a spoken time. */
        val dndUntil = key<String>("dnd_until", "time")
        val dndOff = key("dnd_off")

        /** [target] with a capital first letter; [settings] are [on] or [off], then a [percent] and a white, joined by ", ". */
        val lights = key<String, String>("lights", "target", "settings")
        val scene = key<String>("scene", "scene")

        /** [action] is the TV tool's action with spaces for its underscores ("volume up"), or empty. */
        val tv = key<String>("tv", "action")
    }

    /**
     * "Record a speech test" (app/.../voice/SpeechTestPrompts.kt): the kitchen commands the owner reads aloud, one at a
     * time, filled with the home's own names, and recorded on the tablet to compare the recognisers on a real voice
     * (docs/TESTING.md). Shown, never said. [room], [light], [group], [scene], [routine], [app] and [list] are names as
     * the home has them ("Kitchen", "Floor lamp", "Downstairs", "Movie night", "Good morning", "Netflix",
     * "shopping list").
     */
    object SpeechTest : ReplyGroup("speech_test") {
        val roomOn = key<String>("room_on", "room")
        val roomOff = key<String>("room_off", "room")
        val roomDim = key<String>("room_dim", "room")
        val roomBrighter = key<String>("room_brighter", "room")
        val lightOn = key<String>("light_on", "light")
        val lightOff = key<String>("light_off", "light")
        val lightWarmer = key<String>("light_warmer", "light")
        val lightColour = key<String>("light_colour", "light")
        val groupOn = key<String>("group_on", "group")
        val groupOff = key<String>("group_off", "group")
        val scene = key<String>("scene", "scene")
        val sceneSet = key<String>("scene_set", "scene")
        val routine = key<String>("routine", "routine")
        val appOpen = key<String>("app_open", "app")
        val appPutOn = key<String>("app_put_on", "app")
        val appOpening = key<String>("app_opening", "app")
        val listAdd = key<String>("list_add", "list")
        val listRead = key<String>("list_read", "list")
        /** The list when the home has none named: the commands still make sense. */
        val defaultList = key("default_list")

        /** Commands without a name in them, in the order they are asked for. */
        val fixed = listOf(
            key("timer"), key("named_timer"), key("timer_left"), key("timer_cancel"), key("alarm"), key("time"),
            key("weather"), key("pause"), key("play"), key("volume"), key("mute"), key("all_off"), key("lights_on"),
            key("brighter"), key("good_night"), key("convert"),
        )
    }

    /** Every group, for the tests. */
    val groups: List<ReplyGroup> = listOf(
        Common, Tool, Lists, Lights, Scene, Tv, TvApp, TvSearch, Watch, Status, Duration, Timer, Days, When, Alarm, Reminder, ShoppingLists,
        Weather, News, Time, Dnd, Routine, Ring, Kitchen, Assistant, Planner, Lookup, Voice, Settings, SavedRoutines, Shown,
        Driver, Teach, RoutineScreen, SpeechTest,
    )
}
