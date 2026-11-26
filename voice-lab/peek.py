"""Quick look at one speaker: today's detection, each take's score on the standard spelling, and how the model hears it.

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/peek.py MODEL_DIR AUDIO_DIR SPEAKER_ID
"""
import glob
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from wakelab import Decoder, Spotter, load  # noqa: E402

STANDARD = "▁HE Y ▁COMP U TER"

model, audio, spk = sys.argv[1:4]
sp, dec = Spotter(model), Decoder(model)
for kind in ("enrol", "test", "talk", "neg"):
    for f in sorted(glob.glob(f"{audio}/spk/{spk}/{kind}/*.wav")):
        x = load(f)
        t = time.time()
        s = sp.score(x, STANDARD)
        took = time.time() - t
        print(f"{kind}/{os.path.basename(f):14s} std={s:.3f} ({took:.2f}s)  greedy=[{dec.variants(x)[0]}]  beam=[{dec.variants(x)[1]}]")
