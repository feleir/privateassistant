# Fine-tuning the second-stage model

Scripts to fine-tune a small tool-calling model for the assistant and convert it to `.litertlm`.
Results, and why this was not run to completion on the development machine, are in
[docs/LLM-EVAL.md](../docs/LLM-EVAL.md). No weights or generated data are committed.

| File | What it does |
|---|---|
| `generate_data.sh` | Writes training conversations (JSONL) with the app's own prompt builder and tools on random homes: `llmeval/.../TrainingData.kt`. The evaluation templates are always held out (any request matching one, with any names, is dropped); pass a blind set to hold it out too. |
| `render.py` | Renders a conversation exactly as LiteRT-LM will show it to the model: the Jinja template stored in the published `.litertlm` of the base model (Qwen 3), or the Hugging Face template for files without one (Gemma, FunctionGemma). `--show 2` prints examples. |
| `train.py` | LoRA (default r=16, all projection layers) or full fine-tuning with transformers + peft. Loss on the model's turns only; logits computed only for those tokens. Saves the adapter and a merged checkpoint. |
| `convert.py` | Converts the merged checkpoint with Google's `litert-torch export_hf` (the exporter behind the litert-community files), int8 weights, 2048-token context, shipping the base model's prompt template. |
| `make_notebook.py` → `colab_finetune.ipynb` | The same steps for a free Colab GPU. |

## Run it

```
python3 -m venv venv && venv/bin/pip install litert-torch==0.10.0 tensorflow-cpu transformers peft accelerate
finetune/generate_data.sh 4000 train.jsonl 1 /path/to/blind-eval.json   # held-out sets after the seed

# Qwen3-0.6B: Apache-2.0, no Hugging Face token needed
wget https://huggingface.co/litert-community/Qwen3-0.6B/resolve/8d42ab5f1db14cad987fac57aeb17d070f9e180d/Qwen3-0.6B.litertlm
venv/bin/python finetune/train.py --base Qwen/Qwen3-0.6B --data train.jsonl --out out/merged \
    --litertlm-template Qwen3-0.6B.litertlm --epochs 2 --bf16
venv/bin/python finetune/convert.py --model out/merged --out out/litertlm --name qwen3-0.6b-home.litertlm \
    --template-from Qwen3-0.6B.litertlm

# Score it exactly like every other model
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model out/litertlm/qwen3-0.6b-home.litertlm --label qwen3-0.6b-home --out runs/ft
```

FunctionGemma 270M (`google/functiongemma-270m-it`) and Gemma 3 1B (`google/gemma-3-1b-it`) are gated:
the owner must accept the Gemma licence on Hugging Face and supply a read token (`HF_TOKEN`). With one:
`--base google/functiongemma-270m-it` (no `--litertlm-template`) and `convert.py --model-type function_gemma`.
Its published `.litertlm` has a 1024-token context, too small for the app's 1155-token instructions; the
converter call above builds 2048.

## Measured on this machine (4 shared x86 cores, 15 GB shared RAM, no GPU)

* One training turn is ~1300 tokens (instructions + 9 tool schemas ≈ 1250 of them). Qwen3-0.6B LoRA took
  3.4 minutes per turn in bfloat16 with activation checkpointing while other jobs shared the CPU, and was
  killed for memory at 3.8–6.8 GB in the other settings tried. A useful run (≥ 2000 turns) would take
  days here; on a Colab T4 it is roughly 20–40 minutes.
* Use a GPU. The notebook is the intended path.
