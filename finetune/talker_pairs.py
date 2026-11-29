#!/usr/bin/env python3
"""Question and text pairs for the talker's lookup data, between the teacher's steps (finetune/talker_teacher.py).

  # 1. from the teacher's questions per article: what the judge must confirm
  python3 -I finetune/talker_pairs.py pairs QUESTIONS.jsonl PAIRS.jsonl [--random-share 0.35] [--seed 1]
  #    plus questions to look up as the app does (finetune/talker_wiki.py search)
  python3 -I finetune/talker_pairs.py to-search QUESTIONS.jsonl SEARCH_IN.jsonl [--count 500]
  python3 -I finetune/talker_pairs.py searched SEARCHED.jsonl PAIRS_MORE.jsonl
  python3 -I finetune/talker_pairs.py judge-in PAIRS.jsonl PAIRS_MORE.jsonl JUDGE_IN.jsonl
  # 2. after the judge (talker_teacher.py judge): the lookups to check with llmeval --check-lookups
  python3 -I finetune/talker_pairs.py assemble JUDGED.jsonl [JUDGED2.jsonl ...] OUT.jsonl

Kinds of pair, each with the label it should get:
- own:      a question the teacher wrote as answered by this summary, with its answer: "answer" (a third are judged too,
            and dropped if the judge disagrees; every answer must pass LookupGuard);
- nearmiss: a question about the same subject the teacher wrote as not answered: "decline" only if the judge agrees;
- other:    a question paired with another article's summary (another category): "decline", unless judged and the
            judge finds an answer;
- search:   a question with the top hit of Wikipedia's search for it, as the app does: whatever the judge says,
            and when it says "answers", only with an answer LookupGuard then passes.
A pair the judge disagrees with is dropped, so the labels that matter most (declines of the same subject) rest on two
independent calls.
"""
import json
import random
import re
import sys
import zlib
from collections import Counter


def recase(answer, title, extract):
    """The teacher often answers in the lower case of the spoken question ("manavi is in kakheti"): each word takes
    the case the summary writes it in (counted away from sentence starts), and the sentence starts with a capital."""
    seen = {}
    for w in re.findall(r"[\w'’&-]+", title):  # a title's words are names, not sentence starts
        if w[:1].isupper():
            seen.setdefault(w.lower(), Counter())[w] += 1
    for m in re.finditer(r"[\w'’&.-]+", f"{title}. {extract}"):
        w = m.group().strip(".-")
        if not w:
            continue
        start = m.start() == 0 or re.search(r"[.!?]\s*$", f"{title}. {extract}"[: m.start()]) is not None
        if not start:
            seen.setdefault(w.lower(), Counter())[w] += 1
    def fix(m):
        w = m.group()
        base, tail = re.match(r"(.*?)((?:['’]s)?)$", w).groups()
        forms = seen.get(base.lower())
        if not forms or base.lower() in forms:  # unknown, or the summary also writes it in lower case
            return w
        return forms.most_common(1)[0][0] + tail
    out = re.sub(r"[\w'’&-]+(?:\.[\w]+)*", fix, answer.strip())
    out = re.sub(r"(^|[.!?]\s+)([a-z])", lambda m: m.group(1) + m.group(2).upper(), out)
    if out and out[-1] not in ".!?":
        out += "."
    return out


def vague(answer):
    """An answer that starts with a pronoun ("It is located in…") would be spoken after "Wikipedia says:" without
    saying what it is about."""
    return re.match(r"(?i)(it|its|it's|they|he|she|this|these)\b", answer.strip()) is not None


def load(p):
    return [json.loads(l) for l in open(p) if l.strip()]


def cmd_pairs(qfile, out, random_share=0.35, seed=1):
    """Each article's own and nearmiss pairs from the teacher's questions, plus random_share of them again on another
    category's article ("other"). Round 2's counterpart: talker_round2.cmd_pairs."""
    rnd = random.Random(seed)
    arts = load(qfile)
    rows = []
    for a in arts:
        base = {"title": a["title"], "extract": a["extract"], "source": a["title"], "category": a.get("category", "")}
        for i, qa in enumerate(a.get("answered", [])[:3]):
            if qa.get("q") and qa.get("a"):
                rows.append(dict(base, id=f"{a['id']}-a{i}", question=qa["q"], teacher_answer=qa["a"], kind="own"))
        for i, q in enumerate(a.get("not_answered", [])[:3]):
            if q:
                rows.append(dict(base, id=f"{a['id']}-n{i}", question=q, kind="nearmiss"))
    # Another article's summary for some questions: the unrelated top hit ("Spy Hard" for al dente).
    qs = [r for r in rows]
    for r in rnd.sample(qs, int(len(qs) * random_share)):
        other = rnd.choice([a for a in arts if a.get("category") != r["category"]])
        rows.append({"id": r["id"] + "-o", "title": other["title"], "extract": other["extract"], "source": r["source"],
                     "category": r["category"], "question": r["question"], "kind": "other"})
    with open(out, "w") as w:
        for r in rows:
            w.write(json.dumps(r) + "\n")
    print(f"{len(rows)} pairs from {len(arts)} articles", file=sys.stderr)


def cmd_to_search(qfile, out, count=500, seed=2):
    """count of the teacher's questions, shuffled, for talker_wiki.py's search. Round 2 searches inside
    talker_round2.cmd_pairs (its Search class)."""
    rnd = random.Random(seed)
    qs = []
    for a in load(qfile):
        for i, qa in enumerate(a.get("answered", [])[:3]):
            qs.append({"qid": f"{a['id']}-a{i}", "question": qa.get("q", ""), "source": a["title"], "category": a.get("category", "")})
        for i, q in enumerate(a.get("not_answered", [])[:3]):
            qs.append({"qid": f"{a['id']}-n{i}", "question": q, "source": a["title"], "category": a.get("category", "")})
    qs = [q for q in qs if q["question"]]
    rnd.shuffle(qs)
    with open(out, "w") as w:
        for q in qs[:count]:
            w.write(json.dumps(q) + "\n")


def cmd_searched(sfile, out):
    """The search's top hits as "search" pairs, without the fixture's pages."""
    n = 0
    with open(out, "w") as w:
        for s in load(sfile):
            hit = s.get("hit")
            if not hit or s.get("hit_is_fixture"):
                continue
            w.write(json.dumps({"id": s["qid"] + "-s", "title": hit["title"], "extract": hit["extract"], "source": s["source"],
                                "category": s["category"], "question": s["question"], "kind": "search", "same_article": hit["title"] == s["source"]}) + "\n")
            n += 1
    print(f"{n} searched pairs", file=sys.stderr)


def cmd_judge_in(files, out, own_every=6):
    """What the judge must see: every nearmiss and search pair, and one own pair in own_every (a check on the teacher).
    Round 2 picks its own pairs for the judge in talker_round2.cmd_pairs."""
    n = 0
    with open(out, "w") as w:
        for f in files:
            for r in load(f):
                if r["kind"] in ("nearmiss", "search") or (r["kind"] == "own" and zlib.crc32(r["id"].encode()) % own_every == 0):
                    w.write(json.dumps(r) + "\n")
                    n += 1
    print(f"{n} pairs for the judge", file=sys.stderr)


def cmd_assemble(files, out):
    """Each pair's label from its kind and the judge's verdict, and its candidate answers: the rows for llmeval
    --check-lookups. Round 2's counterpart: talker_round2.cmd_assemble, which imports recase and vague from here."""
    stats = {}
    rows = []
    pairs = {}
    for f in files:  # a judged pair replaces the same pair unjudged
        for r in load(f):
            if "judge" in r or r["id"] not in pairs:
                pairs[r["id"]] = r
    for r in pairs.values():
        kind, judge = r["kind"], r.get("judge")
        if kind == "own":
            # Unjudged: the teacher wrote the question from this text; LookupGuard still checks the answer.
            label = None if judge is False else "answer"
            cands = [r["teacher_answer"], r.get("judge_answer", "")]
        elif kind == "nearmiss":
            label = "decline" if judge is False else None
            cands = []
        elif kind == "other":
            # Another category's article: unjudged it declines; a judge that finds an answer drops it.
            label = None if judge else "decline"
            cands = []
        else:  # search: the judge decides
            label = "answer" if judge else "decline"
            cands = [r.get("judge_answer", "")]
        key = f"{kind} -> {label or 'dropped (judge disagrees)'}"
        stats[key] = stats.get(key, 0) + 1
        if label is None:
            continue
        cands = [recase(c, r["title"], r["extract"]) for c in cands if c and not vague(c)] if label == "answer" else ["The article doesn't say."]
        if not cands:
            continue
        rows.append({"id": r["id"], "question": r["question"], "title": r["title"], "extract": r["extract"],
                     "candidates": cands, "meta": {"label": label, "kind": kind, "source": r["source"]}})
    with open(out, "w") as w:
        for r in rows:
            w.write(json.dumps(r) + "\n")
    print(json.dumps(stats, indent=1, sort_keys=True), file=sys.stderr)


if __name__ == "__main__":
    a = sys.argv[1:]

    def opt(name, default):
        return type(default)(a[a.index(name) + 1]) if name in a else default

    if a[0] == "pairs":
        cmd_pairs(a[1], a[2], opt("--random-share", 0.35), opt("--seed", 1))
    elif a[0] == "to-search":
        cmd_to_search(a[1], a[2], opt("--count", 500))
    elif a[0] == "searched":
        cmd_searched(a[1], a[2])
    elif a[0] == "judge-in":
        cmd_judge_in(a[1:-1], a[-1])
    elif a[0] == "assemble":
        cmd_assemble(a[1:-1], a[-1])
    else:
        sys.exit(__doc__)
