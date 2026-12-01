# Command understanding: the command model

Simple commands ("turn off the kitchen", "set a ten minute timer", "a bit brighter", "undo") are understood by a
small trained model on the tablet, not by hand-written patterns. Anything it is not sure of goes to FunctionGemma,
the command tier ([MODEL-PLAN.md](MODEL-PLAN.md)).

## Current (28 November 2026)

- **Iteration 13** ships: `google/bert_uncased_L-4_H-256_A-4` fine-tuned 3 epochs (lr 1.5e-4, word embeddings
  frozen, seed 13), 66 intents, threshold **0.88**. `nlu/assets/nlu/en/model.bin` (11.2 MB int8) and `vocab.txt`
  are in git.
- **What iteration 13 changed:** remarks and refused wishes ("the porch is really dark tonight", "she wants the X red
  but I said no") are `nothing`, and food-safety questions are `other`, so FunctionGemma gets them.
- **Speed on the tablet:** 31.5 ms median per sentence (24 November), 38 ms in the whole stack (28 November).
- **Results**, the command model alone ("Results" below has every set): 0 wrong actions on the built-in,
  hand-written, ask-and-nothing, TV-names and near-names sets; on blind set 4 (its one use), 140 of 208 passed with 1
  wrong action in-domain and 6 on do-nothing cases.
- **Known gaps:** unusual names ("beedrom", "cena romantica") sit near the threshold and move with every retrain; "the
  X is way brighter than the old one" and "she'd like the X a warmer white but it's fine as it is" are still acted
  on; value corrections other than a brightness step ("no, 40") go to FunctionGemma. Four TV requests are grabbed
  (iteration 14, below, tried to fix them and was not shipped): "what's on the tv" and "what's on tv" read the shopping
  list, "search for the bear on the tv" opens an app called "bear", "search on the tv" switches the TV on, and "search
  disney plus for frozen" opens Disney+ without searching (`EvalTest.KNOWN_GAPS`).

## How it works

```
sentence ──► WordPiece tokenizer ──► BERT encoder (4 layers, 256 wide) ──► intent + slot tags + confidence
                                                                              │
             intents.json (intent → tool table) + home's real names + last command
                                                                              │
                                     tool call  ◄──── fits ────┴──── does not fit ────► FunctionGemma
```

Before anything reads it, a word spelled letter by letter is joined back into one (`SpelledLetters`, in
`Assistant.handle` and `Assistant.choose`, typed and spoken requests alike): Parakeet wrote "turn on the
TV lights" as "T V lights", and "t v" matched no name of the home. Two or more single capital letters separated by
spaces or dots become one word ("T V", "T.V.", "B B C" → "TV", "BBC"); single letters in any case ("t v", from the
zipformer, whose capitals are made small) are joined only into a word of the home's own names (lights, groups, rooms,
scenes, aliases, TV apps), so "a" and a lone "I" stay words. It is a rule about writing letters, in no language's
words; text without such letters goes on unchanged, and the screen and the heard log keep what was heard.

1. **Model** (`nlu/`, plain Kotlin, no native code). `WordPieceTokenizer` is BERT's uncased tokenizer;
   `JointEncoder` is the encoder's forward pass (embeddings, attention, GELU feed-forward, layer norm) with an intent
   head on `[CLS]` and a BIO slot-tag head on every token; `JointNlu` puts the two together. Weights are int8 with
   one scale per row, dequantised at load except the word embeddings.
2. **Reading** (`assistant/.../Understanding.kt`): intent, slots (`target`, `level`, `amount`, `duration`, `label`,
   `tone`, `color`, `scene`, `app`, `place`, `day`, `device`, `routine`, and for alarms, reminders and lists `time`,
   `repeat`, `task`, `item`, `list`) and a confidence: the lower of the intent probability and the least certain token's tag
   probability.
3. **Planning** (`assistant/.../CommandPlanner.kt`) uses only data: the intent's row of
   `nlu/assets/nlu/en/intents.json`, the slot values, the home's real names through `EntityResolver`, and the
   previous command. Slot values are converted by small tested functions (`SlotValues`: "forty percent" → 40, "an
   hour and a half" → 5400 s, "warmer" → warm, "seven thirty" → 07:30). The sentence goes to FunctionGemma when:
   - the confidence is below the table's `threshold`;
   - the intent is `other`, has no row, or its tool is not in the app;
   - the model found a slot the row does not use ("turn on the kitchen at forty" would lose the forty);
   - a value does not convert ("make it cosy", "weather on Monday"): the safety net that keeps wrong actions near
     zero;
   - a follow-up comes after the TV or a scene, or while FunctionGemma is in the conversation ("it" may be something
     said there).
4. **Follow-ups** are ordinary intents without a target: "turn it off" is `lights_off` with no `target`, so the
   planner uses the last command's target, or the TV when that was last (`or_last`). "And the bedroom?" is
   `followup_target`, which repeats the last lights call with a new target. "Undo" restores the snapshot `Assistant`
   keeps. Context expires after 90 seconds.
5. **Nothing, ask and corrections.** The app answers these at once, without FunctionGemma (`AssistantReply.outcome`
   is `DECLINED` or `ASKED`):
   - `nothing` ("don't turn off the hall", "she switched it off", "Tom, can you turn the kitchen off?", "never
     mind", remarks): "Okay, I'll leave things as they are." No action.
   - `ask` ("do the thing", "make it nicer"): "What would you like me to do?"
   - Both sentences are in the replies catalogue (`planner.decline`, `planner.vague` in
     `core/src/main/resources/lang/en/replies.properties`); `intents.json`'s `reply` names the key.
   - **Which light is meant is decided by code, not the model.** `EntityResolver.lookupLights` says whether the
     target words fit one light, group or room, several, or none. Several: "Which one do you mean: Floor Lamp or
     Bedside Lamp?". None: "I don't know a light called garage. Which one do you mean?". A follow-up with nothing to
     follow: "Which lights do you mean?". Code never picks one of several: the call waits (`Plan.Ask.pending`) and the
     answer completes it ("the floor lamp", read as `followup_target`), for the next request only. A singular "the
     lamp" is asked about unless the home has only one lamp or one light.
   - **Corrections of the last lights command:** `correct_target` ("I meant the bedroom", "not the kitchen, the
     hall") takes the change back and repeats it with the new target; `correct_other` ("no, the other one") takes it
     back and asks which; `correct_less` ("not that much") takes back half of the last brightness change. "No, go
     back" is `undo`. A correction after the TV, a scene or an absolute level goes to FunctionGemma. The model reads
     only the current sentence, so "no" alone is not seen as a correction.
   - A household's exact routine phrase still wins over a question or a refusal ("the usual").

Nothing in the assistant looks at the words of a sentence to decide what it means. The old hand-written rules
(`FastPath.kt`, `FollowUp.kt`, a mishearing table) are gone; mishearings ("twitch the lights on", a lost first word)
are part of the training data instead.

## Intents

`lights_on`, `lights_off`, `lights_toggle`, `lights_set_brightness`, `lights_brighter`, `lights_dimmer`,
`lights_white`, `lights_color`, `scene_activate`, `tv_on`, `tv_off`, `tv_play`, `tv_pause`, `tv_stop`, `tv_next`,
`tv_previous`, `tv_rewind`, `tv_fast_forward`, `tv_mute`, `tv_unmute`, `tv_home`, `tv_back`,
`tv_up`/`down`/`left`/`right`, `tv_select`, `tv_menu`, `tv_settings`, `tv_channel_up`/`down`,
`tv_volume_up`/`down`, `tv_set_volume`, `tv_open_app`, `timer_start`, `timer_cancel`, `timer_status`, `time_time`,
`time_date`, `weather`, `news`, `home_status`, `followup_target`, `undo`, `run_routine`, `nothing`, `ask`,
`correct_target`, `correct_other`, `correct_less`, `other`.

Alarms, reminders and lists, one intent per action of the real tools (`core/TimeTools.kt`), each row a constant
`action`:

| Intent | Tool call | Slots → arguments |
|---|---|---|
| `alarm_set` | `alarm` set | `time` (required), `day`, `repeat`, `label` |
| `alarm_cancel` | `alarm` cancel | `time`; `day` accepted, not used |
| `alarm_cancel_all` | `alarm` cancel_all | none ("cancel all alarms for tomorrow" goes to FunctionGemma) |
| `alarm_list` | `alarm` list | `day` accepted, not used |
| `alarm_stop` / `alarm_snooze` | `alarm` stop / snooze | snooze: `duration` → `minutes` (integer, "ten more minutes" → 10) |
| `reminder_set` | `reminder` add | `task` → `text` (required), `time`, `day`, `duration` → `in` |
| `reminder_list` / `reminder_cancel_all` | `reminder` list / cancel_all | |
| `reminder_cancel` | `reminder` cancel | `task` → `about` |
| `list_add` / `list_remove` | `lists` add / remove | `item` → `items` (required), `list` |
| `list_show` / `list_clear` | `lists` read / clear | `list` |

Times, days, repeats, durations and items go to the tools as said ("half past six", "every weekday", "eggs and
bread"), because the tools read those words themselves (`ClockWords`, `ListBook.splitItems`). The planner only checks
that the tool will understand them (`clock_said`, `day_said`, `repeat_said`, `duration_said`: "half six" or "next
week" go to FunctionGemma) and normalises two values: snooze `minutes` to an integer, and the list name to `shopping`
or `todo` (`list_name`; any other list goes to FunctionGemma).

There is **no kitchen intent**. Conversions, cooking times, food safety, "everything except" requests and
acknowledgements ("thanks") are `other`, so FunctionGemma answers them.

## Retraining

The folder's own map (runtime code, training scripts, data, assets) is [nlu/README.md](../nlu/README.md).

```
nlu/train.sh                                   # about 5 minutes on an M2, about 10 on 4 idle x86 cores
./gradlew :nlu:test :assistant:test :assistant:eval
```

`train.sh` makes a virtualenv with the pinned packages (`nlu/requirements.txt`), downloads CLINC150 at a pinned
revision (checked by SHA-256), generates the data (`nlu/train/generate.py`, seed 13), fine-tunes
`google/bert_uncased_L-4_H-256_A-4` (`nlu/train/train.py`, deterministic kernels) and writes
`nlu/assets/nlu/en/model.bin`, `vocab.txt` and the Kotlin parity fixtures (`nlu/train/export.py`). The app packages
`nlu/assets` as assets; the JVM tests and the evaluation read the same files.

The pins need Python 3.11–3.14. `train.sh` uses `NLU_PYTHON` if set, else uv's managed 3.12, else
`python3.12`/`3.13`/`3.11`/`python3`, and stops if the interpreter is too old or, on Apple silicon, an x86_64 build
(Intel Homebrew under Rosetta gets no current torch wheels). Training is CPU only, the reproducible path. It runs
with macOS's bash 3.2.

```
~/.local/bin/uv python install 3.12          # arm64 CPython; train.sh then finds it
# Smoke run that leaves nlu/assets and the parity fixtures alone (about 4 minutes on a fresh venv):
NLU_WORK=/tmp/nlu NLU_SCALE=0.05 NLU_EPOCHS=1 NLU_ASSETS=/tmp/nlu/assets NLU_FIXTURES=/tmp/nlu/parity nlu/train.sh
```

Other settings: `NLU_SCALE` scales the generated sentences (CLINC150 "other" is not scaled); `NLU_ASSETS` and
`NLU_FIXTURES` redirect the export; `NLU_BASE`, `NLU_EPOCHS`, `NLU_LR`, `NLU_SEED` and `NLU_VENV` override the
defaults above.

**Another language.** The folder is the English language pack's: each pack names its command model's folder as
`nlu=<folder>` in `core/src/main/resources/lang/<tag>/pack.properties` (`nlu=nlu/en`), and the app, the Gradle test
and evaluation tasks and `ModelUnderstanding.findModelDir` read it from there. A model for another language goes in
`nlu/assets/nlu/<tag>/`; train it with `NLU_ASSETS=$PWD/nlu/assets/nlu/<tag> nlu/train.sh` and that language's
templates ([ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md)).

**Adding sentences without moving the rest.** Since iteration 11, new kinds of sentence are **added on top from their
own random stream** (`generate.py`: the device-named lights, `EXCEPT_OTHER`, `FOOD_SAFETY_COUNT`, `REMARK_COUNT`,
`REMARK_POSITIVE_COUNT`), so every earlier sentence stays the same and in the same order. Setting such a count to 0
gives the previous iteration's data exactly. Merging new templates into an existing list instead changes the whole
random stream, and has each time lost unrelated commands to the threshold.

**Adding an intent** (as was done for alarms, reminders and lists):

1. Add its sentences to `nlu/train/templates.py` under a new intent name, with slots in brackets, e.g.
   `"alarm_set": [(5, "<PRE> (set|make) an alarm (for|at) [TIME]")]`. Reuse slot generators or add one in
   `generate.py` (and its slot name in `grammar.py`'s `SLOT_OF`). Remove matching sentences from `OTHER`, and the
   matching CLINC150 intents from `CLINC_EXCLUDE_IDS`'s complement (they are "other" otherwise). Give it a count in
   `COUNTS`.
2. Add its row to `nlu/assets/nlu/en/intents.json`, e.g.
   `"alarm_set": {"tool": "alarm", "args": {"action": "set"}, "slots": {"time": {"arg": "time", "as": "clock_said", "required": true}}}`
   (converters: `text`, `percent`, `step`, `count`, `seconds`, `minutes`, `clock_time`, `clock_said`, `day_said`,
   `repeat_said`, `duration_said`, `list_name`, `white_tone`, `color`, `day`, `scene`, `light_target`,
   `status_target`, `tv_app`, `ignore`). A row whose tool the app does not register is ignored.
3. Run `nlu/train.sh`, then the tests and `./gradlew :assistant:eval`; add a few cases to the hand-written sets in
   `nlu/data`.

No Kotlin changes are needed unless a slot needs a new kind of conversion (`CommandPlanner.convert`).

**How a retrain is accepted** (since iteration 12): a variant is discarded when any known-good sentence of the tests
moves below the threshold, even if the totals improve. Then the sets below are run once, the blind sets last and for
totals only.

## Evaluation

`./gradlew :assistant:eval` runs `assistant/src/main/resources/eval/templates.json` and the hand-written sets
`nlu/data/handwritten-test.json` and `nlu/data/ask-nothing-test.json` on the sample home.
`./gradlew :assistant:evalBlind -Pcases=… -Phome=…` runs any case file on any home file (absolute paths;
`-Pnlu=DIR` scores other weights). Each prints per-category scores, wrong actions, coverage, a per-intent confusion
table, a threshold sweep and the time per sentence. Without FunctionGemma, "passed" counts only what the command
model does itself; the rest is "sent to the language model".

Lights are judged by their effect on the devices. Alarm, reminder and list calls too (`eval/AgendaJudge.kt`): the
expected call and the call made each run through the real tool on their own copy of a fixed agenda at a fixed clock
(Wednesday 10:00), and must leave the same alarms, reminders and items. So "half past six" and "6:30" are the same
alarm, and another hour, day, text or list is a wrong action. Calls that change nothing there (list, stop, read) are
compared by action, snooze by its minutes; the other information tools by their arguments.

| Set | Size | What it is | Held out? |
|---|---|---|---|
| Generated | 75k train (12k of them CLINC150 "other"), 9k validation | validation uses held-out name lists and another seed | – |
| Dev, `nlu/data/dev.txt` | 254 sentences, intent and slots marked | used to choose model and settings; its failures were read | no |
| Built-in, `eval/templates.json` | 483 templates → 604 cases (alarms, reminders and timers 158, lists 93, kitchen 36) | its phrasings were folded into the generator by hand | no |
| Hand-written, `nlu/data/handwritten-test.json` | 137 templates → 258 cases | written before the generator, never trained on; only its wrong actions were looked at, once | mostly |
| Ask and nothing, `nlu/data/ask-nothing-test.json` | 55 templates → 99 cases (58 ask for nothing, 10 vague, 10 corrections, 13 look-alikes, 8 TV apps) | never trained on, but by the same author | mostly |
| Remarks dev, `nlu/data/remarks-dev.json` | 50 templates → 122 cases (98 remarks, 24 look-alike requests) | written for iteration 13 before its templates; never trained on | mostly |
| Near names, `nlu/data/near-names-test.json` on `near-names-quirks.json` | 8 | a room "Bedroom" and a scene spelled "beedrom": the exact name must win (`NearNamesTest`) | no |
| TV names, `nlu/data/tv-names-test.json` on `tv-names-quirks.json` | 27 | "TV" is a light group, a room, a scene and the TV: "the TV lights" is the group (`TvNamedLightsTest`) | no |
| Blind sets 1–5, `evaluation/blind*/` | 302, 154, 197, 208, 215 | written by someone who never saw the generator; totals only | yes |

Run a non-default set with, for example,
`./gradlew :assistant:evalBlind -Pcases=$PWD/nlu/data/remarks-dev.json -Phome=sample` or
`./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind4/cases.json -Phome=$PWD/evaluation/blind4/home.json`.

## Results

Iteration 13, the command model alone, threshold 0.88. "Handled" means the command model acted or answered itself;
everything else went to FunctionGemma. A **wrong action** is a handled case whose effect was not acceptable.

| Set | Passed | Wrong actions, in-domain / do-nothing | Handled in-domain |
|---|---|---|---|
| Built-in, 604 | 516 | 0 / 0 | 85.3% |
| Hand-written, 258 | 243 | 0 / 0 | 92.8% |
| Ask and nothing, 99 | 94 | 0 / 0 | 83.3% |
| TV names, 27 | 27 | 0 / 0 | 100% |
| Near names, 8 | 8 | 0 | 100% |
| Remarks dev, 122 | – | 0 / 2 | 95.8% |
| Blind set 1, 302 | 214 | 10 / 8 | 68.5% |
| Blind set 2, 154 | 127 | 0 / 4 | 76.8% |
| Blind set 3, 197 | 140 | 2 / 2 | 57.3% |
| Blind set 4, 208 | 140 | 1 / 6 | – |

On blind set 4, iteration 13 and FunctionGemma v4 together get 161 of 208 right with 12 wrong actions (iteration 12:
159 and 12): [MODEL-PLAN.md](MODEL-PLAN.md).

Validation 98.8% intent / 97.6% exact, dev 98.8 / 97.6; int8 and float agree on 566 of 568 parity sentences.

### Iterations

| It. | Date | Change | Outcome |
|---|---|---|---|
| 7 | 24 Nov | first shipped model, replaces the rules | blind set 1: 69.8% handled, 17 wrong (rules: 43.7%, 9) |
| 9 | 24 Nov | alarm, reminder and list intents | built-in 88.8% handled, 0 wrong; blind set 1 62.2% handled, 15 wrong |
| 10 | 25 Nov | `nothing`, `ask`, corrections, TV apps | hand-written wrong actions 3 → 0; blind set 2 wrong on do-nothing 6 → 3 of 55 |
| 11 | 27 Nov | lights, rooms and scenes named like the TV | TV names 13 → 27 of 27 (2 wrong actions → 0) |
| 12 | 27 Nov | "everything except" and "the other rooms" as `other` | the "bedroom off" wrong action gone; ask-and-nothing 94 → 90 passed (passed on, not wrong) |
| 13 | 28 Nov | remarks as `nothing`, food-safety questions as `other` | remarks dev wrong actions 12 → 2; blind set 4 138 → 140 passed |
| 14 | 29 Nov | TV status questions and TV searches as `other` | **not shipped**: no variant kept every known-good sentence (below) |

**Iteration 14 (29 November, not shipped).** Meant to send what FunctionGemma data v7 answers with `tv_status` and
`search_tv` to it: iteration 13 reads "what's on the tv" and "what's on tv" as the shopping list (0.96, 0.91), "search for
the bear on the tv" as opening an app called "bear" (0.94) and "search on the tv" as switching the TV on (0.90).
`templates.TV_OTHER` (21 templates, labelled `other`: what the TV is showing or playing, which app is open, searches on
the whole TV and in an app, a search with no words) and `TV_QUERIES` (what is searched for, never labelled) were added
on top from their own stream (seed + 31), with plain commands of the intents they look like from another (seed + 37:
lists read, the TV on and off, apps opened, status questions, play). No word list or rule. `generate.py --held-out`
(train.sh passes blind sets 1–6) drops any new sentence equal to a blind request or earlier turn, case and punctuation
aside: 2–4 a variant were dropped, unread. (The older data, iterations 7–13, has 98 sentences equal to a blind
sentence, mostly short commands and CLINC150 lines; they are left as they were, the same for both iterations.) The
built-in set had 22 new cases for the TV tools (626 in all). Iteration 13 on the sets, then the variants:

| Variant | Change | Built-in 626 (wrong) | Hand-written 258 | Ask-nothing 99 | Near names 8 | TV names 27 | Remarks 122 (wrong) |
|---|---|---|---|---|---|---|---|
| iteration 13 | | 522 (1) | 243 | 94 | 8 | 27 | 119 (2) |
| a | 900 `other`, 1,200 commands in the intents' proportions | 515 (0) | 240 | 92 | 8 | 27 | 119 (0) |
| **b** | 600 `other`; commands: list read 400, app 400, TV on 200, off 150, status 200, play 150 | **522 (0)** | **243** | **94** | **8** | **27** | **121 (0)** |
| c | b from streams + 41 and + 43 | 519 (1) | 243 | 91 | 7 | 27 | 121 (0) |
| d | b with 900 lists read | 515 (1) | 241 | 93 | 8 | 27 | 118 (3) |
| e | d from streams + 41 and + 43 | 521 (0) | 243 | 92 | 8 | 27 | 119 (2) |
| f | b with 900 plain lights commands | 520 (1) | 245 | 93 | 8 | 27 | 118 (2) |
| g | b from streams + 31 and + 47 | 517 (1) | 246 | 92 | 8 | 27 | 120 (0) |
| h | f from streams + 41 and + 47 | 518 (0) | 242 | 92 | 8 | 26 | 117 (3) |
| i | b from streams + 53 and + 59 | 522 (0) | 243 | 93 | 7 | 26 | 121 (0) |
| j | b with 900 plain lights commands, streams + 31 and + 61 | 521 (1) | 243 | 91 | 7 | 27 | 119 (1) |

Only b held every total, and it fixed all three misroutes on dev phrasing on a dev list written for
it: all 20 status and search wordings, the three misroutes among them, reached FunctionGemma; "what's on the shopping list", "put netflix on", "turn on the tv"
stayed). It was discarded by the rule above: "dim the lamp" no longer asks which lamp (`AskAndNothingTest`), and "what's
on the shopping list" and "what's on the grocery list" went to FunctionGemma instead of reading the list (five other
built-in sentences moved the other way). As in iteration 13, what moved was mostly the confidence on names and slots,
which changes with every retrain. The generator keeps the templates with both counts at 0 (`TV_OTHER_COUNT`,
`TV_POSITIVES`), which gives iteration 13's data exactly (90,665 sentences), and records b's settings for the next try.
Variants b to j were trained with 2–3 CPU threads each, two or three at once.

**Iteration 13.** `templates.REMARKS` (25 templates, labelled `nothing`): observations that say when or how often
("the X gets so bright after lunch"), tags and questions ("why is the X always so dim"), other people's wishes
reported or refused, "I'd leave the X as it is", and things left on. A complaint about now with "too" stays a
request ("it's too dark in the X"). Added on top: 600 remarks (seed + 17), 1,500 plain commands of the intents they
look like (seed + 29), and the 600 `FOOD_SAFETY_OTHER` sentences, trained for the first time. Data 88,086 → 90,665
sentences. Nine variants were trained; all but the shipped one lost an unusual name ("beedrom", "cena romantica",
"pause the TV" on the TV-names home) below the threshold:

| Variant | Change | Why discarded |
|---|---|---|
| a | 1,000 remarks, no plain commands | "turn the tv down" pressed the remote's Down key; "turn on beedrom" below 0.88 |
| b | 600, the "I wouldn't turn …" templates at lower weight | "dim the lamp" no longer asks which lamp |
| c, d | the "I wouldn't dim the X" template removed; 600 and 400 | "turn on beedrom" |
| e | "I wouldn't turn off the X" removed for lights | "pause the TV" on the TV-names home |
| f, g, h, j | e from other streams, or with 800 / 1,200 / 1,500 plain commands | beedrom, cena romantica or the TV-room lights |
| **i** | **e with 1,500 plain commands from seed + 29** | **shipped** |

In every failure the intent was right (0.93–1.00); what fell was the slot-tag confidence on the unusual name, which
moves between 0.5 and 0.98 from one retrain to the next. Against iteration 12, blind sets 1–3 together went from 483
to 481 passed and 25 to 26 wrong actions; blind set 4 and the readable sets decided. The six terse food-safety
questions iteration 12 answered as the weather ("safe temperature for chicken", "pork temperature") are now `other`.

**Iteration 12.** Twelve `EXCEPT_OTHER` templates ("everything off except the X", "the other rooms too", "the rest of
the house") give 1,900 `other` sentences. Iteration 10 had read "switch everything off but leave the bedroom on" as
"bedroom off", and "now the other rooms as well" as a correction. Two variants that also added acknowledgement
templates each moved "dim the lamp" below the threshold and were discarded. Tested in `ExceptUnderstandingTest` and
`AcknowledgementTest`.

**Iteration 11.** Some homes have a group, room, or scene named "TV" alongside the TV itself; "turn off the TV lights"
sometimes turned off the TV, and "set the TV lights to 30 percent" set every light. In training, every "tv" had
been the TV. The data now has rooms, groups and scenes named after a device (`names.DEVICE_NAMES`), always said with a
light or room word, or with "scene" or "mode"; 2,398 sentences added on top. The planner reads the TV's name in a
lights reading as the light, group or room of exactly that name when the home has one, and sends a lights reading
that also marks the TV to FunctionGemma, never to "all lights".

**Iteration 10.** 83.8k generated sentences plus 12k CLINC150: `nothing` 3,048, `ask` 622, the three corrections
2,249, `undo` 993 with "no, go back", and `tv_open_app` 2,171 with about 90 app names and hard negatives ("I watched
Netflix yesterday"). On the ask-and-nothing set: 72 → 89 right, wrong actions 8 → 0. Speed unchanged (28–30 ms on the
Mac).

**Iteration 9.** The 14 alarm, reminder and list intents with hard negatives against timers, home status and talk
about alarms; built-in time cases 24 → 151 of 158 passed. On blind set 1, which has no alarm or list cases, it
handled less (62.2% against 69.8%): 14 more intents share the same encoder, and confidence on unusual names fell.

### Threshold

Iteration 7 on its sets (handled / correct when handled / wrong actions, in-domain + negative):

| Threshold | Built-in | Hand-written | Blind set 1 |
|---|---|---|---|
| 0.00 | 94.3% / 100% | 98.2% / 98.6% / 3 | 77.9% / 87.5% / 12 + 11 |
| 0.70 | 92.5% / 100% | 96.3% / 98.6% / 3 | 72.1% / 88.8% / 10 + 9 |
| 0.85 | 90.1% / 100% | 92.2% / 98.5% / 3 | 70.3% / 89.0% / 10 + 8 |
| **0.88** | 89.2% / 100% | 91.7% / 98.5% / 3 | **69.8% / 89.5% / 10 + 7** |
| 0.95 | 87.3% / 100% | 89.0% / 98.5% / 3 | 62.6% / 92.3% / 7 + 4 |
| 0.99 | 76.4% / 100% | 75.7% / 100% / 0 | 50.0% / 93.8% / 5 + 2 |

Most of the safety comes from the planner, not the threshold: even at 0 the model never acted on the built-in and
hand-written negatives, because names outside the home, values that do not convert and unused slots all go on. The
blind wrong actions are confident mistakes, which the threshold removes only slowly. **Why 0.88:** it is the highest
value at which the spoken commands of `:speechcheck:test` still pass (the recogniser's "Turn off the kitchen island."
scores 0.89). This is a pragmatic engineering threshold, not an optimal sweep.

### Model choice

All on the same generated data; validation = held-out names and seed; "exact" = intent and all slots right.

| Model | Size | Val intent / exact | Dev intent / exact | Notes |
|---|---|---|---|---|
| L2-H128 | 4.4M | 95.6 / 87.6 | 96.6 / 93.1 | 2.5 ms |
| L4-H128 | 4.8M | 98.3 / 94.9 | 98.9 / 98.3 | 4.5 MB, ~4× faster; weaker on unseen names |
| L2-H256 | | 98.8 / 96.5 | 98.3 / 95.4 | |
| **L4-H256** | **11.1M** | **99.0 / 97.9** | **98.9 / 97.7** | **shipped** |
| MiniLM-L6 | 22.6M | – | – | not finished: over 35 min an epoch, 2× the latency and size |

L4-H256 is 3 points better than L4-H128 on held-out names, which is what a new home looks like, at 15–20 ms instead of
4–5 ms on the Mac. L4-H128 is the choice if the tablet turns out slow or the size matters:
`NLU_BASE=google/bert_uncased_L-4_H-128_A-2 NLU_LR=3e-4 nlu/train.sh`.

**Size:** `model.bin` 11.2 MB (7.8 MB of it the 30k-word embedding table), `vocab.txt` 0.23 MB. About 44 million
multiply-adds for a 14-token sentence.

## Runtime: why not ONNX Runtime

The speech library (sherpa-onnx 1.13.8) ships its own `libonnxruntime.so`, ORT 1.28.2, and its JNI libraries import
versioned symbols (`OrtGetApiBase@VERS_1.28.2`). `onnxruntime-android` 1.32.0 ships another file of the same name
that defines only `VERS_1.32.0`. The APK can hold one, and whichever is dropped leaves the other side's JNI library
unloadable. Pinning onnxruntime-android to 1.28.2 would tie the command model to the speech library's releases and
add a 36 MB library for a few matrix multiplies. So the encoder is plain Kotlin, checked against a NumPy forward pass
of the same int8 weights (largest logit difference under 2e-3, same predictions on every parity sentence) and against
the Python tokenizer (identical ids, accents, CJK, emoji and over-long words included).

## Not yet known on the tablet

- Accuracy on real voices and the real recogniser's output in a kitchen. The training noise imitates the
  synthetic-voice errors seen so far.
- Whether the first request after boot waits for the JIT (the app warms the model up at start).
