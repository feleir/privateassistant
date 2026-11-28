#!/usr/bin/env python3
"""Merges a saved LoRA adapter (train.py --save-every: STEP_DIR/adapter) into the base model on the CPU, for
talker_convert.sh. The final merged checkpoint train.py writes itself; this is for the step-N adapters.

  python finetune/talker_merge.py --base Qwen/Qwen3-0.6B --adapter RUN/step-200/adapter --out RUN/step-200/merged
"""
import argparse

import torch
from peft import PeftModel
from transformers import AutoModelForCausalLM, AutoTokenizer

ap = argparse.ArgumentParser()
ap.add_argument("--base", required=True)
ap.add_argument("--adapter", required=True)
ap.add_argument("--out", required=True)
a = ap.parse_args()
model = AutoModelForCausalLM.from_pretrained(a.base, dtype=torch.float32)
model = PeftModel.from_pretrained(model, a.adapter).merge_and_unload()
model.save_pretrained(a.out, safe_serialization=True)
AutoTokenizer.from_pretrained(a.base).save_pretrained(a.out)
print(f"merged into {a.out}")
