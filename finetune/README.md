# Fine-tuning the second-stage model

Scripts to fine-tune a small tool-calling model (FunctionGemma 270M by default) on the assistant's own tools and
convert it to `.litertlm`. Results, the exact training format and the reasoning are in
[docs/LLM-EVAL.md](../docs/LLM-EVAL.md). No weights or generated data are committed.

| File | What it does |
|---|---|
| `generate_data.sh` | Writes training conversations (JSONL) with the app's own prompt builder and tools on random homes (`llmeval/.../TrainingData.kt`). The built-in evaluation templates are always held out (any request matching one, with any names, is dropped); pass the blind sets' files to hold them out too. `--format compact`: the short prompt and compact command lines (below). |
| `dev_eval.py` | Exact match of a checkpoint's compact answers on a generated dev split, per kind of request, with transformers (before conversion). |
| `convert_functiongemma.py` | FunctionGemma checkpoint → `.litertlm` the way Google's FunctionGemma notebook does it (litert-torch's Gemma 3 270M, int8, context 1024). **Runs on macOS arm64.** |
| `render.py` | Renders a conversation exactly as LiteRT-LM shows it to the model: the Jinja template stored in the base model's published `.litertlm` (Qwen 3), or the model's Hugging Face template when the file has none (Gemma, FunctionGemma). `--show 2` prints examples, `--count-tokens` lengths. |
| `train.py` | LoRA (r 16, all projections) or `--full` fine-tuning with transformers + peft. One example per model turn, loss on that turn only, logits computed only for it. Saves `adapter/` and a merged checkpoint. `--device cpu|cuda|mps`. |
| `convert.py` | Merged checkpoint → `.litertlm` with Google's `litert-torch export_hf` (the exporter behind the litert-community files): int8 weights, **2048-token context** (the app's instructions alone are ~1150–1250 tokens), optional `--template-from` to ship a published file's template, `--model-type function_gemma` for FunctionGemma. |
| `make_notebook.py` → `colab_finetune.ipynb` | The same steps on a free Colab GPU. |

## Where each step runs

| Step | macOS (Apple silicon) | Linux x86-64 / Colab |
|---|---|---|
| `generate_data.sh` (needs JDK 17; 21 works) | yes | yes |
| `render.py`, `train.py`, merging | yes (`--device mps`, float32) | yes |
| `convert_functiongemma.py` (FunctionGemma) | **yes**, in its own venv (below): since late 2026 `ai-edge-litert` and `litert-converter` ship macOS arm64 wheels | yes |
| `convert.py` (`export_hf`, other models) | not tried since; it imports TensorFlow, whose LLVM collides with litert-converter's on macOS | yes |
| Scoring: `./gradlew :llmeval:run` | yes (litertlm-jvm ships macOS arm64 natives) | yes |

So on a MacBook the whole FunctionGemma path runs locally: generate, train, check on dev, convert, score.
MLX (`mlx-lm lora`) is a faster alternative for training on Apple silicon; feed it the text from `render.py` and fuse
the adapter into Hugging Face safetensors before converting. Not tried here.

### macOS (Apple silicon) setup that works

Use an arm64 Python 3.12 (an x86_64 Intel Homebrew Python runs under Rosetta: no MPS, no current torch wheels;
3.15 has no torch wheels). Checked on an Apple M2 MacBook, 16 GB:

```
~/.local/bin/uv python install 3.12
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-finetune-venv
~/.cache/privateassistant-finetune-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "peft==0.22.0" accelerate jinja2 sentencepiece
finetune/generate_data.sh 200 /tmp/ft-train.jsonl 1
~/.cache/privateassistant-finetune-venv/bin/python finetune/train.py --base Qwen/Qwen3-0.6B --data /tmp/ft-train.jsonl \
    --out /tmp/ft-out --device mps --max-steps 3 --grad-accum 4
```

Measured (Qwen3-0.6B, LoRA, float32 on MPS, ~1700-token turns): about 13 s per turn (3 steps x 4 turns in
2.5 minutes), peak memory footprint 12.5 GB, so the 16 GB machine swaps beside other apps; close them for a real run.
A 4000-conversation epoch (~7000 turns) would take about a day at that speed.

## FunctionGemma 270M as the command tier (compact format)

The model the owner chose for requests the command model passes on (docs/MODEL-PLAN.md). It answers in the compact
format `CompactCalls.parse` reads (`tool key=value`, one per line, or `none`, `ask(question)`, `chat`), from a short
prompt of the home's names (`CompactFormat.shortPrompt`, ~150 tokens, no tool declarations): the same parser,
validation and veto as the full-prompt compact format (`--format compact`, last used with Gemma 4, which the app no
longer has). A `chat` answer goes to general questions (`GeneralQuestions`): declined without the internet or with
lookups off, else looked up on Wikipedia and worded by the talker, Qwen3-0.6B (docs/TALKER.md), not by a model of its
own. FunctionGemma 270M (v3, data v3) and the talker are the app's only language models.

```
# data v2: 24,000 training and 1,500 dev requests on random homes; built-in cases and both blind sets held out
# (round 1 was 20,000 of the v1 generator, into compact-train.jsonl / compact-dev.jsonl)
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact2-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json
finetune/generate_data.sh 1500 ~/.cache/privateassistant-finetune/compact2-dev.jsonl 2 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json

# data v3 and later: blind set 3 (frozen 26 November) is held out too; it judges data v3
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact3-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json

# train (Google's FunctionGemma recipe: full fine-tune, cosine, effective batch 32; see below for what differs)
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.7 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 ~/.cache/privateassistant-finetune-venv/bin/python \
    finetune/train.py --base google/functiongemma-270m-it --data ~/.cache/privateassistant-finetune/compact2-train.jsonl \
    --out ~/.cache/privateassistant-finetune/runs/fg-v2 --full --freeze-embeddings --lr 3e-5 --schedule cosine \
    --batch 4 --grad-accum 8 --epochs 1 --attn eager --device mps --save-every 100

# exact match on the dev split, before converting
~/.cache/privateassistant-finetune-venv/bin/python finetune/dev_eval.py --model ~/.cache/privateassistant-finetune/runs/fg-v2 \
    --data ~/.cache/privateassistant-finetune/compact2-dev.jsonl

# convert on the Mac (separate venv, no TensorFlow)
~/.local/bin/uv python install 3.12
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-convert-venv
~/.cache/privateassistant-convert-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "litert-torch==0.10.0" \
    "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" sentencepiece
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py \
    --model ~/.cache/privateassistant-finetune/runs/fg-v2 --out ~/.cache/privateassistant-finetune/runs/fg-v2-litertlm

# score on the built-in cases, same scorer as --format compact (blind set 2 only for the final decision)
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model ~/.cache/privateassistant-finetune/runs/fg-v2-litertlm/functiongemma-home_q8_ekv1024.litertlm \
    --format short --label fg-v2 --out runs/fg-v2
```

`--format short` gives the model `CompactFormat.shortPrompt` and parses its lines exactly as `--format compact` does.
A `chat` answer is counted (no calls) and answered by `--chat-model FILE` if given, else by a fixed sentence.

**Differences from Google's recipe** (gemma-cookbook, "Finetune FunctionGemma 270M for Mobile Actions"), all measured
on the M2:
* `--freeze-embeddings`: the tied 262k-token embedding is 168M of the 270M weights. Training it too needs ~10 GB of
  MPS memory with AdamW in float32, more than the 16 GB Mac has beside other work. The other 100M weights train fully.
* float32 on MPS, not bfloat16; no TRL (`train.py`'s own loop does the same completion-only loss).
* lr 3e-5 rather than 1e-5, one epoch of 20,000: a new output format and frozen embeddings; loss fell from 6.8 to 1.2
  within 6 steps at 5e-5 in a probe.
* Conversion is Google's own (prefill 256, KV cache 1024, int8, `function_gemma` model type, stop on `<end_of_turn>`).

**Measured on the M2, round 1 (v1):** the same command on the 20,000 requests of the v1 generator, alone on the machine, 12.5 s per optimiser step of 32 turns (~180 tokens a
turn), 625 steps in 2 h 5 min, 4–8.6 GB of MPS memory, 13.9 GB peak footprint (close other large apps). Beside a
Gemma 4 llmeval run it was ~22 s a step. Conversion: 0.7–1.3 minutes, 8.8 GB peak, 284 MB. Dev exact match 97.9%,
built-in cases 64% right with 1% wrong actions at 0.2 s median on the Mac: docs/MODEL-PLAN.md, "FunctionGemma 270M
as the command tier".

**Round 2 (v2, 26 November):** the same recipe from the base checkpoint on data v2 (24,000 requests, 750 steps):
9.2 s a step, 1 h 55 min, 6.3 GB of MPS memory, 14.4 GB peak footprint. Conversion 0.7 minutes, 8.6 GB peak. Dev
98.1% exact, 99.9% same outcome; built-in cases 92% right, 0 wrong actions. The first attempt hit a Metal
"GPU Hang" (`kIOGPUCommandBufferCallbackErrorHang`) at step ~640 and every later step was NaN; `train.py` now skips a
step whose loss or gradient is not finite and stops if the weights are no longer finite, so keep `--save-every`.
Started from the base rather than the v1 checkpoint: v2's data covers every kind of v1's, so this is a clean A/B of
the data and one reproducible command, without stacking a second epoch of round 1's phrasings.

**Round 3 (v3, 27 November):** the same recipe on data v3 (`compact3-train.jsonl`), with two memory changes that
leave the loss unchanged. Data v3's answers run to six lines, so 4 × 8 ran out of MPS memory, and the allocator's
cache grew with every new batch shape:

```
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.8 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 ~/.cache/privateassistant-finetune-venv/bin/python \
    finetune/train.py --base google/functiongemma-270m-it --data ~/.cache/privateassistant-finetune/compact3-train.jsonl \
    --out ~/.cache/privateassistant-finetune/runs/fg-v3 --full --freeze-embeddings --lr 3e-5 --schedule cosine \
    --batch 2 --grad-accum 16 --epochs 1 --attn eager --device mps --save-every 100 --bucket 32
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py --model ~/.cache/privateassistant-finetune/runs/fg-v3 \
    --out ~/.cache/privateassistant-finetune/runs/fg-v3-litertlm-mp --prefill 32,64,128,256
```

9.7 s a step, 2 h 2 min, 3.3–4.6 GB of MPS memory, 10.3 GB peak footprint. Use `--bucket 32` for any long MPS run.
Results: docs/MODEL-PLAN.md, "FunctionGemma data v3".

**Round 4 (v4, 27 November):** the round 3 command exactly, on data v4 (acknowledgements answer `reply`, longer and
more varied "everything except" lists; the built-in cases now include kitchen, "except" and acknowledgement cases, all
held out):

```
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact4-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json
finetune/generate_data.sh 1500 ~/.cache/privateassistant-finetune/compact4-dev.jsonl 2 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json
# then train.py as in round 3 with --data .../compact4-train.jsonl --out .../runs/fg-v4, and convert with --prefill 32,64,128,256
```

When another job trains on the same Mac's MPS (the talker), take the shared lock around every MPS run:
`until mkdir ~/.cache/privateassistant-finetune/gpu.lock 2>/dev/null; do sleep 60; done` and `rm -rf` it afterwards.
Results: docs/MODEL-PLAN.md, "FunctionGemma data v4".

## Commands

```
python3 -m venv venv
venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "peft==0.22.0" accelerate jinja2 sentencepiece
# Linux only, for convert.py:
venv/bin/pip install "litert-torch==0.10.0" "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" tensorflow-cpu

finetune/generate_data.sh 4000 train.jsonl 1 /path/to/blind-eval.json

# FunctionGemma 270M: accept the Gemma licence at https://huggingface.co/google/functiongemma-270m-it, then
huggingface-cli login
venv/bin/python finetune/render.py --data train.jsonl --tokenizer google/functiongemma-270m-it --show 1
venv/bin/python finetune/train.py --base google/functiongemma-270m-it --data train.jsonl --out out/merged \
    --epochs 2 --device mps            # or cuda / cpu
venv/bin/python finetune/convert.py --model out/merged --out out/litertlm --name functiongemma-home.litertlm \
    --model-type function_gemma --lightweight        # Linux

./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model out/litertlm/functiongemma-home.litertlm --label fg-home --out runs/fg-home
llmeval/build/install/llmeval/bin/llmeval --model out/litertlm/functiongemma-home.litertlm --label fg-home \
    --cases blind-eval.json --home blind-home.json --out runs/fg-home-blind
```

Qwen3-0.6B (Apache-2.0, no token) works the same way with `--base Qwen/Qwen3-0.6B --litertlm-template Qwen3-0.6B.litertlm`
for training and `--template-from Qwen3-0.6B.litertlm` for conversion.

## Version pins that matter (found the hard way)

* `litert-lm-builder==0.18.1`: 0.19 and 0.20 removed `TfLiteModelType`, which litert-torch 0.10 uses when packaging.
* `jax==0.8.3`: with jax 0.12 the Gemma (GELU) models fail with `failed to legalize operation 'vhlo.fma_v1'`;
  Qwen (SiLU) converts either way.
* `torch` 2.10–2.14: torchao 0.18 (pulled by litert-torch) needs `torch.nn.functional.ScalingType`, missing in 2.9.
* `tensorflow-cpu`: imported unconditionally by litert-torch's exporter registry.
* `--lightweight` (`experimental_lightweight_conversion`) converts a 270M–600M model in ~2 minutes; the default
  path ran out of memory beside other jobs on a 15 GB machine.

## Measured on the development container (4 shared x86 cores, no GPU)

* Pipeline checked end to end with FunctionGemma: 2 LoRA steps (4 turns) → merge → convert (291 MB, 2048 context)
  → loads and answers in LiteRT-LM 0.19.1 through `llmeval`. Qwen3-0.6B's Hugging Face weights also re-converted
  (621 MB) and behaved like the published file.
* No real training run here: one ~1200-token turn took ~6 minutes for 270M (under load average 18) and 3.4 minutes
  for 0.6B in bf16; float32 0.6B runs were killed for memory at 4–7 GB.
