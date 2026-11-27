"""The test material of the wake-word comparison, built the same way for every detector.

Positive trials put one take inside some context: 1.7-3 s of the room before it, 0.8 s after, and one of these
conditions (3 variants each, different rooms and noise windows):
  clean       as recorded (a faint noise floor only)
  far         a simulated kitchen 1-4 m away (test rooms, seed 1), quieter
  speech10    someone else talking (LibriSpeech test-clean) 10 dB below the take
  tv5         the TV-like stream (proxy set tv.wav) 5 dB below
  spanish10   Spanish speech (FLEURS es_419 dev) 10 dB below
  far+speech  far, with speech 10 dB below
  fan5        fan or extractor noise (pink/brown) 5 dB below
  tempo       0.9x or 1.1x speed
  then-talk   followed at once by more speech in the same voice (a command in one breath)
  in-stream   after 25 s of other speech at 15 dB below, which carries on under the take (a detector that has been
              listening for a while, as the app's does)
A trial is caught when the detector wakes between the take's start and 0.8 s after its end.

Negative streams (false wakes per hour) are long recordings fed continuously; negative clips (false wakes per clip)
are short sentences, each fed on its own with a second of room before it.
"""
import glob
import hashlib
import os

import numpy as np

from wake_eval import (PROXY, SR, WAKE, Background, colored, fleurs, librispeech, load, mix, reverb, rirs, scale_to,
                       speed)

CONDITIONS = ["clean", "far", "speech10", "tv5", "spanish10", "far+speech", "fan5", "tempo", "then-talk", "in-stream"]
VARIANTS = 3
# How much room audio comes before a take: random, 1.7-3 s. The spotter misses almost everything whose speech starts
# about 1.4-1.55 s after a fresh stream (measured: 0 of 24 proxy takes then, 8 of 24 a little earlier or later), so a
# fixed pre-roll would measure that quirk instead of the detector.
PRE, POST = (1.7, 3.0), 0.8
STREAM_STEP = int(os.environ.get("STREAM_STEP", "3"))


class Material:
    """Backgrounds and rooms for testing (never used in training)."""

    def __init__(self):
        self.speech = Background.from_files(librispeech("test-clean")[::7], "librispeech-test", limit_s=1800)
        self.tv = Background(load(f"{PROXY}/tv.wav"), "tv")
        self.spanish = Background.from_files(fleurs()[::3], "fleurs-es", limit_s=1200)
        self.rooms = rirs(24, seed=1)


def trial(x, cond, v, mat, others, seed):
    """(audio, start, end) of one positive trial."""
    rng = np.random.default_rng(seed)
    after = np.zeros(0, np.float32)
    if cond in ("far", "far+speech"):
        x = scale_to(reverb(x, mat.rooms[rng.integers(len(mat.rooms))]["h"]), 0.25)
    if cond == "tempo":
        x = speed(x, 0.9 if v % 2 == 0 else 1.1)
    if cond == "then-talk" and others:
        after = others[v % len(others)]
        after = scale_to(after, float(np.max(np.abs(x))))
    pre = int(SR * (25.0 if cond == "in-stream" else rng.uniform(*PRE)))
    body = np.concatenate([np.zeros(pre, np.float32), x, np.zeros(int(SR * 0.15) if len(after) else 0, np.float32),
                           after, np.zeros(int(SR * POST), np.float32)])
    start, end = pre / SR, (pre + len(x)) / SR
    ref = x  # SNRs are relative to the take itself
    floor = colored(len(body), rng, 1.0)
    body = body + floor * (np.sqrt(np.mean(ref ** 2)) / np.sqrt(np.mean(floor ** 2))) / 10 ** (45 / 20)
    bg = {"speech10": (mat.speech, 10), "tv5": (mat.tv, 5), "spanish10": (mat.spanish, 10),
          "far+speech": (mat.speech, 10), "in-stream": (mat.speech, 15)}.get(cond)
    if bg:
        b = bg[0].take(len(body), rng)
        body = body + b * (np.sqrt(np.mean(ref ** 2)) / (np.sqrt(np.mean(b ** 2)) + 1e-9)) / 10 ** (bg[1] / 20)
    if cond == "fan5":
        n = colored(len(body), rng, 1.0 if v % 2 else 2.0)
        body = body + n * (np.sqrt(np.mean(ref ** 2)) / np.sqrt(np.mean(n ** 2))) / 10 ** (5 / 20)
    return np.clip(body, -1, 1).astype(np.float32), start, end


def positive_trials(takes, mat, others, conditions=CONDITIONS, variants=VARIANTS, tag="owner"):
    """takes: [(id, audio)]. Returns [{"take", "cond", "v", "audio", "start", "end"}], deterministic."""
    out = []
    for tid, x in takes:
        for cond in conditions:
            for v in range(variants if cond != "clean" else 1):
                seed = int(hashlib.md5(f"{tag}/{tid}/{cond}/{v}".encode()).hexdigest()[:8], 16)
                a, s, e = trial(x, cond, v, mat, others, seed)
                out.append({"take": tid, "cond": cond, "v": v, "audio": a, "start": s, "end": e})
    return out


def clip_trial(x, seed):
    """A short clip on its own: 1.7-3 s of room before it, 0.8 s after, a faint noise floor."""
    rng = np.random.default_rng(seed)
    body = np.concatenate([np.zeros(int(SR * rng.uniform(*PRE)), np.float32), x, np.zeros(int(SR * POST), np.float32)])
    floor = colored(len(body), rng, 1.0)
    return (body + floor * (np.sqrt(np.mean(x ** 2)) / np.sqrt(np.mean(floor ** 2))) / 10 ** (45 / 20)).astype(np.float32)


def negative_streams():
    """{name: [(stream id, [files])]}: each stream is its files back to back with 0.3 s gaps."""
    out = {"librispeech-test-clean": [], "fleurs-es-dev": [], "tv-proxy": [("tv", [f"{PROXY}/tv.wav"])]}
    # Every third chapter (about 1.8 h of 5.4 h) and half of FLEURS es dev keep a run of the slowest detector near
    # half an hour on four cores.
    chapters = sorted({os.path.dirname(f) for f in librispeech("test-clean")})[::STREAM_STEP]
    for c in chapters:
        out["librispeech-test-clean"].append((os.path.relpath(c, WAKE), sorted(glob.glob(c + "/*.flac"))))
    fl = fleurs()[::2]
    for i in range(0, len(fl), 40):
        out["fleurs-es-dev"].append((f"fleurs-{i}", fl[i:i + 40]))
    return out


def stream_audio(files):
    parts = []
    for f in files:
        parts += [load(f), np.zeros(int(SR * 0.3), np.float32)]
    return np.concatenate(parts)
