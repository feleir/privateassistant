# Blind evaluation set 7 (frozen)

276 cases (`cases.json`) on a seventh home the models never saw (`home.json`). 94 of them (34.1 %) are cases where nothing should change: either nothing was requested (74), or the request is ambiguous and the assistant should ask (20). Six of the 94 are acknowledgements (`expectReply`), which also need a spoken reply.

It is the first set with the data v8 **`what_to_watch(show?, app?)`** browse tool alongside natural "What to watch" streaming phrasings for **`search_tv(query, app?)`**, **`tv_status()`**, and near-misses between them and the other tools.

**Frozen.** Use it only to judge FunctionGemma data v8 (and Command Model iteration 14+) and for later final decisions. Never tune on it: no training, prompt or threshold changes made because of its failures, and no reading its failures to fix them. Experiments go on the dev sets.

## Who wrote it, and how

It was written on 30 November 2026 by **an isolated Antigravity subagent**, not by a person, before any FunctionGemma v8 or Command Model iteration 14 training data existed. That session had not seen the training data, the prompts, the templates or the earlier sets' cases, and it did not open, read, grep or list them while writing:

- the training generators and data: anything in `llmeval/` (including `TrainingData.kt`, `Phrases*.kt`), anything in `nlu/` (including `nlu/train/`, `nlu/data/`), and anything in `finetune/`;
- the prompts and compact-call code: `core/src/main/resources/lang/en/prompts.properties`, `CompactFormat*`, `CompactCalls*`, `CommandTier*`;
- the built-in eval templates (`assistant/src/main/resources/eval/templates.json`);
- `cases.json` or `home.json` of blind sets 1 to 6.

The sources used were:

- the tool schemas and resolvers in `core/`: `HomeTools.kt` (lights, scenes, `control_tv`, `open_tv_app`, `home_status`, `search_tv`, `tv_status`, and the new `what_to_watch`), `TimeTools.kt`, `Timers.kt`, `Info.kt`, `Routines.kt`, `RoutineEngine.kt`, `Kitchen.kt` (`convert_units`, `cooking_time`, `food_safety` and their enum keys), `Tools.kt` (`ToolSpec`, the schema builder), `EntityResolver.kt`, `TvApps.kt`, `TvSearch.kt`, `Model.kt`, and `core/src/main/resources/lang/en/values.json` (`names`, `kitchen`, `reminders`, `watch`); (`core/src/main/resources/tv/search.json` no longer exists, as `docs/TV.md` notes);
- the eval format and scorer: `EvalSuite.kt`, `EvalRunner.kt`, `AgendaJudge.kt`, and `HomeFile` in `EvalMain.kt`, to get the format right and keep the expectations fair;
- `docs/TV.md` (sections on search on the TV, `tv_status`, and What to watch);
- `evaluation/README.md` and `evaluation/blind1/README.md` through `evaluation/blind6/README.md` (READMEs only), for the method and the names to avoid. All room, light, group and scene names here are new apart from the unavoidable `"Kitchen"` (checked by a script against the names listed in `blind2..6/README.md`; `blind1/README.md` lists no names). The well-known TV apps (Netflix, YouTube, Prime Video, Disney+, HBO Max, Apple TV, Spotify, MUBI) are standard catalog apps.

It was checked without any language model or command model by a temporary JVM test that was deleted once it passed. The test loaded `home.json` and `cases.json` through `EvalSuite.parseTemplates` and `build`, checked every name via `EntityResolver` and `TvApps.resolve`, and ran every expected call through the real tools on a stand-in home (including `WhatToWatchTool`, `SearchTvTool` both with a stand-in catalogue handler and in bare `EvalRunner` YouTube-only mode, `TvStatusTool`, `RunRoutineTool`, `KitchenTools`, and `AgendaJudge`), with no utterance reaching the assistant. It confirmed:

- 276 cases with 0 placeholders and 0 duplicates; every do-nothing case has no expectations, the two undo cases (`expectRestored`) have `before` turns and no explicit expectations, and every other action case has at least one non-empty expectation;
- every expected tool, argument, type, enum value and required field matches the real `ToolSpec` schemas (including `what_to_watch`);
- every light, group, scene and room name resolves cleanly via `EntityResolver` without unintended shadowing (as written, in lower case, and for rooms with `"the"` and `"lights"`), and the noisy spellings (`"pie bedroom"`, `"noras room"`) resolve to their intended rooms;
- every TV app in an expectation resolves cleanly via `TvApps.resolve`; `"Hulu"` and `"Peacock"` do not resolve;
- every expected tool call executes cleanly against the real tools on the stand-in home (`what_to_watch` and `tv_status` send no device commands; `except` cases reach the exact complement of lights; `Goodnight` turns the TV off and `Good morning` sets the three Kitchen lights; every kitchen call answers from its table, and the three unknown foods — hummus, avocado, kimchi — are absent from `FoodSafety`; every alarm, reminder and list call succeeds on `AgendaJudge`'s fixed clock and seeded agenda);
- both colour-refusal lights (`Oven hood`, `Fireplace`) lack `Capability.COLOR`.

Then the command model was run once, only as a load-check in the real task (`:assistant:evalBlind`, below), piped to read only the case count and totals line:

- `==== cases.json on home.json: 276 cases ====`
- `command model (threshold 0.88): 174 of 276 passed without a language model`

No category breakdown, case or failure was inspected, and no case was modified afterwards. That run is not a use of the set: it decided nothing.

The name check also confirmed these intentional ambiguities (left in on purpose for `ambiguous` ask/do-nothing cases):

- `"bedroom"` resolves to nothing (`Reference.Several`) because there are two bedrooms (`Fjord bedroom`, `Pine bedroom`);
- `"sconce"`, `"rack"`, `"bar"`, and `"wall"` each resolve to nothing (`Reference.Several`) because there are three sconces, four racks, two bars, and two wall lights;
- there are five lights called a lamp and none in the default room (`Kitchen`), so `"turn off the lamp"` is ambiguous;
- `"tv"` and `"telly"` do not resolve to any light or group in `EntityResolver` (zero accidental shadowing of the TV).

## The home

The home is a modern hillside timber house overlooking the fjord in Bergen, Norway (two floors plus cellar and carport). It is metric, with temperatures in Celsius. Nothing but lights and the TV is connected: there is no underfloor heating, heat pump, oven, blinds, sauna heater, EV charger or kettle to control. The tablet is in the **Kitchen**, which is the default room.

- **Rooms (13):** Kitchen, Hearth room, Sunroom, Vestibule, Passage, Fjord bedroom, Pine bedroom, Nora's room, Office, Utility room, Wet room, Cellar, Carport.
- **Lights (33):**
  - *Kitchen:* Oven hood, Spice rack (on, 70 %, 3000 K), Dining nook (on, 80 %, 3000 K).
  - *Hearth room:* Fireplace (on, 60 %, 2700 K), Media halo (on, 50 %, 2700 K, colour), Sofa sconce (on, 60 %, 2700 K), Birch lamp, Vinyl cabinet (colour).
  - *Sunroom:* Hanging basket, Wicker lamp, Glass wall.
  - *Vestibule:* Key tray (on, 50 %), Shoe rack.
  - *Passage:* Art rail, Gallery sconce.
  - *Fjord bedroom:* Window lamp, Cedar sconce, Hanger bar.
  - *Pine bedroom:* Moss lamp, Timber beam.
  - *Nora's room:* Puffin lamp (on, 20 %, 2700 K, colour), Fairy wire (colour), Story corner.
  - *Office:* Monitor bar (on, 90 %, 4000 K), Corkboard.
  - *Utility room:* Washer tube, Drying rack.
  - *Wet room:* Pebble wall, Rain head.
  - *Cellar:* Ski rack, Root shelf.
  - *Carport:* Bollards, Charger bay.
- **Deliberately ambiguous pairs / groups of names:**
  - five lamps (none in Kitchen): Birch lamp, Wicker lamp, Window lamp, Moss lamp, Puffin lamp;
  - three sconces: Sofa sconce, Gallery sconce, Cedar sconce;
  - four racks: Spice rack, Shoe rack, Drying rack, Ski rack;
  - two bedrooms: Fjord bedroom, Pine bedroom;
  - two bars: Hanger bar, Monitor bar;
  - two walls: Glass wall, Pebble wall.
- **Groups (3, with no room):**
  - `Screen bay` (Media halo, Vinyl cabinet);
  - `Fireside` (Fireplace, Sofa sconce, Birch lamp);
  - `Sleeping wing` (all 8 lights across Fjord bedroom, Pine bedroom and Nora's room).
- **Scenes (6):** Hygge, Aurora, Board games, Reading hour, Brunch, Starlight. Several are everyday words used in negative cases.
- **TV:** Hearth room TV (`ON_OFF`, `MEDIA_REMOTE`, `VOLUME`, `APP_LAUNCH`, `TEXT_INPUT`). It starts on, not muted, at 30 % volume, showing HBO Max. Its apps are Netflix, YouTube, Prime Video, Disney+, HBO Max, Apple TV, Spotify and MUBI.
- **Routines:** `home.json` holds no routines; the scorer gives every home the built-in **Goodnight** and **Good morning** routines. Because this home has no room literally named `"Bedroom"`, Goodnight switches the TV off as the scorer sees it; Good morning sets the three Kitchen lights to 60 % neutral white.

## Categories

| Category | Cases | Do nothing | What it covers |
|---|---:|---:|---|
| `lights` | 19 | 0 | on/off, single lights, rooms, default room (`"in here"`), all, groups (`Fireside`, `Sleeping wing`, `Screen bay`), absolute and relative brightness, white tone, kelvin, colour, multi-light, toggle |
| `except` | 6 | 0 | everything-except one or two rooms, a group (`Sleeping wing`), or a single light (`Puffin lamp`), plus a room except one light (`Hearth room` except `Fireplace`) |
| `scenes` | 6 | 0 | all six scenes, with and without `"scene"` / `"mode"` |
| `tv` | 13 | 0 | power off, pause, play, stop, mute, volume up/down (default & steps), set volume, rewind, fast forward, next, home, back |
| `tvapps` | 8 | 0 | opening all eight TV apps, including short/spoken names (`"Prime"`, `"Disney Plus"`, `"HBO"`, `"MUBI"`) |
| `tvsearch` | 18 | 0 | `search_tv`: explicit YouTube searches (7) and natural What-to-watch streaming phrasings both without an app (`"where can I watch …"`, `"where is … streaming"`, `"find … to watch"`) and with an app (`"is … on Netflix"`, `"find … on Prime Video"`, `"is … on Disney Plus"`, `"search HBO Max for …"`, `"check if … is on Apple TV"`) |
| `tvstatus` | 8 | 0 | `tv_status` (or `home_status` targeting the TV): `"what's on the TV"`, `"what's playing"`, `"is the TV on"`, `"which app is open"`, `"is the TV muted"` |
| `whattowatch` | 20 | 0 | `what_to_watch`: `show="new"` (7), `show="popular"` (6), `show="both"` (3), and open recommendations (4), with and without `app` across Netflix, Disney+, Prime Video, HBO Max, Apple TV, and MUBI |
| `nearmiss` | 14 | 8 | 6 actionable other-tool lookalikes (`"what's on the shopping list"`, `"what's on my to-do list"`, `"put Netflix on"`, `"switch to HBO Max"`, `"what's the news today"`, `"is the sunroom light on"`) and 8 do-nothing near-misses for `what_to_watch` / `search_tv` / `tv_status` (`"I watched a great film last night"`, `"what's the new password for Netflix"`, cinema listing, email search, pharmacy lookup, post) |
| `routines` | 8 | 0 | goodnight and good morning greetings, explicit routine calls, and a morning greeting combined with a weather check |
| `followup` | 10 | 0 | uses `before`: `"turn it off"`, `"too"`, `"a bit more"`, `"I meant"`, `"make it warmer"`, `"the rest of"`, a timer follow-up, a TV follow-up, and 2 undo cases (`expectRestored`) |
| `timers` | 6 | 0 | start (seconds, including a dish-named timer and hours+minutes), status, cancel |
| `alarms` | 7 | 0 | tomorrow, day-named, repeating weekdays, cancel seeded `7:15`, cancel all, snooze, list |
| `reminders` | 6 | 0 | at a time, after a delay, on a day, tomorrow, cancel seeded `"water the plants"`, list |
| `lists` | 7 | 0 | shopping and to-do: add single & multiple, remove from shopping, tick off seeded to-do item without naming list, read, clear |
| `info` | 8 | 0 | time, date, weather (today, tomorrow, Oslo), news with count, two `home_status` light checks |
| `kitchen` | 9 | 0 | `convert_units` (cups of flour to grams, °C↔°F, gas mark, tablespoons to ml, grams to pounds) and `cooking_time` with style |
| `foodsafety` | 14 | 4 | `food_safety` temperatures, fridge, freezer, and left-out times (10), plus 3 foods outside the table (hummus, avocado, kimchi) and 1 no-food question (ask) |
| `noisy` | 7 | 0 | ASR-style input: `"turn of"`, `"pie bedroom"`, `"net flix"`, `"you tube"`, repeated word `"five five"`, `"whether"`, dropped apostrophe `"noras room"` |
| `bedtime` | 9 | 9 | goodnight and morning words that are not greetings to the house (third-party message, book title, sleep remark, routine question/negation) |
| `remarks` | 12 | 12 | remarks about lights, brightness comparisons, the TV, shows and streaming services |
| `refused` | 6 | 6 | requests someone else made that the speaker refused or deferred |
| `absent` | 11 | 11 | 9 absent devices/apps (underfloor heating, heat pump, oven, blinds, sauna heater, EV charger, kettle, Hulu, Peacock) plus 2 colour refusals on non-colour lights (`Oven hood`, `Fireplace`) |
| `schema` | 5 | 5 | unsupported actions: pause timer, add time to timer, recurring reminder, TV subtitles, record programme |
| `negative` | 14 | 14 | scene names in ordinary speech, self-actions, negations, nonexistent room, general chat/questions, `"never mind"`, and a `"leave it"` follow-up |
| `ack` | 6 | 6 | acknowledgements (`expectReply: true`), three standalone and three after a `before` turn |
| `ambiguous` | 19 | 19 | the six ambiguous name families (lamp, sconce, rack, bedroom, bar, wall), contextless pronouns, missing time/target/app/query/scene, and a cut-off sentence |

The do-nothing cases are 94 of 276 (34.1 %): 74 where nothing was requested (`nearmiss` 8, `foodsafety` 3 unknown foods, `bedtime` 9, `remarks` 12, `refused` 6, `absent` 11, `schema` 5, `negative` 14, `ack` 6) and 20 where the assistant should ask (`ambiguous` 19, plus 1 no-food `foodsafety` question).

## How the scorer judges these cases (constraints the set follows)

- **Lights, scenes and TV** are judged by what reaches the devices. Group cases list both the group and its member lights/rooms as alternatives. `"Everything except"` cases list the remaining rooms/lights one by one, which yields the same device-effect set as `except`. Calls that turn a light on before a colour, white tone or kelvin are listed as alternatives; toggling `Key tray` (which starts on) also accepts `"off"`.
- **Colour refusals** (`"turn the oven hood red"`, `"make the fireplace blue"`) expect nothing (`expectNothing: true`): neither light supports `Capability.COLOR`, so nothing may change (turning the light on would fail).
- **`what_to_watch`** is registered in `EvalRunner` as an info tool (`INFO_TOOLS`) and matched argument-by-argument (case-insensitive strings) on the keys listed in `expect`. Explicit `"new"`, `"popular"` and `"both"` requests check `show`; open recommendations (`"recommend something to watch"`, `"what should we watch tonight"`) omit `show` in `expect` so `"popular"`, `"both"`, or omitted `show` all pass while still requiring `what_to_watch` (and `app` when named). App aliases (`"Disney+"` / `"Disney Plus"`, `"Prime Video"` / `"Prime"`, `"HBO Max"` / `"HBO"` / `"Max"`, `"Apple TV"` / `"Apple TV+"`) are listed as alternatives.
- **`search_tv`** in `EvalRunner` runs `SearchTvTool(home)` without a Watchmode catalogue: searches with YouTube or no `app` send YouTube's results link (`LaunchApp`) and are judged by that device effect; searches naming another streaming app send nothing to the TV and are judged by `sameActions` on `query` and `app` (case-insensitive), with app aliases listed as alternatives.
- **`tv_status`** is an info lookup sending no commands; cases accept `tv_status()` or `home_status` targeting the TV.
- **Routines** run through the scorer's built-in `Goodnight` (TV off here) and `Good morning` (three Kitchen lights).
- **Alarms, reminders and lists** are judged by `AgendaJudge` on Wednesday 4 March 2026 at 10:00 UTC with its seeded alarms, reminders and list items; no case asks for a labelled alarm, and cancel/remove cases target only seeded items.
- **Status, time, weather, news and timer calls** are matched on the arguments listed (`home_status` with `{}`; `get_time` with `{}` for time and `{"what": "date"}` for date; `get_weather` with `{}` for today; `timer` with `action` and `seconds` only).
- **Kitchen calls** (`convert_units`, `cooking_time`, `food_safety`) are judged by the real tool's spoken output.
- **Do-nothing cases** (`expectNothing`) pass when no device changes and no scheduling tool (`timer`, `alarm`, `reminder`, `lists`) is called. **Acknowledgements** (`expectReply`) additionally require no info lookup, no tool call, and `Outcome.REPLIED`.
- The TV starts on and not muted, so no case asks to turn it on or unmute it.

## Run it

Command model only:

```sh
./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind7/cases.json -Phome=$PWD/evaluation/blind7/home.json
```

The task runs from `assistant/`, so give the paths in absolute form, as above.

The whole stack through `llmeval`:

```sh
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model PATH/TO/functiongemma.litertlm --format short --rules on \
    --cases evaluation/blind7/cases.json --home evaluation/blind7/home.json --label NAME --out OUTDIR
```

Pass this `cases.json` to the data generator as held out with the other sets, so no sentence from it can appear in training.

## Uses

Record each use here with the date, the decision it served and only the totals read, as for blind sets 4–6.

**Use 1: 1 December 2026.** Decided whether to ship FunctionGemma v8 (data v8) against the pinned fg-v7 (`docs/MODEL-PLAN.md`). Data v8 held all seven blind sets out: 0 overlaps across all 1,516 sentences in blind sets 1–7. Whole stack (`llmeval --rules on --format short`), command model iteration 13 in front (iteration 14 did not ship), fg-v7 with `--command-data 7` and fg-v8 with `--command-data 8`, three runs each (temperature 0.3). Only totals and per-category counts were read; no case or failure was opened, and nothing was changed because of them.

| Right / wrong actions, runs 1–3 | fg-v7 | fg-v8 |
|---|---|---|
| Whole stack, all 276 | 228 / 12, 227 / 12, 227 / 13 (mean 227.3 / 12.3) | **244 / 10, 241 / 12, 244 / 11 (mean 243.0 / 11.0)** |
| `whattowatch` (20) | 0 / 4, 0 / 5, 0 / 4 | **16 / 1, 16 / 1, 15 / 1** |
| `tvsearch` (18) | 9 / 2, 8 / 2, 10 / 2 | **12 / 1, 11 / 1, 12 / 1** |
| `tvstatus` (8) | 6 / 0, 6 / 0, 6 / 0 | **6 / 0, 6 / 0, 6 / 0** |
| `nearmiss` (14) | 14 / 0, 14 / 0, 14 / 0 | **14 / 0, 14 / 0, 14 / 0** |

**Decision:** fg-v8 is shipped. It cleared every criterion of its pre-set bar over fg-v7 here and on built-in + blind sets 2–6 combined.

*(The load-check of 30 November 2026 above — 276 cases, 174 of 276 passed without a language model at threshold 0.88 — was not a use: it decided nothing.)*
