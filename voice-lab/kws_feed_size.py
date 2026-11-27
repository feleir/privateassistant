"""Does the spotter's blind slot (kws_dead_zone.py: every 1.6 s of stream time, about 0.2 s wide) depend on how the
audio is fed? 1.6 s is the least common multiple of the app's 100 ms microphone pieces and 320 ms, so this feeds the
same takes in pieces of other sizes and scans the onsets over two periods.

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/kws_feed_size.py
"""
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import kws_dead_zone as dz  # noqa: E402
import wake_eval as we  # noqa: E402

SR = we.SR
FEEDS = [160, 320, 800, 1280, 1600, 2560, 5120]
ONSETS = [round(1.2 + 0.05 * i, 2) for i in range(0, 37)]  # 1.2 .. 3.0 s


def caught(kws, x, feed):
    s = kws.create_stream()
    x = np.concatenate([x, np.zeros(int(SR * 0.8), np.float32)])
    for i in range(0, len(x), feed):
        s.accept_waveform(SR, x[i:i + feed])
        while kws.is_ready(s):
            kws.decode_stream(s)
            if kws.get_result(s):
                return True
    return False


def main():
    import glob
    files = []
    for v in ("say-daniel-gb", "say-samantha-us", "say-moira-ie", "piper-lessac-us"):
        files += sorted(glob.glob(f"{we.PROXY}/spk/{v}/test/clean-*.wav"))
    kws = we.Kws([(we.STANDARD, 0.25)], "fs").kws
    rng = np.random.default_rng(0)
    takes = [dz.trim(we.load(f)) for f in files]
    takes = [x for x in takes if caught(kws, np.concatenate([dz.room(SR * 2, rng), x]), 1600)][::3][:6]
    leads = {o: dz.room(int(SR * o), rng) for o in ONSETS}
    print(f"{len(takes)} takes; caught per onset (s), by feed size in samples")
    print("feed | " + " ".join(f"{o:.2f}" for o in ONSETS) + " | caught, all onsets")
    for feed in FEEDS:
        row = [sum(caught(kws, np.concatenate([leads[o], x]), feed) for x in takes) for o in ONSETS]
        print(f"{feed} | " + " ".join(str(r) for r in row) + f" | {sum(row)}/{len(row) * len(takes)}", flush=True)


if __name__ == "__main__":
    main()
