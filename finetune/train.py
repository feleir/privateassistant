#!/usr/bin/env python3
"""LoRA (or full) fine-tuning of a small tool-calling model on the generated home-assistant conversations.

The conversations come from `finetune/generate_data.sh` (the app's own prompt builder and tools).
Each assistant turn becomes one training example: the prompt up to that turn, rendered exactly as
LiteRT-LM renders it on the tablet, and the turn itself as the only tokens that carry loss.

Rendering uses the Jinja prompt template stored inside the published .litertlm of the same base model
(`--litertlm-template`), not the Hugging Face template, because that is the text the model will see on
the device. For Qwen 3 the two differ (tool results, thinking block).

Runs on a CPU (slowly) or a GPU. Examples:

  # CPU, this repository's default: Qwen3-0.6B (Apache-2.0, not gated)
  python finetune/train.py --base Qwen/Qwen3-0.6B --data train.jsonl --out out/qwen3-0.6b-home \
      --litertlm-template Qwen3-0.6B.litertlm --max-steps 300

  # GPU (e.g. Colab), FunctionGemma 270M: needs the owner's Hugging Face token (licence acceptance)
  HF_TOKEN=... python finetune/train.py --base google/functiongemma-270m-it --data train.jsonl \
      --out out/functiongemma-home --litertlm-template mobile-actions_q8_ekv1024.litertlm --epochs 2
"""
import argparse
import json
import math
import os
import random
import sys
import time

import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import Renderer  # noqa: E402


def turn_loss(model, ids, labels, device):
    """Loss on the target tokens only. The target is the end of the sequence, so only the logits for
    its positions are computed: with a 150k-token vocabulary, logits for a whole 1300-token prompt
    would cost gigabytes and most of the time."""
    first = next(i for i, x in enumerate(labels) if x != -100)
    keep = len(ids) - first + 1
    out = model(input_ids=torch.tensor([ids], device=device), logits_to_keep=keep)
    logits = out.logits[0, :-1].float()
    target = torch.tensor(labels[first:], device=device)
    return torch.nn.functional.cross_entropy(logits, target)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", required=True, help="Hugging Face model id or local folder")
    ap.add_argument("--data", required=True, help="JSONL from generate_data.sh")
    ap.add_argument("--out", required=True)
    ap.add_argument("--litertlm-template", help=".litertlm whose Jinja template to train with (recommended)")
    ap.add_argument("--full", action="store_true", help="full fine-tuning instead of LoRA")
    ap.add_argument("--lora-r", type=int, default=16)
    ap.add_argument("--lora-alpha", type=int, default=32)
    ap.add_argument("--lr", type=float, default=2e-4)
    ap.add_argument("--epochs", type=float, default=1.0)
    ap.add_argument("--max-steps", type=int, default=0, help="stop after this many optimiser steps (0: epochs)")
    ap.add_argument("--grad-accum", type=int, default=8)
    ap.add_argument("--max-len", type=int, default=2048)
    ap.add_argument("--threads", type=int, default=0)
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--limit", type=int, default=0, help="use only the first N conversations")
    ap.add_argument("--bf16", action="store_true", help="bfloat16 weights (GPU, or a CPU with AMX/AVX512-BF16)")
    ap.add_argument("--no-checkpointing", action="store_true", help="keep activations (faster, much more memory)")
    ap.add_argument("--device", choices=["cpu", "cuda", "mps"], help="default: cuda if available, else cpu; mps on Apple silicon (trains in float32)")
    args = ap.parse_args()

    from transformers import AutoModelForCausalLM, AutoTokenizer

    random.seed(args.seed)
    torch.manual_seed(args.seed)
    if args.threads:
        torch.set_num_threads(args.threads)
    device = args.device or ("cuda" if torch.cuda.is_available() else "cpu")
    # bfloat16 where the hardware has it (Ampere or newer GPUs, CPUs with AMX); a T4 or MPS trains in float32.
    bf16_ok = torch.cuda.is_bf16_supported() if device == "cuda" else device == "cpu"
    dtype = torch.bfloat16 if (args.bf16 or device == "cuda") and bf16_ok else torch.float32

    tok = AutoTokenizer.from_pretrained(args.base)
    renderer = Renderer.for_model(args.base, tok, args.litertlm_template)

    rows = [json.loads(l) for l in open(args.data)]
    if args.limit:
        rows = rows[: args.limit]
    examples = []
    for row in rows:
        for prompt, target in renderer.training_pairs(row):
            p = tok(prompt, add_special_tokens=False)["input_ids"]
            t = tok(target, add_special_tokens=False)["input_ids"]
            if renderer.bos_id is not None and not prompt.startswith(tok.bos_token or "\0"):
                p = [renderer.bos_id] + p
            ids = (p + t)[: args.max_len]
            labels = ([-100] * len(p) + t)[: args.max_len]
            if any(x != -100 for x in labels):
                examples.append((ids, labels))
    random.shuffle(examples)
    lengths = sorted(len(e[0]) for e in examples)
    print(f"{len(rows)} conversations -> {len(examples)} training turns; tokens per turn median {lengths[len(lengths)//2]}, max {lengths[-1]}", flush=True)

    model = AutoModelForCausalLM.from_pretrained(args.base, dtype=dtype).to(device)
    model.config.use_cache = False
    if not args.full:
        from peft import LoraConfig, get_peft_model

        model = get_peft_model(model, LoraConfig(
            r=args.lora_r, lora_alpha=args.lora_alpha, lora_dropout=0.05, task_type="CAUSAL_LM",
            target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
        ))
        model.print_trainable_parameters()
    if not args.no_checkpointing:
        # Recomputes activations in the backward pass: a 1300-token turn of a 0.6B model then fits in a few GB.
        model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
        if not args.full:
            model.enable_input_require_grads()
    model.train()

    steps_per_epoch = math.ceil(len(examples) / args.grad_accum)
    total = args.max_steps or max(1, int(steps_per_epoch * args.epochs))
    opt = torch.optim.AdamW([p for p in model.parameters() if p.requires_grad], lr=args.lr, weight_decay=0.0)
    sched = torch.optim.lr_scheduler.LambdaLR(opt, lambda s: min(1.0, (s + 1) / max(1, total // 20)) * max(0.0, 1 - s / total))
    print(f"training {total} steps x {args.grad_accum} turns on {device} ({dtype})", flush=True)

    start = time.time()
    i = 0
    for step in range(total):
        loss_sum = 0.0
        for _ in range(args.grad_accum):
            ids, labels = examples[i % len(examples)]
            i += 1
            loss = turn_loss(model, ids, labels, device)
            (loss / args.grad_accum).backward()
            loss_sum += loss.item()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
        opt.step()
        sched.step()
        opt.zero_grad(set_to_none=True)
        if step % 5 == 0 or step == total - 1:
            el = time.time() - start
            print(f"step {step + 1}/{total} loss {loss_sum / args.grad_accum:.4f} lr {sched.get_last_lr()[0]:.2e} {el / 60:.1f} min (eta {el / (step + 1) * (total - step - 1) / 60:.0f} min)", flush=True)

    os.makedirs(args.out, exist_ok=True)
    if not args.full:
        model.save_pretrained(os.path.join(args.out, "adapter"))
        model = model.merge_and_unload()
    model = model.to(torch.float32)
    model.save_pretrained(args.out, safe_serialization=True)
    tok.save_pretrained(args.out)
    json.dump(vars(args), open(os.path.join(args.out, "train_args.json"), "w"), indent=1)
    print(f"saved merged model to {args.out} in {(time.time() - start) / 60:.0f} min", flush=True)


if __name__ == "__main__":
    main()
