#!/usr/bin/env python3
"""Writes finetune/colab_finetune.ipynb from the cells below (kept as code so it can be reviewed and diffed)."""
import json
import os

CELLS = [
    ("md", """# Fine-tune FunctionGemma 270M as the home assistant's command tier (Colab, free GPU)

A fallback: since November 2026 every step also runs on an Apple-silicon Mac (finetune/README.md). Runtime → Change runtime type → **T4 GPU**.

What it does:
1. takes `compact-train.jsonl` and `compact-dev.jsonl`, generated on your computer with
   `finetune/generate_data.sh 20000 compact-train.jsonl 1 --format compact evaluation/blind1/cases.json evaluation/blind2/cases.json`
   (and seed 2 for the dev file) — upload both with the file browser on the left;
2. fully fine-tunes FunctionGemma 270M on them as Google's FunctionGemma recipe does (lr 1e-5 cosine, effective batch 32, 2 epochs);
3. reports exact match on the dev file;
4. converts the model to `.litertlm` with Google's recipe (litert-torch Gemma 3 270M, int8, context 1024);
5. you download the `.litertlm` and score it with `llmeval --format short` (docs/LLM-EVAL.md).

Alternatively upload a merged checkpoint trained elsewhere (a folder with `model.safetensors`, `tokenizer.model`, …) as `/content/out/merged` and run only the conversion cell.

**FunctionGemma is gated on Hugging Face**: accept the licence on https://huggingface.co/google/functiongemma-270m-it with your account and paste a read token below."""),
    ("code", """EPOCHS = 2
!pip -q install "transformers==5.24.0" accelerate sentencepiece jinja2
!git clone -q https://github.com/feleir/privateassistant.git repo || true   # or upload the finetune/ folder
import os; os.chdir("repo/finetune") if os.path.isdir("repo/finetune") else None
from huggingface_hub import login
login()   # a read token from an account that accepted the Gemma licence"""),
    ("code", """!python train.py --base google/functiongemma-270m-it --data /content/compact-train.jsonl --out /content/out/merged \\
    --full --lr 1e-5 --schedule cosine --batch 8 --grad-accum 4 --epochs $EPOCHS --attn eager --device cuda
!python dev_eval.py --model /content/out/merged --data /content/compact-dev.jsonl --device cuda --batch 64"""),
    ("code", """# Conversion in its own environment: TensorFlow must not be importable beside litert-converter (see convert_functiongemma.py).
!pip -q uninstall -y tensorflow tensorflow-cpu
!pip -q install "litert-torch==0.10.0" "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3"
!python convert_functiongemma.py --model /content/out/merged --out /content/out/litertlm --name functiongemma-home
import glob
from google.colab import files
files.download(sorted(glob.glob("/content/out/litertlm/*.litertlm"))[-1])"""),
    ("md", """Then, on your computer (the built-in cases; blind set 2 only for the final decision):

```
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model functiongemma-home_q8_ekv1024.litertlm --format short --label fg-home --out runs/fg-home
llmeval/build/install/llmeval/bin/llmeval --compare runs/gemma4-e2b-compact runs/fg-home
```"""),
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
