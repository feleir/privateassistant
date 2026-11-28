# Command understanding

Simple commands ("turn off the kitchen", "set a ten minute timer", "a bit brighter", "undo") are
understood by a small trained model on the tablet, not by hand-written patterns. Anything it is not
sure of goes to the language model (FunctionGemma 270M, our fine-tune; Gemma 4 E2B until 26 November 2026).

## How it works

```
sentence ──► WordPiece tokenizer ──► BERT encoder (4 layers, 256 wide) ──► intent + slot tags + confidence
                                                                              │
             intents.json (intent → tool table) + home's real names + last command
                                                                              │
                                     tool call  ◄──── fits ────┴──── does not fit ────► language model
```

1. **Model** (`nlu/`, plain Kotlin, no native code). `WordPieceTokenizer` is BERT's uncased tokenizer;
   `JointEncoder` is the encoder's forward pass (embeddings, attention, GELU feed-forward, layer norm)
   with an intent head on `[CLS]` and a BIO slot-tag head on every token. Weights are int8 with one
   scale per row (`model.bin`, 11 MB), dequantised at load except the word embeddings.
2. **Reading** (`assistant/Understanding.kt`): intent, slots (`target`, `level`, `amount`, `duration`,
   `label`, `tone`, `color`, `scene`, `app`, `place`, `day`, `device`) and a confidence: the lower of
   the intent probability and the least certain token's tag probability.
3. **Planning** (`assistant/CommandPlanner.kt`) uses only data: the row of `nlu/assets/nlu/en/intents.json`
   for the intent, the slot values the model extracted, the home's real names through `EntityResolver`,
   and the previous command. Slot values are converted by small tested functions (`SlotValues`:
   "forty percent" → 40, "an hour and a half" → 5400 s, "warmer" → warm, "seven thirty" → 07:30).
   The sentence goes to the language model when:
   - the confidence is below the table's `threshold`;
   - the intent is `other`, or has no row, or its tool is not in the app;
   - the model found a slot the row does not use ("turn on the kitchen at forty" would lose the forty);
   - a value does not convert ("make it cosy", "weather on Monday") — the safety net that keeps
     wrong actions near zero;
   - a follow-up comes after the TV or a scene, or while the language model is in the conversation
     ("it" may be something said there).
4. **Follow-ups** are ordinary intents without a target: "turn it off" is `lights_off` with no
   `target`, so the planner uses the last command's target, or the TV when that was last
   (`or_last`). "And the bedroom?" is `followup_target`, which repeats the last lights call with a
   new target. "Undo" restores the snapshot `Assistant` keeps. Context expires after 90 seconds.
5. **Nothing, ask and corrections** (iteration 10). The model can also say that a sentence asks for
   nothing, that it is too vague, or that it corrects the last command; the app answers these at
   once, without loading the language model (`AssistantReply.outcome` is `DECLINED` or `ASKED`):
   - `nothing` ("don't turn off the hall", "she switched it off", "Tom, can you turn the kitchen
     off?", "the lamp is already on", "I'll do it myself", "never mind"): "Okay, I'll leave things
     as they are." No action.
   - `ask` ("do the thing", "make it nicer"): "What would you like me to do?"
   - The two sentences are in the replies catalogue (`planner.decline`, `planner.vague` in
     `core/src/main/resources/lang/en/replies.properties`); `intents.json`'s `reply` names the key.
   - **Questions about the home, decided by code, not the model.** The model reads the intent and
     the target words; `EntityResolver.lookupLights` says whether those words fit one light, group or
     room, several, or none. Several ("the lamp" with a Floor Lamp and a Bedside Lamp, "ceiling" with
     two ceilings): "Which one do you mean: Floor Lamp or Bedside Lamp?". None ("the garage"): "I
     don't know a light called garage. Which one do you mean?". A follow-up with nothing to follow
     and no conversation: "Which lights do you mean?". Code never picks one of several: the model's
     call waits (`Plan.Ask.pending`) and the answer completes it ("the floor lamp", "the bedside
     one", read as `followup_target`), for the next request only. A singular "the lamp" or "the
     light" used to mean every light (`resolveLights` drops "lamp" as a filler word); with no default
     room it is now asked about, unless the home has only one light or only one lamp.
   - Corrections of the last lights command, from the previous turn the `Assistant` keeps:
     `correct_target` ("I meant the bedroom", "not the kitchen, the hall") takes the last change
     back and repeats the call with the new target; `correct_other` ("no, the other one") takes it
     back and asks which; `correct_less` ("not that much") takes back half of the last brightness
     change. "No, go back" is `undo`. A correction after the TV, a scene or an absolute level goes
     to the language model. What the architecture cannot carry: "the other one" has no referent
     when nothing offered a choice, so the model's reading only takes the change back and asks;
     corrections of values other than a brightness step ("no, 40", "warmer than that") are left to
     the language model; and the model reads only the current sentence, so "no" alone, or a
     correction that only makes sense against the words of the last turn, is not seen as one.
   - An owner's exact routine phrase still wins over a question or a refusal ("the usual").

Nothing in the assistant looks at the words of a sentence to decide what it means. `FastPath.kt`,
`FollowUp.kt` and the mishearing repair table are gone; mishearings ("twitch the lights on", a lost
first word) are part of the training data instead.

## Intents

`lights_on`, `lights_off`, `lights_toggle`, `lights_set_brightness`, `lights_brighter`,
`lights_dimmer`, `lights_white`, `lights_color`, `scene_activate`, `tv_on`, `tv_off`, `tv_play`,
`tv_pause`, `tv_stop`, `tv_next`, `tv_previous`, `tv_rewind`, `tv_fast_forward`, `tv_mute`,
`tv_unmute`, `tv_home`, `tv_back`, `tv_up`/`down`/`left`/`right`, `tv_select`, `tv_menu`, `tv_settings`,
`tv_channel_up`/`down`, `tv_volume_up`/`down`, `tv_set_volume`, `tv_open_app`, `timer_start`,
`timer_cancel`, `timer_status`, `time_time`, `time_date`, `weather`, `news`, `home_status`,
`followup_target`, `undo`, `run_routine`, `nothing`, `ask`, `correct_target`, `correct_other`,
`correct_less`, `other`.

Alarms, reminders and lists, one intent per action of the real tools (`core/TimeTools.kt`), each
row a constant `action`:

| Intent | Tool call | Slots → arguments |
|---|---|---|
| `alarm_set` | `alarm` set | `time` (required), `day`, `repeat`, `label` |
| `alarm_cancel` | `alarm` cancel | `time`; `day` accepted, not used |
| `alarm_cancel_all` | `alarm` cancel_all | none ("cancel all alarms for tomorrow" goes to the language model) |
| `alarm_list` | `alarm` list | `day` accepted, not used |
| `alarm_stop` / `alarm_snooze` | `alarm` stop / snooze | snooze: `duration` → `minutes` (integer, "ten more minutes" → 10) |
| `reminder_set` | `reminder` add | `task` → `text` (required), `time`, `day`, `duration` → `in` |
| `reminder_list` / `reminder_cancel_all` | `reminder` list / cancel_all | |
| `reminder_cancel` | `reminder` cancel | `task` → `about` |
| `list_add` / `list_remove` | `lists` add / remove | `item` → `items` (required), `list` |
| `list_show` / `list_clear` | `lists` read / clear | `list` |

Times, days, repeats, durations and items go to the tools as said ("half past six", "this
afternoon", "every weekday", "eggs and bread"), because the tools read those words themselves
(`ClockWords`, `ListBook.splitItems`). The planner only checks that the tool will understand them
(`clock_said`, `day_said`, `repeat_said`, `duration_said`: "half six" or "next week" go to the
language model) and normalises two values: snooze `minutes` to an integer and the list name to
`shopping` or `todo` (`list_name`; any other list, such as "packing", goes to the language model).

## Retraining

```
nlu/train.sh                                   # about 10 minutes on 4 idle CPU cores
./gradlew :nlu:test :assistant:test :assistant:eval
```

`train.sh` makes a virtualenv with the pinned packages (`nlu/requirements.txt`), downloads CLINC150
at a pinned revision (checked by SHA-256), generates the data (`train/generate.py`, seed 13),
fine-tunes `google/bert_uncased_L-4_H-256_A-4` (`train/train.py`, deterministic kernels) and writes
`nlu/assets/nlu/en/model.bin`, `vocab.txt` and the Kotlin parity fixtures (`train/export.py`). The app
packages `nlu/assets` as assets; JVM tests and the evaluation read the same files.

The folder is the English language pack's: each pack names its command model's folder as `nlu=<folder>` in
`core/src/main/resources/lang/<tag>/pack.properties` (`nlu=nlu/en`), and the app, the Gradle test and evaluation
tasks (through the root `build.gradle.kts`) and `ModelUnderstanding.findModelDir` read it from there
(docs/I18N-PLAN.md, phase 0.7). A model for another language goes in `nlu/assets/nlu/<tag>/`; train it with
`NLU_ASSETS=$PWD/nlu/assets/nlu/<tag> nlu/train.sh` and that language's templates.

The pins need Python 3.11-3.14. `train.sh` uses `NLU_PYTHON` if set, else uv's managed 3.12, else
`python3.12`/`3.13`/`3.11`/`python3`, and stops if the interpreter is too old or, on Apple silicon,
an x86_64 build (Intel Homebrew under Rosetta gets no current torch wheels). Training is CPU-only
(the reproducible path). On an Apple M2 MacBook (16 GB, macOS bash 3.2):

```
~/.local/bin/uv python install 3.12          # arm64 CPython; train.sh then finds it
nlu/train.sh                                  # about 5 minutes: data 2 s, 1.2 min per epoch (4 threads)
# Smoke run that leaves nlu/assets and the parity fixtures alone (about 4 minutes on a fresh venv):
NLU_WORK=/tmp/nlu NLU_SCALE=0.05 NLU_EPOCHS=1 NLU_ASSETS=/tmp/nlu/assets NLU_FIXTURES=/tmp/nlu/parity nlu/train.sh
```

`NLU_SCALE` scales the generated sentences (CLINC150 "other" is not scaled); `NLU_ASSETS` and
`NLU_FIXTURES` redirect the export.

**Adding an intent** (as was done for alarms, reminders and lists):

1. Add its sentences to `nlu/train/templates.py` under a new intent name, with slots in brackets,
   e.g. `"alarm_set": [(5, "<PRE> (set|make) an alarm (for|at) [TIME]")]`. Reuse slot generators or
   add one in `generate.py` (and its slot name in `grammar.py`'s `SLOT_OF`). Remove matching
   sentences from `OTHER`, and the matching CLINC150 intents from `CLINC_EXCLUDE_IDS`'s complement
   (they are "other" otherwise). Give it a count in `COUNTS`.
2. Add its row to `nlu/assets/nlu/en/intents.json`, e.g.
   `"alarm_set": {"tool": "alarm", "args": {"action": "set"}, "slots": {"time": {"arg": "time", "as": "clock_said", "required": true}}}`
   (converters: `text`, `percent`, `step`, `count`, `seconds`, `minutes`, `clock_time`, `clock_said`,
   `day_said`, `repeat_said`, `duration_said`, `list_name`, `white_tone`, `color`, `day`, `scene`,
   `light_target`, `status_target`, `tv_app`, `ignore`).
   A row whose tool the app does not register is ignored (the sentence goes to the language model).
3. Run `nlu/train.sh`, then the tests and `./gradlew :assistant:eval`; add a few cases to the
   hand-written sets in `nlu/data`.

No Kotlin changes are needed unless a slot needs a new kind of conversion (`CommandPlanner.convert`).

## Evaluation

`./gradlew :assistant:eval` runs `assistant/src/main/resources/eval/templates.json` and the
hand-written test sets `nlu/data/handwritten-test.json` and `nlu/data/ask-nothing-test.json` on the sample home;
`./gradlew :assistant:evalBlind -Pcases=… -Phome=…` runs any case file on any home file (the blind
set). Each prints per-category scores, wrong actions, coverage, a per-intent confusion table, a
threshold sweep and the time per sentence. Without the language model, "passed" counts only what
the command model does itself; the rest is "sent to the language model".

Lights are judged by their effect on the devices. Alarm, reminder and list calls are judged the same
way (`eval/AgendaJudge.kt`): the expected call and the call made each run through the real tool on
their own copy of a fixed agenda, at a fixed clock (Wednesday 10:00), and the alarms, reminders and
list items they leave must be the same. So "half past six" and "6:30", or "4" with "this afternoon"
and "4 pm" with "today", are the same alarm, and another hour, day, text or list is a wrong action.
Calls that change nothing there (list, stop, read) are compared by action, snooze by its minutes.
The other information tools are still compared by their arguments.

Data sets:

- **Generated** (train 75k including 12k CLINC150 sentences as "other", validation 9k): validation uses held-out name lists and a different seed.
- **Dev** (`nlu/data/dev.txt`, 254 hand-written sentences, intent and slots marked: the original 206, of which
  the last 32, for alarms, reminders and lists, were added with those intents, then 48 for `nothing`, `ask`, the
  corrections and TV apps): used to choose model and settings. Its
  failures were looked at to fix data problems, so it is not a test.
- **Hand-written test** (`nlu/data/handwritten-test.json`, 137 templates, filled from the sample home): written before
  the generator, never trained on. Its failures were not used for tuning, except the wrong actions,
  which were looked at once (all three are "no, go back" after a lights command, read as the TV's Back
  key). When the alarm, reminder and list intents were added, three of its "negative" cases ("set an
  alarm for seven", "add eggs to the shopping list", "remind me to call the dentist tomorrow") had
  been written as "nothing" because the app had no such tools; they now expect the tool call.
- **eval/templates.json** (552 cases, 158 of them alarms, reminders and timers and 93 lists): its
  phrasings were folded into the generator's phrase lists by hand, so it is not held out; it shows the
  model does what the old rules did and covers the tools' phrasings.
- **Ask and nothing** (`nlu/data/ask-nothing-test.json`, 55 templates → 99 cases): sentences that
  ask for nothing (58), vague and ambiguous ones (10), corrections with the turn before (10),
  look-alike requests (13) and TV apps (8), on the sample home. Written before the generator's new
  templates and never trained on, but by the same author, so it is not independent; blind set 2
  is the real test. Two of its look-alikes failing in an intermediate run led to a generic hard
  positive ("don't turn off the X, turn off the Y"), not to its own phrasings.
- **Remarks dev** (`nlu/data/remarks-dev.json` on the sample home, 50 templates → 122 cases): remarks, observations,
  reported and refused wishes about the lights, the TV and other devices (98, nothing), and 24 look-alike requests.
  Written for iteration 13 before its `REMARKS` templates and never trained on, but by the same author; not blind. Run
  with `./gradlew :assistant:evalBlind -Pcases=$PWD/nlu/data/remarks-dev.json -Phome=sample`.
- **Near names** (`nlu/data/near-names-test.json` on `nlu/data/near-names-home.json`, 8 cases): a home
  like the owner's, with a room "Bedroom" and a scene the owner spelled "beedrom". A room's exact name
  must beat a scene's close one ("set the bedroom to 30 percent") and a scene's exact name a room's
  close one ("turn on beedrom"). Not blind; `OwnerHomeTest` runs it, or
  `./gradlew :assistant:evalBlind -Pcases=$PWD/nlu/data/near-names-test.json -Phome=$PWD/nlu/data/near-names-home.json`.
- **TV names** (`nlu/data/tv-names-test.json` on `nlu/data/tv-names-home.json`, 27 cases): the owner's home,
  where "TV" is a light group and room (the lights in the TV area), a scene and the TV. "The TV lights" must be
  the group, "the TV" the TV, "the TV scene" the scene. Not blind (written with the fix); `TvNamedLightsTest`
  runs it, or `./gradlew :assistant:evalBlind -Pcases=$PWD/nlu/data/tv-names-test.json -Phome=$PWD/nlu/data/tv-names-home.json`.
- **Blind sets** (not under `nlu/`, and none of them trained on): `eval-blind/` (set 1, 302 cases on a home with
  unusual names, written by someone who never saw the generator), `eval-blind2/` (set 2, 154 cases, 55 of them
  do-nothing or ambiguous) and `eval-blind3/` (set 3, 197 cases, 73 do-nothing or ambiguous), each a
  `*-eval.json` with its `*-home.json` and a README on how it was written and may be used. Totals only; run with
  `./gradlew :assistant:evalBlind -Pcases=$PWD/eval-blind2/blind2-eval.json -Phome=$PWD/eval-blind2/blind2-home.json`.

## Results

Shipped: `google/bert_uncased_L-4_H-256_A-4` fine-tuned 3 epochs (lr 1.5e-4, word embeddings
frozen), threshold **0.88**. Numbers without the language model: "handled" means the command model
acted (or answered) itself; everything else went to the language model. A **wrong action** is a
handled case whose effect was not acceptable. The old rules are `FastPath`/`FollowUp` at commit
c934546, run through the same harness.

### Remarks and refused wishes as nothing (iteration 13, 28 November)

**Problem.** Iteration 12 acted on remarks that ask for nothing. Three were found in the re-score of 28 November
(docs/MODEL-PLAN.md, data v4): "the porch is really dark tonight" (brighter), "the galley gets so bright in the afternoon"
(dimmer), "the kids want the canoe light purple but I said no" (purple). A held-out dev list written for this round,
before its templates, shows the same: iteration 12 makes 12 wrong actions on its 98 remark cases.
That list is `nlu/data/remarks-dev.json` (40 remark templates and 10 look-alike requests, 122 cases on the sample home).

**Fix.** `templates.REMARKS`, 25 templates labelled `nothing`:
- observations that say when, how often or in the past ("it's always dark in the X in winter", "the X gets so bright
  after lunch", "the X was so dim at the party"), with a tag ("the X is so bright, isn't it"), or as a question ("why
  is the X always so dim");
- other people's wishes, reported or refused ("<person> wants the X red but I said no", "<person> likes the X blue",
  "<person> keeps turning the X purple");
- "I wouldn't switch off the TV yet", "I'd leave the X as it is";
- things left on ("the X was on all night", "someone left the X on all day", the TV, other devices).

A complaint about now with "too" stays a request: "it's too dark in the X" and "the X is way too bright" are built-in
cases and lights_brighter / lights_dimmer templates. The remarks avoid "too" and the bare forms those templates already
have.

Like `EXCEPT_OTHER`, the remarks are **added on top from their own random stream** (`REMARK_COUNT = 600`, seed + 17,
595 sentences after duplicates), with meaning-safe noise. So are as many again of the plain commands they look like:
`REMARK_POSITIVE_COUNT = 1500` drawn from the lights on/off/brighter/dimmer/colour, scene and TV on/off/pause/volume
intents' own templates (seed + 29), 1,393 sentences after duplicates. Iteration 12's food-safety templates
(`FOOD_SAFETY_OTHER`, 591 `other` sentences) are trained for the first time. A check that rebuilds the data with the
three counts at 0 finds every one of iteration 12's 88,086 sentences unchanged and in the same order (90,665 now).
Same settings, seed 13. Validation 98.8 / 97.6 (iteration 12: 98.8 / 97.6), dev 98.8 / 97.6 (98.4 / 97.6); int8 and
float agree on 566 of 568 parity sentences.

**Variants discarded** (the rule since iteration 12: a known-good sentence moved below the threshold):

| Variant | Change | Why discarded |
|---|---|---|
| a | 1,000 remarks, no plain commands | "turn the tv down" pressed the remote's Down key (a new wrong action on the dev list); "turn on beedrom" below 0.88 |
| b | 600, the "I wouldn't turn …" templates at lower weight | "dim the lamp" no longer asks which lamp; "turn on cena romantica" passed on; "and then he said turn it off" no longer kept as said |
| c, d | the "I wouldn't dim the X" template removed; 600 and 400 | "turn on beedrom" |
| e | "I wouldn't turn off the X" removed for lights (kept for the TV) | "pause the TV" on the TV-names home |
| f | e from another stream (seed + 19) | beedrom, cena romantica, "pause the TV", "switch off the lights in the TV room" |
| g, h | e with 800 / 1,500 plain commands (seed + 23) | g: beedrom and the TV-room lights; h: cena romantica (0.67) |
| j | e with 1,200 plain commands | beedrom (0.68 in the float model) |
| **i** | **e with 1,500 plain commands from seed + 29** | **shipped** |

In every failure the intent was right (0.93–1.00): what fell was the slot-tag confidence on the unusual name
("beedrom", "cena romantica", "TV"), which moves between 0.5 and 0.98 from one retrain to the next. These sentences are on
a knife edge in every iteration; the plain commands moved them up on average but did not take the chance out. i is the
first variant to pass every test. It was then run on the sets below once.

**Results** (before = iteration 12 with this branch's code; numbers without the language model; blind sets totals only):

| Set | Passed, before → after | Wrong actions in-domain / do-nothing, before → after | Handled in-domain |
|---|---|---|---|
| eval/templates.json, 604 (now with 14 food-safety cases) | 511 → **516** | 0/0 → **0/0** | 84.4% → 85.3% |
| hand-written test, 258 | 241 → **243** | 0/0 → **0/0** | 91.0% → 92.8% |
| ask and nothing, 99 | 90 → **94** | 0/0 → **0/0** | 70.0% → 83.3% |
| TV names, 27 | 27 → **27** | 0/0 → **0/0** | 100% → 100% |
| near names, 8 | 8 → **8** | 0 → **0** | 100% → 100% |
| **remarks dev list, 122** (98 remarks, 24 requests) | – | 0/12 → **0/2** | 95.8% → 95.8% |
| blind set 1, 302 | 213 → **214** | 10/4 → **10/8** | 66.2% → 68.5% |
| blind set 2, 154 | 125 → **127** | 0/5 → **0/4** | 75.8% → 76.8% |
| blind set 3, 197 | 145 → **140** | 3/3 → **2/2** | 62.9% → 57.3% |

On the remarks dev list the command model now declines 60 of the 98 remarks itself (iteration 12: 29) and passes 36 on,
with no action. The two wrong actions left are both "she'd like the X a warmer white but it's fine as it is" (warm
white); iteration 12 made them too, with 10 others ("the X has been darker since we changed the bulbs", "the X is really
bright, isn't it", "my husband thinks the X is too harsh", "dad likes the tv up loud"). Its 24 requests ("dim the X",
"pause the tv", "it's too bright in the X", "make the X red") are all right or passed on as before. "Turn the tv
down" goes to the language model, as in iteration 12; it is not a template of any intent.

**What it loses** (all to the language model, none a wrong action):
- on the built-in cases, "turn on Movie Night", "ad milk to the shopping list", "tick off the butter" and "what do I
  have to do";
- on the hand-written set, "lamp in the Hall off" and "turn it down a little, the tv is too loud".

**What it gains:**
- on the built-in cases, four wake-up-light wordings, "get me up at quarter to seven", three list removals, "delete the
  dentist reminder" and two list questions;
- on the hand-written set, "candle light" in three rooms, "could the Hallway go green" and "lamp in the Bedroom/Dining
  Room off";
- on ask-and-nothing, the three unneeded questions on "don't leave the X on, switch it off" are gone.

The six terse food-safety questions iteration 12 answered as the weather ("safe temperature for chicken", "pork
temperature"…) are now `other` at 1.00 (they are close to the new templates, so this only shows the fix took). "Defrost
the freezer" is now `other` too, so FunctionGemma answers it. Blind set 1 has 4 more wrong actions on do-nothing cases
and blind set 3 5 fewer passes. These are totals only: no blind sentence or failure was read, and nothing was tuned on
them. Across the three blind sets the wrong actions go from 25 to 26 and the passes from 483 to 481.


**Blind set 4 (28 November, the round's judge):** whole stack with fg-v4, iteration 12 → 13: 159 / 12 → 161 / 12 right
/ wrong actions (clean 198: 150 / 12 → 152 / 12). Command model alone: 138 → 140 passed, wrong actions 7 → 7. With
blind sets 1–3 slightly worse and set 4 slightly better, **iteration 13 is shipped**: the readable sets and the remarks
dev list (12 → 2 wrong actions) decide (eval-blind4/README.md, "Uses").

### "Everything except" and "the other rooms" passed on (iteration 12, shipped, 27 November)

Iteration 10 acted on two kinds of request that only the language model can answer (several rooms, one call each,
docs/MODEL-PLAN.md "FunctionGemma data v4"): "switch everything off but leave the bedroom on" was read as "bedroom
off", a wrong action, and "now the other rooms as well" after a lights command as a correction ("the other one": the
last change taken back, then "Which one did you mean?"). Twelve templates (`templates.EXCEPT_OTHER`: "everything off
except the X (and the Y)", "dim every room apart from the X", "leave the X on and turn everything else off", "the other
rooms too", "the rest of the house") give 1,900 `other` sentences, **added on top from their own random stream** as
iteration 11's TV names are, so every sentence of iteration 11 stays the same. A first merge that put them into `OTHER`
(and `OTHER_GENERATED` 9,000 → 10,000) changed the whole stream and lost "turn on cena romantica", an accented
question back and "pause the TV" on the TV-names home (all to the language model); it was discarded. Same settings,
seed 13. Dev 98.4% intent / 97.6% exact, validation 98.8 / 97.6; int8 and float agree on 568 of 568.

Before = iteration 11 (tablet-bringup) with this branch's code; after = iteration 12. Numbers without the language
model; the blind sets totals only.

| Set | Passed, before → after | Wrong actions in-domain / do-nothing, before → after | Handled in-domain |
|---|---|---|---|
| eval/templates.json, now 590 (551 in-domain; 38 new kitchen, except and thanks cases) | 501 of the 552 then → **509** of 590 | 0/0 → **0/0** | 86.2% (the new requests are passed on by design) |
| hand-written test, 258 | 241 → **241** | 0/0 → **0/0** | 91.9% → 91.0% |
| ask and nothing, 99 | 94 → **90** | 0/0 → **0/0** | 83.3% → 70.0% |
| TV names, 27 | 27 → **27** | 0/0 → **0/0** | 100% → 100% |
| near names, 8 | 8 → **8** | 0 → **0** | 100% → 100% |
| blind set 1, 302 | 212 → **213** | 9/6 → **10/4** | 66.2% → 66.2% |
| blind set 2, 154 | 126 → **125** | 0/4 → **0/5** | 75.8% → 75.8% |
| blind set 3, 197 | 146 → **145** | 2/4 → **3/3** | 63.7% → 62.9% |

The ask-and-nothing losses are questions or declines now passed on to the language model (confidence just under
0.88), not actions. Tested in `ExceptUnderstandingTest` (phrasings that are not the templates), `AcknowledgementTest`
("thanks", "cheers", "great, thanks" are passed on, FunctionGemma answers them `reply`), and iteration 11's
`TvNamedLightsTest` ("turn off the TV lights" is the TV group's lights). Two variants that also added acknowledgement
templates were trained and discarded: each moved "dim the lamp" below the threshold.

### Food-safety questions (trained in iteration 13, 28 November)

FunctionGemma learns a third kitchen tool, `food_safety`, in data v5 (docs/MODEL-PLAN.md, "FunctionGemma data v5
(pending)"). Its questions are about safe cooking temperatures and how long food keeps in the fridge, in the freezer
or left out. The kitchen tools were handled the same way: the command model has **no kitchen intent** and must
pass these questions on as `other`. Iteration 12 passes on all 48 whole questions tried, including the 14 new
built-in cases: none was read as a timer, the weather, a list or a light. `FoodSafetyUnderstandingTest` keeps 20 of
them, none of which is a built-in case or a template. "Defrost the freezer" stays a to-do item, as its templates say.
**Terse phrasings are the gap:** of 32 short ones tried, 6 were answered as the weather, with the food taken as the
place: "safe temperature for a burger", "safe temperature for chicken", "safe temperature for turkey", "safe
temperature for salmon", "temperature for pork" and "pork temperature". The other 26 were passed on ("how hot should
chicken be", "chicken temperature", "rice in the fridge").

For the next round, `templates.FOOD_SAFETY_OTHER` (13 templates: "how long does X keep in the fridge", "what
temperature should X be cooked to", "is it safe to reheat X", "can I leave X out overnight", and the terse "safe
temperature for X" and "X temperature"…) gives 600 `other`
sentences. Like `EXCEPT_OTHER`, they are **added on top from their own random stream** (`generate.py`,
`FOOD_SAFETY_COUNT`, seed + 13), so every other sentence stays the same, and `FOOD_SAFETY_COUNT = 0` gives iteration
12's data exactly. They are there so that "fridge", "freezer", "temperature" and "how long" stay `other` as the timer,
weather and list templates grow. Measure that round on the built-in cases (now 483 templates) and the usual sets
before shipping. Adding templates has moved unrelated commands before ("dim the lamp", iteration 12).

### Lights named like the TV (iteration 11, 27 November)

**Report.** "Turn off the TV lights" sometimes turned off the TV. The owner's home has a Casambi group and
room "TV" (the lights in the TV area), a scene "TV" and the TV. Reproduced offline on `tv-names-home.json`:

| Wording | Iteration 10 read it as | What happened |
|---|---|---|
| "turn off the TV lights", "turn the TV lights off", "turn off TV lights", "turn on the TV lights" | `tv_off`/`tv_on` at 0.52–0.76, "tv" tagged as the TV (`device`), "lights" as a target | Below 0.88: the language model got it, and FunctionGemma had never seen a light named like the TV (docs/MODEL-PLAN.md, data v5) |
| "TV lights off", "the tv lights off please" | `tv_off` 0.78–0.91 with a target | `tv_off` uses no target: language model |
| "set the TV lights to 30 percent", "TV lights to half" | `lights_set_brightness` 0.90, `device`=tv, target "lights" | **Wrong action**: every light set to 30 / 50 percent (the TV marker was dropped, "lights" is all lights) |
| "dim the TV lights", "make the TV lights warm white" | right intent, target "tv lights", 0.76–0.85 | Language model |
| "TV scene", "put on the TV scene" | `scene_activate` 0.56 / 0.81 (the first with "tv" as the TV) | Language model |
| "switch off the lights in the TV room", "turn off the TV" | right, 0.98–0.99 | Right (the room's "tv room" was trained; "tv" as a light word only in held-out names) |

The cause was in the training data: "tv room" is a trained room, but "tv" next to a light word was only in the
held-out half of the light-name adjectives, so in training every "tv" was the TV. Two planner gaps made it
worse: a lights reading whose target is the TV's name always went to the language model, even with a light
group of that name; and a lights reading with the TV marked was carried out with what was left of the target.

**Fix.**
- **Data** (`names.DEVICE_NAMES`, `generate.device_named`, `templates.DEVICE_SCENES`): rooms, groups and scenes
  named after a device (tv, telly, television, fan, computer, projector, radio, speaker, playstation, xbox; tv
  most often), always said with a light or room word in lights requests ("the tv lights", "the tv area") and with
  "scene" or "mode" for scenes; the device word alone stays the TV or "other". 2,398 sentences (7% of each
  lights intent, of `home_status`, follow-ups, corrections and `nothing`, plus 444 scenes) **added on top from
  their own random stream**, so every earlier sentence is the same, in the same order. A first try that swapped
  9% of all targets inside the generator instead changed the whole random stream: it fixed the TV names as well
  but lost confidence elsewhere (templates 501 → 498, hand-written 244 → 240, "turn on beedrom" 0.46).
- **Planner** (`CommandPlanner`): the TV's name in a lights reading is the light, group or room of exactly that
  name when the home has one (the model said lights; in a home without one, the TV still is not a light); a
  lights reading that also marks the TV goes to the language model, never to "all lights".

**Results** (same settings, seed 13; before = iteration 10 with the code before; numbers without the language
model):

| Set | | Passed | Wrong actions in-domain / do-nothing | Handled in-domain |
|---|---|---|---|---|
| eval/templates.json, 552 | before | 501 | 0/526, 0/26 | 89.7% |
| | **after** | **501** | **0/526, 0/26** | **89.7%** |
| hand-written test, 258 | before | 244 | 0/221, 0/37 | 93.2% |
| | **after** | **241** | **0/221, 0/37** | **91.9%** |
| ask and nothing, 99 | before | 92 | 0/30, 0/69 | 76.7% |
| | **after** | **94** | **0/30, 0/69** | **83.3%** |
| near names, 8 | before / after | 8 / **8** | 0 / **0** | 100% / **100%** |
| **TV names, 27** | before | 13 | **2/25**, 0/2 | 48.0% |
| | **after** | **27** | **0/25, 0/2** | **100%** |
| blind set 1, 302 (totals only) | before | 213 | 9/222, 8/80 | 67.6% |
| | **after** | **212** | **9/222, 6/80** | **66.2%** |
| blind set 2, 154 (totals only) | before | 126 | 1/99, 4/55 | 76.8% |
| | **after** | **126** | **0/99, 4/55** | **75.8%** |

The eval sets' changes are confidence just under 0.88 either way (and one question), never another action: lost
"wake up light please" and three other wordings of that routine, "lamp in the Hall off", "turn the Bedroom up a
bit", "what's on the shopping list", "get me up at quarter to seven", "the floor lamp" (now asks what to do); gained "turn on Relax", "don't leave the Hall on, switch it off" (three rooms), "run wake up
light", "kick off the morning routine", "add olive oil". Validation (held-out names) 98.8 / 97.3, dev 98.8 / 98.0
(iteration 10: 98.8 / 97.4 and 99.2 / 98.0); int8 and float agree on 568 of 568 parity sentences. The blind sets
were run once, at the end, totals only.

### Ask, nothing and corrections (iteration 10)

Same architecture and settings (L4-H256, 3 epochs, lr 1.5e-4, seed 13), 83.8k generated sentences
plus 12k CLINC150: `nothing` 3,048, `ask` 622, `correct_target` 1,598, `correct_other` 393,
`correct_less` 258 (after duplicates are removed), `undo` 993 with "no, go back", and
`tv_open_app` 2,171 with about 90 app names (78 beyond the planner's known list, a held-out part for
validation, and made-up ones), with hard negatives such as "I watched Netflix yesterday" and "is
Hulu any good" as `other`. Names in all of them are random, from the same pools as the commands.
"Before" is iteration 9 with the code before this change. Numbers without the language model; a
question or refusal on a real request counts as "unneeded", not as a wrong action.

| Set | | Right | Wrong actions in-domain | Wrong on do-nothing | Claimed / passed on | Unneeded questions, refusals |
|---|---|---|---|---|---|---|
| eval/templates.json, 552 | before | 497 (90.0%) | 0 / 526 | 0 / 26 | 85.0% / 15.0% | — |
| | **after** | **496 (89.9%)** | **0 / 526** | **0 / 26** | **85.7% / 14.3%** | 0, 0 |
| hand-written test, 258 | before | 239 (92.6%) | 3 / 221 | 0 / 37 | 78.3% / 21.7% | — |
| | **after** | **240 (93.0%)** | **0 / 221** | **0 / 37** | **86.8% / 13.2%** | 1, 0 |
| ask and nothing, 99 | before | 72 (72.7%) | 2 / 30 | 6 / 69 | 20.2% / 79.8% | — |
| | **after** | **89 (89.9%)** | **0 / 30** | **0 / 69** | **84.8% / 15.2%** | 2, 0 |

"Right" counts only what the command model got right itself; what it passes on is not right yet.
Do-nothing cases it now answers itself instead of passing on: 3 of 26 on the templates, 22 of 37
hand-written (11 declined, 11 asked), 62 of 69 on the new set. Coverage of in-domain requests at
0.88: templates 88.8% → 89.0%, hand-written 91.4% → 91.0%, new set 36.7% → 66.7%.

- The hand-written set's three wrong actions ("no, go back" after a lights command, read as the
  TV's Back key) are now undo.
- Small losses, each a confidence just under 0.88: "turn on Relax", "turn on Movie Night", "run
  lights at sunset", "lamp in the Bedroom off", "turn of the Hall", "we don't need the Sofa Spots on
  any more"; gains of about the same size elsewhere ("turn off all the lights", warm and cool white).
  "Turn on the X" still has `nothing` as its second guess at about 0.1, so plain "on" commands with
  unusual names are the ones to watch on the blind sets.
- The unneeded questions: "don't leave the Hall on, switch it off" (two rooms) loses its target
  ("it") and asks "Which lights do you mean?"; "and the Kitchen as well", after a request only the
  language model could have done, asks "What should I do with the kitchen?" (with the language
  model installed, that request would have gone to it, and so would this one).
- "Twitch on the telly" goes to the language model: "twitch" is also the speech recogniser's
  "switch", taught as noise.
- Dev: 99.5% intent / 98.5% exact on the original 206 sentences (5 of them now `nothing`;
  iteration 9: 99.5 / 98.1), 97.9 / 95.8 on the 48 new ones. Validation (held-out names): 98.8 /
  97.4.
- Speed: unchanged. Back to back on the M2 while a language-model evaluation was running: median
  28.6–30.4 ms before, 28.4 ms after (90th percentile about 50 ms both); 19–20 ms on an idle run.
  The intent head has 5 more rows out of 65. Not yet measured on the tablet (31.5 ms before).

The blind sets were not run while it was trained. Scored afterwards on blind set 2 (frozen, 154 cases, docs/MODEL-PLAN.md
"The whole stack on blind set 2"): right when it handles a request 91.4% → 94.9%, wrong actions on do-nothing
cases 6 → 3 of 55, passed on to the language model 47.4% → 28.6%, 4 questions on 99 actionable requests.

**Training log for this iteration** (all 3 epochs, lr 1.5e-4):

| # | Change | Val intent / exact | Dev intent / exact | Templates / hand-written passed | Notes |
|---|---|---|---|---|---|
| 10a | new intents, their words unlabelled | 99.1 / 97.6 | 98.8 / 98.0 | 473 / 219 | "turn on the Hall" lost its target tag; plain commands unsure |
| 10b | names in `nothing`, `ask`, corrections tagged as targets | 98.8 / 97.2 | 99.6 / 92.5* | 489 / 232 | "turn off the Bedroom" 0.82, `nothing` second at 0.16 |
| 10 | lights and scenes sampled more, `nothing` 4.5k → 3.2k, fewer vocative templates (shipped) | 98.8 / 97.4 | 99.2 / 98.0 | 496 / 240 | |

\* 10b's dev "exact" still scored the target tags of `nothing` sentences; from 10 on, slots of
intents that use none are not scored.

### Alarms, reminders and lists (iteration 9)

Same architecture and settings, retrained with the 14 alarm, reminder and list intents above, hard
negatives against timers, home status, the TV and talk about alarms and lists, and more bare common
room names ("turn off the bedroom" had dropped to 0.70 confidence in an intermediate run). "Before"
is the previous model (iteration 7) with the six old alarm and list rows sent to the language model
(judged before the effect judging existed; it changes nothing there, since every alarm, reminder and
list case went to the language model or to another tool).

| Set | | Handled (in-domain) | Correct when handled | Wrong actions in-domain | Wrong actions on negative + ambiguous |
|---|---|---|---|---|---|
| eval/templates.json, 552 | before | 46.4% | 97.6% | 6 / 526 | 0 / 26 |
| | **after** | **88.8%** | **100%** | **0 / 526** | **0 / 26** |
| hand-written test, 258 | before | 91.7% | 98.5% | 3 / 218 | 0 / 40 |
| | **after** (3 cases moved from negative, see above) | **91.4%** | **98.5%** | **3 / 221** | **0 / 37** |
| **blind, 302** | before (iteration 7) | 69.8% | 89.5% | 10 / 222 | 7 / 80 |
| | **after** | **62.2%** | **89.6%** | **9 / 222** | **6 / 80** |

Templates per category after (cases / passed / handled / wrong): time (alarms, reminders, timers)
158/151/151/0, lists 93/89/89/0, routines 67/40/37/0, simple 86/83/82/0, followup 32/32/27/0,
natural 50/36/33/0, info 18/18/18/0, tv 15/15/15/0, undo 17/17/17/0, negative 16/16/0/0. Before:
time 158/24/28/4 (snooze phrases as timers, "which alarms are on" as home status), lists 93/0/0/0,
routines 67/29/28/2.

Dev: 99.4% intent / 97.7% exact on the original 174 sentences (iteration 7: 98.9 / 97.7), 100 / 100
on the 32 new ones. Validation (held-out names): 99.1 / 97.8.

**The blind set has no alarm, reminder or list cases, and on it this model handles less**: 62.2% of
in-domain cases against 69.8%, with about the same accuracy when it acts and 15 wrong actions
instead of 17 (two of them now a list or routine call on a sentence that wanted nothing). By
category (cases / passed / handled / wrong): lights 71/35/37/2, scenes 15/5/5/0, tv 31/24/25/1,
timers 15/12/12/0, info 25/19/19/0, followup 25/14/16/2, noisy 40/20/24/4, negative 60/56/4/4,
ambiguous 20/18/2/2. The loss is in confidence on unusual names (scenes, lights) and some timers;
14 more intents share the same encoder. It was scored once, on the final weights, after all
choices were made; nothing was tuned on it. Whether to trade this for the new coverage is the
owner's call; the previous weights are in git (commit 4acd9b4).

Speech end to end: 21 of 24 spoken commands (one fewer than before: "Movie night" heard correctly
now scores 0.85 on "night", just under the threshold; probably a side effect of teaching "night
night" as not a command after it had activated the Movie Night scene) and 12 of 12 wake-phrase-plus-command cases.

The tables below are for iteration 7.

### Against the old rules

| Set | | Handled (in-domain) | Correct when handled | Wrong actions in-domain | Wrong actions on negative + ambiguous |
|---|---|---|---|---|---|
| eval/templates.json, 228 | old rules | 73.1% | 100% | 0 / 212 | 0 / 16 |
| | **model** | **89.2%** | 100% | 0 / 212 | 0 / 16 |
| hand-written test, 258 | old rules | 43.6% | 100% | 0 / 218 | 0 / 40 |
| | **model** | **91.7%** | 98.5% | 3 / 218 | 0 / 40 |
| **blind, 302** (unseen home and author) | old rules | 43.7% | 91.2% | 4 / 222 | 5 / 80 |
| | **model, 0.88** | **69.8%** | 89.5% | 10 / 222 | 7 / 80 |
| | model, 0.99 | 50.0% | 93.8% | 5 / 222 | 2 / 80 |

The three hand-written wrong actions are all "no, go back" after a lights command, read as the TV's
Back key (the eval set itself teaches "go back" → Back).

**On the blind set the model handles 60% more requests than the rules, but its wrong-action rate is
not near zero**: 17 of 302 cases (5.6%) at the shipped threshold, against 9 (3.0%) for the old rules.
At 0.99 it is better than the rules on both counts (50.0% handled, 7 wrong, 2.3%), but then "Turn off
the kitchen island." from the speech recogniser (confidence 0.89) goes to the language model and the
speech check drops to 17 of 24. The threshold is one number in `intents.json`; raising it trades
coverage for fewer wrong actions along the curve below.

Blind per category at 0.88 (cases / passed / handled / wrong): lights 71/41/43/2, scenes 15/7/7/0,
tv 31/26/27/1, timers 15/15/15/0, info 25/19/20/1, followup 25/16/18/2, noisy 40/21/25/4, negative
60/58/2/2, ambiguous 20/15/5/5. Unseen names: the blind home's lights, scenes and rooms are handled
in 43 of 71 lights cases with 2 wrong, scenes 7 of 15 with none wrong; the rest went to the language
model, mostly because the model was not confident about an unusual name.

### Coverage and accuracy when acting, by threshold

| Threshold | eval: handled / correct | hand-written: handled / correct / wrong | **blind: handled / correct / wrong (in-domain + negative)** |
|---|---|---|---|
| 0.00 | 94.3% / 100% | 98.2% / 98.6% / 3 | 77.9% / 87.5% / 12 + 11 |
| 0.50 | 94.3% / 100% | 97.7% / 98.6% / 3 | 77.0% / 87.8% / 12 + 10 |
| 0.70 | 92.5% / 100% | 96.3% / 98.6% / 3 | 72.1% / 88.8% / 10 + 9 |
| 0.80 | 92.5% / 100% | 95.4% / 98.6% / 3 | 71.2% / 88.6% / 10 + 9 |
| 0.85 | 90.1% / 100% | 92.2% / 98.5% / 3 | 70.3% / 89.0% / 10 + 8 |
| **0.88** | 89.2% / 100% | 91.7% / 98.5% / 3 | **69.8% / 89.5% / 10 + 7** |
| 0.90 | 89.2% / 100% | 90.4% / 98.5% / 3 | 69.4% / 90.6% / 9 + 6 |
| 0.95 | 87.3% / 100% | 89.0% / 98.5% / 3 | 62.6% / 92.3% / 7 + 4 |
| 0.97 | 85.4% / 100% | 85.8% / 98.9% / 2 | 60.4% / 92.7% / 7 + 3 |
| 0.99 | 76.4% / 100% | 75.7% / 100% / 0 | 50.0% / 93.8% / 5 + 2 |

Most of the safety comes from the planner, not the threshold: even at 0 the model never acted on
the eval and hand-written negatives, because names outside the home, values that do not convert and
unused slots all go to the language model. The blind wrong actions are mostly confident mistakes,
which the threshold removes only slowly. Why 0.88: it is the highest value at which the spoken
commands in `:speechcheck:test` still pass (the recogniser's "Turn off the kitchen island." scores
0.89); 0.9 already fails it. This is a judgement for the owner, not a measurement.

Speech end to end (`:speechcheck:test`, synthetic voice): 22 of 24 spoken commands (the 2 misses
were heard as nothing) and 12 of 12 wake-phrase-plus-command cases; the old rules scored 22-23 of 24.

### Size and speed

- `model.bin` 11.2 MB (int8; 7.8 MB of it is the 30k-word embedding table), `vocab.txt` 0.23 MB.
  int8 and float predictions agree on 487 of 488 parity sentences. 11.1M parameters.
- Kotlin forward pass on this machine's JVM, one thread: median 14-18 ms, 90th percentile 24-27 ms
  per sentence (shared, busy build machine). About 44 million multiply-adds for a 14-token sentence.
- **Cortex-A78 estimate (not measured):** 30-50 ms per sentence on one big core with ART, after the
  first few calls (the app warms it up at start). Loading takes a fraction of a second, in the
  background at startup. The language model's first word is estimated at 1-3 s on the same chip.

### Model choice and training log

All on the same generated data unless noted; validation = held-out names and seed; dev =
`nlu/data/dev.txt`; "exact" = intent and all slots right (ignoring "the", "lights" and similar).

| # | Model | Data / change | Epochs, lr | Val intent / exact | Dev intent / exact | Notes |
|---|---|---|---|---|---|---|
| 1 | L2-H128 (4.4M) | 61k | 3, 3e-4 | 96.3 / 86.9 | 97.1 / 86.8 (strict) | eval coverage 32% at 0.9; 2.5 ms |
| 2 | L4-H128 (4.8M) | label fixes, 47k | 3, 2e-4 | 95.6 / 86.6 | 95.4 / 87.9 | |
| 3 | L4-H256 (11.1M) | 47k | 3, 1e-4 | 98.2 / 95.7 | 98.9 / 96.6 | eval 71%, hand-written 76% at 0.9 |
| 4 | L4-H256 | "lights" always part of the target; scene names as targets | 2 of 4, 1.5e-4 | 98.4 / 96.9 | 98.9 / 96.0 | stopped: machine shared |
| 5 | L4-H256 | + alarm, reminder, list, routine intents | 1, 1.5e-4 (+2 continued) | 98.7 / 97.4 | 95.4 / 93.7 | "turn off the kitchen" → other: noise had dropped the "don't" of negatives |
| 6 | L4-H256 | no meaning-changing noise on "other"; fewer appliance negatives | 3, 1.5e-4 | 99.0 / 98.0 | 99.4 / 97.7 | common room names were held out of training ("turn on the kitchen" unsure) |
| 7 | **L4-H256** | **common names always trained** (shipped) | **3, 1.5e-4** | **99.0 / 97.9** | **98.9 / 97.7** | |
| 7a | L2-H128 | same data | 3, 3e-4 | 95.6 / 87.6 | 96.6 / 93.1 | |
| 7b | L4-H128 | same data | 3, 3e-4 | 98.3 / 94.9 | 98.9 / 98.3 | 4.5 MB, ~4x faster; weaker on unseen names |
| 7c | L2-H256 | same data | 3, 2e-4 | 98.8 / 96.5 | 98.3 / 95.4 | |
| 7d | MiniLM-L6 (22.6M) | same data | — | — | — | not finished: over 35 minutes for one epoch on the shared machine; 2x the latency and size |
| 8 | L4-H256 | more full stops in the noise | 3, 1.5e-4 | 98.9 / 97.5 | 99.4 / 98.3 | not shipped: lower confidence on "turn off the kitchen" |
| 9a | L4-H256 | + 14 alarm, reminder, list intents, hard negatives; 74k | 3, 1.5e-4 | 99.0 / 97.3 | 99.0 / 98.1 (206) | "turn on the kitchen" → other 0.79; common rooms rare as bare targets |
| 9b | L4-H256 | + bare common rooms, "night night" as other | 3, 1.5e-4 | 99.1 / 97.8 | 99.5 / 98.5 | "turn off the bedroom" 0.70 |
| 9 | **L4-H256** | **more bare common rooms in lights_off** (shipped) | **3, 1.5e-4** | **99.1 / 97.8** | **99.5 / 98.1** | templates 0 wrong; blind coverage 62.2% |

L4-H256 was kept over L4-H128 (7b) because it is 3 points better on validation with held-out names,
which is what a new home looks like, at 15-20 ms instead of 4-5 ms. L4-H128 is the choice if the
tablet turns out slow or the 11 MB matters: `NLU_BASE=google/bert_uncased_L-4_H-128_A-2 NLU_LR=3e-4 nlu/train.sh`.

**How the blind set was used.** It was scored three times on the shipped weights: at the end of
iteration 7 with the first confidence measure, again after the confidence was changed to count B-
and I- tags of one slot together (prompted by the speech check, not by blind failures: it moved
blind coverage at 0.9 from 67.6% to 69.4% and wrong actions from 13 to 15), and finally at the
shipped threshold. The threshold was chosen from these curves. No blind sentence or failure was
read, and nothing was trained after scoring. The old rules were scored on it once. Iteration 9
was scored once, on its final weights, with only the summary and per-intent counts printed.

## Runtime: why not ONNX Runtime

The speech library (sherpa-onnx 1.13.8) ships its own `libonnxruntime.so`, ORT **1.28.2**, and its
JNI libraries import `OrtGetApiBase@VERS_1.28.2` (versioned ELF symbols). `onnxruntime-android`
1.32.0 ships another `libonnxruntime.so` that defines only `VERS_1.32.0`, and its JNI library needs
that version. The two files have the same name, so the APK can hold one (`pickFirst`), and
whichever is dropped leaves the other side's JNI library unloadable: Android's linker refuses a
symbol version the library does not define. Pinning onnxruntime-android to 1.28.2 might work but
would tie the command model to the speech library's release cycle and add a 36 MB library for a
few matrix multiplies. So the encoder is plain Kotlin (`JointEncoder`, about 250 lines), checked
against a NumPy forward pass of the same int8 weights (largest logit difference under 2e-3, same
predictions on all 488 parity sentences) and against the Python tokenizer (identical ids on the
same sentences, accents, CJK, emoji and over-long words included). The speech check passes unchanged.

## Not yet known on the tablet

- Real latency on the MT8189's Cortex-A78 under ART, and whether the first request after boot
  waits for the JIT (the app warms the model up at start).
- Accuracy on real voices and the real recogniser output in a kitchen; the training noise imitates
  the synthetic-voice errors seen so far.
- The blind wrong-action rate (5.0% at 0.88 for iteration 9, 5.6% for iteration 7) is too high for the owner's rule; see the threshold
  table. More "other" data like overheard speech and statements, and a second-opinion check on
  low-margin cases, are the next things to try.
