#!/usr/bin/env python3
"""Builds the talker's training rows (docs/TALKER.md, "The fine-tune") from checked teacher candidates.

Every row is the exact text the app's llama.cpp engine gives Qwen3-0.6B (ChatFormat.CHATML_NO_THINK: system turn,
user turn, an empty think block) and the answer it should write, ending with <|im_end|>:
- replies: ModelReplyWriter.SYSTEM_PROMPT and ModelReplyWriter.render(input), as written by llmeval --reply-data;
  the target is a teacher candidate that ReplyGuard passes (llmeval --check-replies) and the checks below;
- acknowledgements ("thanks"): the same prompt with no results, answered "You're welcome." or the like;
- lookups: ModelLookupAnswerer.INSTRUCTIONS and request(question, article); the target is a grounded answer that
  LookupGuard passes (llmeval --check-lookups) and the judge agrees the text answers, or exactly
  "The article doesn't say." when the text does not answer (the judge agrees).

  python3 -I finetune/talker_data.py replies   CHECKED.jsonl OUT.jsonl [--acks N] [--seed 1]
  python3 -I finetune/talker_data.py lookups   CHECKED.jsonl OUT.jsonl DEV_OUT.jsonl [--dev-share 0.1] [--max-other 400] [--seed 1]
                                               [--caps "answer own 700,decline nearmiss 400"]   # round 2: rows per label and kind
  python3 -I finetune/talker_data.py ack-cases OUT.jsonl                      # acknowledgement inputs for --check-replies
  python3 -I finetune/talker_data.py merge OUT.jsonl IN.jsonl ...             # shuffle into one training file

The instruction texts are read from the Kotlin sources, so they cannot drift from the app's.
"""
import json
import os
import random
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..")
DECLINE = "The article doesn't say."


def kotlin_reply_prompt():
    src = open(os.path.join(ROOT, "assistant/src/main/kotlin/dev/privateassistant/assistant/ReplyWriter.kt")).read()
    body = src.split('val SYSTEM_PROMPT: String = """', 1)[1].split('""".trimIndent()', 1)[0]
    lines = body.split("\n")
    lines = lines[1:-1] if not lines[0].strip() else lines
    indent = min(len(l) - len(l.lstrip()) for l in lines if l.strip())
    return "\n".join(l[indent:] if l.strip() else "" for l in lines).strip("\n")


def kotlin_lookup_prompt():
    src = open(os.path.join(ROOT, "assistant/src/main/kotlin/dev/privateassistant/assistant/LookupAnswers.kt")).read()
    expr = src.split("const val INSTRUCTIONS = ", 1)[1].split("\n\n", 1)[0]
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', expr)
    text = "".join(parts).replace('\\"', '"')
    return text.replace("$DECLINE", DECLINE)


REPLY_SYSTEM = kotlin_reply_prompt()
LOOKUP_SYSTEM = kotlin_lookup_prompt()


def chatml(system, user):
    """ChatFormat.CHATML_NO_THINK.prefix(system) + user + userClose."""
    return f"<|im_start|>system\n{system.strip()}<|im_end|>\n<|im_start|>user\n{user}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"


def row(kind, system, user, answer, **meta):
    return {"kind": kind, "prompt": chatml(system, user), "target": answer.strip() + "<|im_end|>", **meta}


def norm(s):
    return re.sub(r"[^a-z0-9]", "", s.lower())


# Phrasings the guard allows but a voice reply should not have: filler the results never gave.
FILLER = re.compile(r"\b(successfully|let me know|for you|anything else|happy to|hope|enjoy|great choice|no worries|right away)\b|[!]{2,}|[\U0001F300-\U0001FAFF]", re.I)


def source_text(case):
    return " ".join([case["request"]] + [s["message"] for s in case["steps"]]).lower()


# Words a reply may use that its input need not contain: the glue of a spoken sentence.
GLUE = set("""now your been also both still currently right there here have that this they them their with into from
then just okay sure done sorry turned switched started running playing paused stopped added taken cleared cancelled
removed opened opening pressed dimmed brightened reach find couldn't can't isn't aren't wasn't don't doesn't didn't
there's that's you've you're it's we've i've i'll you'll anything nothing everything which what when where should
would will shall could alarms alarm timer timers reminder reminders list lists lights light lamp lamps scene routine
television volume percent minutes minute hours hour seconds second degrees today tomorrow tonight""".split())


def invented_words(case, text):
    """Content words (4+ letters) in the reply that are not in the input, comparing the first five letters, as
    LookupGuard does: a teacher's "the routine is ready" for "Good morning has no steps yet"."""
    src = re.findall(r"[a-z0-9']+", source_text(case) + " " + " ".join(f"{k} {v}" for s in case["steps"] for k, v in s["args"].items()).lower())
    pre = {w[:5] for w in src}
    out = []
    for w in re.findall(r"[a-z0-9']+", text.lower()):
        if len(w) < 4 or w in GLUE or w[:5] in pre or w.rstrip("s")[:5] in pre:
            continue
        out.append(w)
    return out


def acceptable(case, text):
    if FILLER.search(text):
        return False
    if invented_words(case, text):
        return False
    src = source_text(case)
    # A reason, an apology for nothing, or a "please" only when the input has one.
    for w in ("because", "since", "please", "unfortunately"):
        if re.search(rf"\b{w}\b", text.lower()) and w not in src and not (w == "unfortunately" and any(not s["ok"] for s in case["steps"])):
            return False
    return True


VERB = re.compile(r"\b(is|are|was|were|has|have|had|will|can|could|couldn't|can't|isn't|aren't|don't|doesn't|didn't|wasn't|"
                  r"set|added|taken|cleared|cancelled|turned|started|opened|opening|paused|playing|stopped|pressed|dimmed|"
                  r"brightened|reach|find|see|remind|should|left|running|shows?|showing)\b|'(s|re|ve|ll|m)\b", re.I)


def style(text):
    sentences = [x for x in re.split(r"(?<=[.!?])\s+", text.strip()) if x]
    score = sum(1 for x in sentences if VERB.search(x)) / max(1, len(sentences))
    if re.search(r"[\"'‘’“”](?=\w)|(?<=\w)[\"“”‘]", text.replace("'s", "").replace("'re", "").replace("'ve", "").replace("'ll", "").replace("'m", "").replace("n't", "")):
        score -= 1
    if re.match(r"(?i)(can't|couldn't|won't)\b", text.strip()):
        score -= 1
    return score


def cmd_replies(checked, out, acks_file=None, seed=1):
    rnd = random.Random(seed)
    rows, stats = [], {"cases": 0, "kept": 0, "reworded": 0, "template": 0, "dropped": 0}
    for line in open(checked):
        c = json.loads(line)
        stats["cases"] += 1
        # An acknowledgement has no results: its reply is one of ACK_REPLIES, so only the guard applies.
        ok = [s for s, p in zip(c["spoken"], c["problems"]) if not p and (not c["steps"] or acceptable(c, s))]
        ok = list(dict.fromkeys(ok))
        reworded = [s for s in ok if norm(s) != norm(c["template"])]
        if reworded:
            # Spoken sentences rather than the teacher's telegraphic ones ("Gym off."): prefer a candidate whose every
            # sentence has a verb, with no quotes and no subjectless "Can't…"; then any at random.
            best = max(style(s) for s in reworded)
            pick = rnd.choice([s for s in reworded if style(s) == best])
            stats["reworded"] += 1
        elif ok:
            pick = ok[0]
            stats["template"] += 1
        else:
            stats["dropped"] += 1
            continue
        stats["kept"] += 1
        user = c["prompt"]
        rows.append(row("reply", REPLY_SYSTEM, user, pick, id=c["id"], category=c["category"] if c["steps"] else "ack"))
    with open(out, "w") as w:
        for r in rows:
            w.write(json.dumps(r) + "\n")
    cats = {}
    for r in rows:
        cats[r["category"]] = cats.get(r["category"], 0) + 1
    print(json.dumps(dict(stats, by_category=cats)), file=sys.stderr)


ACKS = [
    "thanks", "thank you", "cheers", "great, thanks", "thanks a lot", "thank you so much", "perfect, thank you", "brilliant, thanks",
    "lovely, cheers", "thanks mate", "many thanks", "nice one, thanks", "that's great, thank you", "awesome, thanks", "ta",
    "cheers mate", "thanks very much", "thank you very much", "ok thanks", "okay, thank you", "great thanks", "super, thanks",
    "thanks for that", "thank you for that", "much appreciated", "cheers, that's great", "fab, thanks", "thanks love", "wonderful, thank you",
    "good, thanks", "that's perfect, thanks", "thanks, that's all", "cool, thanks", "excellent, thank you", "right, thanks",
]
ACK_REPLIES = ["You're welcome."] * 7 + ["You're very welcome."] * 2 + ["You're welcome, any time."]  # "No problem." fails ReplyGuard (a "no" with nothing failed)


def cmd_ack_cases(out, n=240, seed=3):
    """Inputs for --check-replies: an acknowledgement with no results, each with every candidate reply."""
    rnd = random.Random(seed)
    with open(out, "w") as w:
        for i in range(n):
            a = rnd.choice(ACKS)
            a = a.capitalize() if rnd.random() < 0.3 else a
            a = a + rnd.choice(["", "", "", "!", "."])
            prompt = f"Request: {a}\nResults:\nReply:"
            cands = [rnd.choice(ACK_REPLIES)] + [r for r in dict.fromkeys(ACK_REPLIES)]
            w.write(json.dumps({"id": f"ack{i:04d}", "category": "ack", "request": a, "steps": [], "names": [], "prompt": prompt, "candidates": cands[:1]}) + "\n")


def question_form(q, rnd):
    """The app strips the final ? . ! (GeneralQuestions.answer); the benchmark and typed requests keep it."""
    q = q.strip()
    if rnd.random() < 0.8:
        q = q.rstrip("?.!").strip()
    if rnd.random() < 0.15:
        q = q[0].upper() + q[1:]
    return q


STOP = set("a an the of in on at to for is are was were be by and or what whats how do does did i you can should which who where when why it its s".split())
META_TALK = re.compile(r"(?i)\b(the article|the text|the summary|the passage)\b|\b(doesn't|does not|isn't|is not|not)\b[^.]{0,30}?"
                       r"\b(say|says|mention\w*|specif\w*|state[sd]?|provide[sd]?|information)\b")


def cmd_lookups(checked, out, dev_out, dev_share=0.1, seed=1, max_other=400, caps=()):
    """CHECKED rows: {"id","question","title","extract","candidates":[answer],"verdicts","meta":{"kind","label","judge"...}}
    meta.label is "answer" or "decline"; for an answer the candidate must pass LookupGuard."""
    rnd = random.Random(seed)
    items = [json.loads(l) for l in open(checked)]
    titles = sorted({i["meta"].get("source", i["title"]) for i in items})
    rnd.shuffle(titles)
    dev_titles = set(titles[: int(len(titles) * dev_share)])
    train, dev, stats = [], [], {}
    from talker_teacher import shorten  # noqa: E402

    # The fixture's questions stay held out even when another article answers them ("capital of Peru" from Peru).
    fixture_q = [set(re.findall(r"[a-z]+", q["q"].lower())) - STOP for q in json.load(open(os.path.join(ROOT, "llmeval/tools/general-questions-wikipedia.json")))]

    def like_fixture(q):
        w = set(re.findall(r"[a-z]+", q.lower())) - STOP
        return any(w and f and len(w & f) / len(w | f) >= 0.6 for f in fixture_q)

    for it in items:
        m = it["meta"]
        label = m["label"]
        if like_fixture(it["question"]):
            stats["dropped: like a fixture question"] = stats.get("dropped: like a fixture question", 0) + 1
            continue
        if label == "answer":
            passing = [c for c, v in zip(it["cleaned"], it["verdicts"]) if v == "pass"]
            # An answer about the text rather than from it ("The text doesn't mention…") is a decline in other words:
            # never a target. Every decline target is exactly DECLINE, the one sentence LookupGuard takes as a decline.
            passing = [c for c in passing if not META_TALK.search(c)]
            if not passing:
                stats["answer dropped (guard)"] = stats.get("answer dropped (guard)", 0) + 1
                continue
            # A whole sentence rather than a bare "1992." where the teacher and the judge offer both.
            answer = next((c for c in passing if len(c.split()) >= 5), passing[0])
        else:
            answer = DECLINE
        q = question_form(it["question"], rnd)
        text = shorten(it["extract"]) if it["extract"] else "(no article found)"
        r = row("lookup", LOOKUP_SYSTEM, f"Question: {q}\nText: {text}", answer, id=it["id"], label=label, source=m.get("kind"), title=it["title"])
        # Round 2's rows carry their split (talker_round2.py: round 1's dev titles, and one new subject in ten).
        is_dev = m["split"] == "dev" if "split" in m else m.get("source", it["title"]) in dev_titles
        (dev if is_dev else train).append(r)
        key = f"{'dev' if is_dev else 'train'} {label} {m.get('kind')}"
        stats[key] = stats.get(key, 0) + 1
    # Another category's article is the easiest decline; keep at most max_other of them so that declines of the same
    # subject (nearmiss) and of a search's own hit carry the weight.
    others = [r for r in train if r["source"] == "other"]
    rnd.shuffle(others)
    drop = {id(r) for r in others[max_other:]}
    train = [r for r in train if id(r) not in drop]
    stats["train decline other, after the cap"] = len(others[:max_other])
    # Round 2: at most N training rows of a label and kind ("answer own 700"), sampled, so the set stays balanced.
    for label, kind, n in caps:
        group = [r for r in train if r["label"] == label and r["source"] == kind]
        rnd.shuffle(group)
        drop = {id(r) for r in group[n:]}
        train = [r for r in train if id(r) not in drop]
        stats[f"train {label} {kind}, after the cap"] = min(n, len(group))
    for path, rows in ((out, train), (dev_out, dev)):
        with open(path, "w") as w:
            for r in rows:
                w.write(json.dumps(r) + "\n")
    print(json.dumps(stats, indent=1, sort_keys=True), file=sys.stderr)


def cmd_merge(out, inputs, seed=1):
    rnd = random.Random(seed)
    rows = [l for f in inputs for l in open(f) if l.strip()]
    rnd.shuffle(rows)
    open(out, "w").write("".join(rows))
    print(f"{len(rows)} rows", file=sys.stderr)


if __name__ == "__main__":
    sys.path.insert(0, HERE)
    a = sys.argv[1:]

    def opt(name, default):
        return type(default)(a[a.index(name) + 1]) if name in a else default

    if a[0] == "replies":
        cmd_replies(a[1], a[2], seed=opt("--seed", 1))
    elif a[0] == "ack-cases":
        cmd_ack_cases(a[1])
    elif a[0] == "lookups":
        cmd_lookups(a[1], a[2], a[3], dev_share=opt("--dev-share", 0.1), seed=opt("--seed", 1), max_other=opt("--max-other", 400),
                    caps=[(c.split()[0], c.split()[1], int(c.split()[2])) for c in opt("--caps", "").split(",") if c.strip()])
    elif a[0] == "merge":
        cmd_merge(a[1], a[2:])
    elif a[0] == "prompts":
        print(REPLY_SYSTEM + "\n-----\n" + LOOKUP_SYSTEM)
    else:
        sys.exit(__doc__)
