#!/usr/bin/env python3
"""Exact match of a (fine-tuned) model's compact answers on a held-out generated split, with Hugging Face
transformers, before any conversion.

  python finetune/dev_eval.py --model out/fg-home --data compact-dev.jsonl --device mps [--limit 500] [--show 20]

Prompts are rendered the same way as for training (render.py). The answer is decoded greedily up to the end of
the turn. Reported per kind of request:
  exact    - the same command lines (in any order), or the same none / chat; ask(...) needs the same question;
  outcome  - the same kind of answer: commands with the same tools, none, ask or chat.
"""
import argparse
import collections
import json
import os
import sys

import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import Renderer  # noqa: E402


def outcome(text):
    lines = [l.strip() for l in text.strip().splitlines() if l.strip()]
    if not lines:
        return ("empty",)
    first = lines[0].lower()
    if first == "none":
        return ("none",)
    if first == "chat":
        return ("chat",)
    if first.startswith("ask("):
        return ("ask",)
    return ("calls",) + tuple(sorted(l.split(" ")[0] for l in lines))


def same(a, b):
    la = sorted(l.strip() for l in a.strip().splitlines() if l.strip())
    lb = sorted(l.strip() for l in b.strip().splitlines() if l.strip())
    return la == lb


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--data", required=True)
    ap.add_argument("--device", default="mps")
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--show", type=int, default=10, help="print this many mistakes")
    ap.add_argument("--max-new-tokens", type=int, default=128,
                    help="the app's limit for an answer (data v3's \"everything except\" answers run to six lines; 48 until data v3)")
    ap.add_argument("--out", help="write every answer to this JSONL")
    args = ap.parse_args()
    from transformers import AutoModelForCausalLM, AutoTokenizer

    tok = AutoTokenizer.from_pretrained(args.model)
    renderer = Renderer.for_model(args.model, tok)
    rows = [json.loads(l) for l in open(args.data)]
    if args.limit:
        rows = rows[: args.limit]
    items = []
    for row in rows:
        prompt, target = renderer.training_pairs(row)[-1]
        target = target.replace("<end_of_turn>", "").strip()
        ids = tok(prompt, add_special_tokens=False)["input_ids"]
        if renderer.bos_id is not None and not prompt.startswith(tok.bos_token or "\0"):
            ids = [renderer.bos_id] + ids
        items.append((row, ids, target))

    model = AutoModelForCausalLM.from_pretrained(args.model, dtype=torch.float32, attn_implementation="eager").to(args.device).eval()
    end = tok.convert_tokens_to_ids("<end_of_turn>")
    pad = tok.pad_token_id if tok.pad_token_id is not None else 0
    answers = []
    for b in range(0, len(items), args.batch):
        chunk = items[b: b + args.batch]
        width = max(len(ids) for _, ids, _ in chunk)
        input_ids = torch.tensor([[pad] * (width - len(ids)) + ids for _, ids, _ in chunk], device=args.device)
        mask = torch.tensor([[0] * (width - len(ids)) + [1] * len(ids) for _, ids, _ in chunk], device=args.device)
        with torch.no_grad():
            out = model.generate(input_ids=input_ids, attention_mask=mask, max_new_tokens=args.max_new_tokens, do_sample=False,
                                 eos_token_id=[end, tok.eos_token_id], pad_token_id=pad)
        for seq in out[:, width:]:
            answers.append(tok.decode(seq, skip_special_tokens=True).strip())
        print(f"  {min(b + args.batch, len(items))} / {len(items)}", file=sys.stderr, flush=True)

    per = collections.defaultdict(lambda: [0, 0, 0])
    shown = 0
    log = open(args.out, "w") if args.out else None
    for (row, _, target), got in zip(items, answers):
        kind = row.get("kind", "?")
        exact = same(got, target)
        oc = outcome(got) == outcome(target)
        per[kind][0] += 1
        per[kind][1] += exact
        per[kind][2] += oc
        if log:
            log.write(json.dumps({"kind": kind, "say": row["messages"][-2]["content"].split("Request: ")[-1], "target": target, "got": got, "exact": exact}) + "\n")
        if not exact and shown < args.show:
            shown += 1
            print(f"[{kind}] {row['messages'][-2]['content'].split('Request: ')[-1]!r}\n   want {target!r}\n   got  {got!r}")
    total = [sum(v[i] for v in per.values()) for i in range(3)]
    print(f"\n{'kind':<18}{'n':>6}{'exact':>8}{'outcome':>9}")
    for kind in sorted(per):
        n, e, o = per[kind]
        print(f"{kind:<18}{n:>6}{e / n:>8.0%}{o / n:>9.0%}")
    print(f"{'ALL':<18}{total[0]:>6}{total[1] / total[0]:>8.1%}{total[2] / total[0]:>9.1%}")


if __name__ == "__main__":
    main()
