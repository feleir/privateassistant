"""Reproduces the wake spotter's dead zone: a wake phrase whose speech starts about 1.4-1.6 s after a fresh
KeywordSpotter stream is missed, even when the same take is caught when it starts a little earlier or later.

The app creates a fresh stream (WakeDetector.reset / a new stream after each wake) whenever the microphone restarts
(after every answer, after teaching, at start-up) and after each wake. So "hey computer" said about 1.5 s after the
tablet goes back to listening is in the zone.

For each onset (seconds of near-silence fed to the fresh stream before the speech starts) it counts how many takes are
caught, three ways:
  fresh        a new stream, as the app does today
  primed       a new stream first fed PRIME seconds of the same near-silence (the proposed fix: pre-feed silence, or
               the last seconds of the microphone ring, before listening)
  reset        reset_stream() on a stream that has already heard 3 s of room, instead of a new stream
Takes: the proxy set's held-out clean takes by the native English voices (caught when fed on their own), cut to start
at the speech; any other folder of 16 kHz WAV takes can be given instead.

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/kws_dead_zone.py [TAKES_DIR]
"""
import glob
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import wake_eval as we  # noqa: E402

SR = we.SR
PRIME = 2.0
ONSETS = [round(0.1 * i, 1) for i in range(0, 61)]
MAX_TAKES = 8


def trim(x):
    """Cuts the take to start at its speech (the first 10 ms frame above 5 % of the peak), 50 ms earlier."""
    frames = np.abs(x[: len(x) // 160 * 160]).reshape(-1, 160).max(axis=1)
    first = int(np.argmax(frames > 0.05 * frames.max()))
    return x[max(0, first * 160 - 800):]


def room(n, rng):
    if n < 2:
        return np.zeros(0, np.float32)
    return (we.colored(n, rng, 1.0) * 0.01).astype(np.float32)  # about -60 dBFS


def caught(kws, stream, x):
    x = np.concatenate([x, np.zeros(int(SR * 0.8), np.float32)])
    for i in range(0, len(x), SR // 10):
        stream.accept_waveform(SR, x[i:i + SR // 10])
        while kws.is_ready(stream):
            kws.decode_stream(stream)
            if kws.get_result(stream):
                return True
    return False


def main():
    if len(sys.argv) > 1:
        files = sorted(glob.glob(os.path.join(sys.argv[1], "*.wav")))
    else:
        files = []
        for v in ("say-daniel-gb", "say-samantha-us", "say-moira-ie", "piper-lessac-us"):
            files += sorted(glob.glob(f"{we.PROXY}/spk/{v}/test/clean-*.wav"))
    det = we.Kws([(we.STANDARD, 0.25)], "dz")
    kws = det.kws
    rng = np.random.default_rng(0)
    takes = [trim(we.load(f)) for f in files]
    # Kept when caught at some onset outside the zones found by a coarse scan (2.0 s or 4.5 s).
    takes = [x for x in takes if any(caught(kws, kws.create_stream(), np.concatenate([room(int(SR * o), rng), x]))
                                     for o in (2.0, 4.5))]
    takes = takes[:: max(1, len(takes) // MAX_TAKES)][:MAX_TAKES]
    print(f"{len(takes)} takes caught when they start 2 s or 4.5 s into a fresh stream")
    print("onset s | fresh | primed | reset")
    for onset in ONSETS:
        n = {"fresh": 0, "primed": 0, "reset": 0}
        for x in takes:
            lead = room(int(SR * onset), rng)
            a = np.concatenate([lead, x])
            n["fresh"] += caught(kws, kws.create_stream(), a)
            s = kws.create_stream()
            s.accept_waveform(SR, room(int(SR * PRIME), rng))
            while kws.is_ready(s):
                kws.decode_stream(s)
            n["primed"] += caught(kws, s, a)
            s = kws.create_stream()
            s.accept_waveform(SR, room(SR * 3, rng))
            while kws.is_ready(s):
                kws.decode_stream(s)
            kws.reset_stream(s)
            n["reset"] += caught(kws, s, a)
        print(f"{onset:.1f} | {n['fresh']}/{len(takes)} | {n['primed']}/{len(takes)} | {n['reset']}/{len(takes)}", flush=True)


if __name__ == "__main__":
    main()
