#!/usr/bin/env python3
"""Writes finetune/colab_finetune.ipynb from the cells below (kept as code so it can be reviewed and diffed)."""
import json
import os

CELLS = [
    ("md", """# Fine-tune a small tool-calling model for the home assistant (Colab, free GPU)

Every step that this repository's CPU-only machine could not finish in reasonable time. Runtime → Change runtime type → **T4 GPU**.

What it does:
1. installs litert-torch (Google's converter), transformers and peft;
2. takes `train.jsonl` — generated on your computer with `finetune/generate_data.sh` (the app's own prompt and tools, random homes; the evaluation cases are held out) — upload it with the file browser on the left;
3. LoRA fine-tunes the base model (FunctionGemma 270M by default; Qwen3-0.6B needs no token);
4. converts the merged model to `.litertlm` with `litert-torch export_hf`;
5. you download the `.litertlm` and score it with `./gradlew :llmeval:run --args="--model file.litertlm ..."` against the same cases as every other model (docs/LLM-EVAL.md).

**FunctionGemma and Gemma 3 are gated on Hugging Face**: accept the licence on the model page with your account (https://huggingface.co/google/functiongemma-270m-it) and paste a read token below. Qwen3 (Apache-2.0) needs neither."""),
    ("code", """BASE = "google/functiongemma-270m-it"   # or "Qwen/Qwen3-0.6B" (no token needed)
# The published .litertlm of the same base model: its prompt template is used for training and shipped in the result.
TEMPLATE_FILE = {"google/functiongemma-270m-it": None,
                 "Qwen/Qwen3-0.6B": "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/8d42ab5f1db14cad987fac57aeb17d070f9e180d/Qwen3-0.6B.litertlm"}[BASE]
MODEL_TYPE = {"google/functiongemma-270m-it": "function_gemma", "Qwen/Qwen3-0.6B": None}[BASE]
EPOCHS = 2
"""),
    ("code", """!pip -q install litert-torch==0.10.0 litert-lm-builder==0.18.1 jax==0.8.3 jaxlib==0.8.3 tensorflow-cpu peft==0.22.0 accelerate
!git clone -q https://github.com/OWNER/privateassistant.git repo || true   # or upload the finetune/ folder
import os; os.chdir("repo/finetune") if os.path.isdir("repo/finetune") else None"""),
    ("code", """import os
if BASE.startswith("google/"):
    from huggingface_hub import login
    login()   # paste a read token from an account that accepted the Gemma licence
if TEMPLATE_FILE:
    !wget -q -O base.litertlm "$TEMPLATE_FILE"
"""),
    ("code", """# train.jsonl: upload it (left panel) — e.g. `finetune/generate_data.sh 4000 train.jsonl 1`
!python train.py --base $BASE --data /content/train.jsonl --out /content/out/merged --epochs $EPOCHS \\
    --lora-r 16 --grad-accum 8 --lr 2e-4 {"--litertlm-template base.litertlm" if TEMPLATE_FILE else ""}"""),
    ("code", """!python convert.py --model /content/out/merged --out /content/out/litertlm --name home-assistant.litertlm \\
    --quant dynamic_wi8_afp32 {"--template-from base.litertlm" if TEMPLATE_FILE else ""} {"--model-type " + MODEL_TYPE + " --set use_jinja_template=false" if MODEL_TYPE else ""} --lightweight
from google.colab import files
files.download("/content/out/litertlm/home-assistant.litertlm")"""),
    ("md", """Then, on your computer:

```
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model home-assistant.litertlm --label finetuned --out runs/finetuned
llmeval/build/install/llmeval/bin/llmeval --model home-assistant.litertlm --label finetuned --cases blind-eval.json --home blind-home.json --out runs/finetuned-blind
llmeval/build/install/llmeval/bin/llmeval --compare runs/gemma4-e2b runs/finetuned
```

Adopt it only if the wrong-action rate on the blind set is at or below Gemma 4 E2B's and accuracy is close; then point the model download in `app/.../models/Models.kt` at the new file (with its SHA-256) and run the same cases on the tablet."""),
]


def main():
    nb = {
        "cells": [
            {"cell_type": "markdown" if kind == "md" else "code", "metadata": {}, "source": src.splitlines(keepends=True),
             **({"outputs": [], "execution_count": None} if kind == "code" else {})}
            for kind, src in CELLS
        ],
        "metadata": {"accelerator": "GPU", "kernelspec": {"name": "python3", "display_name": "Python 3"}, "colab": {"provenance": []}},
        "nbformat": 4, "nbformat_minor": 5,
    }
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "colab_finetune.ipynb")
    json.dump(nb, open(out, "w"), indent=1)
    print("wrote", out)


if __name__ == "__main__":
    main()
