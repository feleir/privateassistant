#!/usr/bin/env python3
"""Wikipedia articles for the talker's lookup data (docs/TALKER.md, "The fine-tune").

The text is English Wikipedia's, under CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/): it is used
only to train and test the talker on this computer, and is never committed or published.
Only titles and the questions written for the data are sent, with a generic User-Agent, one request every 1.5 s
(faster bursts get HTTP 429, and the tablet shares the address).

  # article titles from categories (namespace 0 only), at most N per category
  python3 -I finetune/talker_wiki.py titles OUT.json [--per-category 40]
  # each title's REST summary, as the app reads it (WikipediaSearch: type, extract); disambiguation pages skipped
  python3 -I finetune/talker_wiki.py summaries TITLES.json OUT.jsonl
  # the app's own lookup for questions: the top hit of the search for the question text, then its summary
  python3 -I finetune/talker_wiki.py search QUESTIONS.jsonl OUT.jsonl

Wikimedia's API answered HTTP 429 to anonymous category and search requests even at one every 1.5 s (27 November),
and the tablet's own lookups come from the same address, so the data comes from Wikimedia's own dump instead
(huggingface.co/datasets/wikimedia/wikipedia, 20231101.en, two of its 41 shards; CC BY-SA), read with pyarrow:

  # the lead of every article (the text before its first heading, as the REST summary gives it), with a topic
  # (kitchen, general or other) from words in it, sampled: N kitchen, M general and K other articles
  python3 -I finetune/talker_wiki.py dump OUT.jsonl SHARD.parquet ... [--kitchen 1100 --general 700 --other 300]
  # a local search over the leads (BM25 on title and text), standing in for the app's Wikipedia search
  python3 -I finetune/talker_wiki.py local-search LEADS.jsonl QUESTIONS.jsonl OUT.jsonl

The lookup fixture's articles (llmeval/tools/general-questions-wikipedia.json) are never fetched for training:
`summaries` drops them, and `search` marks a hit on one of them so the data builder can drop it.
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://en.wikipedia.org/w/api.php"
SUMMARY = "https://en.wikipedia.org/api/rest_v1/page/summary/"
UA = "PrivateAssistantEval/0.1 (offline evaluation of a home assistant)"
HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = os.path.join(HERE, "..", "llmeval", "tools", "general-questions-wikipedia.json")

# Kitchen first (the tablet's own subjects), then the general knowledge people ask a home assistant about.
CATEGORIES = [
    "Sauces", "Cooking techniques", "Culinary terminology", "Herbs", "Spices", "Cheeses", "Breads", "Types of pasta", "Cakes",
    "Soups", "Edible fruits", "Leaf vegetables", "Root vegetables", "Kitchenware", "Cooking appliances", "Desserts",
    "IBA official cocktails", "Teas", "Coffee drinks", "Italian cuisine", "French cuisine", "Japanese cuisine", "Indian cuisine",
    "Mexican cuisine", "Breakfast foods", "Condiments", "Edible nuts and seeds", "Edible legumes", "Edible fungi", "Baking",
    "Cuts of beef", "Sausages", "Salads", "Sandwiches", "Food additives", "Food preservation", "Dumplings", "Pastries",
    "Capitals in Europe", "Capitals in Asia", "Capitals in Africa", "Capitals in South America", "Capitals in North America",
    "Island countries", "Dog breeds", "Cat breeds", "Planets of the Solar System", "Chemical elements", "Musical instruments",
    "Board games", "Ball games", "Olympic sports", "Rivers of Europe", "Deserts", "Volcanoes", "Seas", "Mammals",
    "Birds of Europe", "Dinosaurs", "Constellations", "Units of measurement", "Gemstones", "Trees", "Flowers",
    "Romantic composers", "Renaissance painters", "Novels", "Wonders of the World", "Inventions", "Bridges in London",
    "Human anatomy", "Vitamins", "Weather", "Clouds", "Ancient Greek philosophers", "English-language poets",
]


PACE = 1.5  # seconds between requests: Wikimedia answers 429 to anything faster from an anonymous client
_last = [0.0]


def get(url, tries=4):
    for i in range(tries):
        wait = _last[0] + PACE - time.time()
        if wait > 0:
            time.sleep(wait)
        _last[0] = time.time()
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
            with urllib.request.urlopen(req, timeout=20) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            if e.code == 429 or e.code >= 500:
                print(f"HTTP {e.code}, waiting", file=sys.stderr, flush=True)
                time.sleep(120 * (i + 1))
                continue
            raise
        except (urllib.error.URLError, TimeoutError):
            time.sleep(3 * (i + 1))
    return None


def fixture_titles():
    return {q["title"] for q in json.load(open(FIXTURE)) if q.get("title")}


def title_path(title):
    return urllib.parse.quote(title.replace(" ", "_"), safe=";@$!(),~:")


def summary(title):
    s = get(SUMMARY + title_path(title))
    if not s or s.get("type") == "disambiguation" or not (s.get("extract") or "").strip():
        return None
    return {"title": s.get("title") or title, "extract": s["extract"], "description": s.get("description", "")}


def cmd_titles(out, per):
    seen, rows = set(), []
    for cat in CATEGORIES:
        q = f"{API}?action=query&list=categorymembers&cmtitle={urllib.parse.quote('Category:' + cat)}&cmnamespace=0&cmlimit=200&format=json"
        r = get(q) or {}
        members = [m["title"] for m in r.get("query", {}).get("categorymembers", [])]
        members = [t for t in members if not t.startswith(("List of", "Outline of", "Index of", "Glossary of")) and t not in seen]
        # spread over the category, not only its first letters
        step = max(1, len(members) // per)
        picked = members[::step][:per]
        seen.update(picked)
        rows += [{"title": t, "category": cat} for t in picked]
        print(f"{cat}: {len(members)} members, {len(picked)} kept", file=sys.stderr, flush=True)
    json.dump(rows, open(out, "w"), indent=0)
    print(f"{len(rows)} titles", file=sys.stderr)


def cmd_summaries(titles_file, out):
    held = fixture_titles()
    done = set()
    if os.path.exists(out):
        done = {json.loads(l)["title_asked"] for l in open(out)}
    with open(out, "a") as w:
        for i, row in enumerate(json.load(open(titles_file))):
            t = row["title"]
            if t in done or t in held:
                continue
            s = summary(t)
            if s and s["title"] not in held:
                w.write(json.dumps(dict(row, title_asked=t, **s)) + "\n")
                w.flush()
            if i % 50 == 0:
                print(f"{i} titles", file=sys.stderr)


def cmd_search(qfile, out):
    held = fixture_titles()
    done = set()
    if os.path.exists(out):
        done = {json.loads(l)["qid"] for l in open(out)}
    with open(out, "a") as w:
        for i, line in enumerate(open(qfile)):
            q = json.loads(line)
            if q["qid"] in done:
                continue
            text = q["question"].strip().rstrip("?.!").strip()
            r = get(f"{API}?action=query&list=search&srsearch={urllib.parse.quote_plus(text)}&srlimit=1&format=json") or {}
            hits = r.get("query", {}).get("search", [])
            hit = None
            if hits:
                hit = summary(hits[0]["title"])
            w.write(json.dumps(dict(q, hit=hit, hit_is_fixture=bool(hit and hit["title"] in held))) + "\n")
            w.flush()
            if i % 50 == 0:
                print(f"{i} questions", file=sys.stderr)


KITCHEN = re.compile(r"\b(dish|dishes|food|foods|cuisine|sauce|cook|cooking|cooked|ingredient|recipe|fruit|vegetable|herb|spice|cheese|"
                     r"bread|beverage|drink|baked|baking|dessert|soup|meat|flour|pastry|cake|edible|flavou?r|culinary|kitchen|wine|beer|tea|coffee)\b", re.I)
GENERAL = re.compile(r"\b(capital|country|city|river|mountain|island|lake|ocean|species|animal|mammal|bird|planet|star|element|"
                     r"instrument|sport|invented|invention|novel|painter|composer|scientist|disease|vitamin|language|empire|war|"
                     r"festival|holiday|museum|bridge|volcano|desert|tree|flower|breed|programming|physicist|chemist)\b", re.I)


def lead(text):
    """The paragraphs before the first heading (a short line without a final stop), at most ~1,500 characters."""
    out = []
    for para in text.split("\n"):
        p = para.strip()
        if not p:
            continue
        if len(p) < 80 and not p.endswith((".", "!", "?", ":")):
            break
        if p.endswith(":"):
            break
        out.append(p)
        if sum(len(x) for x in out) > 1500:
            break
    return " ".join(out)


def cmd_dump(out, shards, kitchen=1100, general=700, other=300, seed=1):
    import random
    import pyarrow.parquet as pq

    held = fixture_titles()
    rnd = random.Random(seed)
    pools = {"kitchen": [], "general": [], "other": []}
    for shard in shards:
        t = pq.read_table(shard, columns=["title", "text"])
        for title, text in zip(t["title"].to_pylist(), t["text"].to_pylist()):
            if title in held or title.startswith(("List of", "Lists of", "Outline of", "Index of", "Glossary of")) or "(disambiguation)" in title:
                continue
            ex = lead(text)
            if len(ex) < 150 or "may refer to" in ex[:200] or ex.count(" ") < 25:
                continue
            first = ex[:600]
            topic = "kitchen" if len(KITCHEN.findall(first)) >= 2 else "general" if GENERAL.search(first) else "other"
            pools[topic].append({"title": title, "extract": ex, "category": topic})
    rows = []
    for topic, n in (("kitchen", kitchen), ("general", general), ("other", other)):
        rnd.shuffle(pools[topic])
        rows += pools[topic][:n]
        print(f"{topic}: {len(pools[topic])} articles, {min(n, len(pools[topic]))} kept", file=sys.stderr)
    rnd.shuffle(rows)
    with open(out, "w") as w:
        for i, r in enumerate(rows):
            w.write(json.dumps(dict(r, id=f"w{i:05d}")) + "\n")
    # the others, as the local search's other pages
    with open(out + ".corpus", "w") as w:
        for topic in pools:
            for r in pools[topic][:20000]:
                w.write(json.dumps(r) + "\n")


STOP = set("a an the of in on at to for is are was were be by and or what whats how do does did i you can should "
           "which who where when why it its with from as that this there many much long".split())


def tokens(s):
    return [w for w in re.findall(r"[a-z0-9]+", s.lower()) if w not in STOP]


def cmd_local_search(leads, qfile, out):
    import math
    from collections import Counter, defaultdict

    docs = [json.loads(l) for l in open(leads + ".corpus")] + [json.loads(l) for l in open(leads)]
    seen, uniq = set(), []
    for d in docs:
        if d["title"] not in seen:
            seen.add(d["title"])
            uniq.append(d)
    index, lengths = defaultdict(list), []
    for i, d in enumerate(uniq):
        tf = Counter(tokens(d["title"]) * 3 + tokens(d["extract"][:600]))
        lengths.append(sum(tf.values()))
        for w, c in tf.items():
            index[w].append((i, c))
    avg = sum(lengths) / len(lengths)
    n = len(uniq)
    with open(out, "w") as w:
        for line in open(qfile):
            q = json.loads(line)
            score = defaultdict(float)
            for t in set(tokens(q["question"])):
                post = index.get(t, [])
                if not post:
                    continue
                idf = math.log(1 + (n - len(post) + 0.5) / (len(post) + 0.5))
                for i, c in post:
                    score[i] += idf * c * 2.2 / (c + 1.2 * (0.25 + 0.75 * lengths[i] / avg))
            best = max(score, key=score.get) if score else None
            hit = {"title": uniq[best]["title"], "extract": uniq[best]["extract"]} if best is not None else None
            w.write(json.dumps(dict(q, hit=hit, hit_is_fixture=False)) + "\n")


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "titles":
        a = sys.argv[3:]
        cmd_titles(sys.argv[2], int(a[a.index("--per-category") + 1]) if "--per-category" in a else 40)
    elif cmd == "summaries":
        cmd_summaries(sys.argv[2], sys.argv[3])
    elif cmd == "dump":
        a = sys.argv[3:]
        shards = [x for x in a if x.endswith(".parquet")]

        def opt(name, d):
            return int(a[a.index(name) + 1]) if name in a else d
        cmd_dump(sys.argv[2], shards, opt("--kitchen", 1100), opt("--general", 700), opt("--other", 300))
    elif cmd == "local-search":
        cmd_local_search(sys.argv[2], sys.argv[3], sys.argv[4])
    elif cmd == "search":
        cmd_search(sys.argv[2], sys.argv[3])
    else:
        sys.exit(__doc__)
