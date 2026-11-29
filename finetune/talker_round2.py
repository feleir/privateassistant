#!/usr/bin/env python3
"""Round 2 of the talker's lookup data (docs/TALKER.md, "The fine-tune, round 2").

Round 1's texts were an article's lead (every paragraph before the first heading, ~1,500 characters). Since
28 November the app sends the intro's first paragraph without brackets (WikipediaSearch.introText), chosen from
Wikipedia's top three by LookupRanking. Round 2 rewrites round 1's lookups to that text, and adds the pairs round 1
lacked: questions meeting a related but wrong page (the same name in a film or adaptation, the same word in a company,
product or game, a broader topic page) and answerable number questions. Everything comes from Wikimedia's dump
(the same four shards as round 1); Wikipedia's API is never called.

  # 1. every article's intro as the app reads it: the first paragraph, brackets removed (introText)
  python3 -I finetune/talker_round2.py intros OUT.jsonl SHARD.parquet ...
  # 2. round 1's checked lookups on the new text: kept as they are, or sent to the judge again (an answer whose text
  #    changed); the dev split's titles are round 1's
  python3 -I finetune/talker_round2.py transform INTROS.jsonl LOOKUPS_CHECKED.jsonl KEEP.jsonl REJUDGE.jsonl
  # 3. articles for the teacher: bases that have a related page (film, adaptation, company, product, game; a broader
  #    topic), and articles whose intro holds numbers
  python3 -I finetune/talker_round2.py bases INTROS.jsonl ROUND1_ARTICLES.jsonl BASES.jsonl NUMBERS.jsonl [--bases 320 --numbers 220]
  # 4. after the teacher's questions: the pairs for the judge (related pages, the local top-3 search, numbers)
  python3 -I finetune/talker_round2.py pairs INTROS.jsonl BASES_Q.jsonl NUMBERS_Q.jsonl ROUND1_Q.jsonl LOOKUPS_CHECKED.jsonl PAIRS.jsonl \
      --corpus ROUND1_ARTICLES.jsonl --corpus ROUND1_ARTICLES.jsonl.corpus [--search 900]
  # 5. after the judge: rows for llmeval --check-lookups
  #    (JUDGED files: the judge's output, and PAIRS.jsonl.own, the own answers left unjudged)
  python3 -I finetune/talker_round2.py assemble JUDGED.jsonl [JUDGED2.jsonl ...] KEEP.jsonl OUT.jsonl
  # whether the English pack's ranking words (lookup.json) still match the frozen copy below; every command warns too
  python3 -I finetune/talker_round2.py check-pack

The text is English Wikipedia's (CC BY-SA 4.0), used only on this computer; neither the data nor the model is published.
"""
import json
import math
import os
import random
import re
import sys
import unicodedata
import zlib
from collections import Counter, defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..")
sys.path.insert(0, HERE)
from talker_pairs import recase, vague  # noqa: E402 (round 1's, after the path above)
from talker_teacher import shorten  # noqa: E402 (ModelLookupAnswerer.shorten)

DECLINE = "The article doesn't say."
BRACKETS = re.compile(r"\s*[(\[][^()\[\]]*[)\]]")


def intro_text(extract):
    """WikipediaSearch.introText: the first non-blank line, brackets removed until none are left, spaces tidied."""
    t = next((line for line in extract.split("\n") if line.strip()), "")
    while True:
        n = BRACKETS.sub("", t)
        if n == t:
            break
        t = n
    return re.sub(r"\s+([,.;:!?])", r"\1", re.sub(r"\s+", " ", t)).strip()


def load(p):
    return [json.loads(line) for line in open(p) if line.strip()]


def write(p, rows):
    with open(p, "w") as w:
        for r in rows:
            w.write(json.dumps(r, ensure_ascii=False) + "\n")


def held_titles():
    """The fixture's and the saved top-3 responses' pages: never trained on (the replay must stay unseen)."""
    held = {q["title"] for q in json.load(open(os.path.join(ROOT, "llmeval/tools/general-questions-wikipedia.json"))) if q.get("title")}
    for r in json.load(open(os.path.join(ROOT, "llmeval/tools/general-questions-wikipedia-top3.json"))):
        held |= {p["title"] for p in r["response"].get("query", {}).get("pages", [])}
    return held


# ---- LookupRanking, ported (assistant/src/main/kotlin/dev/privateassistant/assistant/LookupRanking.kt) ----
#
# FUNCTION_WORDS, ENDINGS, MIN_STEM and SAME_PREFIX are frozen copies of the English pack's ranking table
# (core/src/main/resources/lang/en/lookup.json, "ranking") as round 2 was built with, so a rerun gives the same data
# after a pack edit. They are not read from the pack on purpose: check-pack (and a warning at the start of every
# command) says when the pack has moved on, and a new round then decides whether to copy the new words here.
# LookupRanking.kt's KDoc points back here.

FUNCTION_WORDS = set((
    "what whats which who whom whose why how when where is are was were be been being am do does did done doing "
    "can could should would will shall may might must have has had get gets got "
    "i me my we our us you your it its they them their he him she his her this that these those there here "
    "a an the some any "
    "of in on at to for from by with about into onto over under than as and or but if so not no "
    "mean means meaning long many much far take takes know tell say called like").split())
ENDINGS = ["ing", "ed", "es", "s", "e"]
MIN_STEM = 3  # lookup.json min_stem: an ending is set aside only when this many letters are left
SAME_PREFIX = 5  # lookup.json same_prefix: two words this long or longer that start alike count as one
PACK_LOOKUP = os.path.join(ROOT, "core/src/main/resources/lang/en/lookup.json")


def pack_drift():
    """How the English pack's ranking table differs from the frozen copy above: an empty list when it does not."""
    try:
        with open(PACK_LOOKUP) as f:
            r = json.load(f)["ranking"]
    except (OSError, ValueError, KeyError) as e:
        return [f"cannot read {PACK_LOOKUP}: {e}"]
    out = []
    pack_words = set(r.get("function_words", []))
    if pack_words != FUNCTION_WORDS:
        out.append(f"function_words: the pack adds {sorted(pack_words - FUNCTION_WORDS)}, drops {sorted(FUNCTION_WORDS - pack_words)}")
    for key, frozen in (("endings", ENDINGS), ("min_stem", MIN_STEM), ("same_prefix", SAME_PREFIX)):
        if r.get(key) != frozen:
            out.append(f"{key}: the pack has {r.get(key)!r}, round 2 {frozen!r}")
    return out


def warn_pack_drift():
    for d in pack_drift():
        print(f"talker_round2.py: warning: lang/en/lookup.json differs from the frozen LookupRanking port: {d}", file=sys.stderr)


def _fold(s):
    return "".join(c for c in unicodedata.normalize("NFD", s) if not unicodedata.combining(c))


def _words(text):
    return [w for w in re.findall(r"[^\W_]+", _fold(text.lower())) if len(w) > 1 or w[0].isdigit()]


def _stem(w):
    for _ in range(2):
        e = next((e for e in ENDINGS if w.endswith(e) and len(w) - len(e) >= MIN_STEM), None)
        if e is None:
            return w
        w = w[: -len(e)]
    return w


def _same(a, b):
    return a == b or (len(a) >= SAME_PREFIX and len(b) >= SAME_PREFIX and a[:SAME_PREFIX] == b[:SAME_PREFIX])


def terms(text):
    return list(dict.fromkeys(_stem(w) for w in _words(text) if w not in FUNCTION_WORDS))


def rank_score(question, title, extract):
    asked = set(terms(question))
    if not asked:
        return 0.0
    tt = []
    for i, w in enumerate(x for x in re.findall(r"[^\W_]+", _fold(title)) if len(x) > 1 or x[0].isdigit()):
        if w.lower() in FUNCTION_WORDS:
            continue
        tt.append((_stem(w.lower()), i == 0 or not w[0].islower()))
    found = set(terms(extract)) | {t for t, _ in tt}

    def has(coll, term):
        return any(_same(x, term) for x in coll)
    coverage = sum(1 for a in asked if has(found, a)) / len(asked)
    if coverage == 0:
        return 0.0
    matched = len({t for t, _ in tt if has(asked, t)})
    against = len({t for t, named in tt if named and not has(asked, t)})
    return coverage + (matched / (matched + against) if matched + against else 0.0)


def rank(question, pages):
    """LookupRanking.rank: score > 0, best first, equal scores keep the search's order."""
    scored = [(rank_score(question, p["title"], p["extract"]), i, p) for i, p in enumerate(pages)]
    return [p for s, i, p in sorted((x for x in scored if x[0] > 0), key=lambda x: (-x[0], x[1]))]


# ---- 1. intros ----

def skip_title(title):
    return title.startswith(("List of", "Lists of", "Outline of", "Index of", "Glossary of", "Timeline of")) or "(disambiguation)" in title


def cmd_intros(out, shards):
    """Every article's intro as the app reads it. Round 1's counterpart: talker_wiki.cmd_dump (leads, not intros).
    pyarrow is imported here, not at the top: only this step needs it (the data venv's)."""
    import pyarrow.parquet as pq
    n = 0
    with open(out, "w") as w:
        for shard in shards:
            pf = pq.ParquetFile(shard)
            for batch in pf.iter_batches(columns=["title", "text"], batch_size=4000):
                for title, text in zip(batch.column(0).to_pylist(), batch.column(1).to_pylist()):
                    if skip_title(title):
                        continue
                    t = intro_text(text)
                    # a first paragraph the app would read: a sentence or more, not a list of meanings
                    if len(t) < 60 or t.count(" ") < 8 or t[-1] not in ".!?" or "may refer to" in t[:200] or "may also refer to" in t[:200]:
                        continue
                    w.write(json.dumps({"title": title, "extract": t}, ensure_ascii=False) + "\n")
                    n += 1
            print(f"{shard}: {n} intros so far", file=sys.stderr, flush=True)


def intro_map(path, wanted=None):
    m = {}
    for line in open(path):
        r = json.loads(line)
        if wanted is None or r["title"] in wanted:
            m[r["title"]] = r["extract"]
    return m


# ---- 2. transform ----

def norm(s):
    return re.sub(r"[^a-z0-9]", "", s.lower())


def answer_terms(answer, question):
    """What makes an answer an answer: its numbers, names and content words that the question does not have."""
    q = {w[:5] for w in re.findall(r"[a-z0-9]+", question.lower())}
    return [w for w in re.findall(r"[a-z0-9]+", answer.lower()) if (len(w) >= 4 or w.isdigit()) and w[:5] not in q]


def coverage(words, text):
    t = {w[:5] for w in re.findall(r"[a-z0-9]+", text.lower())}
    return sum(1 for w in words if w[:5] in t) / len(words) if words else 1.0


def round1_dev_titles(items, dev_share=0.1, seed=1):
    """talker_data.cmd_lookups's split, reproduced: the same rows and seed give the same dev titles."""
    rnd = random.Random(seed)
    titles = sorted({i["meta"].get("source", i["title"]) for i in items})
    rnd.shuffle(titles)
    return set(titles[: int(len(titles) * dev_share)])


def cmd_transform(intros, checked, keep_out, rejudge_out):
    """Round 1's checked lookups (talker_pairs.cmd_assemble, then llmeval --check-lookups) on the new text: kept, or
    sent to the judge again when an answer's text changed."""
    items = load(checked)
    dev = round1_dev_titles(items)
    m = intro_map(intros, {i["title"] for i in items})
    keep, rejudge, stats = [], [], Counter()
    for it in items:
        meta = dict(it["meta"], split="dev" if it["meta"].get("source", it["title"]) in dev else "train", round=1)
        new = m.get(it["title"])
        if not new:
            stats["dropped: no intro in the dump"] += 1
            continue
        base = {"id": it["id"], "question": it["question"], "title": it["title"], "extract": new}
        if meta["label"] == "decline":
            # The first paragraph is part of the lead that did not answer: still a decline.
            keep.append(dict(base, candidates=[DECLINE], meta=dict(meta, r2="decline kept")))
            stats["decline kept"] += 1
            continue
        passing = [c for c, v in zip(it["cleaned"], it["verdicts"]) if v == "pass"]
        if not passing:
            stats["answer dropped (guard, round 1)"] += 1
            continue
        if norm(shorten(new)) == norm(shorten(it["extract"])):
            keep.append(dict(base, candidates=passing, meta=dict(meta, r2="answer, same text")))
            stats["answer, same text"] += 1
            continue
        rejudge.append(dict(base, kind="rejudge", source=meta.get("source", it["title"]), category="",
                            candidates_r1=passing, meta=dict(meta, r2="rejudged")))
        stats["answer, text changed: to the judge"] += 1
    write(keep_out, keep)
    write(rejudge_out, rejudge)
    print(json.dumps(dict(stats, dev_titles=len(dev)), indent=1), file=sys.stderr)


# ---- 3. bases and number articles ----

# A page that shares a name with a subject but is about something else: a film or other adaptation, a company,
# product or game ("Animal Farm (1954 film)", "Natta Company", "Egg, Inc.").
ADAPTATION = re.compile(r"\((?:\d{4} )?(?:[A-Z][a-z]+ )?(film|films|film series|TV series|television series|miniseries|TV film|novel|play|"
                        r"musical|opera|ballet|album|song|single|EP|band|video game|game|board game|comics|comic|manga|anime|soundtrack|"
                        r"poem|painting|magazine|newspaper|company|brand|restaurant|novella|short story|book|radio series|web series|"
                        r"franchise|software|website|app|computer game|card game|TV programme|TV program|show|cocktail|sculpture)\)$")
COMPANY_SUFFIX = re.compile(r"^(?:The )?(.+?)(?:,? (?:Inc\.|Ltd\.?|Limited|plc|PLC|Corporation|Corp\.|Company|Co\.|Records|Games|Studios|"
                            r"Entertainment|Foods|Brewing Company|Brewery|Restaurants?))$")
# The first sentence says what a page is: a company, film, game, band... ("Duck Detective: The Secret Salami is a 2024
# adventure game").
IS_A_THING = re.compile(r"\b(?:is|was|are|were) (?:an?|the) (?:[\w'-]+ ){0,6}?(company|corporation|video game|game|film|band|album|song|"
                        r"single|brand|restaurant|chain|television series|TV series|sitcom|novel|manufacturer|retailer|franchise|"
                        r"magazine|website|app|application|supermarket|musical|play|opera|record label|studio|board game|comic|"
                        r"manga|anime|television programme|soap opera|cartoon|toy|mascot)\b")
NUMBER = re.compile(r"\b\d[\d,.]*\b|\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|twenty|thirty|forty|fifty|"
                    r"hundred|thousand|million|billion|half|third|quarter|dozen)\b", re.I)
KITCHEN = re.compile(r"\b(dish|dishes|food|foods|cuisine|sauce|cook|cooking|cooked|ingredient|recipe|fruit|vegetable|herb|spice|cheese|"
                     r"bread|beverage|drink|baked|baking|dessert|soup|meat|flour|pastry|cake|edible|flavou?r|culinary|kitchen|wine|beer|tea|coffee)\b", re.I)
GENERAL = re.compile(r"\b(capital|country|city|river|mountain|island|lake|ocean|species|animal|mammal|bird|planet|star|element|"
                     r"instrument|sport|invented|invention|novel|play|poem|painter|composer|scientist|disease|vitamin|language|empire|war|"
                     r"festival|holiday|museum|bridge|volcano|desert|tree|flower|breed|physicist|chemist|writer|author)\b", re.I)


def topic(extract):
    first = extract[:600]
    return "kitchen" if KITCHEN.search(first) else "general" if GENERAL.search(first) else "other"


def base_name(title):
    t = re.sub(r"\s*\([^)]*\)$", "", title).strip()
    m = COMPANY_SUFFIX.match(t)
    return m.group(1).strip() if m else t


def first_sentence(extract):
    return re.split(r"(?<=[.!?])\s", extract, 1)[0]


def cmd_bases(intros, round1_articles, bases_out, numbers_out, n_bases=320, n_numbers=220, seed=7):
    rnd = random.Random(seed)
    held = held_titles()
    r1 = {a["title"] for a in load(round1_articles)}
    m = intro_map(intros)
    by_lower = defaultdict(list)
    for t in m:
        by_lower[t.lower()].append(t)

    def usable_base(b):
        return b not in held and b not in r1 and not ADAPTATION.search(b) and base_name(b) == b and "(" not in b

    # 1. Same name: "X (2004 film)", "X (company)", "X, Inc.", "X Records"...
    related = defaultdict(set)
    for t in m:
        if t in held:
            continue
        name = base_name(t)
        if ADAPTATION.search(t) or (name != t and COMPANY_SUFFIX.match(re.sub(r"\s*\([^)]*\)$", "", t))):
            related[name.lower()].add(t)
    # 2. The same word in a company, product or game: a title holding the subject's name among other words, whose first
    #    sentence says it is a company, game, film... (for kitchen and general subjects with a short name).
    by_word = defaultdict(list)
    for t, ex in m.items():
        if t in held or len(t.split()) > 6:
            continue
        if IS_A_THING.search(first_sentence(ex)):
            for w in set(re.findall(r"[a-z]+", t.lower())):
                if len(w) >= 3:
                    by_word[w].append(t)
    bases = []
    for t, ex in m.items():
        if not usable_base(t):
            continue
        top = topic(ex)
        rel = set(related.get(t.lower(), ()))
        if top != "other" and 1 <= len(t.split()) <= 2:
            name = t.lower()
            for w in set(re.findall(r"[a-z]+", name)):
                for cand in by_word.get(w, [])[:400]:
                    if cand != t and re.search(rf"\b{re.escape(name)}s?\b", cand.lower()):
                        rel.add(cand)
        rel = sorted(r for r in rel if r != t and r not in held)
        if rel:
            rnd.shuffle(rel)
            bases.append({"title": t, "extract": ex, "related": rel[:2], "relation": "same name", "topic": top})
    lower_titles = {t.lower(): t for t in m}

    # 3. Broader pages: the head of what the first sentence says the subject is ("Furikake is a dry Japanese condiment
    #    sprinkled on…" -> "Condiment"; "a type of quick bread" -> "Quick bread"), and the place it is in.
    def broader_of(title, extract):
        first = first_sentence(extract)
        out = []
        pred = re.split(r"\b(?:is|are|was|were) (?:an?|the|one of the|any of)\b", first, 1)
        if len(pred) == 2:
            np = re.split(r"[,;:]|\b(?:in|of|from|that|which|who|with|made|used|for|by|on|at|and|or|native|found|known|typically|usually)\b", pred[1], 1)[0]
            m2 = re.search(r"\b(?:type|kind|variety|form|style|species|genus|member|piece|dish|unit) of (?:the )?([\w' -]+?)(?:[,.;]| that| which| in| made| with|$)", pred[1])
            heads = []
            if m2:
                heads.append(m2.group(1).strip())
            words = re.findall(r"[A-Za-z][\w'-]*", np)
            for n in (3, 2, 1):
                if len(words) >= n:
                    heads.append(" ".join(words[-n:]))
            loc = re.search(r"\bin ((?:[A-Z][\w'-]+ ?){1,3})", first)
            if loc:
                heads.append(loc.group(1).strip())
            for h in heads:
                t = lower_titles.get(h.lower())
                if t and t != title and t not in held and t not in out and not skip_title(t) and len(h) >= 4:
                    out.append(t)
        return out[:2]

    for b in bases:
        b["broader"] = broader_of(b["title"], b["extract"])
    rnd.shuffle(bases)
    # Kitchen subjects first, then general ones: the tablet's own questions.
    order = {"kitchen": 0, "general": 1, "other": 2}
    quota = {"kitchen": int(n_bases * 0.45), "general": int(n_bases * 0.4)}
    quota["other"] = n_bases - quota["kitchen"] - quota["general"]
    picked, took = [], Counter()
    for b in sorted(bases, key=lambda b: order[b["topic"]]):
        if took[b["topic"]] < quota[b["topic"]]:
            picked.append(b)
            took[b["topic"]] += 1
    for b in bases:  # fill a short quota from the rest
        if len(picked) >= n_bases:
            break
        if b not in picked:
            picked.append(b)
    used = {b["title"] for b in picked} | r1 | held
    broad_only = []
    titles = [t for t in m if t not in used and usable_base(t)]
    rnd.shuffle(titles)
    for t in titles:
        if len(broad_only) >= n_bases // 2:
            break
        top = topic(m[t])
        if top == "other" or (top == "general" and rnd.random() < 0.4):
            continue
        br = broader_of(t, m[t])
        if br:
            broad_only.append({"title": t, "extract": m[t], "related": [], "broader": br, "relation": "broader", "topic": top})
    rows = [dict(b, id=f"b{i:04d}") for i, b in enumerate(picked + broad_only)]
    write(bases_out, rows)
    # 4. Number articles: an intro with at least two numbers (digits or words), kitchen and general first.
    used |= {b["title"] for b in broad_only}
    nums = [t for t in m if t not in used and usable_base(t) and len(NUMBER.findall(m[t])) >= 2 and len(m[t]) >= 150]
    rnd.shuffle(nums)
    nums.sort(key=lambda t: order[topic(m[t])])
    write(numbers_out, [{"id": f"n{i:04d}", "title": t, "extract": m[t], "topic": topic(m[t])} for i, t in enumerate(nums[:n_numbers])])
    print(f"{len(bases)} bases with a same-name page ({len(picked)} kept: {dict(Counter(b['topic'] for b in picked))}), "
          f"{len(broad_only)} broader-only ({dict(Counter(b['topic'] for b in broad_only))}), "
          f"{sum(len(b['related']) for b in rows)} related pages, {sum(len(b['broader']) for b in rows)} broader pages, "
          f"{len(nums)} number articles ({min(n_numbers, len(nums))} kept)", file=sys.stderr)

# ---- 4. pairs ----

BM25_STOP = set("a an the of in on at to for is are was were be by and or what whats how do does did i you can should "
                "which who where when why it its with from as that this there many much long".split())


def bm25_tokens(s):
    return [w for w in re.findall(r"[a-z0-9]+", s.lower()) if w not in BM25_STOP]


class Search:
    """BM25 over title (x3) and intro, standing in for Wikipedia's search; top 3 as the app's one request."""

    def __init__(self, docs):
        self.docs = docs
        self.index, self.lengths = defaultdict(list), []
        for i, d in enumerate(docs):
            tf = Counter(bm25_tokens(d["title"]) * 3 + bm25_tokens(d["extract"][:600]))
            self.lengths.append(sum(tf.values()))
            for w, c in tf.items():
                self.index[w].append((i, c))
        self.avg = sum(self.lengths) / len(self.lengths)

    def top(self, q, k=3):
        score = defaultdict(float)
        n = len(self.docs)
        for t in set(bm25_tokens(q)):
            post = self.index.get(t, [])
            if not post or len(post) > n // 10:
                continue
            idf = math.log(1 + (n - len(post) + 0.5) / (len(post) + 0.5))
            for i, c in post:
                score[i] += idf * c * 2.2 / (c + 1.2 * (0.25 + 0.75 * self.lengths[i] / self.avg))
        best = sorted(score, key=score.get, reverse=True)[:k]
        return [self.docs[i] for i in best]


def split_of(title):
    """New subjects' dev split: one title in ten, by a hash of the title."""
    return "dev" if zlib.crc32(title.encode()) % 10 == 0 else "train"


def cmd_pairs(intros, bases_q, numbers_q, round1_q, round1_checked, out, corpus_files=(), search_count=900, seed=5, own_every=6):
    """OUT: the pairs for the judge; OUT.own: the subjects' own answers left unjudged (one in own_every is judged, a
    check on the teacher, as round 1). A pair is kept only when LookupRanking would keep its page (score > 0).
    Round 1's counterparts: talker_pairs.cmd_pairs, cmd_to_search, cmd_searched and cmd_judge_in."""
    rnd = random.Random(seed)
    held = held_titles()
    bases = load(bases_q)
    numbers = load(numbers_q)
    r1 = load(round1_q)
    r1_dev = round1_dev_titles(load(round1_checked))
    m = intro_map(intros)
    rows, own, stats = [], [], Counter()
    broader_uses = Counter()

    def pair(pid, q, page_title, src, kind, split, **extra):
        if rank_score(q, page_title, m[page_title]) == 0:
            stats[f"{kind}: dropped, the app would not read the page"] += 1
            return
        if kind == "own" and zlib.crc32(pid.encode()) % own_every != 0:
            own.append(dict({"id": pid, "question": q, "title": page_title, "extract": m[page_title], "source": src, "kind": kind,
                             "category": "", "split": split}, **extra))
            return
        rows.append(dict({"id": pid, "question": q, "title": page_title, "extract": m[page_title], "source": src, "kind": kind,
                          "category": "", "split": split}, **extra))

    for b in bases:
        split = split_of(b["title"])
        answered = [qa for qa in b.get("answered", [])[:3] if qa.get("q") and qa.get("a")]
        unanswered = [q for q in b.get("not_answered", [])[:3] if q]
        # The subject's own page: the answers (judged one in three) and its unanswered questions (judged), as round 1.
        for i, qa in enumerate(answered):
            pair(f"{b['id']}-a{i}", qa["q"], b["title"], b["title"], "own", split, teacher_answer=qa["a"])
        for i, q in enumerate(unanswered):
            pair(f"{b['id']}-n{i}", q, b["title"], b["title"], "nearmiss", split)
        # The same questions on the related pages: a film, a company, a game, or a broader topic.
        for j, rt in enumerate(b.get("related", [])[:2]):
            for i, qa in enumerate(answered):
                pair(f"{b['id']}-r{j}a{i}", qa["q"], rt, b["title"], "samename", split, base_answer=qa["a"])
            for i, q in enumerate(unanswered[:1]):
                pair(f"{b['id']}-r{j}n{i}", q, rt, b["title"], "samename", split)
        for j, bt in enumerate(b.get("broader", [])[:2]):
            broader_uses[bt] += 1
            if broader_uses[bt] > 3:  # "City", "Author": a few of each, not hundreds
                continue
            for i, qa in enumerate(answered):
                pair(f"{b['id']}-b{j}a{i}", qa["q"], bt, b["title"], "broader", split, base_answer=qa["a"])
    for a in numbers:
        split = split_of(a["title"])
        for i, qa in enumerate(a.get("answered", [])[:3]):
            if qa.get("q") and qa.get("a"):
                pair(f"{a['id']}-a{i}", qa["q"], a["title"], a["title"], "number", split, teacher_answer=qa["a"])
    # The local top-3 search, ranked as the app ranks it, for questions from every subject: a best hit that is not the
    # question's own page is a related but different page.
    # Round 1's search corpus (its leads' titles, ~85,000) plus every page above, each with its new intro.
    corpus = {json.loads(line)["title"] for f in corpus_files for line in open(f)} | {r["title"] for r in rows + own}
    docs = [{"title": t, "extract": x} for t, x in m.items() if t not in held and t in corpus]
    print(f"search over {len(docs)} intros", file=sys.stderr, flush=True)
    search = Search(docs)
    qs = []
    for a in r1:
        sp = "dev" if a["title"] in r1_dev else "train"
        for qa in a.get("answered", [])[:3]:
            if qa.get("q"):
                qs.append((qa["q"], a["title"], sp, qa.get("a", "")))
        for q in a.get("not_answered", [])[:3]:
            if q:
                qs.append((q, a["title"], sp, ""))
    for b in bases + numbers:
        for qa in b.get("answered", [])[:3]:
            if qa.get("q"):
                qs.append((qa["q"], b["title"], split_of(b["title"]), qa.get("a", "")))
        for q in b.get("not_answered", [])[:3]:
            if q:
                qs.append((q, b["title"], split_of(b["title"]), ""))
    rnd.shuffle(qs)
    n = 0
    for i, (q, src, split, ans) in enumerate(qs):
        if n >= search_count:
            break
        hits = rank(q, search.top(q.strip().rstrip("?.!")))
        if not hits:
            stats["no hit"] += 1
            continue
        best = hits[0]
        if best["title"] == src:
            stats["best is the own page"] += 1
            continue
        stats["best is another page"] += 1
        rows.append({"id": f"s{i:05d}", "question": q, "title": best["title"], "extract": best["extract"], "source": src, "kind": "search",
                     "category": "", "split": split, "base_answer": ans})
        n += 1
    write(out, rows)
    write(out + ".own", own)
    print(json.dumps(dict(Counter(r["kind"] for r in rows), own_unjudged=len(own), **stats), indent=1), file=sys.stderr)


# ---- 5. assemble ----

DEFINITION = re.compile(r"(?i)^(what|who|what's|whats)( is| are| was| were|'s)( a| an| the)?( [\w'&.-]+){1,4}\s*\??$")


def cmd_assemble(judged_files, keep, out):
    """Labels and candidate answers from the judge's verdicts, plus KEEP's rows: the rows for llmeval --check-lookups.
    Round 1's counterpart: talker_pairs.cmd_assemble (its recase and vague are shared)."""
    rows, stats = [], Counter()
    for f in judged_files:
        for r in load(f):
            kind, judge = r["kind"], r.get("judge")
            split = r.get("split") or r.get("meta", {}).get("split", "train")
            ja = r.get("judge_answer", "")
            if kind == "rejudge":
                # Round 1's answer, on the shorter text: an answer when the judge still finds it, a decline when it
                # does not and the answer's own words are not in the text (a second, independent check).
                words = answer_terms(r["candidates_r1"][0], r["question"])
                if judge:
                    # Round 1's answer only when its own words are in the new text (it may come from a later
                    # paragraph: "grey nurse shark" for "what is Wolf Rock known for"); else the judge's.
                    label = "answer"
                    cands = [c for c in r["candidates_r1"] if coverage(answer_terms(c, r["question"]), r["extract"]) >= 0.8] + [ja]
                elif coverage(words, r["extract"]) < 0.5:
                    label, cands = "decline", []
                else:
                    label = None
            elif kind in ("own", "number"):
                label = None if judge is False else "answer"
                cands = [r["teacher_answer"], ja]
                if kind == "number":
                    # Judged, and the teacher's numbers must be the judge's ("17–22% ABV" for a text's 17–25%).
                    nums = lambda t: set(re.findall(r"\d[\d,.]*\d|\d", t))
                    if judge is None:
                        label = None
                    elif not nums(r["teacher_answer"]) <= nums(ja):
                        cands = [ja]
            elif kind == "nearmiss":
                label = "decline" if judge is False else None
                cands = []
            else:  # samename, broader, search: the judge decides, against what the question's own page answers
                base = r.get("base_answer", "")
                if judge and (not base or coverage(answer_terms(base, r["question"]), ja) >= 0.5):
                    label, cands = "answer", [ja]
                elif judge:
                    # The page answers, but not as the question's own subject does ("Baz Luhrmann wrote Romeo and
                    # Juliet" from the film's page): a decline when the own answer's words are not in it either.
                    label = "decline" if coverage(answer_terms(base, r["question"]), r["extract"]) < 0.5 else None
                    # "what is tutti frutti" on the TV series' page: the page does define a Tutti Frutti, so the
                    # question alone cannot tell which was meant. Neither label is right: dropped.
                    if DEFINITION.match(r["question"].strip()):
                        label = None
                    cands = []
                else:
                    words = answer_terms(r.get("base_answer", ""), r["question"])
                    label = "decline" if not words or coverage(words, r["extract"]) < 0.5 else None
                    cands = []
            stats[f"{kind} -> {label or 'dropped'}"] += 1
            if label is None:
                continue
            if label == "answer":
                cands = list(dict.fromkeys(recase(c, r["title"], r["extract"]) for c in cands if c and not vague(c)))
                if kind == "number":
                    # a number question's answer must give a number the text has
                    cands = [c for c in cands if NUMBER.search(c)]
                if not cands:
                    stats[f"{kind} -> answer dropped (no usable answer)"] += 1
                    continue
            else:
                cands = [DECLINE]
            meta = {k: str(v) for k, v in dict(r.get("meta", {}), label=label, kind=kind, source=r.get("source", r["title"]), split=split, round=r.get("meta", {}).get("round", 2)).items()}  # llmeval reads strings
            rows.append({"id": r["id"], "question": r["question"], "title": r["title"], "extract": r["extract"], "candidates": cands, "meta": meta})
    rows += [dict(r, meta={k: str(v) for k, v in r["meta"].items()}) for r in load(keep)]
    write(out, rows)
    labels = Counter(f"{r['meta']['split']} {r['meta']['label']} {r['meta']['kind']}" for r in rows)
    print(json.dumps(dict(stats), indent=1, sort_keys=True), file=sys.stderr)
    print(json.dumps(dict(sorted(labels.items())), indent=1), file=sys.stderr)


if __name__ == "__main__":
    a = sys.argv[1:]

    def opt(name, default):
        return type(default)(a[a.index(name) + 1]) if name in a else default
    if a[0] == "check-pack":
        drift = pack_drift()
        for d in drift:
            print(d)
        sys.exit(1 if drift else 0)
    warn_pack_drift()
    if a[0] == "intros":
        cmd_intros(a[1], a[2:])
    elif a[0] == "transform":
        cmd_transform(a[1], a[2], a[3], a[4])
    elif a[0] == "bases":
        cmd_bases(a[1], a[2], a[3], a[4], opt("--bases", 320), opt("--numbers", 220))
    elif a[0] == "pairs":
        cmd_pairs(a[1], a[2], a[3], a[4], a[5], a[6], [a[i + 1] for i, x in enumerate(a) if x == "--corpus"], opt("--search", 900))
    elif a[0] == "assemble":
        cmd_assemble(a[1:-2], a[-2], a[-1])
    else:
        sys.exit(__doc__)
