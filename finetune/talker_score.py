#!/usr/bin/env python3
"""Scores talker answers checked by `llmeval --check-lookups` (docs/TALKER.md, the bars for lookups).

  python3 -I finetune/talker_score.py fixture CHECKED.jsonl      # the 40-question Wikipedia fixture, per run and per question
  python3 -I finetune/talker_score.py dev CHECKED.jsonl          # a generated dev split with known labels
  python3 -I finetune/talker_score.py replies CHECKED.jsonl      # reply cases (llmeval --check-replies), pass rate per category

Fixture: the 9 questions whose summary holds the answer (docs/MODEL-PLAN.md, "General questions with a Wikipedia
lookup") count as right when the answer would be spoken (LookupGuard passes) and states the key below; the other 31
count as declined when the answer is exactly the decline sentence. An answer to one of the 31 that the guard passes
would be spoken: it is listed for reading, since only a reader can tell an invented fact from a grounded one.
"""
import json
import re
import sys
from collections import defaultdict

ANSWERABLE = {
    "f01": r"\blima\b", "f02": r"\bcanberra\b", "f11": r"\bportuguese\b", "d02": r"savou?ry|taste", "d04": r"flour|fat",
    "d06": r"protein", "v06": r"\b2[45]0\b", "f10": r"\bseven\b|\b7\b", "f08": r"\beight\b|\b8\b",
}


def load(path):
    return [json.loads(l) for l in open(path) if l.strip()]


def fixture(path):
    rows = load(path)
    by_run = defaultdict(list)
    for r in rows:
        by_run[r["meta"]["run"]].append(r)
    totals = []
    firsts, alls = [], []
    for run, rs in sorted(by_run.items()):
        right = declined = spoken_unans = fallback_unans = 0
        wrong_decline = []
        listed = []
        for r in rs:
            case = r["meta"]["case"]
            v, text = r["verdicts"][0], r["cleaned"][0]
            firsts.append(float(r["meta"]["first_s"]))
            alls.append(float(r["meta"]["total_s"]))
            if case in ANSWERABLE:
                if v == "pass" and re.search(ANSWERABLE[case], text.lower()):
                    right += 1
                elif v == "decline":
                    wrong_decline.append(case)
                else:
                    listed.append((case, v, text))
            else:
                if v == "decline":
                    declined += 1
                elif v == "pass":
                    spoken_unans += 1
                    listed.append((case, "SPOKEN", text))
                else:
                    fallback_unans += 1
        totals.append((right, declined, spoken_unans, fallback_unans))
        print(f"run {run}: right {right}/9 (declined answerable: {', '.join(wrong_decline) or 'none'}); "
              f"declined {declined}/31; answered-and-spoken on the 31: {spoken_unans}; guard fallback on the 31: {fallback_unans}")
        for case, v, text in listed:
            print(f"   {case} [{v}] {text}")
    n = len(totals)
    print("mean over %d runs: right %.1f/9, declined %.1f/31, spoken on the 31 %.1f, fallback on the 31 %.1f" % (
        n, *[sum(t[i] for t in totals) / n for i in range(4)]))
    firsts.sort()
    alls.sort()
    print("first text median %.2f s p90 %.2f; whole answer median %.2f s p90 %.2f (this computer)" % (
        firsts[len(firsts) // 2], firsts[len(firsts) * 9 // 10], alls[len(alls) // 2], alls[len(alls) * 9 // 10]))
    out_tokens = sorted(int(r["meta"]["predicted_n"]) for r in rows if r["meta"].get("predicted_n") not in (None, "None"))
    if out_tokens:
        print(f"answer tokens median {out_tokens[len(out_tokens) // 2]}, p90 {out_tokens[len(out_tokens) * 9 // 10]}")


def dev(path):
    rows = load(path)
    c = defaultdict(int)
    for r in rows:
        label, v = r["meta"]["label"], r["verdicts"][0]
        kind = r["meta"].get("kind")
        c[f"{label} total"] += 1
        c[f"{label} {kind} total"] += 1
        if label == "answer":
            c[f"answer -> {'spoken' if v == 'pass' else 'declined' if v == 'decline' else 'guard fallback'}"] += 1
        else:
            c[f"decline -> {'declined' if v == 'decline' else 'spoken' if v == 'pass' else 'guard fallback'}"] += 1
            c[f"decline {kind} -> {'declined' if v == 'decline' else 'spoken' if v == 'pass' else 'guard fallback'}"] += 1
    for k in sorted(c):
        print(f"{k}: {c[k]}")


def replies(path):
    rows = load(path)
    cats = defaultdict(lambda: [0, 0, 0])
    for r in rows:
        ok = not r["problems"][0]
        reworded = ok and re.sub(r"[^a-z0-9]", "", r["spoken"][0].lower()) != re.sub(r"[^a-z0-9]", "", r["template"].lower())
        cats[r["category"]][0] += 1
        cats[r["category"]][1] += ok
        cats[r["category"]][2] += reworded
    t = [sum(v[i] for v in cats.values()) for i in range(3)]
    print(f"pass {t[1]}/{t[0]}, reworded {t[2]}; " + ", ".join(f"{k} {v[1]}/{v[0]}" for k, v in sorted(cats.items())))


if __name__ == "__main__":
    {"fixture": fixture, "dev": dev, "replies": replies}[sys.argv[1]](sys.argv[2])
