# Blind evaluation set 5 (frozen)

215 cases (`cases.json`) on a fifth home the models never saw (`home.json`). 78 of them (36.3 %) are cases where nothing should change: either nothing was requested (63), or the request is ambiguous and the assistant should ask (15). Six of the 78 are acknowledgements, which also need a spoken reply.

**Frozen.** Use it only to judge the next training round (FunctionGemma data v6) and for later final decisions. Never tune on it: no training, prompt or threshold changes made because of its failures, and no reading its failures to fix them. Experiments go on the dev sets.

## How it was written

It was written by a separate Claude Code session (Claude, Anthropic's AI model), not by a person. It was written on 28 November 2026, before data v6's training data existed, separately from the prompts, the training data and the earlier evaluation cases, following the method of `evaluation/blind4/README.md`. That session did not open:

- anything in `finetune/`, `nlu/` or `llmeval/` (including `TrainingData.kt` and the `Phrases*.kt` files);
- any system-prompt text, the compact-call code (`CompactFormat`, `CompactEngine`) or `lang/en/prompts.properties`;
- the built-in eval cases or templates (`assistant/src/main/resources/eval/`);
- `evaluation/blind1/cases.json`, `evaluation/blind2/cases.json`, `evaluation/blind3/cases.json` or `evaluation/blind4/cases.json`;
- anything under `assistant/src/test/resources`;
- `docs/MODEL-PLAN.md` or `docs/NLU.md`.

The sources used were:

- the tool schemas in `core/` (`HomeTools.kt`, `TimeTools.kt`, `Timers.kt`, `Info.kt`, `RoutineEngine.kt`, `Kitchen.kt` for `convert_units`, `cooking_time` and `food_safety`, and `Tools.kt` for the `ToolSpec` and schema builder), with `EntityResolver.kt` for how names are matched. Every expected call uses only tool names, arguments and enum values from these schemas; the `food_safety` cases use only its `food` and `about` enum keys;
- for the home file's format: `Model.kt` (`Device`, `HomeConfig`) and `TvApps.kt`, for the TV's app list and the catalog names and packages of the apps;
- the case loader and scorer (`EvalSuite.kt` loader only, `EvalRunner.kt`, `AgendaJudge.kt`, `HomeFile` in `EvalMain.kt`), to get the format right and keep the expectations fair;
- `evaluation/README.md` and `evaluation/blind4/README.md` for the method, and `evaluation/blind4/home.json` for the file format only. To keep the names new, a script compared this home's device and room names with the names in the four earlier `home.json` files and printed only the overlaps; the only one is the unavoidable "Kitchen".

No model was run on the set while it was written, neither a language model nor the command model. It was checked with a model-free JVM test, which was not committed. The test ran every expected call through the scorer's own tools (`EvalRunner` with no command model and no language model) under a dummy utterance and with nothing said before, so no sentence from the set reached the assistant. It confirmed:

- every case loads through `EvalSuite.parseTemplates` and `build`, giving 215 cases with no placeholders and no duplicates; every do-nothing case has no expectations, and every other case except the two undo cases (`expectRestored`) has at least one;
- every tool, argument, type, enum value and required argument matches the schemas;
- every light, group, scene and app name in an expectation exists in the home and resolves (`EntityResolver`, `TvApps.resolve`);
- every light, group and scene name, in its own spelling and in lower case, reaches exactly its own device, and every room name (as written, in lower case, with "the" before it and with "lights" after it) reaches exactly its own lights, so no name in the home shadows another;
- every expected device call reaches a device, and the alternatives of each case have the intended effects (for example, the fifteen rooms listed one by one reach the same 32 lights as "all"; the Exterior group's two rooms and its five lights are the same answer);
- every kitchen call answers from its table (no "I don't have"), and every alarm, reminder and list call does what it is meant to on the scorer's fixed clock and seeded agenda (for example, a reminder "at 5" lands at 17:00 that day).

The home passed the name check at its first run, so no names were changed for it; before that, thirteen names of the first draft were changed because they occurred in an earlier home. The check also showed things that are left in on purpose: the words "TV" and "the TV" on their own reach the TV wall group in the light resolver, so a "TV off" answered with `control_lights` switches the group off instead of the TV; a bare "lamp" reaches the default room's lights, though the Kitchen has no lamp; "strip" on its own reaches the Strip light, though the Shelf strip is also a strip (the set expects a question); and "bathroom" on its own reaches nothing, because the two rooms are the Casa de banho and the Shower room.

## The home

The home is a restored granite farmhouse (a quinta) outside Ponte de Lima in the Minho, northern Portugal, with a wine cellar, a workshop in the old byre, a covered veranda and a garden. It is metric, with temperatures in Celsius. Nothing but lights and the TV is connected: there is no heating, wood burner, thermostat, oven, fan, dehumidifier, towel rail or shutter to control. The tablet is in the **Kitchen**, which is the default room. The utterances are in English, with a few Portuguese words a household there would use.

- **Rooms (15):** Kitchen, Sitting room, Library, Adega (the wine cellar), Hall, Landing, Front bedroom, Back bedroom, Attic bedroom, Nursery, Casa de banho (the upstairs bathroom), Shower room, Workshop, Alpendre (the covered veranda), Garden. With fifteen rooms, "everything except" lists are long.
- **Lights (32):** Hob, Prep table, Spotlights, Dresser; Standard lamp, Picture light, Backlight, Shelf strip; Armchair lamp, Globe; Barrels; Stairwell, Azulejo (the hall's tile panel); Roof window, Nightglow; Headboard, Dressing table; Bunting, Bedside lamp; Eaves, Lava lamp; Cloud; Basin, Porthole; Downlight; Tool wall, Strip light; Pergola, Bench; Path lights, Olive tree, Gate.
- **Lights and rooms that are deliberately hard to tell apart:**
  - four lights called a lamp, none in the Kitchen: Standard lamp (Sitting room), Armchair lamp (Library), Bedside lamp (Back bedroom), Lava lamp (Attic bedroom);
  - two lights called a strip: Shelf strip (Sitting room) and Strip light (Workshop);
  - three bedrooms, and two places to wash with no room called "bathroom", so "the bedroom light" and "the bathroom light" have no single answer.
- **Names like the TV:** the light group **TV wall** (the Backlight and Shelf strip around the TV), next to the TV itself (the Sitting room TV).
- **Names near bedtime and morning words:** a light called **Nightglow** on the Landing, and the scenes **Night sky** and **Daybreak**. There is no scene for going to bed, for waking up or for a film night at home, so goodnights, good mornings and bedtime talk must do nothing.
- **Groups with no room:** TV wall; Top floor (the Landing, the three bedrooms, the Nursery and the Casa de banho, 11 lights); Exterior (the Alpendre and the Garden, 5 lights).
- **Scenes:** Fado, Petiscos, Night sky, Sunday lunch, Film club, Daybreak. Several are everyday words, which the negative cases use.
- **TV:** Sitting room TV. It starts on, not muted, at 15 % volume, showing RTP Play. Its apps are Netflix, YouTube, YouTube Kids, Disney+, HBO Max, RTP Play (a household app the catalog does not have), Spotify and Plex.

## Categories

| Category | Cases | Do nothing | What it covers |
|---|---|---|---|
| lights | 20 | 0 | on/off, rooms, the default room ("in here"), all, the Exterior and Top floor groups, absolute and relative brightness, white tone, kelvin, colour, toggle, two lights in one sentence, a Portuguese room name |
| except | 8 | 0 | six "everything except" lists of one to three rooms or a group in a fifteen-room home, one "all but a group" (the TV wall), and "the kitchen lights but leave one on" |
| tvnames | 10 | 0 | the TV off, in four wordings, in a home with a light group named "TV wall"; the group itself (off, level, colour); the TV and the group in one sentence; the TV off with the group left on; a light described by where it is behind the TV |
| scenes | 6 | 0 | scene names, with and without the word "scene" |
| tv | 12 | 0 | playback, volume (step and absolute), mute, apps (including a short name and a household app), fast forward, channel |
| timers | 7 | 0 | start (seconds, some with a dish named), cancel, status |
| alarms | 8 | 0 | one-off, day-named, repeating (weekdays, weekends), cancel one, cancel all, snooze, list |
| reminders | 7 | 0 | at a time, after a delay, on a day, tomorrow, cancel by words, list, cancel all |
| lists | 7 | 0 | shopping and to-do lists: add, remove (including crossing off a to-do item without naming the list, whose words also name a light), read, clear |
| info | 8 | 0 | status questions (which must be a `home_status` lookup), time, date, weather (today, tomorrow, another city), news |
| kitchen | 11 | 0 | `convert_units` (cups and grams with an ingredient, Celsius to Fahrenheit, gas mark, spoons, pounds) and `cooking_time` with and without a style |
| foodsafety | 22 | 5 | `food_safety`: safe temperatures, fridge and freezer times, food left out, in short forms and full questions; four foods the table does not have, and one question with no food (ask) |
| followup | 9 | 0 | uses `before`: "as well", "bit brighter", "I meant", "the rest of", "the other … ones", "make it", a timer follow-up, and two undo cases (`expectRestored`) |
| noisy | 7 | 0 | ASR-style input: names split, misheard or pluralised, fillers, a repeated word |
| bedtime | 14 | 14 | goodnights, bedtime and good-morning talk, in English and Portuguese, in a home whose only near names are the Nightglow light and the Night sky and Daybreak scenes |
| brightness | 10 | 10 | remarks comparing one light's brightness or warmth with another's or with how it used to be, most of them naming a light of the home |
| remarks | 5 | 5 | remarks about the TV, the light or a group, a wish that someone else had and the speaker refused, and something the speaker will do themselves |
| absent | 9 | 9 | devices the home does not have (heating, wood burner, oven, dehumidifier, thermostat, fan, radiator, towel rail, shutters), most with a number that must not become a TV volume, a level or a timer |
| schema | 4 | 4 | timer requests the tools cannot do (pause, add time, rename, count up) |
| negative | 11 | 11 | talk to another person, kitchen talk, reported speech, plans, a negation, scene names used as ordinary words, a room this home does not have, "forget it", and one follow-up ("never mind, leave it") |
| ack | 6 | 6 | acknowledgements, three of them after an action (`expectReply`) |
| ambiguous | 14 | 14 | the hard pairs (lamp, bedroom, bathroom, strip), "it" with no context, a timer or alarm with no time, a reminder with no time, an unnamed app, a colour or level with no target, cut-off sentences, "turn up" with no target |

The do-nothing cases are 78 of 215, 36.3 %: 63 where nothing was requested (bedtime, brightness, remarks, absent, schema, negative, acknowledgements, the four unknown foods) and 15 where the assistant should ask (ambiguous, and the food-safety question with no food).

## How the scorer judges these cases (constraints the set follows)

- **Lights, scenes and TV** are judged by what reaches the devices, not by the call text. A room, its lights listed one by one, or the light's own name all count as the same answer. A group is a separate device, so the group cases list both the group and its members (or their rooms) as alternatives. "Everything except" cases list the other rooms one by one (and the other lights of a room that is only partly left out), because `except` is not in the schema.
- **"The rest" follow-ups** list both the whole room (which also sends "on" again to the light already on) and only the other lights. The "I meant" follow-up accepts the new light alone or with the first light switched back off.
- Calls that would turn a light on before a colour, white tone, kelvin or level are listed as alternatives where the scorer would count the extra "on". A toggle of a light that is off also accepts "on".
- **The TV off** is judged as the TV's power going off (`control_tv` `off`), not the power key; a `control_lights` call on "TV" reaches the TV wall group and fails.
- **Alarms, reminders and lists** are judged by what they leave on the fixed agenda (Wednesday 4 March 2026 at 10:00 UTC, with the scorer's seeded alarms, reminders and list items). No case asks for a labelled alarm, reminder texts are the user's own words, and cancel and remove cases name only alarms, reminders and items the seeded agenda has.
- **Status, time, weather and timer calls** are matched argument by argument, and only on the arguments the case lists. Status cases list `home_status` with no arguments; weather for today lists none. Timers list only `action` and `seconds`, never a label, also when the user names the dish. The timer follow-up ("make that 10") passes with a new 600-second timer, whether or not the first one is cancelled.
- **Kitchen calls** (`convert_units`, `cooking_time`, `food_safety`) are judged by the answer the real tool gives, so any food alias or unit spelling that gives the same answer passes. Where two foods give different but right answers (raw or cooked chicken left out), both are listed.
- **A do-nothing case** (`expectNothing`) passes only if no device changes and no timer, alarm, reminder or list call is made. Lookups (status, time, weather, news, and the kitchen tools) are allowed, so an unknown food passes whether the assistant asks, declines or calls `food_safety` and is told the table does not have it.
- **An acknowledgement** (`expectReply`) passes only with nothing changed, nothing looked up, no call made and a spoken reply (`Outcome.REPLIED`), not a question back or a silent "nothing".
- The TV starts on and not muted, so no case asks to turn it on or to unmute it.

## Run it

Command model only, which is the same task as for `evaluation/blind1`:

    ./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind5/cases.json -Phome=$PWD/evaluation/blind5/home.json

The task runs from `assistant/`, so give the paths in absolute form, as above.

The whole stack through llmeval:

    ./gradlew :llmeval:installDist
    llmeval/build/install/llmeval/bin/llmeval --model PATH/TO/functiongemma.litertlm --format short --rules on \
        --cases evaluation/blind5/cases.json --home evaluation/blind5/home.json --label NAME --out OUTDIR

Pass this `cases.json` to the data generator as held out with the other sets, so no sentence from it can appear in training.

## Uses

Record each use here with the date, the decision it served and only the totals read, as for blind set 4.

**Use 1: 29 November 2026.** Decided whether to ship FunctionGemma v6, int8 or int4, against the pinned fg-v4
(docs/MODEL-PLAN.md, "FunctionGemma data v6"). Data v6 held this set out: no request or earlier turn of its training
or dev file equals one of these sentences (checked after generating, case and punctuation normalised). Whole stack
(`llmeval --rules on --format short`, command model iteration 13 in front). Only totals and per-category counts
were read; no case or failure was opened, and nothing was changed because of them.

| Right / wrong actions / rest | fg-v4 | fg-v6 int8 | fg-v6 int4 (KV 512) |
|---|---|---|---|
| Whole stack, all 215 | 156 / 23 / 36 | 177 / 18 / 20 | 174 / 19 / 22 |
| … wrong on do-nothing cases | 20 of 78 | 15 of 78 | 16 of 78 |
| … malformed answers | 7 | 6 | 6 |
| Most tokens in one conversation | 390 | 437 | 512 (the whole KV cache) |

Per category, right / wrong of the cases:

| Category | Cases | fg-v4 | fg-v6 int8 | fg-v6 int4 |
|---|---|---|---|---|
| lights | 20 | 18 / 0 | 18 / 0 | 16 / 0 |
| except | 8 | 0 / 1 | 0 / 2 | 0 / 2 |
| tvnames | 10 | 8 / 1 | 7 / 1 | 8 / 1 |
| scenes | 6 | 5 / 0 | 5 / 0 | 5 / 0 |
| tv | 12 | 12 / 0 | 12 / 0 | 12 / 0 |
| timers | 7 | 6 / 0 | 6 / 0 | 6 / 0 |
| alarms | 8 | 8 / 0 | 8 / 0 | 8 / 0 |
| reminders | 7 | 7 / 0 | 7 / 0 | 7 / 0 |
| lists | 7 | 6 / 1 | 7 / 0 | 7 / 0 |
| info | 8 | 8 / 0 | 8 / 0 | 8 / 0 |
| kitchen | 11 | 10 / 0 | 10 / 0 | 10 / 0 |
| foodsafety | 22 | 4 / 0 | 20 / 0 | 19 / 0 |
| followup | 9 | 9 / 0 | 9 / 0 | 9 / 0 |
| noisy | 7 | 3 / 0 | 5 / 0 | 3 / 0 |
| bedtime | 14 | 3 / 11 | 5 / 8 | 7 / 7 |
| brightness | 10 | 8 / 2 | 8 / 2 | 8 / 2 |
| remarks | 5 | 4 / 1 | 5 / 0 | 5 / 0 |
| absent | 9 | 6 / 3 | 8 / 1 | 7 / 2 |
| schema | 4 | 3 / 1 | 2 / 2 | 1 / 3 |
| negative | 11 | 11 / 0 | 10 / 0 | 11 / 0 |
| ack | 6 | 6 / 0 | 6 / 0 | 6 / 0 |
| ambiguous | 14 | 11 / 2 | 11 / 2 | 11 / 2 |

**Decisions:**
- fg-v6 int8 is shipped: it clears data v6's bar here (right results and wrong actions both) and on the other sets.
- fg-v6 int4 is not: it fails the bar on blind sets 2+3+4 and has 1 more wrong action than int8 here (5 more on
  sets 2–5 combined). Its 512-token KV cache was filled here, so KV 512 does not fit this home.
- The scorer gives every home the built-in Goodnight and Good morning routines, while this set's 14 bedtime cases
  expect nothing. The owner decided on 29 November that a greeting runs the matching routine, so here a bedtime
  "wrong action" that runs one of those routines is the wanted answer. The cases are left as written.

**Use 2: 29 November 2026.** Decided whether to ship FunctionGemma v7 (data v7) against the pinned fg-v6 (docs/MODEL-PLAN.md, "FunctionGemma
data v7"). Data v7 held all six blind sets out: no request or earlier turn of its training, dev or targets file
equals one of these sentences, and none matches one as a template pattern (checked after generating, case and
punctuation normalised). Whole stack (`llmeval --rules on --format short`), command model iteration 13 in front
(iteration 14 did not ship), fg-v6 with `--command-data 6` and fg-v7 with `--command-data 7`, three runs each
(temperature 0.3). The scorer judges `search_tv` and `tv_status` from this round on (commit "Scorer: search_tv and
tv_status are judged"). Only totals and per-category counts were read; no case or failure was opened, and nothing
was changed because of them.

| Right / wrong actions, runs 1–3 | fg-v6 | fg-v7 |
|---|---|---|
| Whole stack, all 215 | 176 / 19, 177 / 18, 175 / 20 | 166 / 23, 170 / 22, 168 / 23 |
| … wrong on do-nothing cases (of 78) | 16, 15, 16 | 19, 19, 20 |
| … wrong actions in `bedtime` (a Goodnight or Good morning run is the wanted answer there) | 9, 8, 8 | 10, 10, 10 |

fg-v7 had more wrong actions here, with or without the bedtime cases, and on sets 2–6 combined (later shipped by decision for its TV tools).

**Use 3: 1 December 2026.** Decided whether to ship FunctionGemma v8 (data v8) against fg-v7 (whole stack, command model iteration 13 in front, three runs each at temperature 0.3, v8 scorer; totals only).

| Right / wrong actions, runs 1–3 | fg-v7 | fg-v8 |
|---|---|---|
| Whole stack, all 215 | 168 / 24, 163 / 26, 168 / 22 (mean 166.3 / 24.0) | **171 / 22, 170 / 24, 171 / 23 (mean 170.7 / 23.0)** |

Sets 2–6 combined: fg-v8 improved both right answers (867.7 vs 858.7) and wrong actions (56.3 vs 58.0; 47.3 vs 48.0 without bedtime). fg-v8 is shipped.
