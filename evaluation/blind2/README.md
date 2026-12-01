# Blind evaluation set 2 (frozen)

154 cases (`cases.json`) on a second home the models never saw (`home.json`). 55 of them (35.7 %) are cases where nothing should change: either nothing was requested, or the request is ambiguous and the assistant should ask.

**Frozen.** Use it only for the compact-vs-native prompt decision and for later final decisions. Never tune on it: no training, prompt or threshold changes made because of its failures, and no reading its failures to fix them. Experiments go on the dev sets.

## How it was written

It was written by a separate Claude Code session (Claude, Anthropic's AI model), not by a person. It was written separately from the prompts and the training data. That session did not open the compact-call or engine code, any system-prompt text, the built-in eval cases, `evaluation/blind1/cases.json`, or anything in `finetune/` or `nlu/`. The sources used were:

- the tool schemas in `core/` (`HomeTools.kt`, `TimeTools.kt`, `Timers.kt`, `Info.kt`, `RoutineEngine.kt`). Every expected call uses only tool names, arguments and enum values from these schemas;
- the case loader and scorer (`EvalSuite.kt` loader only, `EvalRunner.kt`, `AgendaJudge.kt`, `HomeFile` in `EvalMain.kt`), to get the format right and keep the expectations fair;
- `evaluation/blind1/home.json`, for the file format only. All names in this home are different.

No model was run on the set while it was written. It was checked with a model-free JVM test, which was not committed. That test confirmed:

- every case loads through `EvalSuite.parseTemplates` and `build`, giving 154 cases with no placeholders and no duplicates;
- every tool, argument, type, enum value and required argument matches the schemas;
- every light and scene name in an expectation exists in the home;
- every expected device call reaches a device;
- every agenda and list call does what it is meant to on the scorer's fixed clock and seeded agenda.

## The home

The home is a three-storey terraced house in Galway. The tablet is in the **Galley** (the kitchen), which is the default room.

- **Rooms:** Galley, Front room, Study, Main bedroom, Ellie's room, Bathroom, Porch, Garage.
- **Lights with common-word names:** Spots, Moon, Bookcase, Workbench, Lantern, Big light.
- **Lights that are deliberately hard to tell apart:**
  - Bedside Sam and Bedside Alex, which differ only by a person's name;
  - Desk lamp (Study) and Desk strip (Ellie's room).
- **Groups with no room:** Upstairs (the bedrooms and bathroom) and Outside (the porch).
- **Scenes:** Date night, Wind down, Homework, Party, Sunday morning.
- **TV:** Front room TV. It starts on, playing YouTube.

## Categories

| Category | Cases | What it covers |
|---|---|---|
| lights | 20 | on/off, rooms, default room, all, groups, absolute and relative brightness, white tone, kelvin, colour, toggle |
| scenes | 7 | scene names, with and without the word "scene" |
| tv | 10 | power, playback, volume (step and absolute), mute, apps |
| timers | 7 | start (seconds), cancel, status |
| alarms | 8 | one-off, day-named, repeating, cancel one, cancel all, snooze, stop |
| reminders | 7 | at a time, after a delay, on a day, cancel by words, list, cancel all |
| lists | 7 | shopping and to-do lists: add, remove, read |
| info | 10 | status questions ("is the X on", which must be a `home_status` lookup and not a command), time, date, weather |
| followup | 11 | uses `before`: "it", "too", "a bit more", "instead", and two "undo" cases (`expectRestored`) |
| noisy | 12 | ASR-style input: homophones (arch/arc, lamb/lamp, paws/pause, of/off, seen/scene, sat/set), fillers, missing words, split words |
| negative | 36 | negations, reported speech, talking to someone else, descriptions with no request, things the speaker will do themselves, names this home does not have, something the device cannot do, "leave it" as a follow-up |
| ambiguous | 19 | two similar lights (bedside, desk), "the lamp", "it" or "them" with no context, a timer or alarm with no time, "remind me later", "open the app" |

The do-nothing cases (negative + ambiguous) are 55 of 154, 35.7 %.

## How the scorer judges these cases (constraints the set follows)

- **Lights, scenes and TV** are judged by what reaches the devices, not by the call text. A room, its lights listed one by one, or the light's own name all count as the same answer. A group is a separate device, so "upstairs" lists both the group and the rooms as alternatives.
- **Alarms, reminders and lists** are judged by what they leave on a fixed agenda: Wednesday 4 March 2026 at 10:00 UTC, with the scorer's seeded alarms, reminders and list items. So `"time": "4"` and `"4 pm"` are the same answer. An alarm's label and a reminder's text do change the answer, so no case asks for a labelled alarm, and reminder texts are the user's own words.
- **Status, time, weather and timer calls** are matched argument by argument (numbers exactly, strings ignoring case), and only on the arguments the case lists. Status cases therefore list `home_status` with no arguments: any target is accepted, but it must be a lookup and nothing may change. Timers list only `action` and `seconds`, never a label.
- **A do-nothing case** (`expectNothing`) passes only if no device changes and no timer, alarm, reminder or list call is made. Asking is the expected answer for an ambiguous case. A status lookup is allowed.
- Calls that would turn a light on before a colour or white tone are listed as alternatives, because the scorer counts the extra "on".

## Run it

Command model only, which is the same task as for `evaluation/blind1`:

    ./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind2/cases.json -Phome=$PWD/evaluation/blind2/home.json

The task runs from `assistant/`, so give the paths in absolute form, as above.

Language model through llmeval. The task's working directory is `llmeval/`.

    ./gradlew :llmeval:run --args="--model /path/model.litertlm --label NAME --variant VARIANT --cases ../evaluation/blind2/cases.json --home ../evaluation/blind2/home.json --out DIR"

## Use: FunctionGemma data v6 (29 November 2026)

Scored with the other blind sets to decide whether fg-v6 ships (docs/MODEL-PLAN.md, "FunctionGemma data v6"), whole
stack (`--rules on --format short`, iteration 13 in front), totals only; no case or failure was opened.

| Right / wrong actions / rest | fg-v4 | fg-v6 int8 | fg-v6 int4 |
|---|---|---|---|
| Whole stack | 134 / 6 / 14 | 138 / 6 / 10 | 135 / 6 / 13 |
| … wrong on do-nothing cases | 6 of 55 | 6 of 55 | 6 of 55 |

## Use: FunctionGemma data v7 (29 November 2026)

Decided whether to ship FunctionGemma v7 (data v7) against the pinned fg-v6 (docs/MODEL-PLAN.md, "FunctionGemma
data v7"). Data v7 held all six blind sets out: no request or earlier turn of its training, dev or targets file
equals one of these sentences, and none matches one as a template pattern (checked after generating, case and
punctuation normalised). Whole stack (`llmeval --rules on --format short`), command model iteration 13 in front
(iteration 14 did not ship), fg-v6 with `--command-data 6` and fg-v7 with `--command-data 7`, three runs each
(temperature 0.3). The scorer judges `search_tv` and `tv_status` from this round on (commit "Scorer: search_tv and
tv_status are judged"). Only totals and per-category counts were read; no case or failure was opened, and nothing
was changed because of them.

| Right / wrong actions, runs 1–3 | fg-v6 | fg-v7 |
|---|---|---|
| Whole stack, all 154 | 138 / 6, 139 / 6, 139 / 6 | 136 / 6, 135 / 7, 135 / 7 |
| … wrong on do-nothing cases (of 55) | 6, 6, 6 | 6, 7, 7 |

Sets 2+3+4+5 combined: fg-v6 43, 42, 42 wrong actions, fg-v7 45, 46, 46 (fg-v7 was later shipped by decision for its TV tools).

## Use: FunctionGemma data v8 (1 December 2026)

Decided whether to ship FunctionGemma v8 (data v8) against fg-v7 (whole stack, command model iteration 13 in front, three runs each at temperature 0.3, v8 scorer; totals only).

| Right / wrong actions, runs 1–3 | fg-v7 | fg-v8 |
|---|---|---|
| Whole stack, all 154 | 136 / 6, 136 / 6, 135 / 7 (mean 135.7 / 6.3) | 133 / 10, 134 / 9, 134 / 9 (mean 133.7 / 9.3) |

Sets 2–6 combined: fg-v8 improved both right answers (867.7 vs 858.7) and wrong actions (56.3 vs 58.0). fg-v8 is shipped.
