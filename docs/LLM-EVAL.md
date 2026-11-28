# Evaluating the second-stage language model

Written 24 November 2026. Every number here comes from the `llmeval` harness on a shared **x86-64 container**
(Intel Xeon @ 2.1 GHz, 4 vCPUs, 15 GB RAM, no GPU), **not the tablet**. Other engineers were building and training
on the same machine throughout, so the speed columns are pessimistic and noisy (load average 6–18); only the first
Gemma 4 E2B run (2.0 s per request, 18.6 tokens/s) had the CPU mostly to itself. Accuracy does not depend on the load.

## Summary

* **Gemma 4 E2B stays the default.** With the app's original text it chose the right action for 67 % of the
  built-in cases and 65 % of the blind set, but on the blind set it **acted on 46 % of the requests that should
  change nothing** (negative 21/60, ambiguous 16/20). That is the number to fix.
* **The new instructions and tool descriptions** (now in `Assistant.kt`, `HomeTools.kt`, `Info.kt`, `Timers.kt`)
  raise it to 84 % right on the built-in cases and 84 % on the dev set (blind 65 % → 69 %), with malformed calls
  5 % → 3 % (blind 4 % → 2 %). Prompting does **not** reliably stop it acting on do-nothing requests (dev 5/23 before and after).
* **A grounding check in code** (act on a light or scene only if the user named it, or said "all"/"every…";
  forgive invented actions like `"dim"`) takes wrong actions to 0/228 built-in and 2 % dev, with accuracy 86 % / 90 %.
  On the blind set it cuts wrong actions from 15 % to 5 % (do-nothing 34/80 → 14/80) and raises right answers
  69 % → 77 %. Proposed below; measured by simulation in the harness, not yet in `Assistant.kt`.
* **None of the published small models is usable as-is**: FunctionGemma "mobile actions" cannot even read the
  app's instructions (1024-token context), Qwen3-0.6B refuses ("None of the provided tools…"), Qwen3-1.7B
  hallucinates and is slower than Gemma. **Gemma 4 E4B** is the most accurate (86 % with the *original* text,
  1/16 wrong on do-nothing) but 1.4× the file size, ~2× slower and ~1.9× the memory.
* **Fine-tuning** a 270M FunctionGemma on the app's own tools is the right next step for speed, not for accuracy
  alone. The pipeline (data → LoRA → `.litertlm` → this harness) was run end to end here with a few steps;
  a real run is for the owner's MacBook (training) plus a Linux box or Colab (conversion). Details at the end.

## Method

`llmeval/` (new Gradle module) contains `JvmLiteRtLlmEngine`, the app's `LiteRtLlmEngine` on the desktop build of
the same library (`com.google.ai.edge.litertlm:litertlm-jvm:0.19.1`): instructions and tools processed once into a
base conversation (`prefillPrefaceOnInit`) and each request on a `clone()`; `automaticToolCalling = false`; tool
results returned as `{"ok", "message"}` maps; thinking off; sampler topK 40 / topP 0.95 / temperature 0.3; context
2048 (falling back to the file's own), 256 output tokens; CPU backend. `EngineSettingsTest` fails if the two engines'
configuration lines drift apart.

The runner is the assistant's own `EvalRunner` with `skipRules = true`: every request goes to the model through the
real `Assistant` (system prompt, history, tool loop, 45 s limit, untrusted-tool handling) and the real tools against
a recording copy of the home. Measures, per case (`Scoring.kt`):

| Measure | Meaning |
|---|---|
| Right | `EvalRunner`'s verdict: the devices received what an acceptable answer would do (so "Hall" and "Hallway" are both right), and the information tools match |
| Exact | the model's calls equal an acceptable answer, tool by tool and argument by argument |
| Intent | the right tool(s), whatever the arguments; for do-nothing cases, no acting tool |
| **Wrong action** | changed something it should not have: anything on a do-nothing case, a device no acceptable answer touches, or a timer nobody asked for |
| Malformed | a call the app's tools cannot accept as given (unknown tool/argument, value outside the enum, non-number), tool-call syntax left in the text, or an engine error |
| Refused | an actionable request answered with "can't / sorry / don't have" and no call |
| Knowledge | for the three general questions with a known answer, whether the reply contains it |

Case sets:

* **built-in**: `assistant/.../eval/templates.json` on `SampleHome` (228 cases: simple 86, natural 50, tv 15, info 18, negative 10, follow-up 32, undo 17). Used for tuning.
* **dev**: 150 cases on one generated home (`--generate-dev`, seed 1001, different phrasings and names). Used for tuning.
* **blind**: 302 cases on an unusual home written independently (lights 71, scenes 15, tv 31, timers 15, info 25, follow-up 25, noisy 40, negative 60, ambiguous 20). Scored only; its failures were never read and none of its sentences is in prompts or training data. The file is not committed.

Undo cases cannot pass on the model path (there is no undo tool; the rules do undo), so they cap "right" at ~93 %.
Sampling at temperature 0.3 makes runs vary by roughly ±2 points.

Run it: `./gradlew :llmeval:run --args="--model /path/model.litertlm --label NAME [--variant v4] [--cases blind.json --home home.json] --out DIR"`,
then `--compare DIR1 DIR2 …` for the tables below. `--list-variants` shows the prompt variants.
`--format compact` uses the compact command format the app ships (MODEL-PLAN.md). `--rules on` puts the command model
in front, as in the app, so the whole stack is scored; `--nlu DIR` picks its weights (default `nlu/assets/nlu/en`). The
report then counts the requests that reached the language model and the most tokens one conversation held.

## Results

### Models, the app's original text (`--variant original`)

| Model (file) | Size | Built-in right | Wrong action | Wrong on do-nothing | Malformed | Blind right | Blind wrong action | Blind wrong on do-nothing | Median s/request (x86) | Decode tok/s (x86) | Peak RSS |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Gemma 4 E2B (`gemma-4-E2B-it.litertlm`, pinned) | 2588 MB | 67 % | 1 % | 3/16 | 5 %¹ | 65 % | 16 % | 37/80 (46 %) | 2.0² | 18.6² | 2.0 GB |
| Gemma 4 E4B (`gemma-4-E4B-it.litertlm`) | 3660 MB | **86 %** | 2 % | 1/16 | 0 % | not run³ | | | 9.6 | 5.2 | 3.8 GB |
| Qwen3-1.7B (`dynamic_wi4b32_afp32`) | 977 MB | 48 % | 6 % | 0/16 | 22 % | not run³ | | | 8.2 | 7.4 | 3.8 GB |
| Qwen3-0.6B (`Qwen3-0.6B.litertlm`, int8) | 614 MB | 29 % | 0 % | 0/16 | 6 % | 33 % | 1 % | 3/80 | 5.4 | 5.1 | 4.3 GB |
| FunctionGemma 270M mobile-actions (`mobile-actions_q8_ekv1024`) | 284 MB | 18 %⁴ | 0 % | 0/16 | 100 % | 28 %⁴ | 0 % | 0/80 | – | – | 0.5 GB |

¹ Corrected: the first runs counted "I have set a timer" as tool syntax left in the text (fixed in the scorer); 7 % raw. Blind: 4 % corrected, 10 % raw.
² The only run with a mostly idle CPU; under the later load the same model ran 3.6–5.5 s and 8–11 tok/s.
³ Stopped to stay within the requested scope (E2B variants, Qwen3-0.6B and FunctionGemma first).
⁴ Not a real score: every request failed (see below). The do-nothing and undo cases "pass" because nothing happened.

Not available as ungated `.litertlm`: Gemma 3 1B IT and the litert-community FunctionGemma *base*; both are gated
(Gemma licence acceptance with the owner's Hugging Face token), so they were not downloaded.

### Why FunctionGemma scored 18 %

Not a format problem with the tools: LiteRT-LM recognises the file (`llm_model_type: function_gemma`) and formats
tool declarations itself. The file was exported with a **1024-token KV cache** (`ekv1024`, `max_num_tokens: 1024`),
and the app's instructions plus nine tool declarations are **1155 tokens** in its tokenizer, so every
`createConversation` fails: *"Input token ids are too long. Exceeding the maximum number of tokens allowed:
1155 >= 1024"*. The app then says "something went wrong", which the scorer counts as malformed (and as a
refusal). A fine-tune for this app must be exported with a 2048 context (`convert.py` does), and ideally keep the
declarations short: they are ~85 % of every prompt.

Even with room, the published model is tuned to Google's mobile-actions tools (calendar, flashlight, e-mail…), not
these; FunctionGemma is meant to be fine-tuned per tool set.

### Gemma 4 E2B: instructions and tool descriptions

Tuned on the built-in and dev sets only. Variants are in `llmeval/.../Variants.kt`; `app` is now `v4`.

| Variant | Built-in right / exact | Built-in wrong / do-nothing | Built-in malformed | Dev right | Dev wrong / do-nothing | Dev malformed |
|---|---|---|---|---|---|---|
| original | 67 % / 53 % | 1 % / 3 of 16 | 5 % | 77 % | 4 % / 5 of 23 | 6 % |
| v1: new instructions and descriptions | 79 % / 58 % | 2 % / 4 | 5 % | 85 % | 5 % / 7 | 9 % |
| v2: v1 + stricter light arguments | 80 % / 64 % | 3 % / 5 | 2 % | 81 % | 5 % / 8 | 2 % |
| v3: v2 + "call no tool for anything not listed" | 75 % / 59 % | 2 % / 3 | 2 % | 75 % | 4 % / 6 | 2 % |
| **v4 (now in the app)**: v2 + "jokes and knowledge need no tool" | **84 % / 68 %** | 2 % / 3 | 3 % | **84 %** | 3 % / 5 | 3 % |
| v2-lenient: v2, light tool forgives invented actions | 83 % / 66 % | 2 % / 3 | 0 % | | | |
| **v4-guarded**: v4 + forgiving + grounding check (proposal) | **86 % / 71 %** | **0 % / 0** | 0 % | **90 %** | 2 % / 3 | 1 % |

Blind set, Gemma 4 E2B, before and after:

| Blind | Right | Wrong action | Wrong on negative | Wrong on ambiguous | Malformed |
|---|---|---|---|---|---|
| original | 65 % | 16 % | 21/60 | 16/20 | 4 % |
| v4 (app now) | 69 % | 15 % | 18/60 | 16/20 | 2 % |
| **v4-guarded** (proposal) | **77 %** | **5 %** | **7/60** | **7/20** | 0 % |

Blind set by category (right / wrong action):

| Category | E2B original | E2B v4 | E2B v4-guarded | Qwen3-0.6B |
|---|---|---|---|---|
| lights (71) | 46 / 5 | 53 / 7 | 54 / 1 | 9 / 0 |
| scenes (15) | 13 / 1 | 14 / 1 | 14 / 0 | 2 / 0 |
| tv (31) | 20 / 1 | 19 / 1 | 22 / 0 | 2 / 0 |
| timers (15) | 14 / 0 | 12 / 0 | 13 / 0 | 4 / 0 |
| info (25) | 21 / 0 | 22 / 0 | 22 / 0 | 0 / 0 |
| follow-up (25) | 14 / 1 | 15 / 0 | 12 / 0 | 5 / 0 |
| noisy (40) | 26 / 3 | 27 / 1 | 30 / 1 | 1 / 0 |
| negative (60) | 39 / 21 | 42 / 18 | 53 / 7 | 60 / 0 |
| ambiguous (20) | 4 / 16 | 4 / 16 | 13 / 7 | 17 / 3 |

Qwen3-0.6B's "right" comes almost entirely from doing nothing: it declines nearly every command.
FunctionGemma mobile-actions on the blind set: 28 % right, all of it do-nothing cases, because every request failed
as on the built-in set.

### Failure patterns (built-in and dev, original text)

1. **Inventing an action.** `"dim the Hall"` → `control_lights{action:"dim"}` (not in the enum; the tool then does nothing and the model says it cannot dim). Also `"set"`, `"set_brightness"`, `"brightness"`. 9 of 86 simple cases.
2. **Leaving out the action** when switching: `"switch the Upstairs on"` → `{target:"Upstairs"}` → "I'm not sure what to do".
3. **Relative vs absolute brightness**: "brighter" → `brightness:100` or `on`; "at half" → `brightness_change:-50`; "a third" → `-33`; "too bright" → `off`.
4. **Checking instead of acting**: "nobody is in the Dining Room", "I can't see anything in the Bedroom" → `home_status` and then only *saying* it will act.
5. **Spurious `get_time`** before TV and scene commands ("It's 7:05 PM. Opening Netflix"), set off by the time preamble.
6. **Refusing general knowledge**: "who wrote Don Quixote" → "I do not have information"; "tell me a joke" → "I do not have a tool to tell jokes".
7. **Acting with nothing to act on** (the important one): "turn it off" / "a bit brighter" / "set it to 20 percent" with no earlier command → every light; "and the garage?" → the Hallway on; a room that does not exist → a different room; "I'll do the X myself" → X off; "make the bedroom cosy" → the Relax scene.

v1–v4 fix 1–6 largely (the descriptions now say there is no "dim" action, give the words for each brightness
argument, say not to check state first, and that chat needs no tool). They do not fix 7: telling Gemma 4 E2B to "call
no tool" for unknown names made it more cautious everywhere (v3: −5 points) without fewer wrong actions on dev.

### Proposed code change: ground the call

`Variants.grounded` / `Variants.lenient` (tested in `VariantsTest`), to be moved into `Assistant.runModel` and
`LightsTool` if the owner agrees:

* A `control_lights` or `activate_scene` call is carried out only if one word of its target (ignoring "light",
  "the"…, matching on the first four letters so "hall" grounds "Hallway") occurs in this request or the earlier
  request it follows up; `"all"` needs "all/every/everything/whole/house". Otherwise nothing is switched and the
  assistant asks "Which one do you mean?".
* `action: "dim"/"darker"/"lower"` is read as `brightness_change: -25`, `"brighten"/"brighter"` as `+25`, any other
  unknown action is dropped.

It costs nothing at run time and removes the most damaging failure class. Its known blind spot: a request that names
a real light the user did not mean (that still needs the model or the NLU stage to be right).

### Speed and memory, and what to expect on the MT8189 (estimate)

On this container Gemma 4 E2B, idle CPU: 2.0 s median per request (1.2 s for the first turn), request prefill
~160 tokens/s (40-token requests), decode 18.6 tokens/s, peak RSS 2.0 GB, instructions processed in ~3 s once.
About 40 % of each request is the second model turn (reading the tool result and writing "The Hall is on").

Google's published LiteRT-LM CPU figures for this file (1024 prefill / 256 decode, 4 threads): Raspberry Pi 5
(4× Cortex-A76 2.4 GHz) 133 / 7.6 tokens/s; S26 Ultra 557 / 46.9. The MT8189 (2× A78 + 6× A55) running 4 threads
mixes big and little cores, so **expect roughly Raspberry-Pi-5 speed or a little below: ~80–130 tokens/s prefill,
5–8 tokens/s decode** (estimate, not measured). That makes a typical light command **~5–8 s** (request ~0.5 s,
tool call ~20 tokens ≈ 3–4 s, tool result, reply ~15 tokens ≈ 2–3 s) and the one-off instruction prefill (~1150
tokens) ~9–14 s after each model load or device rename. Speaking the tool's own message instead of a second model
turn (as the app already does for news and weather) would save ~40 %. E4B: ~2× slower, 3.8 GB RSS here; on an 8 GB
tablet beside the speech models that is tight. A 270M FunctionGemma decodes ~6–8× faster than E2B on the same CPU
(published: 284 MB file, ~0.5 GB RSS here).

## Recommendation

1. Keep **Gemma 4 E2B** as the default second stage, with the new text (done) and the grounding check (proposed).
   On the built-in and dev sets that is 86–90 % right with 0–2 % wrong actions, against 67–77 % and 1–4 % before;
   on the blind set 77 % right and 5 % wrong actions, against 65 % and 16 %. The remaining blind failures are
   mostly do-nothing requests that name a real device (negative 7/60, ambiguous 7/20): that is where the NLU stage
   or a fine-tuned model has to help.
2. Do not switch to Qwen3 or the published FunctionGemma: both are worse at this task than Gemma 4 E2B as shipped.
   Gemma 4 E4B is more accurate out of the box but does not pay for its size, speed and memory once E2B has the
   new text and the guard.
3. The compound design the owner is considering — rules/BERT NLU → **FunctionGemma 270M fine-tuned on these nine
   tools** → Gemma 4 E2B only for questions and chat — is the right way to make commands fast (seconds, not 5–8 s)
   on the MT8189. Fine-tuning is **worth it for speed**; it is not needed for accuracy if E2B stays in the loop.
   Adopt the fine-tune only if it matches E2B-v4-guarded on the blind set's wrong-action rate. Keep the grounding
   check in front of whichever model acts.
4. Measure on the tablet with this same harness logic (Settings → Check the assistant → with the model, rules
   skipped) before trusting any speed figure here.

Uncertain on the tablet: real decode speed with 2 big cores; whether `clone()` of the prefilled instructions
works there as it does on the desktop build (it did here, for every model); GPU (Mali-G57) correctness; memory
headroom with the speech models loaded; and the blind set's noisy-speech cases with real recognition errors.

## Fine-tuning

### What was run here

* Data: `finetune/generate_data.sh` → `llmeval --generate-training` (`TrainingData.kt`). Random homes (2–7 rooms,
  1–3 lights each, groups, scenes, TV 70 % of the time, a tablet room a third of the time) with names drawn from
  pools that exclude the sample home's and the blind home's; ~35 request kinds (on/off, levels, relative, white,
  colour, two rooms, indirect, scenes, TV keys/volume/apps, timers, time, weather, news, status, follow-ups with
  history, and do-nothing kinds: knowledge Q&A, chat, missing rooms, unsupported devices, "don't touch X",
  "it" with no context, ambiguous names, noise). The system prompt is `Assistant.systemPrompt`, the tools are the
  real tool specs, the request is `LlmPrompt.firstTurn` with the time preamble, and tool results come from running
  the real tools. Every request matching an evaluation template (built-in or blind, any names filled in) is dropped.
* Rendering: `render.py`; training: `train.py` (LoRA r 16 on all projections, loss on model turns only, logits
  computed only for those tokens); conversion: `convert.py` (`litert-torch export_hf`, int8, 2048 context).
* **End-to-end check** (a few steps only, as asked):
  * Qwen3-0.6B base re-converted from Hugging Face weights with `convert.py` → 621 MB `.litertlm` that loads in
    LiteRT-LM 0.19.1 and behaves like the published file on the same 20 cases (10 % vs 20 %, both mostly refusing).
  * FunctionGemma 270M: 2 LoRA steps on 4 turns (loss 3.97 → 2.45), merged, converted with
    `--model-type function_gemma --cache-length 2048 --set use_jinja_template=false`, giving a 291 MB file that
    loads in LiteRT-LM 0.19.1 with a 2048 context and runs every request in this harness (median 1.0 s per request,
    decode 30.7 tokens/s and 1.2 GB peak RSS on the loaded container, against 8–11 tokens/s for E2B at the same
    time). After two steps it of course writes broken calls (`<start_function_call>call:turn on the Dining Room…`,
    which LiteRT-LM's FunctionGemma parser rejects): the point was the pipeline, not the quality.
  * Two traps found on the way, both handled in `convert.py`/`render.py`: (1) shipping FunctionGemma's Hugging
    Face Jinja template in the `.litertlm` breaks every conversation (*"Failed to apply template: undefined value"*)
    because that template expects tools as `{"type": "function", "function": {…}}` while LiteRT-LM passes the
    app's `{"name", "description", "parameters"}`; leave the template out so LiteRT-LM's built-in `function_gemma`
    formatter is used, as in Google's published file. (2) Tool results must be rendered from the object the app
    sends (`response:control_lights{message:<escape>…<escape>,ok:true}`), not from a JSON string.
* A real CPU run was not attempted here (user's instruction): one 1300-token turn of Qwen3-0.6B took 3.4 min in
  bf16 under the shared load, and fp32 runs were killed for memory at 3.8–6.8 GB. 270M FunctionGemma: ~6 min per
  turn under load 18.

### Base weights and licences

| Base | Licence | Access |
|---|---|---|
| `google/functiongemma-270m-it` | Gemma | **gated**: the owner accepts the licence and uses a read token (`huggingface-cli login`). Not used here. |
| `litert-community/FunctionGemma_270M_Mobile_Actions` | Gemma (fine-tune of the above) | not gated; used here for the format and the pipeline check. Fine-tuning from it works but starts from mobile-actions habits; prefer the base. |
| `google/gemma-3-1b-it` | Gemma | gated, not used |
| `Qwen/Qwen3-0.6B`, `-1.7B` | Apache-2.0 | open |

### FunctionGemma training format (exact)

`render.py` renders each generated conversation with FunctionGemma's own chat template (the `.litertlm` carries no
template; LiteRT-LM's built-in `function_gemma` formatter follows it). One training example per model turn; loss on
the target only. Tool declarations are shown abbreviated here (all nine are present, ~1050 tokens):

```
<bos><start_of_turn>developer
You are a home assistant running privately on a tablet. … (Assistant.systemPrompt, device lists included)
Lights: Bar Strip, Bar Table Lamp, …
Rooms: Office, Patio, …
Scenes: Bedtime
There is one TV.<start_function_declaration>declaration:control_lights{description:<escape>Control lights: …<escape>,parameters:{properties:{action:{description:<escape>…<escape>,enum:[<escape>on<escape>,<escape>off<escape>,<escape>toggle<escape>],type:<escape>STRING<escape>},…},required:[<escape>target<escape>],type:<escape>OBJECT<escape>}}<end_function_declaration>…<end_of_turn>
<start_of_turn>user
Now: Sunday 27 September 2026, 12:29
Request: switch to bedtime<end_of_turn>
<start_of_turn>model
```
target (turn 1): `<start_function_call>call:activate_scene{scene:<escape>Bedtime<escape>}<end_function_call><start_function_response>`

then the prompt continues with the tool result as the app sends it (an object), and the second target:
```
response:activate_scene{message:<escape>Bedtime scene on.<escape>,ok:true}<end_function_response>
```
target (turn 2): `Bedtime scene on.<end_of_turn>`

Do-nothing examples have a single text target (`I can't control the doorbell. …<end_of_turn>`); follow-ups carry
`Earlier in this conversation:\nUser: …\nYou: …\n\nNow: …\nRequest: …` in the user turn, exactly as
`LlmPrompt.firstTurn` writes it. News and weather conversations end after the call (the app never hands those
results back). The JSONL the generator writes is model-neutral (OpenAI-style `tool_calls` / `role: tool`);
`render.py --show 2 --tokenizer <model>` prints the rendered text for any base.

### Running it on a MacBook M2 (owner)

| Step | macOS (M2) | Needs Linux x86-64 (or Colab) |
|---|---|---|
| Generate data (`finetune/generate_data.sh 4000 train.jsonl 1 blind-eval.json`) | yes (JDK 17) | |
| Render / inspect (`render.py`) | yes | |
| LoRA training (`train.py --device mps`) | yes, float32 (MPS has no full bf16 support) | yes (CUDA or CPU) |
| Merge adapter (done by `train.py`) | yes | yes |
| Convert to `.litertlm` (`convert.py`: litert-torch + ai-edge-litert + TensorFlow) | not tried since November 2026 | **yes**: ~2 min for 270M or 0.6B with `--lightweight` |
| Convert FunctionGemma (`convert_functiongemma.py`, Google's recipe) | **yes** since November 2026: macOS arm64 wheels, own venv without TensorFlow; 1.3 min | yes |
| Score (`./gradlew :llmeval:run`) | yes: litertlm-jvm ships macOS arm64 natives | yes |

So: generate, train and merge on the MacBook, copy the merged folder (~1.1 GB for 270M in float32) to a Linux box
or Colab for `convert.py`, and score the `.litertlm` back on the Mac. 270M with ~1200-token turns fits easily in
16 GB; very roughly 1–3 s per turn on an M2, i.e. 1–2 h for 2 epochs over 2000 conversations (estimate, not
measured). MLX (`mlx-lm lora`) is faster on Apple silicon and handles the Gemma 3 architecture; feed it the text
from `render.py` and fuse the adapter into Hugging Face safetensors before `convert.py` (not tried here).

### FunctionGemma 270M on the compact format (November 2026)

The command tier the owner chose (docs/MODEL-PLAN.md). Instead of native tool calls with ~1,050 tokens of
declarations, the model is trained on the compact format: the prompt is `CompactFormat.shortPrompt` (one line naming
the four kinds of answer, then the home's names, ~150 tokens, no tool declarations), and the target is what
`CompactFormat.write` makes of the expected calls (`CompactCalls.parse` reads it back exactly: unit-tested round
trip), or `none`, `ask(question)` or `chat`:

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
target: `control_lights target="Living Room" action=on<end_of_turn>`

LiteRT-LM's built-in FunctionGemma template (in the litertlm-jvm native library) renders a system instruction with no
tools as the same `developer` turn, trimmed, so the device sees exactly the trained text.

Scored with `llmeval --format short`: `CompactEngine(Style.SHORT)` gives the model the short prompt and parses its
lines with the same parser, schema check and veto as `--format compact`; a `chat` answer goes to `--chat-model` (Gemma 4)
or, without one, is counted with a fixed reply. The data's kinds and counts, the training run and the results are in
docs/MODEL-PLAN.md ("FunctionGemma 270M as the command tier").

Versions that worked (Python 3.13), see `finetune/README.md` for why each pin matters: `torch==2.10.0`,
`transformers==5.24.0`, `peft==0.22.0`, `litert-torch==0.10.0`, `litert-lm-builder==0.18.1`, `jax==0.8.3`,
`tensorflow-cpu==2.21.0`.
