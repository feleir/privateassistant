# Command understanding

Simple commands ("turn off the kitchen", "set a ten minute timer", "a bit brighter", "undo") are
understood by a small trained model on the tablet, not by hand-written patterns. Anything it is not
sure of goes to the language model (Gemma 4 E2B).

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
3. **Planning** (`assistant/CommandPlanner.kt`) uses only data: the row of `nlu/assets/nlu/intents.json`
   for the intent, the slot values the model extracted, the home's real names through `EntityResolver`,
   and the previous command. Slot values are converted by small tested functions (`SlotValues`:
   "forty percent" → 40, "an hour and a half" → 5400 s, "warmer" → warm, "seven thirty" → 07:30).
   The sentence goes to the language model when:
   - the confidence is below the table's `threshold`;
   - the intent is `other`, or has no row, or its tool is not in the app;
   - the model found a slot the row does not use ("turn on the kitchen at forty" would lose the forty);
   - a value does not convert ("make it cosy", "weather on Monday") or a name is not in the home
     ("the garage", "the oven") — the safety net that keeps wrong actions near zero;
   - a follow-up has nothing to follow (no recent light or TV command).
4. **Follow-ups** are ordinary intents without a target: "turn it off" is `lights_off` with no
   `target`, so the planner uses the last command's target, or the TV when that was last
   (`or_last`). "And the bedroom?" is `followup_target`, which repeats the last lights call with a
   new target. "Undo" restores the snapshot `Assistant` keeps. Context expires after 90 seconds.

Nothing in the assistant looks at the words of a sentence to decide what it means. `FastPath.kt`,
`FollowUp.kt` and the mishearing repair table are gone; mishearings ("twitch the lights on", a lost
first word) are part of the training data instead.

## Intents

`lights_on`, `lights_off`, `lights_toggle`, `lights_set_brightness`, `lights_brighter`,
`lights_dimmer`, `lights_white`, `lights_color`, `scene_activate`, `tv_on`, `tv_off`, `tv_play`,
`tv_pause`, `tv_stop`, `tv_next`, `tv_previous`, `tv_rewind`, `tv_fast_forward`, `tv_mute`,
`tv_home`, `tv_back`, `tv_up`/`down`/`left`/`right`, `tv_select`, `tv_menu`, `tv_settings`,
`tv_channel_up`/`down`, `tv_volume_up`/`down`, `tv_set_volume`, `tv_open_app`, `timer_start`,
`timer_cancel`, `timer_status`, `time_time`, `time_date`, `weather`, `news`, `home_status`,
`followup_target`, `undo`, `run_routine`, `other`.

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
`nlu/assets/nlu/model.bin`, `vocab.txt` and the Kotlin parity fixtures (`train/export.py`). The app
packages `nlu/assets` as assets; JVM tests and the evaluation read the same files.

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
2. Add its row to `nlu/assets/nlu/intents.json`, e.g.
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
hand-written test set `nlu/data/handwritten-test.json` on the sample home;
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
- **Dev** (`nlu/data/dev.txt`, 206 hand-written sentences, intent and slots marked; the last 32,
  for alarms, reminders and lists, were added with them): used to choose model and settings. Its
  failures were looked at to fix data problems, so it is not a test.
- **Hand-written test** (`nlu/data/handwritten-test.json`, 120 templates → 258 cases): written before
  the generator, never trained on. Its failures were not used for tuning, except the wrong actions,
  which were looked at once (all three are "no, go back" after a lights command, read as the TV's Back
  key). When the alarm, reminder and list intents were added, three of its "negative" cases ("set an
  alarm for seven", "add eggs to the shopping list", "remind me to call the dentist tomorrow") had
  been written as "nothing" because the app had no such tools; they now expect the tool call.
- **eval/templates.json** (552 cases, 158 of them alarms, reminders and timers and 93 lists): its
  phrasings were folded into the generator's phrase lists by hand, so it is not held out; it shows the
  model does what the old rules did and covers the tools' phrasings.
- **Blind** (302 cases, a home with unusual names, written by someone who never saw the generator):
  scored once at the end; not committed.

## Results

Shipped: `google/bert_uncased_L-4_H-256_A-4` fine-tuned 3 epochs (lr 1.5e-4, word embeddings
frozen), threshold **0.88**. Numbers without the language model: "handled" means the command model
acted (or answered) itself; everything else went to the language model. A **wrong action** is a
handled case whose effect was not acceptable. The old rules are `FastPath`/`FollowUp` at commit
c934546, run through the same harness.

### Alarms, reminders and lists (iteration 9, shipped)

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
