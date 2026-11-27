#!/usr/bin/env python3
"""LoRA (or full) fine-tuning of a small tool-calling model on the generated home-assistant conversations.

The conversations come from `finetune/generate_data.sh` (the app's own prompt builder and tools).
Each assistant turn becomes one training example: the prompt up to that turn, rendered exactly as
LiteRT-LM renders it on the tablet, and the turn itself as the only tokens that carry loss
(TRL's `completion_only_loss`).

Rendering uses the Jinja prompt template stored inside the published .litertlm of the same base model
(`--litertlm-template`), not the Hugging Face template, because that is the text the model will see on
the device. For Qwen 3 the two differ (tool results, thinking block). FunctionGemma files carry no
template: LiteRT-LM formats them like the Hugging Face template (system turn as `developer`).

Examples:

  # FunctionGemma 270M on the compact format (generate_data.sh ... --format compact), as Google's own
  # FunctionGemma recipe: full fine-tune, lr 1e-5 cosine, effective batch 32, eager attention.
  python finetune/train.py --base google/functiongemma-270m-it --data compact-train.jsonl --out out/fg-home \\
      --full --lr 1e-5 --schedule cosine --batch 8 --grad-accum 4 --epochs 2 --device mps

  # The talker (Qwen3-0.6B, docs/TALKER.md): rows rendered by finetune/talker_data.py, LoRA on MPS
  python finetune/train.py --base Qwen/Qwen3-0.6B --data talker-train.jsonl --out out/talker --device mps \\
      --lora-r 32 --lora-alpha 64 --lr 2e-4 --schedule cosine --batch 4 --grad-accum 4 --epochs 2 --bucket 32

  # CPU, Qwen3-0.6B (Apache-2.0, not gated), LoRA
  python finetune/train.py --base Qwen/Qwen3-0.6B --data train.jsonl --out out/qwen3-0.6b-home \\
      --litertlm-template Qwen3-0.6B.litertlm --max-steps 300
"""
import argparse
import json
import math
import os
import random
import shutil
import sys
import time

import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import Renderer  # noqa: E402


def batch_loss(model, batch, pad_id, device, bucket=0):
    """Mean loss over the target tokens of a batch. Sequences are left-padded so every target sits at the end,
    and only the logits for the last positions are computed: with a 262k-token vocabulary, logits for whole
    prompts would cost gigabytes and most of the time.

    bucket: round the padded width up to a multiple of it, and the kept positions up to a multiple of half of it,
    so batches come in a few shapes. The extra positions are masked or carry no target, so the loss is the same;
    on MPS every new shape leaves cached blocks the allocator cannot give back (data v3, 27 November: the cache
    grew past 6 GB in 550 steps and the run stopped out of memory)."""
    width = max(len(ids) for ids, _ in batch)
    keep = max(len(ids) - next(i for i, x in enumerate(labels) if x != -100) for ids, labels in batch) + 1
    if bucket:
        width = -(-width // bucket) * bucket
        half = max(1, bucket // 2)
        keep = min(width, -(-keep // half) * half)
    input_ids, attention, positions, targets = [], [], [], []
    for ids, labels in batch:
        pad = width - len(ids)
        input_ids.append([pad_id] * pad + ids)
        attention.append([0] * pad + [1] * len(ids))
        positions.append([0] * pad + list(range(len(ids))))
        targets.append([-100] * pad + labels)
    input_ids = torch.tensor(input_ids, device=device)
    out = model(
        input_ids=input_ids,
        attention_mask=torch.tensor(attention, device=device),
        position_ids=torch.tensor(positions, device=device),
        logits_to_keep=keep,
    )
    logits = out.logits[:, :-1].float()
    target = torch.tensor(targets, device=device)[:, -(keep - 1):]
    return torch.nn.functional.cross_entropy(logits.reshape(-1, logits.shape[-1]), target.reshape(-1), ignore_index=-100)


def copy_tokenizer_model(base, out):
    """litert-torch's Gemma converter needs the SentencePiece file, which a fast tokenizer may not re-save."""
    target = os.path.join(out, "tokenizer.model")
    if os.path.exists(target):
        return
    source = os.path.join(base, "tokenizer.model")
    if not os.path.exists(source):
        try:
            from huggingface_hub import hf_hub_download

            source = hf_hub_download(base, "tokenizer.model")
        except Exception as e:  # not every base model has one (Qwen does not)
            print(f"no tokenizer.model copied: {e}")
            return
    shutil.copy(source, target)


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
    ap.add_argument("--schedule", choices=["linear", "cosine"], default="linear", help="decay after a 5%% warm-up")
    ap.add_argument("--epochs", type=float, default=1.0)
    ap.add_argument("--max-steps", type=int, default=0, help="stop after this many optimiser steps (0: epochs)")
    ap.add_argument("--batch", type=int, default=1, help="turns per forward pass (left-padded)")
    ap.add_argument("--grad-accum", type=int, default=8, help="forward passes per optimiser step")
    ap.add_argument("--max-len", type=int, default=2048)
    ap.add_argument("--threads", type=int, default=0)
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--limit", type=int, default=0, help="use only the first N conversations")
    ap.add_argument("--bf16", action="store_true", help="bfloat16 weights (GPU, or a CPU with AMX/AVX512-BF16)")
    ap.add_argument("--attn", default=None, help="attn_implementation, e.g. eager (Google's recipe for Gemma 3)")
    ap.add_argument("--freeze-embeddings", action="store_true",
                    help="with --full: keep the (tied) 262k-token embedding fixed; 168M of FunctionGemma's 270M weights, "
                         "so the optimiser state fits beside other work on a 16 GB Mac")
    ap.add_argument("--no-checkpointing", action="store_true", help="keep activations (faster, much more memory)")
    ap.add_argument("--save-every", type=int, default=0, help="also save a merged checkpoint every N steps")
    ap.add_argument("--bucket", type=int, default=0, help="pad batch shapes to multiples of N tokens (32 on MPS for long runs; see batch_loss)")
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
        # Rows already rendered (finetune/talker_data.py: the exact text the app's llama.cpp engine gives the talker)
        # carry "prompt" and "target"; conversations are rendered with the model's template.
        pairs = [(row["prompt"], row["target"])] if "prompt" in row else renderer.training_pairs(row)
        for prompt, target in pairs:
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

    extra = {"attn_implementation": args.attn} if args.attn else {}
    model = AutoModelForCausalLM.from_pretrained(args.base, dtype=dtype, **extra).to(device)
    model.config.use_cache = False
    if not args.full:
        from peft import LoraConfig, get_peft_model

        model = get_peft_model(model, LoraConfig(
            r=args.lora_r, lora_alpha=args.lora_alpha, lora_dropout=0.05, task_type="CAUSAL_LM",
            target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
        ))
        model.print_trainable_parameters()
    if args.full and args.freeze_embeddings:
        model.get_input_embeddings().weight.requires_grad_(False)
        trainable = sum(p.numel() for p in model.parameters() if p.requires_grad)
        print(f"embeddings frozen: training {trainable / 1e6:.0f}M of {sum(p.numel() for p in model.parameters()) / 1e6:.0f}M weights", flush=True)
    if not args.no_checkpointing:
        # Recomputes activations in the backward pass: a 1300-token turn of a 0.6B model then fits in a few GB.
        model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
        if not args.full:
            model.enable_input_require_grads()
    model.train()
    pad_id = tok.pad_token_id if tok.pad_token_id is not None else 0

    per_step = args.batch * args.grad_accum
    steps_per_epoch = math.ceil(len(examples) / per_step)
    total = args.max_steps or max(1, int(steps_per_epoch * args.epochs))
    # foreach=False: the fused multi-tensor step allocates temporaries for every weight at once (over 1 GB on MPS).
    opt = torch.optim.AdamW([p for p in model.parameters() if p.requires_grad], lr=args.lr, weight_decay=0.0, foreach=False)
    warm = max(1, total // 20)

    def factor(s):
        if s < warm:
            return (s + 1) / warm
        progress = (s - warm) / max(1, total - warm)
        return 0.5 * (1 + math.cos(math.pi * progress)) if args.schedule == "cosine" else max(0.0, 1 - progress)

    sched = torch.optim.lr_scheduler.LambdaLR(opt, factor)
    print(f"training {total} steps x {per_step} turns ({steps_per_epoch} steps per epoch) on {device} ({dtype})", flush=True)

    def save(folder):
        os.makedirs(folder, exist_ok=True)
        m = model
        if not args.full:
            model.save_pretrained(os.path.join(folder, "adapter"))
            m = model.merge_and_unload() if folder == args.out else None
        if m is not None:
            m.to(torch.float32).save_pretrained(folder, safe_serialization=True)
            tok.save_pretrained(folder)
            copy_tokenizer_model(args.base, folder)
        json.dump(vars(args), open(os.path.join(folder, "train_args.json"), "w"), indent=1)

    start = time.time()
    i = 0
    trained = [p for p in model.parameters() if p.requires_grad]
    bad_steps = 0
    for step in range(total):
        loss_sum = 0.0
        for _ in range(args.grad_accum):
            batch = [examples[(i + k) % len(examples)] for k in range(args.batch)]
            i += args.batch
            loss = batch_loss(model, batch, pad_id, device, args.bucket)
            (loss / args.grad_accum).backward()
            loss_sum += loss.item()
        norm = torch.nn.utils.clip_grad_norm_(trained, 1.0, foreach=False)
        # A Metal "GPU Hang" on the M2 (25 November, fg-v2 step ~640) left NaN in the run and every later step
        # was NaN. Never apply a non-finite step; if the weights themselves are no longer finite, stop rather
        # than train on, so the last step-N checkpoint is what is left.
        if not (math.isfinite(loss_sum) and math.isfinite(norm.item())):
            opt.zero_grad(set_to_none=True)
            sched.step()
            bad_steps += 1
            weights_ok = all(torch.isfinite(p).all().item() for p in trained)
            print(f"step {step + 1}/{total}: loss {loss_sum / args.grad_accum} grad norm {norm.item()}, skipped; weights finite: {weights_ok}", flush=True)
            if not weights_ok or bad_steps >= 5:
                raise SystemExit(f"stopping at step {step + 1}: non-finite weights or {bad_steps} skipped steps")
            continue
        opt.step()
        sched.step()
        opt.zero_grad(set_to_none=True)
        if device == "mps":
            # The MPS allocator's cache grows with every differently shaped batch; without this a long run
            # creeps past the memory limit.
            torch.mps.empty_cache()
        if step % 10 == 0 or step == total - 1:
            el = time.time() - start
            mem = f", MPS {torch.mps.driver_allocated_memory() / 1e9:.1f} GB" if device == "mps" else ""
            print(f"step {step + 1}/{total} loss {loss_sum / args.grad_accum:.4f} lr {sched.get_last_lr()[0]:.2e} "
                  f"{el / 60:.1f} min, {el / (step + 1):.2f} s/step (eta {el / (step + 1) * (total - step - 1) / 60:.0f} min){mem}", flush=True)
        if args.save_every and (step + 1) % args.save_every == 0 and step + 1 < total:  # LoRA: the adapter only
            save(os.path.join(args.out, f"step-{step + 1}"))
            model.to(dtype)

    save(args.out)
    print(f"saved merged model to {args.out} in {(time.time() - start) / 60:.0f} min", flush=True)


if __name__ == "__main__":
    main()
