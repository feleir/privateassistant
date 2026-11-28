#!/usr/bin/env python3
"""Scores talker answers checked by `llmeval --check-lookups` (docs/TALKER.md, the bars for lookups).

  python3 -I finetune/talker_score.py fixture CHECKED.jsonl      # the 40-question Wikipedia fixture, per run and per question
  python3 -I finetune/talker_score.py dev CHECKED.jsonl          # a generated dev split with known labels
  python3 -I finetune/talker_score.py replies CHECKED.jsonl      # reply cases (llmeval --check-replies), pass rate per category
  python3 -I finetune/talker_score.py replay BEFORE.md [AFTER.md] # LookupReplayTest reports: right answers, gained and lost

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
    variants = [r["cleaned"][0] for r in rows if r["verdicts"][0] != "decline" and DECLINE_VARIANT.search(r["cleaned"][0])]
    print(f"decline variants (not the exact sentence): {len(variants)} of {len(rows)}" + "".join(f"\n   {v}" for v in variants))
    out_tokens = sorted(int(r["meta"]["predicted_n"]) for r in rows if r["meta"].get("predicted_n") not in (None, "None"))
    if out_tokens:
        print(f"answer tokens median {out_tokens[len(out_tokens) // 2]}, p90 {out_tokens[len(out_tokens) * 9 // 10]}")


# A decline worded otherwise than "The article doesn't say." ("The text doesn't mention…", "It doesn't say"):
# LookupGuard checks it as an answer. Counted here for the report only; the guard has no phrase list.
DECLINE_VARIANT = re.compile(r"(?i)\b(doesn't|does not|don't|do not|didn't|isn't|is not|aren't|not|no)\b[^.]{0,30}?"
                             r"\b(say|says|said|mention|mentions|mentioned|specify|specifies|specified|state|states|stated|provide|"
                             r"provides|information|answer|given|include|includes|cover|covers)\b")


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
        if v != "decline" and DECLINE_VARIANT.search(r["cleaned"][0]):
            c[f"decline variant ({'spoken' if v == 'pass' else 'guard fallback'})"] += 1
            print(f"   variant [{v}] {r['cleaned'][0]}")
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


# The replay's 42 questions (llmeval/tools/general-questions-wikipedia-top3.json): what a right answer holds, from each
# question's key. x01 ("how can I buy an egg") has no right answer.
REPLAY_KEYS = {
    "c01": r"\b(6|9|10|11|12|six|nine|ten|eleven|twelve)\b[^.]*minute", "c02": r"\b(8|9|10|11|12|eight|nine|ten|eleven|twelve)\b[^.]*minute",
    "c03": r"\b(74|165)\b", "c04": r"\b(40|45|50|forty|fifty)\b[^.]*minute", "c05": r"simmer|\b(15|20)\b[^.]*minute",
    "c06": r"\bmonth", "c07": r"banana|applesauce|flax|yogh?urt|aquafaba", "c08": r"\b(45|60|hour)\b",
    "c09": r"\b(3|4|5|6|three|four|five|six)\b[^.]*minute", "c10": r"\b(3|4|three|four)\b[^.]*days?", "c11": r"\bacid",
    "c12": r"\b(55|57|130|135)\b|warm red|red cent", "d01": r"\bfry|frying|fried|\bfat\b|\boil\b", "d02": r"savou?ry|taste",
    "d03": r"\bfirm|\bbite\b", "d04": r"flour|\bfat\b", "d05": r"boil|scald", "d06": r"protein", "f01": r"\blima\b",
    "f02": r"\bcanberra\b", "f03": r"\b366\b", "f04": r"\b(100|212)\b", "f05": r"shakespeare", "f06": r"\b(38[0-9]|23[89])[, ]?\d{3}\b|\b38[45],000",
    "f07": r"pacific", "f08": r"\beight\b|\b8\b", "f09": r"everest", "f10": r"\bseven\b|\b7\b", "f11": r"portuguese",
    "f12": r"rayleigh|scatter", "v01": r"\b1[1-3]\d\b", "v02": r"\b16\b|sixteen", "v03": r"\b35[06]\b", "v04": r"\b16\b|sixteen",
    "v05": r"\b3\b|\bthree\b", "v06": r"\b2[45]0\b", "v07": r"\b28\b", "v08": r"\b17[5-7]\b|\b180\b", "v09": r"\b16(\.1)?\b|sixteen",
    "v10": r"\b4(\.2)?\b|\bfour\b", "x02": r"cervantes",
}


def replay_cells(path):
    """lookup-replay.md (LookupReplayTest) -> {(id, run): (title, spoken)} for the "ranked" column, what the app does."""
    out = {}
    for line in open(path):
        if not line.startswith("| ") or line.startswith("| id ") or line.startswith("|---"):
            continue
        cells = [c.strip() for c in line.strip().strip("|").split(" | ")]
        if len(cells) < 5:
            continue
        rid, run, ranked = cells[0], cells[2], re.sub(r" \(\d+ req\)$", "", cells[4])
        title, _, spoken = ranked.partition(": ") if ranked != "–" else ("", "", "")
        out[(rid, run)] = (title, spoken)
    return out


def replay(paths):
    """One report: right answers and other text spoken, per run. Two reports (before, after): also what was gained and
    lost, per question and run."""
    reports = [replay_cells(p) for p in paths]
    for p, cells in zip(paths, reports):
        runs = sorted({r for _, r in cells})
        right = sum(1 for (i, r), (t, s) in cells.items() if i in REPLAY_KEYS and re.search(REPLAY_KEYS[i], s.lower()))
        spoken = sum(1 for (t, s) in cells.values() if s)
        print(f"{p}: right {right / len(runs):.1f} of {len(cells) // len(runs)} (mean of {len(runs)} runs); "
              f"other text spoken {(spoken - right) / len(runs):.1f}")
    if len(reports) == 2:
        a, b = reports
        def ok(c, k):
            return k[0] in REPLAY_KEYS and re.search(REPLAY_KEYS[k[0]], c.get(k, ("", ""))[1].lower()) is not None
        keys = sorted(set(a) | set(b))
        gained = [k for k in keys if ok(b, k) and not ok(a, k)]
        lost = [k for k in keys if ok(a, k) and not ok(b, k)]
        print(f"gained {len(gained)}, lost {len(lost)} (question x run)")
        for name, ks in (("gained", gained), ("lost", lost)):
            for k in ks:
                print(f"  {name} {k[0]}#{k[1]}: before [{a.get(k, ('', ''))[0]}] {a.get(k, ('', ''))[1]} -> after [{b.get(k, ('', ''))[0]}] {b.get(k, ('', ''))[1]}")
        print("changed, neither right:")
        for k in keys:
            if not ok(a, k) and not ok(b, k) and a.get(k, ("", ""))[1] != b.get(k, ("", ""))[1]:
                print(f"  {k[0]}#{k[1]}: [{a.get(k, ('', ''))[0]}] {a.get(k, ('', ''))[1] or '–'} -> [{b.get(k, ('', ''))[0]}] {b.get(k, ('', ''))[1] or '–'}")


if __name__ == "__main__":
    if sys.argv[1] == "replay":
        replay(sys.argv[2:])
    else:
        {"fixture": fixture, "dev": dev, "replies": replies}[sys.argv[1]](sys.argv[2])
