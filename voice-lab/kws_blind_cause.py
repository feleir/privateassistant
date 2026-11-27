"""Where does the spotter's blind slot come from: the streaming encoder or the keyword search?

The same takes, starting inside the slot (1.45 s into a fresh stream) and outside it (1.25 s), are decoded with the
model's encoder, decoder and joiner as a plain streaming recogniser (greedy and beam search). If the recogniser still
hears "HEY COMPUTER" in the slot, the encoder is fine and the keyword search loses it. Then the proposed fix is
checked: a second spotter stream started 0.8 s (half the 1.6 s period) earlier, waking when either stream fires.

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/kws_blind_cause.py
"""
import glob
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import kws_dead_zone as dz  # noqa: E402
import wake_eval as we  # noqa: E402
from decode import decode, recognizer  # noqa: E402

SR = we.SR


def main():
    files = []
    for v in ("say-daniel-gb", "say-samantha-us", "say-moira-ie", "piper-lessac-us"):
        files += sorted(glob.glob(f"{we.PROXY}/spk/{v}/test/clean-*.wav"))
    rng = np.random.default_rng(0)
    kws = we.Kws([(we.STANDARD, 0.25)], "c").kws
    takes = [dz.trim(we.load(f)) for f in files]
    takes = [x for x in takes if dz.caught(kws, kws.create_stream(), np.concatenate([dz.room(SR * 2, rng), x]))][::3][:6]
    greedy, beam = recognizer(we.KWS_MODEL, "greedy_search"), recognizer(we.KWS_MODEL, "modified_beam_search", 4)
    for onset in (1.25, 1.45, 1.5, 3.05):
        heard_g = heard_b = spot = dual = 0
        for x in takes:
            a = np.concatenate([dz.room(int(SR * onset), rng), x])
            heard_g += " ".join(decode(greedy, a)).endswith("COMP U TER")
            heard_b += " ".join(decode(beam, a)).endswith("COMP U TER")
            one = dz.caught(kws, kws.create_stream(), a)
            spot += one
            # The second stream has heard 0.8 s more of the room: the same take is 0.8 s later in its time.
            two = dz.caught(kws, kws.create_stream(), np.concatenate([dz.room(int(SR * 0.8), rng), a]))
            dual += one or two
        n = len(takes)
        print(f"onset {onset:.2f} s: recogniser hears the phrase greedy {heard_g}/{n}, beam {heard_b}/{n}; "
              f"spotter {spot}/{n}; two streams 0.8 s apart {dual}/{n}", flush=True)


if __name__ == "__main__":
    main()
