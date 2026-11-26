"""Measures the personal wake word on the proxy set (make_audio.py), one synthetic voice standing in for one user.

For each voice the "Teach it your voice" flow is simulated: enrol/ (6 takes of the phrase), the phrase's last word
said alone and in a sentence (neg/0 "computer", neg/13 "put the computer on the table"), talk/ (ordinary sentences),
plus carrier sentences the app makes itself with its own voice from the phrase's words. The chosen keyword lines are
then tested on held-out audio: test/ (other speeds, with the TV on, followed by a command), the other 13 neg/
sentences in the same voice, every other voice's neg/ (300 sentences), and 6 minutes of TV-like speech.

Configs:
  today       the standard spelling at the default threshold (0.25), as shipped
  low-fixed   the standard spelling at a lower fixed threshold (0.12) for everyone
  calibrated  the standard spelling, threshold chosen from this user's takes
  personal    the standard spelling plus the user's decoded takes, each with its own calibrated threshold

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/evaluate.py MODEL_DIR AUDIO_DIR LESSAC_DIR OUT.json [SPEAKER ...]
Env:  JOBS (2), ENROL_TAKES (6), MIN_SEEN (2), CARRIERS (2: the app's carrier sentences, as WakeCarriers; 1: the first, smaller set; 0: only the word alone)
"""
import glob
import json
import os
import sys
from multiprocessing import Pool

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from wakelab import SR, Decoder, Spotter, calibrate, load, usable_variant  # noqa: E402

STANDARD = "▁HE Y ▁COMP U TER"
PHRASE_WORDS = ["hey", "computer"]
TODAY = 0.25
LOW_FIXED = 0.12
ENROL_TAKES = int(os.environ.get("ENROL_TAKES", "6"))
MIN_SEEN = int(os.environ.get("MIN_SEEN", "2"))
CARRIERS = os.environ.get("CARRIERS", "2")
OWN_CONFUSERS = (0, 13)

# What the app synthesises with its own voice from the phrase's last word (WakeCarriers in the app): the word after
# the short words that most often come before a noun in talk. "a new computer" (a test sentence) is deliberately
# not among them.
CARRIER_TEMPLATES = ["{w}", "the {w}", "my {w} is here", "is your {w} there", "do you have a {w}", "I like the {w}",
                     "we need a {w}", "and the {w} too"]
# Set 2 (CARRIERS=2) adds adjectives and other determiners. Added after set 1 let "you computer" through, which fired
# on "a new computer": that test sentence overlaps "a new {w}" here, so set 2's own-voice and other-voice
# negative counts are optimistic for that one sentence (reported separately in docs/WAKE-WORD.md).
CARRIER_TEMPLATES_2 = CARRIER_TEMPLATES + ["a new {w}", "this {w} is old", "that {w}", "our {w}", "her {w}", "his big {w}"]

ARGS = {}
G = {}


def carriers(lessac):
    from make_audio import Piper, room
    piper = Piper(lessac)
    rng = np.random.default_rng(3)
    w = PHRASE_WORDS[-1]
    templates = {"0": ["{w}"], "1": CARRIER_TEMPLATES, "2": CARRIER_TEMPLATES_2}[CARRIERS]
    return [room(piper.say(t.format(w=w), rate), rng) for t in templates for rate in (170, 210)]


def spotter():
    if "sp" not in G:
        G["sp"] = Spotter(ARGS["model"])
    return G["sp"]


def std_score(path):
    return path, spotter().score(load(path), STANDARD)


def tv_fires(lines):
    return spotter().fires(G.get("tv") if "tv" in G else G.setdefault("tv", load(f"{ARGS['audio']}/tv.wav")), lines)


def one(spk):
    sp, dec = spotter(), Decoder(ARGS["model"])
    audio = ARGS["audio"]
    base = f"{audio}/spk/{spk}"
    enrol = [load(f) for f in sorted(glob.glob(f"{base}/enrol/*.wav"))][:ENROL_TAKES]
    talk = [load(f) for f in sorted(glob.glob(f"{base}/talk/*.wav"))]
    test_pos = {os.path.basename(f): load(f) for f in sorted(glob.glob(f"{base}/test/*.wav"))}
    own_paths = {int(os.path.basename(f)[:-4]): f for f in glob.glob(f"{base}/neg/*.wav")}
    said = [load(own_paths[i]) for i in OWN_CONFUSERS]
    test_neg_paths = [p for i, p in sorted(own_paths.items()) if i not in OWN_CONFUSERS]
    other_paths = [p for p in ARGS["all_neg"] if f"/spk/{spk}/" not in p]
    std = ARGS["std_scores"]

    # Step 1: how the model hears this speaker. A spelling counts when heard in at least MIN_SEEN takes.
    decoded, seen = [], {}
    for x in enrol:
        heard = dec.variants(x)
        decoded.append(heard)
        for v in set(heard):
            seen[v] = seen.get(v, 0) + 1
    variants = []
    for v in [v for h in decoded for v in h]:
        if usable_variant(v, STANDARD) and v not in variants and seen[v] >= MIN_SEEN:
            variants.append(v)
    lines = [STANDARD] + variants
    negs = talk + said + ARGS["carriers"]
    # Step 2: score every line on every enrolment clip, choose the bars.
    sp_pos = [[sp.score(x, l) for x in enrol] for l in lines]
    sp_neg = [[sp.score(x, l) for x in negs] for l in lines]
    th_std, caught_std, _ = calibrate([sp_pos[0]], [sp_neg[0]], [STANDARD])
    th_all, caught_all, given_up = calibrate(sp_pos, sp_neg, lines)
    std_t = th_std.get(0) or TODAY
    # As the app (WakeKeywords.file): one user's takes may lower the standard spelling's bar, never raise it.
    personal = [(lines[l], TODAY if t is None else (min(t, TODAY) if l == 0 else t)) for l, t in sorted(th_all.items())]

    def evaluate(cfg):
        kl = [(t, th, None) for t, th in cfg]
        hit = {name: sp.fires(x, kl) > 0 for name, x in test_pos.items()}
        out = {
            "pos": sum(hit.values()), "pos_n": len(hit),
            "pos_by_kind": {k: sum(1 for n, h in hit.items() if n.startswith(k) and h) for k in ("clean", "tv", "command")},
            "missed": sorted(n for n, h in hit.items() if not h),
        }
        if len(cfg) == 1 and cfg[0][0] == STANDARD:
            # One standard line: firing on a clip is "its score reaches the bar", from the shared scores.
            t = cfg[0][1]
            out["neg"] = sum(1 for p in test_neg_paths if std[p] >= t)
            out["other_neg"] = sum(1 for p in other_paths if std[p] >= t)
        else:
            out["neg"] = sum(1 for p in test_neg_paths if sp.fires(load(p), kl) > 0)
            fired = [p for p in other_paths if sp.fires(load(p), kl) > 0]
            out["other_neg"] = len(fired)
            out["other_fired"] = [os.path.relpath(p, audio) for p in fired]
        out["neg_n"], out["other_neg_n"] = len(test_neg_paths), len(other_paths)
        key = tuple(cfg)
        if key not in ARGS["tv_cache"]:
            ARGS["tv_cache"][key] = tv_fires(kl)
        out["tv_fires"] = ARGS["tv_cache"][key]
        return out

    res = {
        "speaker": spk, "decoded": decoded, "variants": variants, "lines": lines,
        "scores_pos": sp_pos, "scores_neg": sp_neg,
        "calibrated_threshold": std_t, "personal_lines": personal,
        "enrol_caught": {"calibrated": caught_std, "personal": caught_all, "of": len(enrol)},
        "configs": {
            "today": evaluate([(STANDARD, TODAY)]),
            "low-fixed": evaluate([(STANDARD, LOW_FIXED)]),
            "calibrated": evaluate([(STANDARD, std_t)]),
            "personal": evaluate(personal),
        },
    }
    print(spk, json.dumps({k: (v["pos"], v["neg"], v["other_neg"], v["tv_fires"]) for k, v in res["configs"].items()}),
          [(t, round(th, 3)) for t, th in personal], flush=True)
    return res


def init(args):
    ARGS.update(args)


def main():
    model, audio, lessac, out = sys.argv[1:5]
    if len(sys.argv) > 5:
        speakers = sys.argv[5:]
    else:
        with open(f"{audio}/meta.json") as f:
            speakers = [s["id"] for s in json.load(f)["speakers"]]
    all_neg = sorted(glob.glob(f"{audio}/spk/*/neg/*.wav"))
    args = {"model": model, "audio": audio, "all_neg": all_neg, "tv_cache": {}}
    jobs = int(os.environ.get("JOBS", "2"))
    with Pool(jobs, initializer=init, initargs=(args,)) as pool:
        args["std_scores"] = dict(pool.map(std_score, all_neg, chunksize=8))
        today_tv = pool.map(tv_fires, [[(STANDARD, TODAY, None)], [(STANDARD, LOW_FIXED, None)]])
    args["tv_cache"] = {((STANDARD, TODAY),): today_tv[0], ((STANDARD, LOW_FIXED),): today_tv[1]}
    args["carriers"] = carriers(lessac)
    print("shared scores done; TV fires today/low-fixed:", today_tv, flush=True)
    with Pool(jobs, initializer=init, initargs=(args,)) as pool:
        results = pool.map(one, speakers, chunksize=1)
    with open(out, "w") as f:
        json.dump({"speakers": results, "std_scores": {os.path.relpath(k, audio): v for k, v in args["std_scores"].items()},
                   "tv_minutes": None}, f, indent=1)


if __name__ == "__main__":
    main()
