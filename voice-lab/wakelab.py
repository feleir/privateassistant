"""The pieces of the personal wake-word prototype: spot, score, decode, calibrate.

The app's Kotlin code (app/.../voice/wake/) implements the same calibration; keep the two in step.
"""
import os
import tempfile

import numpy as np
import sherpa_onnx
import soundfile as sf

from decode import DEC, ENC, JOIN, decode, recognizer

SR = 16000
TAIL = np.zeros(int(SR * 0.6), dtype=np.float32)


def load(path):
    x, sr = sf.read(path, dtype="float32")
    assert sr == SR, path
    return x if x.ndim == 1 else x[:, 0]


class Spotter:
    """One KeywordSpotter; each run gets its own stream with its own keyword lines (no file rewrite needed)."""

    def __init__(self, model, boost=1.0):
        d = tempfile.mkdtemp()
        # The constructor needs a file; this line can never fire (a probability is never above 1) and shares
        # no first piece with any wake phrase, so it does not change the search for the lines under test.
        self.dummy = os.path.join(d, "k.txt")
        with open(self.dummy, "w") as f:
            f.write("▁QUESTION ▁QUESTION ▁QUESTION #1.01 @never\n")
        self.kws = sherpa_onnx.KeywordSpotter(
            tokens=f"{model}/tokens.txt", encoder=f"{model}/{ENC}", decoder=f"{model}/{DEC}", joiner=f"{model}/{JOIN}",
            keywords_file=self.dummy, num_threads=1, keywords_score=boost, keywords_threshold=0.25,
        )

    def fires(self, x, lines):
        """How many times the keyword lines fire on x (a fresh stream after each, as the app does).

        lines: list of (tokens, threshold, boost or None)."""
        text = "/".join(f"{t}{'' if b is None else f' :{b:g}'} #{th:.4f} @wake" for t, th, b in lines)
        s = self.kws.create_stream(text)
        n = 0
        step = SR // 10
        audio = np.concatenate([x, TAIL])
        for i in range(0, len(audio), step):
            s.accept_waveform(SR, audio[i:i + step])
            while self.kws.is_ready(s):
                self.kws.decode_stream(s)
                if self.kws.get_result(s):
                    n += 1
                    self.kws.reset_stream(s)
        return n

    def score(self, x, tokens, boost=None, steps=7):
        """The highest threshold at which this one line still fires on x (0 when it never does)."""
        lo, hi = 0.0, 1.0
        if not self.fires(x, [(tokens, 0.005, boost)]):
            return 0.0
        lo = 0.005
        for _ in range(steps):
            mid = (lo + hi) / 2
            if self.fires(x, [(tokens, mid, boost)]):
                lo = mid
            else:
                hi = mid
        return lo


class Decoder:
    def __init__(self, model):
        self.greedy = recognizer(model, "greedy_search")
        self.beam = recognizer(model, "modified_beam_search", 4)

    def variants(self, x):
        out = []
        for r in (self.greedy, self.beam):
            toks = [t for t in decode(r, x) if t.strip()]
            out.append(" ".join(toks))
        return out


def usable_variant(tokens, standard):
    """A decoded take becomes a keyword line only when it is a real alternative: not empty, not the standard
    spelling, and at least as long as the shortest phrase the app accepts (3 pieces)."""
    pieces = tokens.split()
    return len(pieces) >= 3 and tokens != standard


def calibrate(scores_pos, scores_neg, lines, margin=0.04, t_min=0.05, t_max=0.6, standard_index=0, personal_min=None,
              excluded=(), standard_bar=None):
    """Chooses each keyword line's threshold from the enrolment scores (the app's WakeCalibration does the same).

    scores_pos[l][p], scores_neg[l][n]: the highest threshold at which line l fires on positive p / negative n.
    Each positive goes to the line that separates it best from that line's loudest negative. A positive that no
    line separates by at least 2 x margin cannot be caught safely and is given up. A kept line's threshold sits
    midway between its loudest negative and the weakest positive it separates safely, not below t_min unless
    that positive needs it. Lines responsible for no positive are dropped, except the standard spelling, which
    stays at the default (other people in the household).

    personal_min: as the app's WakeCalibration.PERSONAL_MIN (0.25 since the wider beam): a personal line whose bar would
    be lower is dropped and the calibration run again without it. None keeps the behaviour the first results used.

    standard_bar: as the app's WakeTraining.standardBar (0.25 at the slider's middle): the standard spelling listens at
    that bar whatever the takes say, so its takes are measured against min(loudest negative, standard_bar - margin), and
    a bar midway at or above standard_bar stays the default (None). None keeps the behaviour before 28 November.

    Returns (thresholds by line index, None meaning the default; caught positives; given-up positives)."""
    if personal_min is not None:
        excluded = set(excluded)
        while True:
            th, caught, given_up = calibrate(scores_pos, scores_neg, lines, margin, t_min, t_max, standard_index, None, excluded,
                                             standard_bar)
            low = {l for l, t in th.items() if l != standard_index and t is not None and t < personal_min}
            if not low:
                return th, caught, given_up
            excluded |= low
    L, P = len(lines), len(scores_pos[0]) if scores_pos else 0
    negmax = [max(scores_neg[l]) if scores_neg[l] else 0.0 for l in range(L)]
    if standard_bar is not None:
        negmax[standard_index] = min(negmax[standard_index], standard_bar - margin)
    owner, given_up = {}, set()
    for p in range(P):
        seps = [scores_pos[l][p] - negmax[l] if l not in excluded else -1e9 for l in range(L)]
        l = int(np.argmax(seps))
        if seps[l] >= 2 * margin:
            owner[p] = l
        else:
            given_up.add(p)
    thresholds = {}
    for l in range(L):
        # Kept when it catches some take best; its bar then comes from every take it separates safely.
        if l not in owner.values():
            continue
        low = min(scores_pos[l][p] for p in range(P) if scores_pos[l][p] - negmax[l] >= 2 * margin)
        t = min(max((negmax[l] + low) / 2, min(t_min, low - margin)), t_max)
        thresholds[l] = None if (l == standard_index and standard_bar is not None and t >= standard_bar) else t
    thresholds.setdefault(standard_index, None)
    return thresholds, len(owner), given_up
