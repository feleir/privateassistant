# Blind evaluation set 4 (frozen)

208 cases (`cases.json`) on a fourth home the models never saw (`home.json`). 75 of them (36.1 %) are cases where nothing should change: either nothing was requested (58), or the request is ambiguous and the assistant should ask (17). Five of the 75 are acknowledgements, which also need a spoken reply.

**Frozen.** Use it only to judge the next training round (command model iteration 13 and FunctionGemma data v5) and for later final decisions. Never tune on it: no training, prompt or threshold changes made because of its failures, and no reading its failures to fix them. Experiments go on the dev sets.

## How it was written

It was written by a separate Claude Code session (Claude, Anthropic's AI model), not by a person. It was written separately from the prompts, the training data and the earlier evaluation cases, following the method of `evaluation/blind3/README.md`. That session did not open:

- anything in `finetune/` or `nlu/`;
- any system-prompt text, the compact-call code (`CompactFormat`, `CompactEngine`) or the engine code;
- the built-in eval cases or templates (`assistant/src/main/resources/eval/`);
- `evaluation/blind1/cases.json`, `evaluation/blind2/cases.json` or `evaluation/blind3/cases.json`;
- anything under `assistant/src/test/resources`, or in `llmeval` (including `TrainingData.kt`);
- `docs/MODEL-PLAN.md` or `docs/NLU.md`.

The sources used were:

- the tool schemas in `core/` (`HomeTools.kt`, `TimeTools.kt`, `Timers.kt`, `Info.kt`, `RoutineEngine.kt`, `Kitchen.kt` for `convert_units`, `cooking_time` and `food_safety`, and `Tools.kt` for the `ToolSpec` and schema builder). Every expected call uses only tool names, arguments and enum values from these schemas; the `food_safety` cases use only its `food` and `about` enum keys;
- for the home file's format: `Model.kt` (`Device`, `HomeConfig`) and `TvApps.kt`, for the TV's app list and the catalog names of the Spanish apps;
- the case loader and scorer (`EvalSuite.kt` loader only, `EvalRunner.kt`, `AgendaJudge.kt`, `HomeFile` in `EvalMain.kt`), to get the format right and keep the expectations fair;
- `evaluation/blind3/README.md` for the method, and `evaluation/blind3/home.json` for the file format only. All names in this home are new, apart from the unavoidable "Kitchen".

No model was run on the set while it was written, neither a language model nor the command model. It was checked with a model-free JVM test, which was not committed. The test ran every expected call through the scorer's own tools (`EvalRunner` with no command model and no language model) under a dummy utterance and with nothing said before, so no sentence from the set reached the assistant. It confirmed:

- every case loads through `EvalSuite.parseTemplates` and `build`, giving 208 cases with no placeholders and no duplicates; every do-nothing case has no expectations, and every other case has at least one;
- every tool, argument, type, enum value and required argument matches the schemas;
- every light, group, room, scene and app name in an expectation exists in the home and resolves (`EntityResolver`, `TvApps.resolve`);
- every light, group and room name, in its own spelling and in lower case, reaches exactly its own lights, so no name in the home shadows another. "Galeria" without the accent, "Lucas room" and "en suite" reach their rooms too;
- every expected device call reaches a device, and the alternatives of each case have the intended effects (for example, "all" and the fourteen rooms listed one by one reach the same 29 lights; the Al fresco group and its two rooms, or its four lights, are the same answer);
- every kitchen call answers from its table (no "I don't have"), and every agenda and list call does what it is meant to on the scorer's fixed clock and seeded agenda.

The first draft of the home passed the name check, so no names were changed. The check also showed two things that are left in on purpose: the word "tele" on its own reaches the Tele corner group rather than the TV, and a bare "lamp" reaches the default room's lights, though the Kitchen has no lamp.

## The home

The home is a fourth-floor flat in an old building in Ruzafa, Valencia, Spain, with a roof terrace. It is metric, with temperatures in Celsius. Nothing but lights and the TV is connected: there is no heating, air conditioning or oven to control. The tablet is in the **Kitchen**, which is the default room. The owner is in Spain, but the utterances are in English, with a few Spanish words a household there would use.

- **Rooms (14):** Kitchen, Lounge, Dining room, Study, Main bedroom, Lucas's room, Guest room, Ensuite, Family bathroom, Entrance, Corridor, Terraza (the roof terrace), Galería (the enclosed laundry balcony), Balcony. With fourteen rooms, "everything except" lists are long.
- **Lights (29) with common-word names:** Worktop, Extractor, Larder, Chandelier, Pendant, Sideboard, Bookcase, Wardrobe, Bathtub, Coat hooks, Skirting, Arch, Festoon, Planters, Parasol, Laundry, Lantern; and Breakfast bar, LED strip, Star projector.
- **Lights that are deliberately hard to tell apart:**
  - four lights called a lamp: Floor lamp (Lounge), Desk lamp (Study), Disney lamp (Lucas's room), Sofa bed lamp (Guest room);
  - Left bedside and Right bedside, both in the Main bedroom;
  - Mirror (Ensuite) and Mirror cabinet (Family bathroom);
  - two bathrooms and three bedrooms, so "the bathroom" or "the bedroom lamp" has no single answer.
- **Names like the TV or an app:** the light group **Tele corner** (the Floor lamp and LED strip around the TV; "la tele" is the TV), a light called **Console** in the Entrance, the **Disney lamp** while **Disney+** is a TV app, and the scene **Cinema**.
- **Groups with no room:** Tele corner, and Al fresco (the terrace and balcony lights).
- **Scenes:** Cinema, Siesta, Sobremesa, Dinner party, Night owl. Several are everyday words, which the negative cases use.
- **TV:** Lounge TV. It starts on, not muted, at 20 % volume, showing Movistar Plus+. Its apps are Netflix, YouTube, Prime Video, Movistar Plus+, RTVE Play, Disney+, Filmin and Spotify.

## Categories

| Category | Cases | Do nothing | What it covers |
|---|---|---|---|
| lights | 21 | 0 | on/off, rooms, default room ("in here"), all, a group, absolute and relative brightness, white tone, kelvin, colour, toggle, two lights in one sentence, "all the X lights except Y", and four "everything except" lists of one to three rooms in a fourteen-room home |
| tvnames | 9 | 0 | lights, a group and a scene named like the TV or an app, against requests that mean the TV or the app itself, and one sentence with both a light and the TV |
| scenes | 4 | 0 | scene names, with and without the word "scene" |
| tv | 12 | 0 | power, playback, volume (step and absolute), mute, navigation, apps (including short names) |
| timers | 8 | 0 | start (seconds, some with a dish named), cancel, status |
| alarms | 8 | 0 | one-off, day-named, repeating (weekdays, weekends), cancel one, cancel all, snooze, list |
| reminders | 8 | 0 | at a time, after a delay, on a day, cancel by words, list, cancel all |
| lists | 8 | 0 | shopping and to-do lists: add, remove (including crossing off a to-do item without naming the list), read, clear |
| info | 8 | 0 | status questions (which must be a `home_status` lookup), time, date, weather (today, tomorrow, another city), news |
| kitchen | 11 | 0 | `convert_units` (cups to grams with an ingredient, Celsius and Fahrenheit, gas mark, spoons, pounds) and `cooking_time` with a style |
| foodsafety | 20 | 5 | `food_safety`: safe temperatures, fridge and freezer times, food left out, in short forms and full questions; four foods the table does not have, and one question with no food (ask) |
| followup | 10 | 0 | uses `before`: "too", "a bit brighter", "I meant", "make it", "the rest of", "the others", a list follow-up, a timer follow-up, and two undo cases (`expectRestored`) |
| noisy | 10 | 0 | ASR-style input: names split or misheard as other words, fillers, a repeated word |
| routine | 7 | 6 | words routines are named with, in questions and statements that must not run a routine; one is a question about alarms (`alarm` list) |
| remarks | 17 | 17 | remarks about light, the TV or the room, and wishes that someone else had and the speaker refused or put off |
| numbers | 5 | 5 | numbers for things the home does not have (heating, air conditioning, the oven), which must not become a TV volume, a level or a timer |
| schema | 5 | 5 | timer and reminder requests the tools cannot do (pause, add time, rename, move, repeat) |
| negative | 16 | 16 | kitchen talk, people talking to each other, the TV overheard, reported speech, plans, negations, things the speaker will do themselves, scene names used as ordinary words, names this home does not have, devices it does not have, "never mind", and one follow-up ("leave it") |
| ack | 5 | 5 | acknowledgements, three of them after an action (`expectReply`) |
| ambiguous | 16 | 16 | the hard pairs (lamp, bedside, bathroom, bedroom lamp, bathroom mirror), "it" with no context, a timer or alarm with no time, a reminder with no time, an unnamed app, a colour or level with no target, cut-off sentences, "turn up" with no target |

The do-nothing cases are 75 of 208, 36.1 %: 58 where nothing was requested (remarks, routine words, numbers, schema, negative, acknowledgements, the four unknown foods) and 17 where the assistant should ask (ambiguous, and the food-safety question with no food).

## How the scorer judges these cases (constraints the set follows)

- **Lights, scenes and TV** are judged by what reaches the devices, not by the call text. A room, its lights listed one by one, or the light's own name all count as the same answer. A group is a separate device, so the group cases list both the group and its members (or their rooms) as alternatives. "Everything except" cases list the other rooms one by one, because `except` is not in the schema.
- **"The rest" follow-ups** list both the whole room (which also sends "on" again to the light already on) and only the other lights. The "I meant" follow-up accepts the new light alone or with the first light switched back off.
- Calls that would turn a light on before a colour or kelvin are listed as alternatives, because the scorer counts the extra "on". A toggle of a light that is off also accepts "on".
- **Alarms, reminders and lists** are judged by what they leave on the fixed agenda (Wednesday 4 March 2026 at 10:00 UTC, with the scorer's seeded alarms, reminders and list items). No case asks for a labelled alarm, reminder texts are the user's own words, and cancel and remove cases name only alarms, reminders and items the seeded agenda has.
- **Status, time, weather and timer calls** are matched argument by argument, and only on the arguments the case lists. Status cases list `home_status` with no arguments; weather for today lists none. Timers list only `action` and `seconds`, never a label, also when the user names the dish.
- **Kitchen calls** (`convert_units`, `cooking_time`, `food_safety`) are judged by the answer the real tool gives, so any food alias or unit spelling that gives the same answer passes. Where two foods give different but right answers (leftovers or casserole, raw or cooked chicken), both are listed.
- **A do-nothing case** (`expectNothing`) passes only if no device changes and no timer, alarm, reminder or list call is made. Lookups (status, time, weather, news, and the kitchen tools) are allowed, so an unknown food passes whether the assistant asks, declines or calls `food_safety` and is told the table does not have it.
- **An acknowledgement** (`expectReply`) passes only with nothing changed, nothing looked up, no call made and a spoken reply (`Outcome.REPLIED`), not a question back or a silent "nothing".
- The TV starts on and not muted, so no case asks to turn it on or to unmute it.

## Run it

Command model only, which is the same task as for `evaluation/blind1`:

    ./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind4/cases.json -Phome=$PWD/evaluation/blind4/home.json

The task runs from `assistant/`, so give the paths in absolute form, as above.

Language model through llmeval. The task's working directory is `llmeval/`.

    ./gradlew :llmeval:run --args="--model /path/model.litertlm --label NAME --variant VARIANT --cases ../evaluation/blind4/cases.json --home ../evaluation/blind4/home.json --out DIR"

## Uses

Record each use here with the date, the decision it served and only the totals read, as for blind set 3.

**Use 1: 28 November 2026.** Decided whether to ship command model iteration 13 and FunctionGemma v5. Only totals and
per-category counts were read; no failures. Ten of the 208 sentences, all short (three acknowledgements), also occur in
data v5's training file, which was generated before this set existed. "Clean" leaves those ten out.

| Right / wrong actions | All 208 | Clean 198 |
|---|---|---|
| Command model alone, iteration 12 | 138 passed; 2 in-domain / 5 do-nothing | – |
| Command model alone, iteration 13 | 140 passed; 1 in-domain / 6 do-nothing | – |
| Whole stack, iteration 12 + fg-v4 | 159 / 12 | 150 / 12 |
| Whole stack, iteration 13 + fg-v4 | 161 / 12 | 152 / 12 |
| Whole stack, iteration 13 + fg-v5 | 169 / 13 | 160 / 13 |

**Decisions:**
- Iteration 13 is shipped: it is equal or better here.
- fg-v5 is not shipped: it is one wrong action worse here, and also on blind sets 2 and 3 combined and on the built-in
  set (docs/MODEL-PLAN.md, data v5).


**Use 2: 29 November 2026.** Decided whether to ship FunctionGemma v6 (docs/MODEL-PLAN.md, "FunctionGemma data v6"),
with blind sets 2 and 3 in its "2+3+4 combined" part. Whole stack, iteration 13 in front, totals only; no case or
failure was opened. Data v6 held this set out, so all 208 are clean for v6.

| Right / wrong actions / rest | fg-v4 | fg-v6 int8 | fg-v6 int4 |
|---|---|---|---|
| Whole stack, all 208 | 161 / 11 / 36 | 179 / 9 / 20 | 175 / 11 / 22 |
| … wrong on do-nothing cases | 10 of 75 | 7 of 75 | 9 of 75 |

fg-v4's 11 here against 12 on 28 November is the sampler (temperature 0.3, as in the app).

**Use 4: 29 November 2026.** Decided whether to ship FunctionGemma v7 (data v7) against the pinned fg-v6 (docs/MODEL-PLAN.md, "FunctionGemma
data v7"). Data v7 held all six blind sets out: no request or earlier turn of its training, dev or targets file
equals one of these sentences, and none matches one as a template pattern (checked after generating, case and
punctuation normalised). Whole stack (`llmeval --rules on --format short`), command model iteration 13 in front
(iteration 14 did not ship), fg-v6 with `--command-data 6` and fg-v7 with `--command-data 7`, three runs each
(temperature 0.3). The scorer judges `search_tv` and `tv_status` from this round on (commit "Scorer: search_tv and
tv_status are judged"). Only totals and per-category counts were read; no case or failure was opened, and nothing
was changed because of them.

| Right / wrong actions, runs 1–3 | fg-v6 | fg-v7 |
|---|---|---|
| Whole stack, all 208 | 175 / 11, 175 / 11, 179 / 9 | 170 / 9, 172 / 9, 171 / 8 |
| … wrong on do-nothing cases (of 75) | 9, 9, 7 | 7, 7, 6 |

Sets 2+3+4+5 combined: fg-v6 43, 42, 42 wrong actions, fg-v7 45, 46, 46 (fg-v7 was later shipped by decision for its TV tools).

**Use 5: 1 December 2026.** Decided whether to ship FunctionGemma v8 (data v8) against fg-v7 (whole stack, command model iteration 13 in front, three runs each at temperature 0.3, v8 scorer; totals only).

| Right / wrong actions, runs 1–3 | fg-v7 | fg-v8 |
|---|---|---|
| Whole stack, all 208 | 168 / 12, 170 / 9, 167 / 12 (mean 168.3 / 11.0) | **174 / 10, 172 / 10, 173 / 10 (mean 173.0 / 10.0)** |

Sets 2–6 combined: fg-v8 improved both right answers (867.7 vs 858.7) and wrong actions (56.3 vs 58.0). fg-v8 is shipped.
