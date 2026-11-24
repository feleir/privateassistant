# Language understanding: where we are and the plan

Written 24 November 2026, after:

- training the command model, which replaced the hand-written rules ([NLU.md](NLU.md));
- measuring the language models ([LLM-EVAL.md](LLM-EVAL.md));
- one research-and-critique round on alternatives ([model-research/](model-research/)).

This is the hand-over for the next steps on the owner's MacBook M2.

**Nothing here has been measured on the tablet.** All speeds are from an x86 container CPU unless marked. Tablet figures are estimates.

## The rule

**Models decide what a request means; code may validate, normalise values and veto.** The owner accepted this rule on 24 November 2026.

| Allowed in code | Not allowed |
|---|---|
| **Checking** a tool's arguments | **If/else or regex parsing** that picks a command |
| **Normalising a value:** "half past six" to 6:30, "a bit" to 10% | **Code that picks an action** the model didn't choose, e.g. rewriting an invented "dim" action into a brightness change |
| **Blocking an action** the user never asked for (the veto below) | |
| **Looking up the owner's own data:** a routine's phrases, light names | |

## What the app does now

Each request goes through these stages in order:

1. **Command model** (`nlu/`, BERT-style, 11.1M parameters, 11 MB int8, about 15 ms on the container; 30–50 ms per sentence on one tablet core, estimated).
   - It reads the intent and the slots, and acts only above a confidence threshold of 0.88.
   - It is plain Kotlin, with no ONNX Runtime; [NLU.md](NLU.md) explains why.
2. **The owner's routine phrases.** "Goodnight" or "movie time" runs a routine, by exact lookup. This comes after the command model, so a routine phrase can never take over a device command.
3. **Gemma 4 E2B** through LiteRT-LM, for everything else.
   - It uses the improved instructions and tool descriptions.
   - Its light and scene calls pass through `ActionVeto`: the call runs only if the user named its target in this request or the one before.
   - The veto can be switched off in Settings, and every block is logged.

The command model covers alarms, reminders and lists too, through the real tools. A request it can't handle confidently, such as an unusual list name, goes to Gemma 4.

## Measured results

**Blind set:** 302 cases written separately, never used for tuning. It is in `eval-blind/` and frozen: score on it only for final decisions.

| Stage | Handled | Right when handled | Wrong actions |
|---|---|---|---|
| Old rules (deleted) | 43.7% | 91.2% | 9 (3.0%) |
| Command model, first version, threshold 0.88 | 69.8% | 89.5% | 17 (5.6%) |
| **Command model, retrained with alarms, reminders and lists (shipping), 0.88** | 62.2% | 89.6% | 15 (5.0%) |

| Language model alone (every case) | Right | Wrong actions | Malformed |
|---|---|---|---|
| Gemma 4 E2B, original instructions | 65% | 16% | 10% |
| Gemma 4 E2B, improved instructions | 69% | 15% | — |
| Gemma 4 E2B, improved + veto (shipping) | 77% | 5.3% | 0% |
| Qwen3-0.6B | 33% | 1% (it mostly does nothing) | — |

**Built-in cases** (228):

| Model | Right | Wrong actions | Malformed | Seconds per request |
|---|---|---|---|---|
| Gemma 4 E2B (improved + veto) | 86% | 0% | 0% | — |
| Gemma 4 E4B | 86% | 2% | — | 9.6 s |
| Qwen3-1.7B | 48% | 6% | 22% | 8.2 s |

**FunctionGemma 270M:** the published "mobile actions" file cannot run our prompt. It has a 1,024-token limit and our instructions are 1,155 tokens, so its 18% is not a real score.

A version converted here with a 2,048-token limit loads and runs at:

- about 1 s per request;
- 30.7 tokens/s, about 3× Gemma 4 E2B;
- 1.2 GB peak memory.

**Where the remaining wrong actions come from:**

- **Gemma 4 + veto:** 14 of the remaining 16 are do-nothing requests that name a real device. A word check can't catch these; the system has to learn to ask or hold back.
- **Command model:** all its hand-written-set mistakes are "no, go back" read as the TV's Back key. Corrections need their own intent.

## Recommended architecture

The decision is still open; the experiments below settle it.

- **Command tier: keep the command model** in front, and **train it to say "ask" and "nothing"** (proposal A). This is cheap and targets the wrong-action source directly.
- **Middle tier:** a small fine-tuned model for what the command model passes on. Run a **head-to-head between FunctionGemma 270M (B) and Flan-T5-small (C)**:
  - same data, same output format;
  - the format is generated from the tool schemas, so there is no hand-written grammar;
  - a tie goes to FunctionGemma, because its runtime and conversion already work.
- **Gemma 4 E2B** only for questions and open conversation, loaded on demand.
- **The open question of dropping the command model:**
  - Drop it only if fine-tuned FunctionGemma alone matches its wrong-action rate and reliably passes questions on.
  - It must also answer a simple command in about 1 s or less on the tablet.
  - Speed on the tablet decides this.

**Proposals considered:** [model-research/proposals-v2.md](model-research/proposals-v2.md) has all eight, each with:

- estimates;
- risks;
- a cheap experiment and a kill rule.

**Critique:** [model-research/critique.md](model-research/critique.md) has the independent critique (28 issues, all addressed in v2).

## Two weeks on the MacBook M2

From proposals v2 §8, with the critique's re-ordering. Device first, then one shared dataset, then one head-to-head.

| Day | Work |
|---|---|
| 1 | Install on the tablet and walk through [TESTING.md](TESTING.md): voice, lights, TV. Fix blockers only. |
| 2 | Measure on the tablet (see the checklist below). |
| 3 | Record 200–300 real spoken requests from each household member: 1 m and 3 m, TV on and off. Label them. |
| 4 | Skip the second model turn after an action, by speaking the tool's own confirmation (about 40% faster). Re-measure. Measure how much recognition errors cost (real speech against clean text). |
| 5 | Harness: count "asked" separately from "did nothing", scripted answers to questions, and a bridge engine so models running in Python or llama.cpp on the Mac can be scored. |
| 6–7 | One shared data generator for every model (proposals v2 §3), with hard negatives and corrections. Write **blind set 2**: about 150 cases, at least 30% do-nothing or ambiguous, written by someone else or a cloud model given placeholder names. |
| 8 | Overnight training: FunctionGemma 270M (B) and Flan-T5-small (C) on identical data; the command model with ask/nothing outputs. |
| 9 | Score all three on dev, hand-written cases, blind set 2 and the real-speech transcripts. |
| 10 | Decide. If B wins: convert and install. If C wins: plan its Android runtime (see NLU.md for why not ONNX Runtime). Score the chosen stack once on the original blind set. |

**Decision rule**, judged on blind set 2 plus real speech, in this order:

1. Wrong actions no higher than Gemma 4 with the veto.
2. Unneeded questions at most 5%.
3. Median under 1.5 s on the tablet for commands.
4. Fewest runtimes and least effort.

### Tools on the M2

| Step | On the Mac | Needs Linux x86-64 or Colab |
|---|---|---|
| Command model: generate data, train, export (`nlu/train.sh`) | yes | |
| Score the command model (`./gradlew :assistant:eval`) | yes | |
| FunctionGemma: generate data (`finetune/generate_data.sh`) | yes | |
| FunctionGemma: LoRA training (`finetune/train.py --device mps`); MLX is an untried faster option | yes | |
| Convert to `.litertlm` (`finetune/convert.py`) | **no** | yes, about 2 minutes; `finetune/colab_finetune.ipynb` |
| Score a `.litertlm` (`./gradlew :llmeval:run`) | yes, macOS arm64 natives | |

Pinned versions are in `finetune/README.md` and LLM-EVAL.md. The conversion breaks if the Hugging Face chat template is shipped inside the file; `convert.py` leaves it out.

**Gemma 4 E2B fine-tuning:** possible (Google publishes a LoRA example on the mobile build), but it needs a GPU. Re-quantising ourselves would lose Google's 2/4/8-bit training-time quantisation. Only worth it if the middle tier fails.

## Measure on the tablet

- Command model latency, cold and warm.
- Gemma 4 E2B on CPU:
  - load time;
  - time to process the instructions, and whether reusing them through `clone()` works;
  - seconds per request;
  - peak memory with the speech models loaded.
- The GPU: only if its tool calls are correct.
- End to end, two times: end of speech to the action, and end of speech to the first sound. The 0.7 s silence wait before recognition alone nearly uses up a 1 s target.
- A 30-minute loop, one command every 20 s, logging thermal status. The chip has only two big cores.

## Open

- **The blind-set dip:** the retrain cost 7.6 points of blind-set coverage on lights, scenes and timers with unusual names (wrong actions slightly fewer). The shared generator and hard negatives in the plan should win it back; the earlier weights are in git (commit 4acd9b4) if needed.
- **"Movie night" just under the threshold:** spoken, it scores 0.85, so it goes to Gemma 4.
- **Correction intents:** "no, go back", "not that one".
- **The re-downloaded Gemma 4 build** (after 5 May 2026) for speculative decoding: check whether the pinned revision has it.
- **Model licences:** FunctionGemma is under the Gemma Terms (gated). Gemma 4 E2B is Apache-2.0. xLAM-2 and Hammer are non-commercial.
