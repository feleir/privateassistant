"""Save the processed instructions exactly at their end, and restore them after a restart (llama-server with
--slot-save-path). Saving at the end of the instructions (not after a whole request) also works for hybrid models
(LFM2, Granite H, Qwen3.5), whose recurrent state cannot be cut back to a shorter prefix.

  python3 -I kv_save_instructions.py URL prompt.txt save FILE      # process the instructions only, then save the slot
  python3 -I kv_save_instructions.py URL prompt.txt restore FILE   # restore, then one request
  python3 -I kv_save_instructions.py URL prompt.txt cold           # one request with nothing restored
"""
import json
import sys
import time
import urllib.request

url, prompt_file, mode = sys.argv[1].rstrip("/"), sys.argv[2], sys.argv[3]
fname = sys.argv[4] if len(sys.argv) > 4 else None
system = open(prompt_file).read().strip()
REQUEST = "Request: kitchen off and a timer for ten minutes\nResults:\ndone: Kitchen off.\ndone: Timer set for 10 minutes.\nReply:"
MARK = "§§MARK§§"


def post(path, body):
    t = time.time()
    req = urllib.request.Request(url + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        out = json.loads(r.read())
    return out, time.time() - t


def messages(user):
    return [{"role": "system", "content": system}, {"role": "user", "content": user}]


if mode == "save":
    tpl, _ = post("/apply-template", {"messages": messages(MARK), "chat_template_kwargs": {"enable_thinking": False}})
    prefix = tpl["prompt"].split(MARK)[0]
    out, wall = post("/completion", {"prompt": prefix, "n_predict": 0, "cache_prompt": True})
    t = out.get("timings", {})
    print(json.dumps({"step": "instructions", "wall_s": round(wall, 3), "prompt_n": t.get("prompt_n"), "prompt_ms": t.get("prompt_ms")}), flush=True)
    out, wall = post("/slots/0?action=save", {"filename": fname})
    print(json.dumps({"step": "save", "wall_s": round(wall, 3), **out}), flush=True)
else:
    if mode == "restore":
        out, wall = post("/slots/0?action=restore", {"filename": fname})
        print(json.dumps({"step": "restore", "wall_s": round(wall, 3), **out}), flush=True)
    out, wall = post("/v1/chat/completions", {"messages": messages(REQUEST), "temperature": 0, "max_tokens": 48, "cache_prompt": True,
                                              "chat_template_kwargs": {"enable_thinking": False}})
    t = out.get("timings", {})
    print(json.dumps({"step": "request", "wall_s": round(wall, 3), "prompt_n": t.get("prompt_n"), "prompt_ms": t.get("prompt_ms"),
                      "predicted_n": t.get("predicted_n"), "predicted_ms": t.get("predicted_ms"),
                      "answer": out["choices"][0]["message"].get("content")}), flush=True)
