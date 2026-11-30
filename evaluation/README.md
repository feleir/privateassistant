# Evaluation sets

This folder holds the **blind sets**. Each is a home and a few hundred requests with their expected results. They were
written with Claude Code (Anthropic's AI coding assistant), not by a person. From set 2 on, each was written by a
separate Claude session that did not open the training generators, the prompts, the templates or the other sets' cases
(each set's README lists what its session did and did not open); set 1 was written separately from all training and
tuning data. No model was trained, prompted or tuned on them. They are the only honest test of whether a new model is
better, so they are used **only to decide whether a model ships**, and only their totals are read.

## Why keep several

A blind set stays blind only while nobody learns from its failures. Every decision made with a set leaks a little:
choosing between two models by their totals is still choosing by the set. So:
- each set's README records every use (date, decision, and only the totals read);
- a set used for several decisions is no longer a fair judge of new work;
- when the latest set has been used, write a new one before the next training round.

That is why there are seven: the fifth was written for data v6, after the fourth had been used once; the sixth for data v7, after the fifth had been used; and the seventh for data v8 (`what_to_watch` and What-to-watch `search_tv`), after the sixth had been used.

## What is here

| Folder | Cases | Do nothing or ask | Home | Written | Uses so far |
|---|---|---|---|---|---|
| [`blind1/`](blind1/README.md) | 302 | 80 | A house in Hexham, England (6 rooms, 20 devices) | 24 Nov 2026 | Command model iterations 7–13; the Gemma 4 decisions of 24–25 November |
| [`blind2/`](blind2/README.md) | 154 | 55 (35.7%) | A terraced house in Galway, Ireland (8 rooms) | 25 Nov 2026 | Compact prompt format; FunctionGemma v2; data v3–v7 |
| [`blind3/`](blind3/README.md) | 197 | 73 (37.1%) | A log cabin on a lake in Minnesota, °F (11 rooms) | 26 Nov 2026 | Data v3–v7 |
| [`blind4/`](blind4/README.md) | 208 | 75 (36.1%) | A flat in Valencia, Spain, °C (14 rooms, 29 lights) | 28 Nov 2026 | Three times: iteration 13 shipped, FunctionGemma v5 not (28 November); FunctionGemma v6 shipped, v7 not (29 November) |
| [`blind5/`](blind5/README.md) | 215 | 78 (36.3%) | A farmhouse near Ponte de Lima, Portugal, °C (15 rooms, 32 lights) | 28 Nov 2026 | Twice: FunctionGemma v6 int8 shipped, its int4 file not; v7 not shipped (29 November) |
| [`blind6/`](blind6/README.md) | 259 | 83 (32.0%) | A machiya (townhouse) in Kyoto, Japan, °C (14 rooms, 35 lights); first set with `search_tv` and `tv_status` | 29 Nov 2026 | **Once**: FunctionGemma v7 not shipped (29 November) |
| [`blind7/`](blind7/README.md) | 276 | 94 (34.1%) | A hillside timber house in Bergen, Norway, °C (13 rooms, 33 lights); first set with `what_to_watch` and What-to-watch `search_tv` | 30 Nov 2026 | **None** (load-check only) |

Each folder holds three files:
- **`cases.json`**: the requests. A case is a sentence (sometimes with the turns before it), its category, and what
  must happen: the expected tool calls or their effect on the devices, "nothing", "ask", or a spoken reply with no
  tool. The format is the one `assistant/.../eval/EvalSuite.kt` loads.
- **`home.json`**: the home those sentences are said in: rooms, lights, groups, scenes, the TV and its apps, and the
  default room. The format is `core/.../Model.kt`'s `Device` and `HomeConfig`, described in the file's `_format` key.
- **`README.md`**: how the set was written (what its session did and did not open), the home, the categories, how the
  scorer judges the cases, how to run it, and every use, with its totals.

## How to score a set

Command model alone (no language model):

```
./gradlew :assistant:evalBlind -Pcases=$PWD/evaluation/blind4/cases.json -Phome=$PWD/evaluation/blind4/home.json
```

The whole stack, command model first and then FunctionGemma (`--rules on`), with `llmeval`:

```
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model PATH/TO/functiongemma.litertlm --format short --rules on \
    --cases evaluation/blind4/cases.json --home evaluation/blind4/home.json --label NAME --out OUTDIR
```

Read only the totals: right results, wrong actions, and wrong actions on do-nothing cases. Then add the use to that
set's README.

**Keep the sets out of the training data.** Pass every set's `cases.json` to the data generator as held out, so no
sentence from a blind set can appear in training. See `finetune/README.md`, "FunctionGemma: a training round".

## How to write a new set

Follow [`blind4/README.md`](blind4/README.md), "How it was written":
- Write it **before** the new round's training data exists.
- Make it a home unlike the earlier ones, with all-new names.
- About a third of the cases should be "do nothing" or "ask".
- Use only the tool schemas in `core/` and the file formats.
- Never open the training generators, prompts, templates or the other sets' cases.
- Check it without any model: every case loads, every call fits the schemas, every name reaches exactly its own
  devices.
- Commit it frozen, with a README in the same shape.

For another language, the owner's rule is a translation of an existing set, frozen before that language's training
data, plus about 30 sentences in the speaker's own words ([../docs/ADDING-A-LANGUAGE.md](../docs/ADDING-A-LANGUAGE.md)).

## The other test sets (not blind, kept next to the code that uses them)

These are written alongside the training data, so they check behaviour, not generalisation. They
live where the code loads them:

| What | Where | Size | Used by |
|---|---|---|---|
| Built-in cases: every tool's phrasings, kitchen, food safety, "except" lists, acknowledgements | `assistant/src/main/resources/eval/templates.json` | 604 cases | `./gradlew :assistant:eval`, `llmeval` (default) |
| Hand-written command-model test | `nlu/data/handwritten-test.json` | 137 templates (258 cases) | `:assistant:eval` |
| Ask and nothing | `nlu/data/ask-nothing-test.json` | 55 templates (99 cases) | `:assistant:eval` |
| A room beats a scene with a close name ("beedrom") | `nlu/data/near-names-test.json` + `near-names-quirks.json` | 8 | `NearNamesTest`, `evalBlind` |
| Lights and scenes named like the TV | `nlu/data/tv-names-test.json` + `tv-names-quirks.json` | 27 | `TvNamedLightsTest`, `evalBlind` |
| Remarks that must do nothing (dev list for iteration 13) | `nlu/data/remarks-dev.json` | 50 | `evalBlind` |
| Command-model dev sentences (used to choose settings, so not a test) | `nlu/data/dev.txt` | 258 lines | `nlu/train` |
| Reply-writer cases (the talker's replies) | `assistant/src/test/resources/reply/cases.json` (`ReplyCases.kt`) | 125 | `llmeval --writer`, `LlamaEngineBenchmark#replies` |
| General questions for lookups | `llmeval/tools/general-questions.json`, `general-questions-wikipedia.json` | 40 | `talker_eval.py`, `LlamaEngineBenchmark#lookup` |
| Saved Wikipedia responses for the lookup tests | `assistant/src/test/resources/lookup/` | 9 files | `LookupReplayTest`, the lookup unit tests |

What each set shows, and the latest numbers, are in [docs/NLU.md](../docs/NLU.md) (command model),
[docs/MODEL-PLAN.md](../docs/MODEL-PLAN.md) (FunctionGemma and the whole stack) and [docs/TALKER.md](../docs/TALKER.md) (talker).
