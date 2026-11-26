"""Which ordinary sentences does a spelling fire on, and how strongly? (Own voice and every other voice.)

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/neg_probe.py MODEL_DIR AUDIO_DIR SPEAKER TOKENS [TOKENS ...]
"""
import glob
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from make_audio import NEGATIVES  # noqa: E402
from wakelab import Spotter, load  # noqa: E402

model, audio, spk = sys.argv[1:4]
sp = Spotter(model)
for tokens in sys.argv[4:]:
    print(f"== {tokens}")
    for f in sorted(glob.glob(f"{audio}/spk/*/neg/*.wav")) + sorted(glob.glob(f"{audio}/spk/{spk}/enrol/*.wav")):
        s = sp.score(load(f), tokens, steps=5)
        if s > 0:
            who = f.split("/spk/")[1].split("/")[0]
            i = os.path.basename(f)[:-4]
            what = NEGATIVES[int(i)] if "/neg/" in f else "ENROL take"
            print(f"  {s:.3f}  {'OWN ' if who == spk else '    '}{who:18s} {what}")
