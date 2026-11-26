"""Cold-start check for llama-server (docs/MODEL-PLAN.md, "Replacing Gemma 4: resident models"): read the
instructions once, save the slot's KV cache to a file, and after a server restart restore it and answer a request
that then reads only its own tokens. The server must run with `--slot-save-path DIR`; FILE is relative to it.

  python3 -I kv_restore.py URL prompt.txt prefill FILE.bin   # first start: one request, then save the slot
  python3 -I kv_restore.py URL prompt.txt restore FILE.bin   # after a restart: restore, then one request
  python3 -I kv_restore.py URL prompt.txt cold               # after a restart, no restore: one request

prompt.txt is the instructions, e.g. the system-prompt.txt an `llmeval --format compact` run writes. Requests are
greedy, at most 32 tokens, with the app's time preamble. Prints one JSON line per step with the server's own timings.
"""
import json
import sys
import time
import urllib.request

url, prompt_file, mode = sys.argv[1], sys.argv[2], sys.argv[3]
fname = sys.argv[4] if len(sys.argv) > 4 else None
system = open(prompt_file).read().strip()


def post(path, body):
    t = time.time()
    req = urllib.request.Request(url + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        out = json.loads(r.read())
    return out, time.time() - t


def ask(text):
    out, wall = post("/v1/chat/completions", {
        "messages": [{"role": "system", "content": system},
                     {"role": "user", "content": "Now: Thursday 26 November 2026, 08:00\nRequest: " + text}],
        "temperature": 0, "max_tokens": 32, "cache_prompt": True,
        "chat_template_kwargs": {"enable_thinking": False},
    })
    t = out.get("timings", {})
    print(json.dumps({"step": "request", "text": text, "wall_s": round(wall, 3), "prompt_n": t.get("prompt_n"),
                      "prompt_ms": t.get("prompt_ms"), "predicted_n": t.get("predicted_n"),
                      "predicted_ms": t.get("predicted_ms"), "answer": out["choices"][0]["message"].get("content")}), flush=True)


if mode == "prefill":
    ask("turn on the kitchen")
    out, wall = post("/slots/0?action=save", {"filename": fname})
    print(json.dumps({"step": "save", "wall_s": round(wall, 3), **out}), flush=True)
elif mode == "restore":
    out, wall = post("/slots/0?action=restore", {"filename": fname})
    print(json.dumps({"step": "restore", "wall_s": round(wall, 3), **out}), flush=True)
    ask("switch off the hallway")
else:
    ask("switch off the hallway")
