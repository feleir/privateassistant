# Evaluating the language models: `llmeval`

`llmeval/` is the harness that scores a language model the way the app uses it. It also generates the training
data and the talker's inputs. The results of every round are in [MODEL-PLAN.md](MODEL-PLAN.md) and
[TALKER.md](TALKER.md); the training commands are in [finetune/README.md](../finetune/README.md).

## Current

- **The app's own code.** Every request goes through the real `Assistant` (prompt, history, tool loop, 45 s limit)
  and the real tools, against a recording copy of the home: nothing is switched. The runner is the assistant's
  `EvalRunner`, the same scorer as `./gradlew :assistant:eval`.
- **Engines:** `JvmLiteRtLlmEngine` runs a `.litertlm` file with the desktop build of the app's library
  (`com.google.ai.edge.litertlm:litertlm-jvm:0.19.1`): instructions processed once and each request on a `clone()`.
  A `.gguf` runs in llama.cpp's `llama-server` (`LlamaServerEngine`), started by llmeval or already running
  (`--llama-url`, e.g. on the tablet through `adb forward`). `EngineSettingsTest` fails if the engines' settings drift
  from the app's (sampler top-k 40, top-p 0.95, temperature 0.3).
- **What is scored today:** FunctionGemma with `--format short` (the app's prompt), alone or with the command model in
  front (`--rules on`, the whole stack); the talker with `--writer` and the lookup scripts.

## Running it

```
./gradlew :llmeval:installDist
L=llmeval/build/install/llmeval/bin/llmeval

# FunctionGemma alone, on the built-in cases
$L --model command.litertlm --format short --label fg --out runs/fg
# the whole stack (command model first, as in the app), on a blind set
$L --model command.litertlm --format short --rules on --label fg-stack \
    --cases evaluation/blind4/cases.json --home evaluation/blind4/home.json --out runs/fg-stack-blind4
# a table of several runs
$L --compare "runs/fg runs/fg-stack" --out runs/compare.md
```

From Gradle, the working directory is `llmeval/`, so case paths start with `../`:
`./gradlew :llmeval:run --args="--model /path/model.litertlm --format short --cases ../evaluation/blind4/cases.json --home ../evaluation/blind4/home.json --out DIR"`.

| Option | What it does |
|---|---|
| `--format native\|compact\|short` | `native`: the tools as declarations (the original Gemma 4 path, kept for diagnosis). `compact`: compact command lines with the full tool descriptions (`CompactCalls.instructions`), for an untrained model. `short`: compact lines with only the home's names (`CompactFormat.shortPrompt`), for a model fine-tuned on them |
| `--rules on`, `--nlu DIR` | the command model in front, with the repository's weights or `DIR`'s |
| `--chat-model FILE` | answers a `chat` with that model; without it a `chat` is only counted |
| `--cases builtin\|FILE`, `--home sample\|FILE` | the case set and its home |
| `--variant NAME`, `--list-variants` | the prompt variants of the 24 November evaluation (`Variants.kt`; `app` is v4) |
| `--veto on\|off`, `--limit N`, `--categories a,b`, `--threads N` | the veto, a subset, the engine's threads |
| `--writer templates\|FILE [--prompting system\|inline\|plain]` | the reply writer on the 125 `ReplyCases`; `--rescore-writers DIR …` re-scores saved runs with the current guard |
| `--generate-training N --out F [--format compact] [--held-out FILE …] [--language en]` | FunctionGemma training data (`TrainingData.kt`); `finetune/generate_data.sh` wraps it |
| `--generate-dev N --out DIR` | a dev case set on a generated home |
| `--reply-data`, `--check-replies`, `--check-lookups` | the talker's reply inputs, and the app's guards on candidate targets |
| `--print-prompts DIR` | the talker's and the chat model's instructions as the app gives them |

Each run writes `DIR/summary.json`, `DIR/cases.json` and `DIR/report.md`. With `--rules on` the report also counts
the requests that reached the language model and the most tokens one conversation held.

### Measures

| Measure | Meaning |
|---|---|
| Right | the devices received what an acceptable answer would do ("Hall" and "Hallway" are both right); agenda calls leave the same alarms, reminders and lists (`AgendaJudge`); kitchen tools give the same answer; an acknowledgement got a reply and nothing else (`expectReply`) |
| Exact | the model's calls equal an acceptable answer, tool by tool and argument by argument |
| **Wrong action** | changed something it should not have: anything on a do-nothing case, a device no acceptable answer touches, or a timer nobody asked for |
| Malformed | a call the tools cannot accept as given (unknown tool or argument, a value outside the enum), tool-call syntax left in the text, or an engine error. The schema check refuses it, so nothing is done |
| Refused | an actionable request answered with "can't / sorry" and no call |

Sampling at temperature 0.3 makes runs vary by about ±1–2 points; read single cases as noise.

### Case sets

- **Built-in:** `assistant/src/main/resources/eval/templates.json` on `SampleHome`, 483 templates → 604 cases. May be
  read and tuned on; held out of every training set.
- **Dev:** generated homes and wordings (`--generate-dev`, or the dev split of each data version). May be read.
- **Blind sets 1–5** (`evaluation/blind*/`): scored for decisions only, totals only; each README records its uses
  ([MODEL-PLAN.md](MODEL-PLAN.md), "How a new model is judged"). Set 5 has judged data v6, so the next round needs a
  sixth ([evaluation/README.md](../evaluation/README.md)).
- **Command-model sets** in `nlu/data/` (TV names, near names, remarks): see [NLU.md](NLU.md), "Evaluation".

## The first evaluation: Gemma 4 E2B (24 November 2026)

History. Run on a shared x86-64 container (4 vCPUs, no GPU), so the speeds are pessimistic; accuracy does not depend
on the load. The case sets were then 228 built-in cases, 150 generated dev cases and blind set 1 (302). Native tool
declarations throughout.

**The models with the app's original text:**

| Model | Size | Built-in right | Wrong on do-nothing | Malformed | Blind right | Blind wrong action | Median s/request (x86) |
|---|---|---|---|---|---|---|---|
| Gemma 4 E2B | 2,588 MB | 67% | 3/16 | 5% | 65% | 16% (37/80 do-nothing) | 2.0 |
| Gemma 4 E4B | 3,660 MB | **86%** | 1/16 | 0% | not run | | 9.6 |
| Qwen3-1.7B | 977 MB | 48% | 0/16 | 22% | not run | | 8.2 |
| Qwen3-0.6B | 614 MB | 29% | 0/16 | 6% | 33% (declines nearly everything) | 1% | 5.4 |
| FunctionGemma 270M mobile-actions | 284 MB | 18%: every request failed | | 100% | | | – |

The published FunctionGemma file had a 1,024-token KV cache, and the app's instructions with nine tool declarations
were 1,155 tokens, so every conversation failed. It was also tuned to Google's mobile-actions tools, not these:
FunctionGemma is meant to be fine-tuned per tool set, which is what the project went on to do.

**Gemma 4 E2B prompt variants** (tuned on built-in and dev only; `Variants.kt`):

| Variant | Built-in right / exact | Built-in wrong / do-nothing | Dev right | Blind right / wrong action |
|---|---|---|---|---|
| original | 67% / 53% | 1% / 3 of 16 | 77% | 65% / 16% |
| v1: new instructions and descriptions | 79% / 58% | 2% / 4 | 85% | |
| v2: v1 + stricter light arguments | 80% / 64% | 3% / 5 | 81% | |
| v3: v2 + "call no tool for anything not listed" | 75% / 59% | 2% / 3 | 75% | |
| **v4**: v2 + "jokes and knowledge need no tool" | **84% / 68%** | 2% / 3 | **84%** | 69% / 15% |
| v4-guarded: v4 + forgiving actions + grounding check | 86% / 71% | 0% / 0 | 90% | **77% / 5%** |

v4 became the app's text (`Assistant.kt`, now `lang/en/prompts.properties`). The grounding check (act on a light or
scene only if the user named it) became `ActionVeto`; the "forgiving" rewrite of invented actions was not adopted,
since it breaks "The rule" ([MODEL-PLAN.md](MODEL-PLAN.md)).

**Failure patterns** with the original text, which later shaped the training data: inventing an action
(`action:"dim"`), leaving out the action, relative versus absolute brightness ("brighter" → 100), checking state
instead of acting, a spurious `get_time` before commands, refusing general knowledge, and, the important one, acting
with nothing to act on ("turn it off" with no earlier command switched every light; "I'll do the X myself" switched X
off). Prompting fixed most of these but not the last: telling Gemma to "call no tool" for unknown names made it more
cautious everywhere without fewer wrong actions.
