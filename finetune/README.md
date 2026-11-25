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
| `convert.py` | **no**: litert-torch's converter, `ai-edge-litert` and TensorFlow wheels are Linux x86-64 only | yes |
| Scoring: `./gradlew :llmeval:run` | yes (litertlm-jvm ships macOS arm64 natives) | yes |

So on a MacBook: generate, train and merge locally, copy the merged folder (~1.1 GB for 270M in float32) to a Linux
machine or Colab for `convert.py`, and copy the `.litertlm` back to score it.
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
