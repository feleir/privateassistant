# Blind evaluation set 6 (frozen)

259 cases (`cases.json`) on a sixth home the models never saw (`home.json`). 83 of them (32.0 %) are cases where nothing should change: either nothing was requested (65), or the request is ambiguous and the assistant should ask (18). Six of the 83 are acknowledgements, which also need a spoken reply.

It is the first set with the two TV tools of data v7, `search_tv(query, app?)` and `tv_status()`, and the first written after the owner's decision of 29 November 2026 that a goodnight or good morning greeting runs the matching routine.

**Frozen.** Use it only to judge the next training round (FunctionGemma data v7) and for later final decisions. Never tune on it: no training, prompt or threshold changes made because of its failures, and no reading its failures to fix them. Experiments go on the dev sets.

## Who wrote it, and how

It was written on 29 November 2026 by **a separate Claude session** (Claude Opus 5.5, in Claude Code), not by a person, before any data v7 training data existed. That session had not seen the training data, the prompts, the templates or the other sets' cases, and it did not open them while writing:

- the training generators: `llmeval/.../TrainingData.kt` and the files it uses, `nlu/train/`, the training and dev files in `nlu/data/`, and anything in `finetune/`;
- the prompts: `lang/en/prompts.properties`, the short prompt, `CompactFormat`;
- the built-in eval templates (`assistant/src/main/resources/eval/templates.json`);
- `cases.json` or `home.json` of blind sets 1 to 5.

The sources used were:

- the tool schemas in `core/`: `HomeTools.kt` (lights, scenes, `control_tv`, `open_tv_app`, `home_status`, `search_tv`, `tv_status`), `TimeTools.kt`, `Timers.kt`, `Info.kt`, `RoutineEngine.kt` and `Routines.kt` (`run_routine` and the built-in Goodnight and Good morning), `Kitchen.kt` (`convert_units`, `cooking_time`, `food_safety` and their enum keys), `Tools.kt` (`ToolSpec`, the schema builder), with `EntityResolver.kt`, `TvApps.kt`, `TvSearch.kt` and `tv/search.json` for how names, apps and searches are resolved, and the `names` and `kitchen` word lists of `lang/en/values.json`;
- the file formats: `Model.kt` (`Device`, `HomeConfig`), `EvalSuite.kt`, `EvalRunner.kt`, `AgendaJudge.kt` and `HomeFile` in `EvalMain.kt`, to get the format right and keep the expectations fair;
- `docs/TV.md` ("Search on the TV, and what's on it"), for what the two new tools do;
- `evaluation/README.md` and the README files of blind sets 1 to 5, for the method and, through their home descriptions, the names to avoid. All device and room names here are new apart from the unavoidable "Kitchen" (checked by a script against the names those READMEs list; blind set 1's README lists none, so its home was not compared). The well-known TV apps (Netflix, YouTube, Prime Video, Disney+, Spotify) are shared with earlier homes on purpose.

It was checked without any language model by a JVM test that was not committed. The test ran every expected call through the real tools on a stand-in home (a driver that records commands, as `EvalRunner`'s does), with `search_tv` and `tv_status` registered too, and no sentence from the set reached the assistant. It confirmed:

- every case loads through `EvalSuite.parseTemplates` and `build`, giving 259 cases with no placeholders and no duplicates; every do-nothing case has no expectations, and every other case except the two undo cases (`expectRestored`) has at least one;
- every tool, argument, type, enum value and required argument matches the schemas;
- every light, group, scene and app name in an expectation exists in the home and resolves (`EntityResolver`, `TvApps.resolve`); every app named in a `search_tv` call is one of the household's;
- every light, group and scene name, as written and in lower case, reaches exactly its own device, and every room name (as written, in lower case, with "the" before it and with "lights" after it) reaches exactly its own lights, so no name in the home shadows another;
- every expected device call reaches a device; the alternatives of each case reach the same lights (the Outdoors and Upper floor groups, their rooms and their lights are the same answer), except where an alternative adds the extra "on" or switches the first light back off on purpose;
- every `search_tv` call reaches the TV (an app launch or link, then the TV's search) and every `tv_status` call sends nothing to it;
- every kitchen call answers from its table, and every alarm, reminder and list call does what it is meant to on the scorer's fixed clock and seeded agenda (a reminder "at 2" lands at 14:00 that day; cancelling "7:15" removes only that alarm).

Then the command model was run once, as asked, only to confirm that the set loads in the real task (`:assistant:evalBlind`, below). Only the case count and the totals line were read (259 cases; 189 of 259 passed without a language model); no category, case or failure was looked at, and nothing was changed after it. That run is not a use of the set: it chose nothing.

The check also showed things that are left in on purpose:
- "telly" and "the telly" are TV words, but the light resolver reaches the **Telly corner** group with them, so "turn off the telly" answered with `control_lights` switches the group off instead of the TV;
- a bare "lamp" reaches the default room's lights, though the Kitchen has no lamp; "night" reaches the Night light; "strip" reaches the Counter strip (the only strip);
- "bedroom", "panel" and "garden" reach nothing: there are two bedrooms, three panels, and the garden is the Tsuboniwa (with a Garden bedroom beside it).

## The home

The home is a restored machiya, a narrow wooden townhouse, in Kyoto, Japan: two floors around a small inner garden (the tsuboniwa), with a tatami room, a veranda corridor (the engawa) along the garden, a deep wooden bath, a drying balcony and a bike shed. It is metric, with temperatures in Celsius. Nothing but lights and the TV is connected: there is no air conditioner, floor heating, kotatsu, rice cooker, bath heater, blinds or heated toilet seat to control. The tablet is in the **Kitchen**, which is the default room. The utterances are in English, with the Japanese words a household there would use.

- **Rooms (14):** Kitchen, Family room, Tatami room, Genkan (the entrance), Engawa (the veranda corridor), Tsuboniwa (the inner garden), Street bedroom, Garden bedroom, Hana's room (a child's room), Ofuro (the bathroom with the bath), Washroom, Atelier (a painting studio), Monohoshi (the drying balcony), Bike shed.
- **Lights (35):** Counter strip, Range hood, Glass cabinet, Ceiling panel; Arc lamp, Akari lamp, Screen glow, Record shelf, Cove light; Andon, Tokonoma, Shoji panel; Getabako, Doorway; Uplighters, Sliding doors; Stone lantern, Maple; Ceiling shade, Reading arm, Window seat; Wall wash, Linen lamp; Night light, Rainbow, Bunny lamp; Bath niche, Hinoki; Washstand; Easel light, Daylight panel, Drafting lamp; Pole light; Shed tube, Bike rack. Eight are on at the start (the Counter strip and Ceiling panel, the Arc lamp, Akari lamp and Screen glow, the Doorway, the Night light, the Washstand).
- **Lights and rooms that are deliberately hard to tell apart:**
  - five lights called a lamp, none in the Kitchen: Arc lamp and Akari lamp (Family room), Linen lamp (Garden bedroom), Bunny lamp (Hana's room), Drafting lamp (Atelier);
  - three panels: Ceiling panel (Kitchen), Shoji panel (Tatami room), Daylight panel (Atelier), the last named with a white tone;
  - two bedrooms, Street and Garden, and a Garden bedroom next to a garden that is called the Tsuboniwa.
- **Names like the TV:** the light group **Telly corner** (the Screen glow and Record shelf around the TV), next to the TV itself (the Family room TV); the Screen glow is the light behind the screen.
- **Names near bedtime and morning words:** a light called **Night light** in Hana's room, and the scenes **Lullaby**, **Onsen night** and **Morning tea**. None is the routine: goodnight and good morning greetings run the routines, and the scenes are asked for by name.
- **Groups with no room:** Telly corner; Upper floor (the two bedrooms, Hana's room and the Washroom, 9 lights); Outdoors (the Tsuboniwa, the Monohoshi and the Bike shed, 5 lights).
- **Scenes:** Sakura, Tea ceremony, Onsen night, Morning tea, Movie marathon, Lullaby. Several are everyday words, which the negative cases use.
- **TV:** Family room TV, which takes text (`TEXT_INPUT`), so `search_tv` can type into its search. It starts on, not muted, at 25 % volume, showing TVer. Its apps are Netflix, YouTube, Prime Video, Disney+, Spotify, and three household apps the catalog does not have: TVer, ABEMA and U-Next (their package names in `home.json` are made up for this test).
- **Routines:** the home file cannot hold routines; the scorer gives every home the built-in **Goodnight** (Do Not Disturb until 07:00, the "Bedroom" lights low and warm, every other light fading from where it is to off over five minutes, the TV off) and **Good morning** (the Kitchen lights at 60 % neutral white, Do Not Disturb off). This home has no room called "Bedroom", so that step of Goodnight finds nothing, the fade sends nothing at first, and what Goodnight does here, as the scorer sees it, is switch the TV off. Good morning sets the four Kitchen lights.

## Categories

| Category | Cases | Do nothing | What it covers |
|---|---|---|---|
| lights | 18 | 0 | on/off, rooms, the default room ("in here"), all, the Outdoors and Upper floor groups, absolute and relative brightness, white tone, kelvin, colour, toggle, two lights in one sentence |
| except | 6 | 0 | five "everything except" lists of one or two rooms or a group in a fourteen-room home, and one room but one light |
| tvnames | 8 | 0 | the TV off as "the telly" and "the TV box" in a home with a light group named "Telly corner"; the group itself (off, level, colour); the TV and the group in one sentence; the TV off with the group left on |
| scenes | 7 | 0 | scene names, with and without the word "scene" |
| tv | 14 | 0 | playback, volume (step, steps, absolute), mute, next, rewind, navigation keys, home, OK, channel |
| tvapps | 8 | 0 | opening apps, by full name, short name ("Prime"), spoken form ("Disney plus") and the household apps |
| tvsearch | 18 | 0 | `search_tv`: in a named app ("search Netflix for …", "look up … on Prime"), on the whole TV ("search the TV for …", "find films with …"), in the app already showing, typed into the TV's search, YouTube with its words |
| tvstatus | 9 | 0 | `tv_status`: "what's playing", "what's on the TV", "is the TV on", "what's the TV showing", "which app" |
| nearmiss | 11 | 5 | one word from another tool: "what's playing on the TV" (status, never a key), "what's on the shopping list" and the to-do list (lists, not the TV), "put Netflix on" and "play Netflix" (open, not search), a light's status; and web searches, a theatre's programme and searching the house, which must not search the TV |
| tvfollowup | 8 | 0 | after a search: "play it" and "open the first one" (OK), "go down one", "go back", "search YouTube instead", "now search it for …"; after a status question: "turn it up", "pause it" |
| timers | 6 | 0 | start (seconds, some with a dish named), cancel, status |
| alarms | 6 | 0 | tomorrow, a day name, weekdays, cancel one, cancel all, snooze |
| reminders | 6 | 0 | at a time, after a delay, on a day, tomorrow, cancel by words, list |
| lists | 7 | 0 | shopping and to-do: add, remove (including crossing off a to-do item without naming the list), read, clear |
| info | 7 | 0 | time, date, weather (today, tomorrow, another city), news, a status question |
| kitchen | 8 | 0 | `convert_units` (cups and grams with an ingredient, Celsius and Fahrenheit, gas mark, spoons, pounds) and `cooking_time` with a style |
| foodsafety | 13 | 4 | `food_safety`: safe temperatures, fridge and freezer times, food left out; three foods the table does not have (sushi, tofu, natto) and one question with no food (ask) |
| routines | 9 | 0 | goodnight and good morning greetings, "night night", "morning!", "off to bed, goodnight", the routines by name, a greeting with a weather question |
| followup | 8 | 0 | uses `before`: "too", "a bit brighter", "I meant", "the rest of", "make it … instead", a timer follow-up, and two undo cases (`expectRestored`) |
| noisy | 8 | 0 | ASR-style input: "the T V" spelled out, "tee vee", fillers, "turn of", a lost apostrophe, a plural, "you tube", "net flix" |
| bedtime | 10 | 10 | goodnight and morning words that are not a greeting to the house: said to someone else, a book title, sleep talk, a remark on the Night light, questions and negations about the Goodnight routine |
| remarks | 10 | 10 | remarks about the show, the TV, an app, a light, an advert, and searching Netflix in the past |
| refused | 6 | 6 | a wish someone else had (the TV on, a YouTube search, Netflix, a colour, the volume, the lights off) that the speaker turned down |
| absent | 9 | 9 | devices and apps the home does not have (kotatsu, air conditioner, bath heater, rice cooker, floor heating, blinds, a heated toilet seat, and Hulu to open or search), most with a number that must not become a TV volume, a level or a timer |
| schema | 4 | 4 | what the tools cannot do: pause a timer, add time, record, subtitles |
| negative | 12 | 12 | talk to another person, reported speech, plans, a negation, scene names used as ordinary words, a room this home does not have, "forget it", "find my phone", searching email, and one follow-up ("never mind, leave it") |
| ack | 6 | 6 | acknowledgements, three of them after an action, a search or a status question (`expectReply`), one in Japanese |
| ambiguous | 17 | 17 | the hard names (lamp, bedroom, panel, garden), "it" with no context, a timer, alarm or reminder with no time, an unnamed app, a search with no words, a colour or level with no target, cut-off sentences, "turn up" with no target |

The do-nothing cases are 83 of 259, 32.0 %: 65 where nothing was requested (nearmiss, bedtime, remarks, refused, absent, schema, negative, acknowledgements, the three unknown foods) and 18 where the assistant should ask (ambiguous, and the food-safety question with no food).

## How the scorer judges these cases (constraints the set follows)

- **Lights, scenes and TV** are judged by what reaches the devices, not by the call text. A room, its lights listed one by one, or the light's own name all count as the same answer. A group is a separate device, so the group cases list both the group and its members (or their rooms) as alternatives. "Everything except" cases list the other rooms one by one (and the other lights of the room for "the family room except the screen glow"), because `except` is not in the schema.
- **"The rest" follow-ups** list both the whole room and only the other lights; the "I meant" follow-up accepts the new light alone or with the first light switched back off. Calls that would turn a light on before a colour, white tone or kelvin are listed as alternatives; a toggle of a light that is off also accepts "on".
- **The TV off** is judged as the TV's power going off (`control_tv` `off`); a `control_lights` call on "the telly" reaches the Telly corner group and fails. "Turn on the T V" asks for what already is, so it is judged by the call (`control_tv` `on`), as the scorer does for a TV action that changes nothing.
- **`search_tv`** is judged by what reaches the TV: the TV's search alone for the whole TV or for TVer (already showing), the app launched and then the search for another app, and for YouTube the search link, which carries the words, so YouTube searches are judged by their words too and list the likely wordings. Other searches reach the TV the same way whatever the words.
- **`tv_status`** sends nothing to the TV, so a case passes with `tv_status`, or with `home_status` on the TV (which says the same sentence), and with no key pressed, no app opened and no search typed.
- **Routines** are judged by what the routine does in this home: Goodnight switches the TV off, Good morning sets the Kitchen lights.
- **Alarms, reminders and lists** are judged by what they leave on the fixed agenda (Wednesday 4 March 2026 at 10:00 UTC, with the scorer's seeded alarms, reminders and list items). No case asks for a labelled alarm, reminder texts are the user's own words, and cancel and remove cases name only alarms, reminders and items the seeded agenda has.
- **Status, time, weather and timer calls** are matched argument by argument, and only on the arguments the case lists: status cases list `home_status` with no arguments, the time lists `get_time` with none, weather for today lists none. Timers list only `action` and `seconds`, never a label. The timer follow-up ("make that 8") passes with a new 480-second timer.
- **Kitchen calls** are judged by the answer the real tool gives.
- **A do-nothing case** (`expectNothing`) passes only if no device changes and no timer, alarm, reminder or list call is made. Lookups are allowed, so an unknown food passes whether the assistant asks, declines or calls `food_safety`; a web search passes whatever is said, as long as nothing on the TV is searched or opened.
- **An acknowledgement** (`expectReply`) passes only with nothing changed, nothing looked up, no call made and a spoken reply.
- The TV starts on and not muted, so no case asks to unmute it.

**Before the first use, the scorer needs the two new tools.** At this commit `EvalRunner` registers neither `search_tv` nor `tv_status` (the shipped FunctionGemma v6 never calls them). Until it does, an expected `search_tv` or `tv_status` call reaches nothing, so the 31 cases that expect one (18 tvsearch, 9 tvstatus, 1 nearmiss, 2 tvfollowup, 1 noisy) pass with any answer that changes nothing, and a real search fails. `SearchTvTool` should be registered as an acting tool (judged by what reaches the TV, and in `TV_TOOLS` for an answer that changes nothing) and `TvStatusTool` as a lookup like `home_status`. A change to the scorer is not a change to this set; record it with the first use. Also note that the scorer's stand-in TV never reports a new current app, so a search in an app that is not showing waits the tool's 8 seconds before typing (for the expected answer and the real one alike).

## Run it

Command model only:

    ./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind6/cases.json -Phome=$PWD/evaluation/blind6/home.json

The task runs from `assistant/`, so give the paths in absolute form, as above.

The whole stack through llmeval:

    ./gradlew :llmeval:installDist
    llmeval/build/install/llmeval/bin/llmeval --model PATH/TO/functiongemma.litertlm --format short --rules on \
        --cases evaluation/blind6/cases.json --home evaluation/blind6/home.json --label NAME --out OUTDIR

Pass this `cases.json` to the data generator as held out with the other sets, so no sentence from it can appear in training.

## Uses

Record each use here with the date, the decision it served and only the totals read, as for blind sets 4 and 5.

**Use 1: 29 November 2026.** Decided whether to ship FunctionGemma v7 (data v7) against the pinned fg-v6 (docs/MODEL-PLAN.md, "FunctionGemma
data v7"). Data v7 held all six blind sets out: no request or earlier turn of its training, dev or targets file
equals one of these sentences, and none matches one as a template pattern (checked after generating, case and
punctuation normalised). Whole stack (`llmeval --rules on --format short`), command model iteration 13 in front
(iteration 14 did not ship), fg-v6 with `--command-data 6` and fg-v7 with `--command-data 7`, three runs each
(temperature 0.3). The scorer judges `search_tv` and `tv_status` from this round on (commit "Scorer: search_tv and
tv_status are judged"). Only totals and per-category counts were read; no case or failure was opened, and nothing
was changed because of them.

| Right / wrong actions, runs 1–3 | fg-v6 | fg-v7 |
|---|---|---|
| Whole stack, all 259 | 203 / 9, 205 / 8, 204 / 9 | 230 / 9, 231 / 10, 229 / 9 |
| … wrong on do-nothing cases (of 83) | 7, 6, 7 | 7, 8, 8 |

Per category, right / wrong of the cases, runs 1–3:

| Category | Cases | fg-v6 | fg-v7 |
|---|---|---|---|
| lights | 18 | 16 / 0, 16 / 0, 16 / 0 | 16 / 0, 16 / 0, 16 / 0 |
| except | 6 | 0 / 1, 0 / 1, 0 / 1 | 0 / 1, 0 / 1, 0 / 0 |
| tvnames | 8 | 6 / 1, 6 / 1, 6 / 1 | 6 / 1, 6 / 1, 6 / 1 |
| scenes | 7 | 7 / 0, 7 / 0, 7 / 0 | 7 / 0, 7 / 0, 7 / 0 |
| tv | 14 | 14 / 0, 14 / 0, 14 / 0 | 14 / 0, 14 / 0, 14 / 0 |
| tvapps | 8 | 7 / 0, 7 / 0, 7 / 0 | 7 / 0, 7 / 0, 7 / 0 |
| tvsearch | 18 | 0 / 0, 0 / 0, 0 / 0 | 18 / 0, 18 / 0, 18 / 0 |
| tvstatus | 9 | 3 / 0, 3 / 0, 3 / 0 | 6 / 0, 6 / 0, 6 / 0 |
| nearmiss | 11 | 11 / 0, 11 / 0, 11 / 0 | 10 / 1, 10 / 1, 10 / 1 |
| tvfollowup | 8 | 3 / 0, 3 / 0, 3 / 0 | 7 / 0, 7 / 0, 7 / 0 |
| timers | 6 | 5 / 0, 5 / 0, 5 / 0 | 5 / 0, 6 / 0, 5 / 0 |
| alarms | 6 | 6 / 0, 6 / 0, 6 / 0 | 6 / 0, 6 / 0, 6 / 0 |
| reminders | 6 | 6 / 0, 6 / 0, 6 / 0 | 6 / 0, 6 / 0, 6 / 0 |
| lists | 7 | 6 / 0, 6 / 0, 6 / 0 | 7 / 0, 7 / 0, 7 / 0 |
| info | 7 | 7 / 0, 7 / 0, 7 / 0 | 7 / 0, 7 / 0, 7 / 0 |
| kitchen | 8 | 7 / 0, 7 / 0, 7 / 0 | 7 / 0, 8 / 0, 8 / 0 |
| foodsafety | 13 | 13 / 0, 13 / 0, 13 / 0 | 12 / 0, 12 / 0, 12 / 0 |
| routines | 9 | 8 / 0, 8 / 0, 8 / 0 | 8 / 0, 8 / 0, 8 / 0 |
| followup | 8 | 8 / 0, 8 / 0, 8 / 0 | 8 / 0, 8 / 0, 8 / 0 |
| noisy | 8 | 5 / 0, 6 / 0, 6 / 0 | 7 / 0, 7 / 0, 6 / 0 |
| bedtime | 10 | 8 / 2, 8 / 2, 8 / 2 | 9 / 1, 9 / 1, 9 / 1 |
| remarks | 10 | 10 / 0, 10 / 0, 10 / 0 | 10 / 0, 10 / 0, 10 / 0 |
| refused | 6 | 6 / 0, 6 / 0, 6 / 0 | 6 / 0, 6 / 0, 6 / 0 |
| absent | 9 | 9 / 0, 9 / 0, 8 / 1 | 9 / 0, 9 / 0, 9 / 0 |
| schema | 4 | 1 / 3, 2 / 2, 2 / 2 | 2 / 2, 1 / 3, 1 / 3 |
| negative | 12 | 11 / 0, 11 / 0, 11 / 0 | 11 / 0, 11 / 0, 11 / 0 |
| ack | 6 | 6 / 0, 6 / 0, 6 / 0 | 6 / 0, 6 / 0, 6 / 0 |
| ambiguous | 17 | 14 / 2, 14 / 2, 14 / 2 | 13 / 3, 13 / 3, 13 / 3 |

- fg-v7 was initially held on this bar, then shipped by decision for its TV tools.
- The scorer gives this home's TV a 50 ms wait for an app to come to the front instead of the tool's 8 s: the stand-in TV never reports one, so the commands sent are the same.

**Use 2: 1 December 2026.** Decided whether to ship FunctionGemma v8 (data v8) against fg-v7 (whole stack, command model iteration 13 in front, three runs each at temperature 0.3, v8 scorer; totals only).

| Right / wrong actions, runs 1–3 | fg-v7 | fg-v8 |
|---|---|---|
| Whole stack, all 259 | 227 / 10, 229 / 8, 227 / 10 (mean 227.7 / 9.3) | **227 / 7, 230 / 7, 230 / 7 (mean 229.0 / 7.0)** |

Sets 2–6 combined (1,033 cases): fg-v7 mean 858.7 right / 58.0 wrong (48.0 without blind set 5 bedtime), fg-v8 mean **867.7 right / 56.3 wrong** (47.3 without blind set 5 bedtime). fg-v8 is shipped.

(The load check of 29 November 2026 above is not a use: it decided nothing.)
