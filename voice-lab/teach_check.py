"""The app's teaching (WakeTraining.analyse with SherpaWakeModel) mirrored on the owner's kept takes, as it was and as it is.

  before   as at a4e8aa3: every clip after 2 s of silence; each line, the standard one too, measured against its loudest
           negative. Tonight's tablet log said "Taught: 2 of 12 caught".
  after    takes as the catch-up pass hears them (a fresh stream, the take as cut); negatives at the worst of three starts
           (WakeTraining.NEGATIVE_LEADS); the standard spelling measured against the bar it listens with (standard_bar)
  phases   each clip's score on the standard spelling and "▁TAKE ▁COMP U TER" for 0-3.2 s of silence before it: the
           spotter's 1.6 s reset cycle, where a take falls silent and where a "computer" sentence fires

The takes stay in ~/.cache/privateassistant-wake/owner-takes/ (never in git). Run:
  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/teach_check.py before|after|phases [SESSION]
Env: APP_MODELS (the Cori voice for the carrier sentences, as wake_compare.py).
"""
import os
import sys
import tempfile

import numpy as np
import sherpa_onnx

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import wake_eval as we  # noqa: E402
from decode import DEC, ENC, JOIN  # noqa: E402
from wakelab import calibrate  # noqa: E402

SR = we.SR
M = we.KWS_MODEL
TAIL = SR * 6 // 10  # SherpaWakeModel.TAIL
BEAM = 16  # WakeKeywords.BEAM
STANDARD_BAR = 0.25  # WakeTraining.standardBar at the slider's middle
NEGATIVE_LEADS = [0, SR // 2, SR]  # WakeTraining.NEGATIVE_LEADS
OLD_LEAD = SR * 2  # SherpaWakeModel.LEAD before 28 November


class Model:
    """SherpaWakeModel: a recogniser (greedy and 4-wide beam) and the spotter at BEAM, fed in 100 ms pieces."""

    def __init__(self):
        never = os.path.join(tempfile.mkdtemp(), "never.txt")
        with open(never, "w") as f:
            f.write("▁QUESTION ▁QUESTION ▁QUESTION #1.01 @never\n")
        files = dict(tokens=f"{M}/tokens.txt", encoder=f"{M}/{ENC}", decoder=f"{M}/{DEC}", joiner=f"{M}/{JOIN}", num_threads=2)
        self.kws = sherpa_onnx.KeywordSpotter(**files, keywords_file=never, keywords_score=1.0, keywords_threshold=0.25,
                                              max_active_paths=BEAM)
        self.recs = [sherpa_onnx.OnlineRecognizer.from_transducer(**files, decoding_method=m, max_active_paths=4, model_type="zipformer2")
                     for m in ("greedy_search", "modified_beam_search")]

    def heard(self, x):
        out = []
        for r in self.recs:
            s = r.create_stream()
            s.accept_waveform(SR, x)
            s.accept_waveform(SR, np.zeros(TAIL, np.float32))
            s.input_finished()
            while r.is_ready(s):
                r.decode_stream(s)
            out.append(" ".join("▁" + t[1:] if t.startswith(" ") else t for t in r.get_result_all(s).tokens if t))
        return out

    def fires(self, x, tokens, th, lead):
        s = self.kws.create_stream(f"{tokens} #{th:.4f} @wake")
        p = np.concatenate([np.zeros(lead, np.float32), x, np.zeros(TAIL, np.float32)])
        for i in range(0, len(p), SR // 10):
            s.accept_waveform(SR, p[i:i + SR // 10])
            while self.kws.is_ready(s):
                self.kws.decode_stream(s)
                if self.kws.get_result(s):
                    return True
        return False


def highest(fires, steps=7):
    """WakeCalibration.highest."""
    if not fires(0.005):
        return 0.0
    lo, hi = 0.005, 1.0
    for _ in range(steps):
        mid = (lo + hi) / 2
        lo, hi = (mid, hi) if fires(mid) else (lo, mid)
    return lo


def choose(heard):
    """WakeVariants.choose."""
    seen = {}
    for h in heard:
        for v in set(h):
            seen[v] = seen.get(v, 0) + 1
    out = []
    for v in [v for h in heard for v in h]:
        if v and v != we.STANDARD and len(v.split()) >= 3 and seen[v] >= 2 and v not in out:
            out.append(v)
    return out


def analyse(m, takes, all_others, fixed):
    others = [o for o in all_others if we.STANDARD not in m.heard(o)]
    lines = [we.STANDARD] + choose([m.heard(t) for t in takes])
    pos_leads, neg_leads = ([0], NEGATIVE_LEADS) if fixed else ([OLD_LEAD], [OLD_LEAD])

    def score(x, line, leads):
        return highest(lambda th: any(m.fires(x, line, th, ld) for ld in leads))
    pos = [[score(t, l, pos_leads) for t in takes] for l in lines]
    neg = [[score(o, l, neg_leads) for o in others] for l in lines]
    th, caught, given_up = calibrate(pos, neg, lines, personal_min=0.25, standard_bar=STANDARD_BAR if fixed else None)
    print(f"  {len(takes)} takes, {len(others)} negatives ({len(all_others) - len(others)} left out as the phrase)")
    for i, l in enumerate(lines):
        print(f"  {l}: takes {[round(v, 2) for v in pos[i]]}; loudest negative {max(neg[i], default=0):.2f}, "
              f"{sum(v >= STANDARD_BAR for v in neg[i])} negatives at or over {STANDARD_BAR}")
    kept = [(lines[k], None if v is None else round(v, 3)) for k, v in sorted(th.items())]
    print(f"  CAUGHT {caught} of {len(takes)}; lines {kept}", flush=True)
    return caught


def carriers():
    from wake_compare import cori_carriers
    return cori_carriers()


def main():
    mode = sys.argv[1]
    session = sys.argv[2] if len(sys.argv) > 2 else sorted(os.listdir(we.OWNER))[-1]
    d = f"{we.OWNER}/{session}"
    takes = [we.pcm(f"{d}/{f}") for f in sorted(os.listdir(d)) if f.startswith("phrase-") and f.endswith(".pcm")]
    others = [we.pcm(f"{d}/{f}") for f in sorted(os.listdir(d)) if f.startswith("other-") and f.endswith(".pcm")]
    m = Model()
    if mode == "phases":
        leads = [round(0.1 * i, 1) for i in range(33)]
        for line in (we.STANDARD, "▁TAKE ▁COMP U TER"):
            print(line, "  (# at or over 0.25, + fires lower, . silent; one column per 0.1 s of silence before the clip)")
            for name, x in [(f"phrase-{i}", t) for i, t in enumerate(takes)] + [(f"other-{i}", o) for i, o in enumerate(others)]:
                v = [highest(lambda th: m.fires(x, line, th, int(SR * ld))) for ld in leads]
                print(f"  {name:9s} " + "".join("#" if a >= 0.25 else "+" if a > 0 else "." for a in v), flush=True)
        return
    fixed = mode == "after"
    car = carriers()
    print(f"{mode.upper()}: the session's takes, its other clips and the carrier sentences as negatives")
    analyse(m, takes, others + car, fixed)
    print(f"{mode.upper()}: the takes twice and the other clips twice (tonight's tablet: 6 kept takes plus 6 new)")
    analyse(m, takes + takes, others + others + car, fixed)


if __name__ == "__main__":
    main()
