"""Saved Wikipedia top-3 responses and talker answers for LookupReplayTest (docs/LOOKUP-SOURCES.md, "What was built").

  # 1. the app's one request for each question, 8 s apart, stopping at the first HTTP 429 (Wikimedia allows 10 a
  #    minute without contact info); QUESTIONS is [{"id", "q", ...}] like general-questions.json. Then the second,
  #    shorter searches the replay asks for (LookupReplayTest prints the missing ones), as {"id", "query"} rows.
  python3 -I lookup_top3.py fetch QUESTIONS.json OUT.json
  python3 -I lookup_top3.py fetch-queries QUERIES.json OUT.json
  # 2. the talker on every candidate (and on the stored REST fixture, for "before"), with its token counts
  llama-server -m talker-v1.gguf -c 1536 -ub 64 -t 4 -ngl 0 -np 1 --jinja --port 8193
  python3 -I lookup_top3.py answers http://127.0.0.1:8193 TOP3.json REST.json ANSWERS.jsonl --runs 3

The talker's text is the intro's first paragraph without brackets, as WikipediaSearch.introText makes it, in the
app's request ("Question: …\\nText: …", ModelLookupAnswerer.request and shorten) under the app's instructions and
sampler (finetune/talker_data.py).
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
UA = "PrivateAssistant/dev (Android home assistant; test fixture capture)"
SPACING_S = 8


def url(query):
    params = {"action": "query", "format": "json", "formatversion": "2", "generator": "search", "gsrsearch": query, "gsrlimit": "3",
              "prop": "extracts|pageprops", "exintro": "1", "explaintext": "1", "exlimit": "3", "ppprop": "disambiguation", "redirects": "1"}
    return "https://en.wikipedia.org/w/api.php?" + urllib.parse.urlencode(params)


def fetch(rows, out):
    saved = json.load(open(out)) if os.path.exists(out) else []
    done = {(r["id"], r["query"]) for r in saved}
    for r in rows:
        if (r["id"], r["query"]) in done:
            continue
        try:
            with urllib.request.urlopen(urllib.request.Request(url(r["query"]), headers={"User-Agent": UA}), timeout=15) as resp:
                body = json.loads(resp.read().decode())
        except urllib.error.HTTPError as e:
            print(r["id"], "HTTP", e.code, "- stopping; run again later", file=sys.stderr)
            break
        saved.append(dict(r, response=body))
        with open(out, "w") as w:
            w.write("[\n" + ",\n".join(json.dumps(x, ensure_ascii=False) for x in saved) + "\n]\n")
        print(r["id"], r["query"], flush=True)
        time.sleep(SPACING_S)


def intro(extract):
    t = next((p for p in extract.split("\n") if p.strip()), "")
    while True:
        n = re.sub(r"\s*[(\[][^()\[\]]*[)\]]", "", t)
        if n == t:
            break
        t = n
    return re.sub(r"\s+([,.;:!?])", r"\1", re.sub(r"\s+", " ", t)).strip()


def shorten(t, most=1200):
    t = re.sub(r"\s+", " ", t).strip()
    if len(t) <= most:
        return t
    head = t[:most]
    ends = [m.end() - 1 for m in re.finditer(r"[.!?](?=\s)", head)]
    return head[: ends[-1] + 1] if ends and ends[-1] > most // 2 else head.rsplit(" ", 1)[0]


def post(base, path, body):
    req = urllib.request.Request(base + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    return json.loads(urllib.request.urlopen(req, timeout=300).read())


def answers(base, top3, rest, out, runs):
    sys.path.insert(0, os.path.join(HERE, "..", "..", "finetune"))
    from talker_data import LOOKUP_SYSTEM, chatml  # noqa: E402

    asked = {}
    pairs = []  # (case, search, rank, question, title, text)
    for r in json.load(open(top3)):
        q = r["q"].strip().rstrip("?.!").strip()
        asked[r["id"]] = q
        for p in sorted(r["response"].get("query", {}).get("pages", []), key=lambda p: p["index"]):
            text = shorten(intro(p.get("extract", "")))
            if "disambiguation" not in p.get("pageprops", {}) and text:
                pairs.append((r["id"], r["search"], p["index"], q, p["title"], text))
    for r in json.load(open(rest)):
        if r.get("extract") and r["id"] in asked:
            pairs.append((r["id"], "rest", 1, asked[r["id"]], r["title"], shorten(r["extract"])))
    seen = set()
    with open(out, "w") as w:
        for case, search, rank, q, title, text in pairs:
            user = f"Question: {q}\nText: {text}"
            if (user, title) in seen:
                continue
            seen.add((user, title))
            tokens = len(post(base, "/tokenize", {"content": "<|im_end|>\n<|im_start|>user\n" + user +
                                                  "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", "parse_special": True})["tokens"])
            for run in range(runs):
                ev = post(base, "/completion", {"prompt": chatml(LOOKUP_SYSTEM, user), "n_predict": 80, "temperature": 0.3, "top_k": 40,
                                                "top_p": 0.95, "min_p": 0.0, "seed": 1000 * run + rank, "stream": False, "cache_prompt": True})
                ans = ev["content"].strip()
                n = len(post(base, "/tokenize", {"content": ans + "<|im_end|>", "parse_special": True})["tokens"])
                w.write(json.dumps({"id": f"{case}:{search}:{rank}#{run}", "question": q, "title": title, "extract": text, "candidates": [ans],
                                    "meta": {"case": case, "search": search, "index": str(rank), "run": str(run), "request_tokens": str(tokens),
                                             "request_chars": str(len(user)), "answer_tokens": str(n)}}, ensure_ascii=False) + "\n")
                w.flush()
            print(case, search, title, flush=True)


def main():
    a = sys.argv[1:]
    if a[:1] == ["fetch"]:
        fetch([{"id": r["id"], "kind": r.get("kind", "extra"), "q": r["q"], "key": r.get("key", ""), "query": r["q"].strip().rstrip("?.!").strip(),
                "search": "first"} for r in json.load(open(a[1]))], a[2])
    elif a[:1] == ["fetch-queries"]:
        first = {r["id"]: r for r in json.load(open(a[2])) if r["search"] == "first"}
        fetch([dict(first[r["id"]], query=r["query"], search="keywords") for r in json.load(open(a[1]))], a[2])
    elif a[:1] == ["answers"]:
        answers(a[1].rstrip("/"), a[2], a[3], a[4], int(a[a.index("--runs") + 1]) if "--runs" in a else 3)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
