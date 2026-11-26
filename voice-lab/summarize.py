"""Turns evaluate.py's JSON into the tables in docs/WAKE-WORD.md.

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/summarize.py RESULT.json AUDIO_DIR
"""
import json
import sys

res = json.load(open(sys.argv[1]))
meta = {s["id"]: s for s in json.load(open(f"{sys.argv[2]}/meta.json"))["speakers"]}
speakers = res["speakers"]
configs = ["today", "low-fixed", "calibrated", "personal"]


def native(s):
    return meta[s["speaker"]]["accent"].startswith("en") and meta[s["speaker"]]["accent"] != "en-IN"


groups = [("accented (16 voices)", [s for s in speakers if not native(s)]), ("native English (4)", [s for s in speakers if native(s)])]
print("| Config | " + " | ".join(f"Caught, {g}" for g, _ in groups) + " | with TV at 10 dB | phrase + command | False wakes, own voice | False wakes, other voices | TV fires (6 min) |")
print("|---|" + "---|" * 6)
for c in configs:
    cells = []
    for _, ss in groups:
        p = sum(s["configs"][c]["pos"] for s in ss)
        n = sum(s["configs"][c]["pos_n"] for s in ss)
        cells.append(f"{p}/{n} ({100 * p / n:.0f} %)")
    tvp = sum(s["configs"][c]["pos_by_kind"]["tv"] for s in speakers)
    cmd = sum(s["configs"][c]["pos_by_kind"]["command"] for s in speakers)
    tvn = 6 * len(speakers)
    cmn = 3 * len(speakers)
    own = sum(s["configs"][c]["neg"] for s in speakers)
    own_n = sum(s["configs"][c]["neg_n"] for s in speakers)
    oth = sum(s["configs"][c]["other_neg"] for s in speakers)
    oth_n = sum(s["configs"][c]["other_neg_n"] for s in speakers)
    tv = sum(s["configs"][c]["tv_fires"] for s in speakers)
    print(f"| {c} | " + " | ".join(cells) + f" | {tvp}/{tvn} | {cmd}/{cmn} | {own}/{own_n} | {oth}/{oth_n} ({100 * oth / oth_n:.1f} %) | {tv} in {len(speakers)} runs |")

print()
print("| Voice | Accent | today | calibrated | personal | personal: own / others' false wakes, TV | Spellings added |")
print("|---|---|---|---|---|---|---|")
for s in speakers:
    c = s["configs"]
    added = [t for t, _ in s["personal_lines"] if t != "▁HE Y ▁COMP U TER"]
    print(f"| {s['speaker']} | {meta[s['speaker']]['accent']} | {c['today']['pos']}/15 | {c['calibrated']['pos']}/15 | {c['personal']['pos']}/15 | "
          f"{c['personal']['neg']} / {c['personal']['other_neg']}, {c['personal']['tv_fires']} | {', '.join('`' + a + '`' for a in added) or '–'} |")
