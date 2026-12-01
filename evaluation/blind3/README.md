# Blind evaluation set 3 (frozen)

197 cases (`cases.json`) on a third home the models never saw (`home.json`). 73 of them (37.1 %) are cases where nothing should change: either nothing was requested, or the request is ambiguous and the assistant should ask.

**Frozen.** Use it only to judge the next training round (data v3) and for later final decisions. Never tune on it: no training, prompt or threshold changes made because of its failures, and no reading its failures to fix them. Experiments go on the dev sets.

## How it was written

It was written by a separate Claude Code session (Claude, Anthropic's AI model), not by a person. It was written separately from the prompts, the training data and the earlier evaluation cases. That session did not open:

- anything in `finetune/` or `nlu/`;
- any system-prompt text, the compact-call code (`CompactFormat`, `CompactEngine`) or the engine code;
- the built-in eval cases or templates;
- `evaluation/blind1/cases.json` or `evaluation/blind2/cases.json`;
- anything under `assistant/src/test/resources`, or in `llmeval`;
- `docs/MODEL-PLAN.md` or `docs/NLU.md`.

The sources used were:

- the tool schemas in `core/` (`HomeTools.kt`, `TimeTools.kt`, `Timers.kt`, `Info.kt`, `RoutineEngine.kt`, and `Tools.kt` for the `ToolSpec` and schema builder). Every expected call uses only tool names, arguments and enum values from these schemas;
- for the home file's format: `Model.kt` (`Device`, `HomeConfig`) and the `TvApp` class in `TvApps.kt`, for the TV's app list;
- the case loader and scorer (`EvalSuite.kt` loader only, `EvalRunner.kt`, `AgendaJudge.kt`, `HomeFile` in `EvalMain.kt`), to get the format right and keep the expectations fair;
- `evaluation/blind2/README.md` for the method, and `evaluation/blind2/home.json` for the file format only. All names in this home are different.

No model was run on the set while it was written, neither a language model nor the command model. It was checked with a model-free JVM test, which was not committed. The test ran every expected call through the scorer's own tools under a dummy utterance, so no sentence from the set reached the assistant. It confirmed:

- every case loads through `EvalSuite.parseTemplates` and `build`, giving 197 cases with no placeholders and no duplicates;
- every tool, argument, type, enum value and required argument matches the schemas;
- every light, group, room, scene and app name in an expectation exists in the home;
- every light, group and room name reaches exactly its own lights, so no name in the home shadows another;
- every expected device call reaches a device, and the alternatives of each case have the intended effects (for example, "all" and the eleven rooms listed one by one reach the same 27 lights);
- every agenda and list call does what it is meant to on the scorer's fixed clock and seeded agenda.

The name check changed the home while it was written. A first draft had names the resolver could not tell apart: two reading lights that resolved to the same light, a room called Loft that resolved to a "Left lamp", and a light called "Dock posts" that shadowed the Dock room. Those lights were renamed before the set was frozen.

## The home

The home is a single-storey log cabin with a sleeping loft, on a lake near Ely in northern Minnesota. Temperatures are in Fahrenheit. The tablet is in the **Kitchen**, which is the default room.

- **Rooms:** Kitchen, Great room, Loft, Bunk room, Lake room (the main bedroom, not called one), Bathroom, Mudroom, Sauna, Deck, Dock, Boathouse.
- **Lights with common-word names:** Island, Sink, Pantry, Fan, Moose, Mantel, Skylight, Canoe, Posts, Flag, Rafters, Closet, Shower, Vanity.
- **Lights that are deliberately hard to tell apart:**
  - Reading chair (Great room) and Reading nook (Loft);
  - North lamp and South lamp, both in the Lake room;
  - Boot bench (Mudroom) and Sauna bench (Sauna);
  - Top bunk and Bottom bunk;
  - String lights and Step lights, both on the Deck.
- **Groups with no room:** Waterfront (the dock and the boathouse) and Night path (mudroom, deck steps and dock posts). They overlap on the Posts.
- **Scenes:** Campfire, Movie, Card table, Early bird, Storm. Three of them are everyday words, which the negative cases use.
- **TV:** Great room TV. It starts on, playing Plex. Its apps are Plex, Netflix, YouTube, Disney+, Pluto TV, PBS Kids and Spotify.

## Categories

| Category | Cases | What it covers |
|---|---|---|
| lights | 26 | on/off, rooms, default room ("in here"), all, groups, absolute and relative brightness, white tone, kelvin, colour, toggle, two lights in one sentence, "all the X lights except Y", "everything except the X room" |
| scenes | 8 | scene names, with and without the word "scene" |
| tv | 13 | power, playback, volume (step and absolute), mute, apps (including a short name, "Pluto") |
| timers | 8 | start (seconds), cancel, status |
| alarms | 9 | one-off, day-named, repeating (weekdays and named days), cancel one, cancel all, snooze, stop, list |
| reminders | 8 | at a time, after a delay, on a day, cancel by words, list, cancel all |
| lists | 8 | shopping and to-do lists: add, remove (including crossing off a to-do item without naming the list), read, clear |
| info | 11 | status questions (which must be a `home_status` lookup and not a command), time, date, weather (today, tomorrow, another town), news |
| followup | 15 | uses `before`: "it", "too", "a bit more", "instead" ("I meant the south one"), "the rest of the kitchen", "the other ones out there", "the other great room lights", a list and a timer follow-up, and two "undo" cases (`expectRestored`) |
| noisy | 18 | ASR-style input: homophones (I land/island, sync/sink, mantle/mantel, net flicks/Netflix, flex/Plex, knight/night, whether/weather, four/for, bunch/bunk, mousse/moose, doc/dock, rum/room, and/an, remain/remind), fillers, a repeated phrase, cut-off words |
| negative | 50 | kitchen talk, people talking to each other, the TV or radio overheard, reported speech, descriptions and complaints, plans, negations, things the speaker will do themselves, sentences that use a scene name as an ordinary word, names this home does not have, things the device cannot do, "thanks" and "never mind", and three follow-ups ("leave it", "perfect, thanks", "no wait, don't") |
| ambiguous | 23 | the hard pairs (bench, lamp in the Lake room, bunk light, "dim the reading"), "it", "them" or "the other one" with no context, a timer or alarm with no time, "remind me later", "open the app", a colour, level or scene with no target, a cut-off volume |

The do-nothing cases (negative + ambiguous) are 73 of 197, 37.1 %.

## How the scorer judges these cases (constraints the set follows)

- **Lights, scenes and TV** are judged by what reaches the devices, not by the call text. A room, its lights listed one by one, or the light's own name all count as the same answer. A group is a separate device, so the group cases list both the group and its members (or their rooms) as alternatives. "Everything except" cases list the other rooms one by one, because `except` is not in the schema.
- **"The rest" follow-ups** list both the whole room (which also sends "on" again to the light already on) and only the other lights. An "instead" follow-up accepts the new light alone or with the first light switched back off.
- **Alarms, reminders and lists** are judged by what they leave on a fixed agenda: Wednesday 4 March 2026 at 10:00 UTC, with the scorer's seeded alarms, reminders and list items. So `"time": "4"` and `"4 pm"` are the same answer. An alarm's label and a reminder's text do change the answer, so no case asks for a labelled alarm, and reminder texts are the user's own words. Cancel and remove cases name only alarms, reminders and items the seeded agenda has.
- **Status, time, weather and timer calls** are matched argument by argument (numbers exactly, strings ignoring case), and only on the arguments the case lists. Status cases therefore list `home_status` with no arguments: any target is accepted, but it must be a lookup and nothing may change. Weather for today lists no arguments. Timers list only `action` and `seconds`, never a label.
- **A do-nothing case** (`expectNothing`) passes only if no device changes and no timer, alarm, reminder or list call is made. Asking is the expected answer for an ambiguous case. A status lookup is allowed.
- Calls that would turn a light on before a colour or white tone are listed as alternatives, because the scorer counts the extra "on".
- The TV starts on, so no case asks to turn it on.

## Run it

Command model only, which is the same task as for `evaluation/blind1`:

    ./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind3/cases.json -Phome=$PWD/evaluation/blind3/home.json

The task runs from `assistant/`, so give the paths in absolute form, as above.

Language model through llmeval. The task's working directory is `llmeval/`.

    ./gradlew :llmeval:run --args="--model /path/model.litertlm --label NAME --variant VARIANT --cases ../evaluation/blind3/cases.json --home ../evaluation/blind3/home.json --out DIR"

## Baseline (26 November 2026)

Scored once, before data v3, so the next round has something to beat. Only these totals were read; the per-case results and the per-category split were not opened.

The app's stack as shipped on 26 November: the command model, then FunctionGemma v2 (`functiongemma-home_q8_ekv1024.litertlm`) for what it passes on. `llmeval --rules on --format short`, Mac (x86-64, 8 cores), no chat model loaded.

| | Blind set 3 |
|---|---|
| Right | 152 of 197 (77%) |
| Exact call | 117 (59%) |
| Right intent | 164 (83%) |
| Wrong actions | 15 |
| … on do-nothing cases | 9 of 73 |
| Malformed | 3 |
| Refused an actionable request | 0 |
| Reached FunctionGemma | 92 |
| Median per case / FunctionGemma's median | 0.02 s / 0.20 s |

## Used once: judging FunctionGemma data v3 (27 November 2026)

Scored once more, for the data v3 decision (docs/MODEL-PLAN.md, "FunctionGemma data v3"), the same way as the
baseline (`llmeval --rules on --format short`, Mac M2, no chat model). Only the totals were read; no case, failure or
per-category split was opened, and nothing in the data or the training was changed because of them. fg-v2 was
re-scored with the same scorer so that both rows match (the scorer had gained state-aware mute and unmute).

| | fg-v2 (four-prefill file) | fg-v3 |
|---|---|---|
| Right | 153 of 197 | 155 of 197 |
| Exact call | 118 | 124 |
| Wrong actions | 14 | 8 |
| … on do-nothing cases | 9 of 73 | 5 of 73 |
| Malformed | 4 | 3 |
| Refused an actionable request | 0 | 2 |

The set has now been used to judge data v3. Like blind sets 1 and 2 it can still be scored for later decisions, but
its results must not shape data v4. Data v4 needs a new blind set.

## Second use: data v4 (27 November 2026)

Scored a second time, to decide between fg-v3 and fg-v4, both with the data-v4 scorer (kitchen tools registered,
state-aware mute, no-op TV calls judged by the call, acknowledgements need a reply), the retrained command model and
the veto that lets "every room but the named ones" through (docs/MODEL-PLAN.md, "FunctionGemma data v4"). Only the
totals below were read; no case, failure or per-category split was opened, and nothing was changed because of them.

| Right / wrong actions / rest | fg-v3 | fg-v4 |
|---|---|---|
| Whole stack (`--rules on --format short`) | 159 / 6 / 32 | 162 / 5 / 30 |
| … wrong on do-nothing cases | 4 of 73 | 4 of 73 |
| Model alone (`--format short`) | 149 / 8 / 40 | 151 / 7 / 39 |

The set has now judged two data rounds. Data v5 needs a new blind set.

## Use: FunctionGemma data v6 (29 November 2026)

Scored with the other blind sets to decide whether fg-v6 ships (docs/MODEL-PLAN.md, "FunctionGemma data v6"), whole
stack (`--rules on --format short`, iteration 13 in front), totals only; no case or failure was opened. (Data v5's
use on 28 November is recorded in docs/MODEL-PLAN.md: fg-v4 164 / 6, fg-v5 159 / 9.)

| Right / wrong actions / rest | fg-v4 | fg-v6 int8 | fg-v6 int4 |
|---|---|---|---|
| Whole stack | 162 / 6 / 29 | 160 / 6 / 31 | 157 / 8 / 32 |
| … wrong on do-nothing cases | 4 of 73 | 4 of 73 | 5 of 73 |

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
| Whole stack, all 197 | 160 / 7, 160 / 7, 161 / 7 | 160 / 7, 162 / 8, 163 / 8 |
| … wrong on do-nothing cases (of 73) | 5, 5, 5 | 5, 5, 5 |

Sets 2+3+4+5 combined: fg-v6 43, 42, 42 wrong actions, fg-v7 45, 46, 46 (fg-v7 was later shipped by decision for its TV tools).

## Use: FunctionGemma data v8 (1 December 2026)

Decided whether to ship FunctionGemma v8 (data v8) against fg-v7 (whole stack, command model iteration 13 in front, three runs each at temperature 0.3, v8 scorer; totals only).

| Right / wrong actions, runs 1–3 | fg-v7 | fg-v8 |
|---|---|---|
| Whole stack, all 197 | 160 / 8, 163 / 6, 159 / 8 (mean 160.7 / 7.3) | **161 / 7, 162 / 7, 161 / 7 (mean 161.3 / 7.0)** |

Sets 2–6 combined: fg-v8 improved both right answers (867.7 vs 858.7) and wrong actions (56.3 vs 58.0). fg-v8 is shipped.
