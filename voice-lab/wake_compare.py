"""Compares wake-word detectors on the owner's own takes (held out), synthetic accented takes and long negatives.

Steps (each reads what the earlier ones wrote under ~/.cache/privateassistant-wake/compare/):
  teach     checks the labels of the owner's clips, reproduces the app's teaching result (personal.json) and makes
            one leave-one-out profile per take: taught on the other takes, tested on that one
  run SPEC  runs the detectors named in SPEC (a JSON list, see systems()) on every trial and stream
  report    the results table (markdown) from every run so far

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/wake_compare.py teach
      ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/wake_compare.py run baseline [JOBS]
      ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/wake_compare.py report
Env:  APP_MODELS (the app's built speech models: Moonshine, Cori), OWW_DIR (trained heads, oww_train.py)
"""
import glob
import json
import math
import os
import sys
import time
import zlib
from multiprocessing import Pool

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import wake_eval as we  # noqa: E402
import wake_trials as wt  # noqa: E402

OUT = f"{we.WAKE}/compare"
OWW_DIR = os.environ.get("OWW_DIR", f"{we.WAKE}/oww")
CARRIERS = ["{w}", "the {w}", "my {w} is here", "is your {w} there", "do you have a {w}", "I like the {w}",
            "we need a {w}", "and the {w} too", "a new {w}", "this {w} is old", "that {w}", "our {w}", "her {w}",
            "his big {w}"]  # WakeCarriers in the app
TODAY = 0.25
OWW_THRESHOLDS = [float(t) for t in os.environ.get("OWW_THRESHOLDS", "0.5,0.9,0.99,0.999").split(",")]
SYNTH_STEP = int(os.environ.get("SYNTH_STEP", "3"))


# ---------------------------------------------------------------- teaching, as the app does it

def cori_carriers():
    """The carrier sentences in the tablet's own voice (Cori), at 0.9x and 1.1x, as WakeTeacher makes them."""
    import sherpa_onnx
    cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
        vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=f"{we.CORI}/en_GB-cori-medium.onnx", tokens=f"{we.CORI}/tokens.txt",
                                                   data_dir=f"{we.CORI}/espeak-ng-data"), num_threads=2))
    tts = sherpa_onnx.OfflineTts(cfg)
    from piper_synth import resample
    out = []
    for t in CARRIERS:
        for sp in (0.9, 1.1):
            a = tts.generate(t.format(w="computer"), sid=0, speed=sp)
            out.append(resample(np.asarray(a.samples, np.float32), a.sample_rate, we.SR))
    return out


def teach(spotter, decoder, takes, others):
    """WakeTraining.analyse + WakeKeywords.file at the middle of the slider: [(tokens, bar)], caught."""
    from wakelab import calibrate, usable_variant
    heard = [decoder.variants(x) for x in takes]
    seen = {}
    for h in heard:
        for v in set(h):
            seen[v] = seen.get(v, 0) + 1
    variants = []
    for v in [v for h in heard for v in h]:
        if usable_variant(v, we.STANDARD) and v not in variants and seen[v] >= 2:
            variants.append(v)
    lines = [we.STANDARD] + variants
    pos = [[spotter.score(x, l) for x in takes] for l in lines]
    neg = [[spotter.score(x, l) for x in others] for l in lines]
    th, caught, _ = calibrate(pos, neg, lines)
    if caught * 2 <= len(takes):  # not worth keeping: the app keeps the standard spelling alone
        return [(we.STANDARD, TODAY)], caught, heard
    out = []
    for l, t in sorted(th.items()):
        out.append((lines[l], TODAY if t is None else (min(t, TODAY) if l == 0 else t)))
    return out, caught, heard


def cmd_teach():
    from wakelab import Decoder, Spotter
    os.makedirs(OUT, exist_ok=True)
    sp, dec, ms = Spotter(we.KWS_MODEL), Decoder(we.KWS_MODEL), we.Moonshine()
    clips = we.owner_clips()
    relabel = we.check_labels(clips, dec, ms)
    carriers = cori_carriers()
    prompted = [c for c in clips if c["kind"] == "phrase"]
    others = [c for c in clips if c["kind"] == "other"]
    info = {"relabelled": relabel, "clips": {c["id"]: {"kind": c["kind"], "seconds": round(len(c["audio"]) / we.SR, 2),
                                                        "heard": dec.variants(c["audio"]), "moonshine": ms.text(c["audio"]),
                                                        "standard_score": sp.score(c["audio"], we.STANDARD)} for c in clips}}
    # 1. The session as the app saw it (prompted takes, every "other" clip a negative), per session folder.
    sessions = sorted({c["id"].split("/")[0] for c in clips})
    info["as_taught"] = {}
    for s in sessions:
        t = [c["audio"] for c in prompted if c["id"].startswith(s + "/")]
        o = [c["audio"] for c in others if c["id"].startswith(s + "/")]
        lines, caught, _ = teach(sp, dec, t, o + carriers)
        info["as_taught"][s] = {"lines": lines, "caught": caught, "takes": len(t)}
        print("as taught", s, lines, f"caught {caught}/{len(t)}", flush=True)
    # 2. With the labels checked: positives = prompted takes + relabelled clips; leave one positive out each time.
    pos = prompted + [c for c in others if c["id"] in relabel]
    neg = [c for c in others if c["id"] not in relabel]
    info["positives"] = [c["id"] for c in pos]
    info["negatives"] = [c["id"] for c in neg]
    lines, caught, _ = teach(sp, dec, [c["audio"] for c in pos], [c["audio"] for c in neg] + carriers)
    info["fixed_all"] = {"lines": lines, "caught": caught, "takes": len(pos)}
    print("labels checked, all takes", lines, f"caught {caught}/{len(pos)}", flush=True)
    info["loo"] = {}
    for c in pos:
        rest = [d["audio"] for d in pos if d["id"] != c["id"]]
        lines, caught, _ = teach(sp, dec, rest, [d["audio"] for d in neg] + carriers)
        info["loo"][c["id"]] = {"lines": lines, "caught": caught, "takes": len(rest)}
        print("  without", c["id"], lines, f"caught {caught}/{len(rest)}", flush=True)
    with open(f"{OUT}/teach.json", "w") as f:
        json.dump(info, f, indent=1, ensure_ascii=False)


# ---------------------------------------------------------------- detectors by name

def saved_profiles():
    """The personal.json of each session: [(tokens, bar)] as WakeKeywords.file writes it at the slider's middle."""
    out = {}
    for p in sorted(glob.glob(f"{we.OWNER}/*/personal.json")):
        prof = json.load(open(p))
        lines = []
        for l in prof["lines"]:
            if l["tokens"] == prof["standardTokens"]:
                lines.insert(0, (l["tokens"], TODAY if l["threshold"] is None else min(l["threshold"], TODAY)))
            elif l["threshold"] is not None:
                lines.append((l["tokens"], l["threshold"]))
        out[os.path.basename(os.path.dirname(p))] = lines
    return out


def systems(spec_name):
    """Detector specs: {"name", "kind", "all": spec used for negatives, "per_take": {take id: spec} (optional:
    the held-out model for that take)}."""
    teach_info = json.load(open(f"{OUT}/teach.json"))
    loo = {k: v["lines"] for k, v in teach_info["loo"].items()}
    fixed = teach_info["fixed_all"]["lines"]
    saved = list(saved_profiles().values())[-1]
    def kws(name, lines, per=None, paths=4):
        return {"name": name, "kind": "kws", "all": {"lines": lines, "paths": paths},
                "per_take": {k: {"lines": v, "paths": paths} for k, v in (per or {}).items()}}

    out = {
        "baseline": [
            kws("A0 today: standard @0.25", [(we.STANDARD, TODAY)]),
            kws("A1 saved profile (as taught)", saved),
            kws("A2 re-taught, labels checked (LOO)", fixed, loo),
        ],
        # The spotter's beam (max_active_paths, 4 in the app): the owner's path often falls out of a 4-wide beam.
        "beam": [
            kws("A4 standard @0.25, beam 16", [(we.STANDARD, TODAY)], paths=16),
            kws("A5 standard @0.25, beam 32", [(we.STANDARD, TODAY)], paths=32),
            kws("A6 re-taught (LOO), beam 16", fixed, loo, paths=16),
        ],
        # The profile on the tablet on 28 November (taught at beam 4), run at beam 16: what a stale profile would do.
        "tablet": [
            kws("T1 tablet profile at beam 16: standard @0.20 + TAKE @0.37", [(we.STANDARD, 0.20), ("▁TAKE ▁COMP U TER", 0.3717)], paths=16),
            kws("T2 standard @0.25 + TAKE @0.37, beam 16", [(we.STANDARD, TODAY), ("▁TAKE ▁COMP U TER", 0.3717)], paths=16),
        ],
        # The proposed fix for the blind slot (kws_dead_zone.py): a second look at short speech segments it missed.
        "catchup": [
            {"name": "A7 standard @0.25 + catch-up pass", "kind": "catchup",
             "all": {"lines": [(we.STANDARD, TODAY)], "paths": 4}, "per_take": {}},
            {"name": "A8 standard @0.25, beam 16 + catch-up pass", "kind": "catchup",
             "all": {"lines": [(we.STANDARD, TODAY)], "paths": 16}, "per_take": {}},
            {"name": "A9 standard @0.25, beam 32 + catch-up pass", "kind": "catchup",
             "all": {"lines": [(we.STANDARD, TODAY)], "paths": 32}, "per_take": {}},
        ],
        "twostage": [
            {"name": "B1 standard @0.10 beam 16 + Moonshine check", "kind": "two",
             "all": {"lines": [(we.STANDARD, 0.10)], "paths": 16}, "per_take": {}},
        ],
    }
    # openWakeWord heads from oww_train.py: OWW_DIR/<model>/{all.onnx, loo-<take>.onnx, meta.json}
    out["oww"] = []
    for d in sorted(glob.glob(f"{OWW_DIR}/*/meta.json")):
        meta = json.load(open(d))
        base = os.path.dirname(d)
        # The heads are very sure of themselves (the owner's takes score 1.000, "Computer. The computer is over
        # there." 0.995 with the synthetic-only head), so the bars that matter are high ones.
        for th in OWW_THRESHOLDS:
            per = {k: {"head": f"{base}/{v}", "threshold": th} for k, v in meta.get("loo", {}).items()}
            out["oww"].append({"name": f"C {meta['name']} @{th}", "kind": "oww", "all": {"head": f"{base}/all.onnx", "threshold": th},
                               "per_take": per})
    return out[spec_name] if spec_name in out else [s for v in out.values() for s in v if s["name"] in spec_name.split("|")]


G = {}


def build(kind, spec):
    key = json.dumps([kind, spec], sort_keys=True)
    if key not in G:
        if kind == "kws":
            G[key] = we.Kws([tuple(l) for l in spec["lines"]], "kws", paths=spec.get("paths", 4), boost=spec.get("boost", 1.0))
        elif kind == "two":
            if "ms" not in G:
                G["ms"] = we.Moonshine(threads=1)
            G[key] = we.TwoStage(we.Kws([tuple(l) for l in spec["lines"]], "kws", paths=spec.get("paths", 4)), G["ms"], "two")
        elif kind == "catchup":
            lines = [tuple(l) for l in spec["lines"]]
            G[key] = we.CatchUp(we.Kws(lines, "main", paths=spec.get("paths", 4)),
                                we.Kws(lines, "second", paths=spec.get("paths", 4)), "catchup")
        elif kind == "oww":
            if "feats" not in G:
                G["feats"] = we.OwwFeatures()
            G[key] = we.Oww(spec["head"], spec["threshold"], "oww", feats=G["feats"])
    return G[key]


def emb_cache(x):
    """openWakeWord embeddings are the same for every head: computed once per audio, kept on disk."""
    import hashlib
    h = hashlib.sha1(x.tobytes()).hexdigest()
    p = f"{OUT}/emb-cache/{h[:2]}/{h}.npy"
    if os.path.exists(p):
        return np.load(p)
    if "feats" not in G:
        G["feats"] = we.OwwFeatures()
    e = G["feats"].embeddings(np.concatenate([x, np.zeros(int(we.SR * 0.3), np.float32)]))
    os.makedirs(os.path.dirname(p), exist_ok=True)
    np.save(p, e)
    return e


def detect(kind, spec, x):
    """(wake times in s, the first stage's wake times for a two-stage detector else None, extra ms per check)."""
    d = build(kind, spec)
    if kind == "oww":
        e = emb_cache(x)
        if len(e) < 16:
            return [], None, 0.0
        win = np.lib.stride_tricks.sliding_window_view(e, (16, 96))[:, 0].astype(np.float32)
        p = d.head.run(None, {d.inp: win})[0].reshape(-1)
        return we.fires_from_scores(p, d.threshold, 0.68), None, 0.0
    if kind in ("two", "catchup"):
        fires = d.run(x)
        return fires, d.last_first, d.cost_ms
    return d.run(x), None, 0.0


def in_window(fires, t, late=0.0):
    return [f for f in (fires or []) if t["start"] <= f <= t["end"] + wt.POST + late]


# ---------------------------------------------------------------- work items

M = {}


def material():
    if "m" not in M:
        M["m"] = wt.Material()
    return M["m"]


def owner_sets():
    info = json.load(open(f"{OUT}/teach.json"))
    clips = {c["id"]: c["audio"] for c in we.owner_clips()}
    pos = [(i, clips[i]) for i in info["positives"]]
    neg = [clips[i] for i in info["negatives"]]
    return pos, neg


def proxy_positive_takes():
    """The earlier proxy set's held-out takes (macOS and eSpeak voices, Piper lessac): a different TTS family."""
    out = []
    for f in sorted(glob.glob(f"{we.PROXY}/spk/*/test/clean-*.wav")) + sorted(glob.glob(f"{we.PROXY}/spk/*/test/command-*.wav")):
        out.append((os.path.relpath(f, we.PROXY), f))
    return out


def synth_test(kind):
    d = f"{we.WAKE}/synth/test"
    rows = json.load(open(f"{d}.json"))
    return [(r["file"], f"{d}/{r['file']}", r) for r in rows if r["file"].startswith(kind)]


def task_positive(args):
    sys_spec, idx = args
    pos, neg = owner_sets()
    if "trials" not in M:
        M["trials"] = wt.positive_trials(pos, material(), neg)
    trials = M["trials"]
    out = []
    for i in idx:
        t = trials[i]
        spec = sys_spec["per_take"].get(t["take"], sys_spec["all"])
        fires, first, cost = detect(sys_spec["kind"], spec, t["audio"])
        # A catch-up wake comes when voice detection closes the segment, up to about 0.8 s later.
        hit, hit1 = in_window(fires, t, 0.8 if sys_spec["kind"] == "catchup" else 0.0), in_window(first, t)
        out.append({"take": t["take"], "cond": t["cond"], "v": t["v"], "hit": bool(hit),
                    "latency": (hit[0] - t["end"]) if hit else None, "cost_ms": cost,
                    "hit_first": bool(hit1), "latency_first": (hit1[0] - t["end"]) if hit1 else None})
    return out


def task_clips(args):
    """Short clips: positives (hit when it wakes at all) or negatives (a false wake when it does)."""
    sys_spec, items, label = args
    out = []
    for cid, path, extra in items:
        x = we.load(path)
        a = wt.clip_trial(x, seed=zlib.crc32(cid.encode()))
        fires, first, cost = detect(sys_spec["kind"], sys_spec["all"], a)
        out.append({"id": cid, "fired": bool(fires), "fired_first": bool(first), "label": label, "group": extra})
    return out


def task_owner_neg(args):
    """The owner's own non-phrase clips, as recorded and in each test condition."""
    sys_spec, = args
    pos, neg = owner_sets()
    trials = wt.positive_trials([(f"neg{i}", x) for i, x in enumerate(neg)], material(), [], tag="owner-neg")
    out = []
    for t in trials:
        fires, first, _ = detect(sys_spec["kind"], sys_spec["all"], t["audio"])
        out.append({"id": f"{t['take']}/{t['cond']}/{t['v']}", "fired": bool(fires), "fired_first": bool(first),
                    "cond": t["cond"]})
    return out


def task_stream(args):
    sys_spec, set_name, sid, files = args
    x = wt.stream_audio(files)
    fires, first, _ = detect(sys_spec["kind"], sys_spec["all"], x)
    return {"set": set_name, "stream": sid, "seconds": len(x) / we.SR, "fires": len(fires),
            "fires_first": None if first is None else len(first)}


def task_oww_validation(args):
    """openWakeWord's own 11 h false-positive validation set (precomputed embeddings; openWakeWord heads only)."""
    sys_spec, = args
    d = build("oww", sys_spec["all"])
    e = np.load(f"{we.DL}/oww-features/validation_set_features.npy", mmap_mode="r")
    n, fires = 0, 0
    for s in range(0, len(e) - 16, 200000):
        chunk = np.asarray(e[s:s + 200000 + 15], dtype=np.float32)
        win = np.lib.stride_tricks.sliding_window_view(chunk, (16, 96))[:, 0]
        p = d.head.run(None, {d.inp: np.ascontiguousarray(win)})[0].reshape(-1)
        fires += len(we.fires_from_scores(p, d.threshold, 0.0))
        n += len(p)
    return {"set": "oww-validation", "seconds": len(e) * 0.08, "fires": fires}


def cmd_run(spec_name, jobs):
    specs = systems(spec_name)
    pos, neg = owner_sets()
    n_trials = len(wt.positive_trials(pos, material(), neg))
    streams = wt.negative_streams()
    proxy_neg = [(os.path.relpath(f, we.PROXY), f, "proxy-neg") for f in sorted(glob.glob(f"{we.PROXY}/spk/*/neg/*.wav"))]
    proxy_pos = [(i, f, "proxy-pos") for i, f in proxy_positive_takes()]
    # A fixed sample of the synthetic test set keeps one run within the hour on a busy Mac.
    s_pos = [(i, p, r["voice"]) for i, p, r in synth_test("pos")][::SYNTH_STEP]
    s_neg = [(i, p, r["voice"]) for i, p, r in synth_test("neg")][::SYNTH_STEP]
    os.makedirs(f"{OUT}/runs", exist_ok=True)
    for spec in specs:
        t0 = time.time()
        tasks = [("pos", (spec, list(range(i, min(i + 20, n_trials))))) for i in range(0, n_trials, 20)]
        tasks += [("owner_neg", (spec,))]
        for name, lst in (("proxy-pos", proxy_pos), ("proxy-neg", proxy_neg), ("synth-pos", s_pos), ("synth-neg", s_neg)):
            for i in range(0, len(lst), 60):
                tasks.append(("clips", (spec, lst[i:i + 60], name)))
        for set_name, ss in streams.items():
            for sid, files in ss:
                tasks.append(("stream", (spec, set_name, sid, files)))
        if spec["kind"] == "oww":
            tasks.append(("oww_val", (spec,)))
        with Pool(jobs) as pool:
            res = pool.map(run_task, tasks, chunksize=1)
        out = {"name": spec["name"], "kind": spec["kind"], "spec": spec, "seconds": time.time() - t0,
               "positives": [r for k, rs in res if k == "pos" for r in rs],
               "owner_neg": [r for k, rs in res if k == "owner_neg" for r in rs],
               "clips": [r for k, rs in res if k == "clips" for r in rs],
               "streams": [rs for k, rs in res if k in ("stream", "oww_val")]}
        fn = f"{OUT}/runs/{safe(spec['name'])}.json"
        with open(fn, "w") as f:
            json.dump(out, f)
        print(summary_line(out), f"({out['seconds']:.0f} s)", flush=True)


def run_task(t):
    kind, args = t
    fn = {"pos": task_positive, "owner_neg": task_owner_neg, "clips": task_clips, "stream": task_stream,
          "oww_val": task_oww_validation}[kind]
    return kind, fn(args)


def safe(name):
    return "".join(c if c.isalnum() or c in "-_." else "_" for c in name)[:80]


# ---------------------------------------------------------------- report

def wilson(k, n, z=1.96):
    if n == 0:
        return (0.0, 0.0)
    p = k / n
    d = 1 + z * z / n
    c = (p + z * z / (2 * n)) / d
    h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / d
    return (max(0, c - h), min(1, c + h))


def take_bootstrap(by_take, n=4000, seed=0):
    """95 % interval of the catch rate when the takes, not the trials, are resampled: the trials of one take share
    its voice, so the take is the unit (7 takes give a wide interval, honestly)."""
    rng = np.random.default_rng(seed)
    rates = np.array([k / t for k, t in by_take.values()])
    if len(rates) == 0:
        return (0.0, 0.0)
    boots = rates[rng.integers(0, len(rates), (n, len(rates)))].mean(axis=1)
    return float(np.percentile(boots, 2.5)), float(np.percentile(boots, 97.5))


def summarize(r, first=False):
    """Counts for one run. first: a two-stage detector's first stage alone (the same run, before the check)."""
    hk, fk, sk = ("hit_first", "fired_first", "fires_first") if first else ("hit", "fired", "fires")
    lk = "latency_first" if first else "latency"
    P = r["positives"]
    by_take = {}
    for p in P:
        by_take.setdefault(p["take"], []).append(p[hk])
    s = {"name": r["name"] + (" (first stage alone)" if first else "")}
    s["owner"] = (sum(p[hk] for p in P), len(P))
    s["owner_clean"] = (sum(p[hk] for p in P if p["cond"] == "clean"), sum(1 for p in P if p["cond"] == "clean"))
    s["by_cond"] = {c: (sum(p[hk] for p in P if p["cond"] == c), sum(1 for p in P if p["cond"] == c)) for c in wt.CONDITIONS}
    s["by_take"] = {k: (sum(v), len(v)) for k, v in by_take.items()}
    lat = [p[lk] for p in P if p[lk] is not None]
    s["latency_ms"] = 1000 * float(np.median(lat)) if lat else None
    s["cost_ms"] = 0.0 if first else (float(np.mean([p["cost_ms"] for p in P])) if P else 0.0)
    s["owner_neg"] = (sum(o[fk] for o in r["owner_neg"]), len(r["owner_neg"]))
    for g in ("proxy-pos", "proxy-neg", "synth-pos", "synth-neg"):
        c = [x for x in r["clips"] if x["label"] == g]
        s[g] = (sum(x[fk] for x in c), len(c))
    sp = [x for x in r["clips"] if x["label"] == "synth-pos"]
    es = [x for x in sp if x["group"].startswith("es_") or "l2arctic" in x["group"]]
    s["synth-pos-accented"] = (sum(x[fk] for x in es), len(es))
    s["streams"] = {}
    for st in r["streams"]:
        a = s["streams"].setdefault(st["set"], [0, 0.0])
        a[0] += st[sk]
        a[1] += st["seconds"]
    return s


def summary_line(r):
    s = summarize(r)
    fa = ", ".join(f"{k} {v[0]}/{v[1] / 3600:.1f}h" for k, v in s["streams"].items())
    return (f"{s['name']}: owner {s['owner'][0]}/{s['owner'][1]} (clean {s['owner_clean'][0]}/{s['owner_clean'][1]}), "
            f"owner-neg {s['owner_neg'][0]}/{s['owner_neg'][1]}, synth-pos {s['synth-pos'][0]}/{s['synth-pos'][1]}, "
            f"proxy-pos {s['proxy-pos'][0]}/{s['proxy-pos'][1]}, synth-neg {s['synth-neg'][0]}/{s['synth-neg'][1]}, "
            f"proxy-neg {s['proxy-neg'][0]}/{s['proxy-neg'][1]}, {fa}")


def cmd_report():
    rows = []
    for f in sorted(glob.glob(f"{OUT}/runs/*.json")):
        r = json.load(open(f))
        if r["kind"] in ("two", "catchup"):
            rows.append(summarize(r, first=True))
        rows.append(summarize(r))
    pct = lambda k_n: f"{k_n[0]}/{k_n[1]} ({100 * k_n[0] / max(1, k_n[1]):.0f} %)"
    lat = lambda s: "–" if s["latency_ms"] is None else f"{s['latency_ms']:.0f} ms"
    fah = lambda s, k: (f"{s['streams'][k][0] / (s['streams'][k][1] / 3600):.2f}" if k in s["streams"] else "–")
    print("| Detector | Owner, all conditions | 95 % CI (takes resampled) | Owner, clean | Owner's other talk (false) | Synthetic accented (held-out voices) | Proxy set (other TTS) | Confuser clips, false | English speech, false/h | Spanish speech, false/h | TV proxy, fires | oWW 11 h set, false/h | Median latency | Check cost |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for s in rows:
        lo, hi = take_bootstrap(s["by_take"])
        conf = (s["synth-neg"][0] + s["proxy-neg"][0], s["synth-neg"][1] + s["proxy-neg"][1])
        tv = s["streams"].get("tv-proxy", [0])[0]
        print(f"| {s['name']} | {pct(s['owner'])} | {100 * lo:.0f}–{100 * hi:.0f} % | {pct(s['owner_clean'])} | {pct(s['owner_neg'])} | "
              f"{pct(s['synth-pos-accented'])} | {pct(s['proxy-pos'])} | {pct(conf)} | {fah(s, 'librispeech-test-clean')} | "
              f"{fah(s, 'fleurs-es-dev')} | {tv} | {fah(s, 'oww-validation')} | "
              f"{lat(s)} | {s['cost_ms']:.0f} ms |")
    print()
    print("| Detector | " + " | ".join(wt.CONDITIONS) + " |")
    print("|---|" + "---|" * len(wt.CONDITIONS))
    for s in rows:
        print(f"| {s['name']} | " + " | ".join(f"{s['by_cond'][c][0]}/{s['by_cond'][c][1]}" for c in wt.CONDITIONS) + " |")
    print()
    takes = sorted({k for s in rows for k in s["by_take"]})
    print("| Detector | " + " | ".join(f"take {i + 1}" for i in range(len(takes))) + " |")
    print("|---|" + "---|" * len(takes))
    for s in rows:
        print(f"| {s['name']} | " + " | ".join(f"{s['by_take'].get(k, (0, 0))[0]}/{s['by_take'].get(k, (0, 0))[1]}" for k in takes) + " |")


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "teach":
        cmd_teach()
    elif cmd == "run":
        cmd_run(sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 3)
    elif cmd == "report":
        cmd_report()
