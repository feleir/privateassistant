#!/usr/bin/env python3
"""Estimates a talker's reply times on the tablet from its replies on the Mac (llmeval --writer writer-cases.json).

The fine-tune has the base model's architecture and quantization (Qwen3-0.6B, Q8_0, 310 tensors, the same size), so
it reads and writes at the base model's speed on the tablet; what can change is how many tokens it writes. Each reply
is estimated as  c + request tokens / READ + (reply tokens + 1) / WRITE  with the tablet's measured rates
(docs/TALKER.md: reading 71, writing 20.7 tokens a second in the app's engine), and c chosen so that the untrained
model's median is the measured 1.13 s. The instructions are restored from the saved state, so only the request is read.

  python finetune/talker_latency.py BASE_DIR/writer-cases.json TUNED_DIR/writer-cases.json [...]
"""
import json
import sys

from transformers import AutoTokenizer

READ, WRITE, BASE_MEDIAN = 71.0, 20.7, 1.13

tok = AutoTokenizer.from_pretrained("Qwen/Qwen3-0.6B")


def times(path):
    rows = json.load(open(path))
    from_cases = {c["id"]: c for c in json.load(open(__file__.rsplit("/", 2)[0] + "/assistant/src/test/resources/reply/cases.json"))}
    out, outs = [], []
    for r in rows:
        case = from_cases[r["id"]]
        req = "Request: " + case["request"].strip() + "\nResults:\n" + "".join(("done: " if s["ok"] else "failed: ") + s["message"].strip() + "\n" for s in case["steps"]) + "Reply:"
        n_in = len(tok(req + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", add_special_tokens=False)["input_ids"])
        n_out = len(tok(r["raw"] or "", add_special_tokens=False)["input_ids"])
        out.append(n_in / READ + (n_out + 1) / WRITE)
        outs.append(n_out)
    return out, outs


def med(xs):
    return sorted(xs)[len(xs) // 2]


def p90(xs):
    return sorted(xs)[len(xs) * 9 // 10]


base, base_out = times(sys.argv[1])
c = BASE_MEDIAN - med(base)
for path in sys.argv[1:]:
    t, n = times(path)
    t = [x + c for x in t]
    print(f"{path}: reply tokens median {med(n)}, p90 {p90(n)}, max {max(n)}; estimated tablet reply median {med(t):.2f} s, "
          f"p90 {p90(t):.2f} s, slowest {max(t):.2f} s, over 2 s {sum(x > 2 for x in t)} of {len(t)}")
