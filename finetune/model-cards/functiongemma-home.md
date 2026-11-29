---
license: gemma
license_name: gemma-terms-of-use
license_link: https://gemma.ai/resources/terms/
base_model: google/functiongemma-270m-it
base_model_relation: finetune
language:
  - en
pipeline_tag: text-generation
tags:
  - functiongemma
  - gemma3
  - litert-lm
  - litertlm
  - on-device
  - function-calling
  - home-automation
  - voice-assistant
  - android
---

# PrivateAssistant FunctionGemma home commands (v6, int8 LiteRT-LM)

**This is a modified version of Google's FunctionGemma 270M.** It was fully fine-tuned (the tied embedding stayed
frozen) by the PrivateAssistant project to turn a spoken home request into short command lines for an Android
kitchen-tablet voice assistant that runs entirely on the device. It is the assistant's "command tier": it gets the
requests the small command model in front of it does not handle.

> **Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms.**
> This model is a Model Derivative of Gemma. Using it means agreeing to the
> [Gemma Terms of Use](https://gemma.ai/resources/terms/) (a copy is in this repository as `GEMMA_TERMS.txt`), and
> it **must not be used for the restricted uses in the
> [Gemma Prohibited Use Policy](https://gemma.ai/resources/prohibited_use_policy)** (section 3.2 of the terms), nor in
> violation of applicable laws and regulations. Anyone who passes this model on must pass these restrictions on too.

- **Source code, training scripts and evaluation:** <repo-url> (Apache-2.0); `finetune/README.md` has every command.
- **Round:** v6 (training data v6), 29 November 2026.

## Files

| File | Bytes | SHA-256 | Notes |
|---|---|---|---|
| `functiongemma-home_q8_ekv1024.litertlm` | 300,822,656 | `ca91e6171e59b91891ca61cae94a1eb647ba3f3d85f95066a36e83cd7c1ac513` | int8, KV cache 1,024, prefill signatures 32/64/128/256. The file the app pins (`ModelCatalog.COMMAND_TIER`) |
| `GEMMA_TERMS.txt`, `NOTICE` | | | the copy of the terms and the notice the Gemma Terms of Use require |
| `SHA256SUMS` | | | the hashes above |

The file runs with [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (the app uses 0.19.1, CPU). It carries
no Jinja template: LiteRT-LM's built-in FunctionGemma formatter renders the prompt below.

## Intended use

- Turning one request to a home voice assistant (lights, rooms, scenes, a TV and its apps, routines, timers, alarms,
  reminders, shopping and to-do lists, weather, time, news, kitchen conversions, cooking times, food-safety facts)
  into calls of that assistant's own tools, or deciding that nothing should be done, that the user should be asked,
  or that the request is general chat.
- On-device use inside an application that **checks every line** against its tool schemas and can veto an action,
  as the PrivateAssistant app does (`CompactCalls`, `ActionVeto`). The model's lines are suggestions to validate, not
  commands to execute blindly.

**Out of scope:** general chat or answering questions from its own knowledge (it answers `chat` and the app looks the
question up or declines), languages other than English, homes or tools other than the ones in its prompt format,
safety-critical control (locks, heating, medical or security devices), and anything the Gemma Prohibited Use Policy
restricts.

## Prompt and output format

The prompt is the app's short prompt (`CompactFormat.shortPrompt`): a `developer` turn with one fixed first line and
the home's names, then the request with the current time. No tool declarations are sent.

```
<bos><start_of_turn>developer
Home commands: answer with command lines (tool key=value), or none, ask(question) or chat.
Lights: Sofa Globe, Leo's Room Cabinet Lights, Island Arc Lamp, Living Room Bulb
Light groups: Accent Lights
Rooms: Leo's Room, Living Room
Scenes: Away, Morning, Cosy Evening, Good Night
There is one TV.
TV apps: Netflix, Crunchyroll, BBC iPlayer, Tubi
Routines: Goodnight, Good morning, Lights at sunset, Wake-up light, Coming Home, Story Time<end_of_turn>
<start_of_turn>user
Now: Wednesday 14 October 2026, 08:24
Request: light up the lights in the living room<end_of_turn>
<start_of_turn>model
```

Answer: `control_lights target="Living Room" action=on<end_of_turn>`

- One `tool key=value` line per call; or `none` (do nothing), `ask(question)` (ask the user back), `chat` (a general
  question) or `reply` (an acknowledgement such as "thanks").
- Tools it was trained on: `control_lights`, `activate_scene`, `run_routine`, `control_tv`, `open_tv_app`, `timer`,
  `alarm`, `reminder`, `lists`, `home_status`, `get_weather`, `get_time`, `get_news`, `convert_units`,
  `cooking_time`, `food_safety`. Their schemas are in the source repository (`core/`); the parser and writer of the
  lines are `CompactCalls` and `CompactFormat`.
- Earlier turns of a conversation come as an `Earlier in this conversation:` block before the request.
- The app samples at temperature 0.3, at most 128 tokens an answer.

## Training data

**Synthetic only.** 24,000 training and 1,500 dev requests generated by the project's own code
(`llmeval/.../TrainingData.kt`, run by `finetune/generate_data.sh --format compact`, seeds 1 and 2) on randomly
generated homes: random room, light, group, scene, app and routine names from word lists in the code, requests from
phrase templates (`PhrasesEn.kt`), and targets written by the app's own `CompactFormat.write` (the inverse of the
parser, round-trip tested over every tool). 68 kinds of request, among them lights on/off, levels, relative changes,
"everything except", follow-ups, corrections, negations and remarks that ask for nothing, routines and bedtime or
morning greetings, scenes, the TV and its apps, timers, alarms, reminders, lists, unit conversions, cooking times,
food safety, missing names (a question back) and general questions (`chat`).

- **Held out:** every built-in evaluation template (any generated request that matches one, with any names, is
  dropped: 2,368 dropped), all five blind sets and a TV-names set, both as requests and as earlier turns (114 more
  dropped). A check after generating found no request or earlier turn equal to a blind sentence.
- **No personal data:** no recordings, no transcripts of real use, no real home's names or device lists, no
  household data of any kind. The data was generated on the developer's machine from code and word lists alone.
- **Who wrote it:** the generator's code, its phrase templates and its word lists were written by Claude Code (an AI
  coding agent working on the project), not by people. No model produced the data itself when it was generated, and none
  of it is Gemma or FunctionGemma output.

## Training procedure

`finetune/train.py` (transformers 5.24, torch 2.10, MPS on an Apple M2): full fine-tune of the 100M non-embedding
weights with the 262k-token tied embedding frozen; float32; AdamW, lr 3e-5, cosine schedule; batch 2 × gradient
accumulation 16; one epoch, 750 steps (2 h 7 min); loss on the model turn only; eager attention; seed 1. Converted
with `finetune/convert_functiongemma.py` (litert-torch 0.10.0, Google's FunctionGemma conversion: int8, KV cache
1,024, four prefill signatures).

Differences from Google's "Finetune FunctionGemma 270M for Mobile Actions" recipe: frozen embedding, float32, lr 3e-5
instead of 1e-5, a new output format (compact lines instead of native tool calls), and four prefill signatures (a
35-token request no longer pays for a 256-token prefill).

## Evaluation

Scored with the project's `llmeval` harness on the Mac (LiteRT-LM, the same file, temperature 0.3). A **wrong action**
is a call whose effect on the simulated home is not acceptable. "Whole stack" puts the project's command model
(iteration 13) in front, as in the app; "model alone" sends every case to this model.

| Right / wrong actions / rest | Previous file (v4) | **This file (v6 int8)** |
|---|---|---|
| Built-in cases (604), model alone | 537 / 4 / 63 | **554 / 1 / 49** |
| Built-in cases (604), whole stack | 580 / 1 / 23 | **595 / 0 / 9** |
| Blind set 5 (215), whole stack, first use | 156 / 23 / 36 | **177 / 18 / 20** |
| Blind set 2 (154), whole stack | 134 / 6 / 14 | 138 / 6 / 10 |
| Blind set 3 (197), whole stack | 162 / 6 / 29 | 160 / 6 / 31 |
| Blind set 4 (208), whole stack | 161 / 11 / 36 | 179 / 9 / 20 |
| Dev split v6 (1,500), exact match | 89.8% | 96.7% |

- **Blind sets** are frozen case files with their own homes, written without seeing the prompts, the generator or
  the other sets; only totals are read. 36% of blind set 5's cases expect nothing to happen or a question back.
- On blind set 5, 14 bedtime cases expect nothing although the scorer's home has a Goodnight routine; the project
  decided afterwards that a goodnight should run that routine, so some of the 18 "wrong actions" there are the wanted
  answer.
- **v7, not shipped (29 November):** the next round (data v7: `search_tv`, `tv_status`, greetings without the routine,
  refused colour wishes, undo with nothing before) was scored the same way with 626 built-in cases. Its data templates,
  like every earlier round's, were written by Claude Code (an AI coding agent) from the tool schemas, not by people.
  Whole stack, three runs, means: built-in 615.7 right / 0.3 wrong (this file 603.7 / 0.7), blind set 6 230.0 / 9.3
  (204.0 / 8.7; every TV search right, 6 of 9 TV status questions), blind sets 2–5 wrong actions 45.7 (42.3). More wrong
  actions on the blind sets, so this file stays the published one.
- **Speed:** the previous file (same size and layout) took 0.5 s median per request on an MT8189 tablet (2× A78 +
  6× A55, CPU), load 0.5 s, process RSS about 1.9 GB with the rest of the app. This file's own tablet run is pending.

## Limitations

- English only, and only the prompt format above. Other wordings of the developer turn were not trained.
- Greetings in a home without a matching routine sometimes run another routine or invent one
  (`run_routine name=sleep`).
- Refused wishes with a colour word ("she'd like the bedroom a warmer white but it's fine as it is") can be acted on.
- "undo" with nothing before it was once answered with the TV's rewind key; some reminder and list wordings slip
  when the model is used alone.
- Very large homes: the longest conversation measured needed 437 tokens; the KV cache is 1,024.
- Sampling is on in the app, so one wrong action either way on a set is within a re-run's noise.
- It has the base model's limitations and biases; it was not evaluated for anything beyond home commands.

## Licence

The weights are a Model Derivative of FunctionGemma and are distributed under the
[Gemma Terms of Use](https://gemma.ai/resources/terms/) (`license: gemma`), including the use restrictions of its
section 3.2 and the [Prohibited Use Policy](https://gemma.ai/resources/prohibited_use_policy). The project's code
(training, conversion, evaluation, the app) is Apache-2.0 and is not part of this repository.

This model and the PrivateAssistant project are not affiliated with or endorsed by Google. "Gemma" and
"FunctionGemma" are Google's trademarks, used only to say which model this one was made from (Gemma Terms of Use,
section 4.2).

## Citation

If you use this model, please cite FunctionGemma / Gemma 3 as Google asks on the
[base model's card](https://huggingface.co/google/functiongemma-270m-it), and link the source repository above.
