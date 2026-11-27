#!/usr/bin/env python3
"""Asks a talker in a running llama-server the app's own prompts, for docs/TALKER.md's evaluation.

The text sent is exactly what the app's engine builds (ChatFormat.CHATML_NO_THINK, via talker_data.chatml), through
llama-server's raw /completion endpoint, with the app's sampler (temperature 0.3, top-k 40, top-p 0.95) and output
limits (80 tokens for an answer, as LlamaEngineBenchmark; 64 for a reply). Answers are written in the shape
`llmeval --check-lookups` / `--check-replies` read, so the app's own guards score them.

  llama-server -m talker.gguf -c 1536 -ub 64 -t 4 -ngl 0 --port 8191
  python3 -I finetune/talker_eval.py fixture URL llmeval/tools/general-questions-wikipedia.json OUT.jsonl [--runs 3]
  python3 -I finetune/talker_eval.py lookups URL DEV.jsonl OUT.jsonl         # rows from talker_data.py lookups
  python3 -I finetune/talker_eval.py replies URL CASES.jsonl OUT.jsonl       # cases from llmeval --reply-data
"""
import json
import os
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from talker_data import LOOKUP_SYSTEM, REPLY_SYSTEM, chatml  # noqa: E402


def complete(url, prompt, max_tokens, seed):
    body = {"prompt": prompt, "n_predict": max_tokens, "temperature": 0.3, "top_k": 40, "top_p": 0.95, "min_p": 0.0,
            "seed": seed, "stream": True, "cache_prompt": True}
    req = urllib.request.Request(url.rstrip("/") + "/completion", data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    t0 = time.time()
    first, text, timings = None, [], {}
    with urllib.request.urlopen(req, timeout=300) as r:
        for raw in r:
            line = raw.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            ev = json.loads(line[5:].strip())
            piece = ev.get("content", "")
            if piece:
                if first is None and piece.strip():
                    first = time.time() - t0
                text.append(piece)
            if ev.get("stop"):
                timings = ev.get("timings", {})
                break
    total = time.time() - t0
    return "".join(text).strip(), first or total, total, timings


def main():
    mode, url, src, out = sys.argv[1:5]
    a = sys.argv[5:]
    runs = int(a[a.index("--runs") + 1]) if "--runs" in a else 1
    rows = json.load(open(src)) if src.endswith(".json") else [json.loads(l) for l in open(src) if l.strip()]
    with open(out, "w") as w:
        for run in range(runs):
            for i, r in enumerate(rows):
                if mode == "fixture":
                    text = (r.get("extract") or "").strip() or "(no article found)"
                    prompt = chatml(LOOKUP_SYSTEM, f"Question: {r['q']}\nText: {text}")
                    ans, first, total, t = complete(url, prompt, 80, 1000 * run + i)
                    res = {"id": f"{r['id']}#{run}", "question": r["q"], "title": r.get("title") or "", "extract": r.get("extract") or "",
                           "candidates": [ans], "meta": {"case": r["id"], "run": str(run), "key": r.get("key", ""), "first_s": f"{first:.3f}",
                                                         "total_s": f"{total:.3f}", "prompt_n": str(t.get("prompt_n")), "predicted_n": str(t.get("predicted_n"))}}
                elif mode == "lookups":
                    ans, first, total, t = complete(url, r["prompt"], 80, 1000 * run + i)
                    user = r["prompt"].split("<|im_start|>user\n", 1)[1].split("<|im_end|>", 1)[0]
                    q = user.split("\n", 1)[0].removeprefix("Question: ")
                    text = user.split("\nText: ", 1)[1]
                    res = {"id": f"{r['id']}#{run}", "question": q, "title": r.get("title", ""), "extract": "" if text == "(no article found)" else text,
                           "candidates": [ans], "meta": {"label": r["label"], "kind": str(r.get("source")), "first_s": f"{first:.3f}", "total_s": f"{total:.3f}",
                                                         "predicted_n": str(t.get("predicted_n"))}}
                elif mode == "replies":
                    ans, first, total, t = complete(url, chatml(REPLY_SYSTEM, r["prompt"]), 64, 1000 * run + i)
                    res = dict(r, id=f"{r['id']}#{run}", candidates=[ans])
                    res.pop("spoken", None)
                    res.pop("problems", None)
                else:
                    sys.exit(__doc__)
                w.write(json.dumps(res) + "\n")
                w.flush()
                if i % 25 == 0:
                    print(f"run {run} {i}/{len(rows)}", file=sys.stderr, flush=True)


if __name__ == "__main__":
    main()
