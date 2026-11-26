"""General questions against a running llama-server (streamed), for the resident-talker comparison

  python3 -I general_questions.py URL llmeval/tools/general-questions.json OUT.json [--max-tokens 80] [--limit N]

Prints one line per question: time to the first word, total time, tokens, answer. The instructions are a fixed
system message, so llama-server processes them once and keeps them (cache_prompt); the first question pays for them.
"""
import json
import sys
import time
import urllib.request

SYSTEM = (
    "You are the voice assistant on a kitchen tablet. Answer the question in one or two short sentences to be "
    "spoken aloud, at most 30 words. Give the number, time or name first. No lists, no markdown. "
    "If you don't know, say so."
)

url, qfile, out = sys.argv[1].rstrip("/"), sys.argv[2], sys.argv[3]
args = sys.argv[4:]
max_tokens = int(args[args.index("--max-tokens") + 1]) if "--max-tokens" in args else 80
limit = int(args[args.index("--limit") + 1]) if "--limit" in args else None
qs = json.load(open(qfile))[:limit]


def ask(q):
    body = {
        "messages": [{"role": "system", "content": SYSTEM}, {"role": "user", "content": q}],
        "temperature": 0.3, "top_k": 40, "top_p": 0.95, "max_tokens": max_tokens, "cache_prompt": True,
        "stream": True, "chat_template_kwargs": {"enable_thinking": False},
    }
    req = urllib.request.Request(url + "/v1/chat/completions", data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"})
    t0 = time.time()
    first = None
    text = []
    timings = None
    with urllib.request.urlopen(req, timeout=300) as r:
        for raw in r:
            line = raw.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            data = line[5:].strip()
            if data == "[DONE]":
                break
            ev = json.loads(data)
            if "timings" in ev:
                timings = ev["timings"]
            for ch in ev.get("choices", []):
                piece = (ch.get("delta") or {}).get("content")
                if piece:
                    if first is None and piece.strip():
                        first = time.time() - t0
                    text.append(piece)
    return "".join(text).strip(), first, time.time() - t0, timings


results = []
for q in qs:
    answer, first, total, t = ask(q["q"])
    row = dict(q, answer=answer, first_s=round(first or total, 3), total_s=round(total, 3),
               prompt_n=(t or {}).get("prompt_n"), predicted_n=(t or {}).get("predicted_n"),
               prompt_tps=(t or {}).get("prompt_per_second"), predicted_tps=(t or {}).get("predicted_per_second"))
    results.append(row)
    print(f"{q['id']} first {row['first_s']:.2f}s total {row['total_s']:.2f}s n={row['predicted_n']} | {answer[:160]!r}", flush=True)

json.dump(results, open(out, "w"), indent=1)
rest = results[1:] or results
f = sorted(r["first_s"] for r in rest)
tt = sorted(r["total_s"] for r in rest)
print("first word median %.2f s, p90 %.2f; total median %.2f s, p90 %.2f, max %.2f; first question %.2f / %.2f s" % (
    f[len(f) // 2], f[len(f) * 9 // 10], tt[len(tt) // 2], tt[len(tt) * 9 // 10], tt[-1], results[0]["first_s"], results[0]["total_s"]))
