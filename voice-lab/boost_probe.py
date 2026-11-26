"""Does a larger per-line boost let the standard spelling reach a speaker the model hears differently?

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/boost_probe.py MODEL_DIR AUDIO_DIR SPEAKER [TOKENS]
Prints, for each clip, the highest threshold at which the line fires at each boost.
"""
import glob
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from wakelab import Spotter, load  # noqa: E402

model, audio, spk = sys.argv[1:4]
tokens = sys.argv[4] if len(sys.argv) > 4 else "▁HE Y ▁COMP U TER"
boosts = [1.0, 2.0, 3.0, 4.0]
sp = Spotter(model)
print("clip".ljust(24), *[f"b={b:g}".rjust(7) for b in boosts])
for kind in ("enrol", "test", "neg", "talk"):
    for f in sorted(glob.glob(f"{audio}/spk/{spk}/{kind}/*.wav")):
        x = load(f)
        print(f"{kind}/{os.path.basename(f)}".ljust(24), *[f"{sp.score(x, tokens, b, steps=5):7.3f}" for b in boosts], flush=True)
