"""Builds the proxy test set for the wake phrase: "hey computer" said by accented and native synthetic voices.

We have no recordings of the owner, so each synthetic voice stands in for one household member:
  - enrol/   the takes the "Teach it your voice" flow would record (phrase said on its own, quiet room)
  - talk/    a few seconds of that person's ordinary talking (also recorded by the flow)
  - test/    held-out takes of the phrase: other speeds, with the TV on, followed by a command
  - neg/     held-out ordinary sentences by the same voice, many with similar sounds
plus one shared "tv" stream of other voices reading news-like text, for false fires over time.

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/make_audio.py OUT_DIR [LESSAC_MODEL_DIR]
Needs macOS `say`, Homebrew `espeak-ng` and `afconvert`. Writes 16 kHz mono 16-bit WAV files.
"""
import json
import os
import subprocess
import sys
import tempfile

import numpy as np
import soundfile as sf

SR = 16000
PHRASE = "hey computer"
ESPEAK = "/opt/homebrew/bin/espeak-ng"

# (id, engine, voice, accent). The owner lives in Switzerland: German, French, Italian first, then Spanish, Portuguese.
SPEAKERS = [
    ("say-anna-de", "say", "Anna", "de"),
    ("say-eddy-de", "say", "Eddy (German (Germany))", "de"),
    ("say-thomas-fr", "say", "Thomas", "fr"),
    ("say-jacques-fr", "say", "Jacques", "fr"),
    ("say-alice-it", "say", "Alice", "it"),
    ("say-eddy-it", "say", "Eddy (Italian (Italy))", "it"),
    ("say-monica-es", "say", "Mónica", "es"),
    ("say-eddy-es", "say", "Eddy (Spanish (Spain))", "es"),
    ("say-joana-pt", "say", "Joana", "pt"),
    ("say-luciana-ptbr", "say", "Luciana", "pt"),
    ("espeak-de", "espeak", "de", "de"),
    ("espeak-fr", "espeak", "fr+m3", "fr"),
    ("espeak-it", "espeak", "it", "it"),
    ("espeak-es", "espeak", "es+f2", "es"),
    ("espeak-pt", "espeak", "pt", "pt"),
    ("say-rishi-in", "say", "Rishi", "en-IN"),
    # Native English controls
    ("say-daniel-gb", "say", "Daniel (English (UK))", "en-GB"),
    ("say-samantha-us", "say", "Samantha", "en-US"),
    ("say-moira-ie", "say", "Moira", "en-IE"),
    ("piper-lessac-us", "piper", "lessac", "en-US"),
]

ENROL_RATES = [150, 170, 190, 210, 230, 250]
TEST_RATES = [160, 200, 240]
WITH_COMMAND = [
    "hey computer, turn on the kitchen lights",
    "hey computer, set a timer for ten minutes",
    "hey computer, what's the weather tomorrow",
]
TALK = [
    "I think we should have pasta tonight, with a bit of salad on the side.",
    "Can you check whether the oven is still on before we leave?",
    "The kids are coming home at four, so let's eat a little earlier.",
]
NEGATIVES = [
    "computer",
    "hey",
    "the computer is really slow today",
    "hey, come here please",
    "they computed the total twice",
    "hey Peter, how are you doing",
    "the commuter train was late again",
    "my computer needs an update",
    "hey, can you hear me",
    "I bought a new computer yesterday",
    "he can compute it in his head",
    "hey, a cup of tea would be lovely",
    "hay is for horses",
    "put the computer on the table",
    "hey you, come and see this",
]
TV = [
    "Good evening, and welcome to the news at six.",
    "Tonight, heavy rain is expected across the north of the country.",
    "Shares in technology companies rose sharply after the announcement.",
    "The minister said the new computer system would be ready next year.",
    "Scientists have found a new species of frog in the rainforest.",
    "In sport, the home team won by two goals to one.",
    "Traffic is heavy on the motorway after an accident near the junction.",
    "Hey, you know what? I never said that, and you know it.",
    "The company recalled thousands of laptops because of a battery fault.",
    "Coming up after the break, the weather for the weekend.",
    "Police are asking anyone who saw the crash to come forward.",
    "The festival returns this summer with more than fifty bands.",
    "Prices in the shops went up again for the third month in a row.",
    "A new hospital will open in the city centre next spring.",
    "Hey there, welcome back to the show, it's great to have you.",
    "Experts say young people spend too long in front of a computer screen.",
    "The bridge will be closed for repairs until the end of the month.",
    "Thank you for watching, and have a good night.",
    "Here's a recipe that takes only twenty minutes from start to finish.",
    "The election results will be announced tomorrow morning.",
    "Hackers broke into the computers of a large bank last week.",
    "Today we visit a small farm in the mountains where they make cheese.",
    "The match was stopped for half an hour because of the storm.",
    "Hey, hey, slow down, we're not in a hurry.",
    "Researchers used a powerful computer to model the climate.",
    "And now, the latest from our correspondent in Brussels.",
    "Fans queued all night to buy tickets for the final.",
    "The museum has reopened after two years of work.",
    "A cold front will bring snow to the higher ground by Friday.",
    "We'll be right back after these messages.",
]
TV_VOICES = [("say", "Samantha"), ("say", "Daniel (English (UK))"), ("say", "Karen"), ("say", "Moira"),
             ("say", "Tessa"), ("say", "Aman"), ("piper", "lessac"), ("say", "Fred"), ("say", "Albert")]


class Piper:
    def __init__(self, model_dir):
        import sherpa_onnx
        cfg = sherpa_onnx.OfflineTtsConfig(
            model=sherpa_onnx.OfflineTtsModelConfig(
                vits=sherpa_onnx.OfflineTtsVitsModelConfig(
                    model=os.path.join(model_dir, "en_US-lessac-medium.onnx"),
                    tokens=os.path.join(model_dir, "tokens.txt"),
                    data_dir=os.path.join(model_dir, "espeak-ng-data"),
                ),
                num_threads=2,
            ),
        )
        self.tts = sherpa_onnx.OfflineTts(cfg)

    def say(self, text, rate):
        audio = self.tts.generate(text, sid=0, speed=rate / 190.0)
        x = np.asarray(audio.samples, dtype=np.float32)
        return resample(x, audio.sample_rate, SR)


def resample(x, src, dst):
    if src == dst:
        return x
    from scipy.signal import resample_poly
    from math import gcd
    g = gcd(int(src), int(dst))
    return resample_poly(x, dst // g, src // g).astype(np.float32)


def read16k(path):
    with tempfile.TemporaryDirectory() as d:
        out = os.path.join(d, "o.wav")
        subprocess.run(["afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1", path, out], check=True)
        x, sr = sf.read(out, dtype="float32")
    assert sr == SR
    return x


def synth(engine, voice, text, rate, piper):
    if engine == "piper":
        return piper.say(text, rate)
    with tempfile.TemporaryDirectory() as d:
        if engine == "say":
            f = os.path.join(d, "a.aiff")
            subprocess.run(["say", "-v", voice, "-r", str(rate), "-o", f, text], check=True)
        else:
            f = os.path.join(d, "a.wav")
            subprocess.run([ESPEAK, "-v", voice, "-s", str(int(rate * 0.9)), "-w", f, text], check=True)
        return read16k(f)


def perturb(x, factor):
    """Speed perturbation (changes tempo and pitch together), the usual speech augmentation."""
    n = int(len(x) / factor)
    return np.interp(np.arange(n) * factor, np.arange(len(x)), x).astype(np.float32)


def normalise(x, peak=0.5):
    m = np.max(np.abs(x)) or 1.0
    return (x * (peak / m)).astype(np.float32)


def room(x, rng, snr_db=40.0):
    """Pads with half a second each side and adds a faint noise floor: a real microphone never gives digital silence."""
    pad = np.zeros(SR // 2, dtype=np.float32)
    y = np.concatenate([pad, normalise(x), pad])
    p = np.mean(y ** 2)
    noise = rng.standard_normal(len(y)).astype(np.float32)
    noise *= np.sqrt(p / (10 ** (snr_db / 10)) / np.mean(noise ** 2))
    return (y + noise).astype(np.float32)


def mix(x, background, rng, snr_db):
    start = rng.integers(0, len(background) - len(x))
    b = background[start:start + len(x)]
    ps, pb = np.mean(x ** 2), np.mean(b ** 2) or 1e-9
    return (x + b * np.sqrt(ps / (pb * 10 ** (snr_db / 10)))).astype(np.float32)


def main():
    out = sys.argv[1]
    lessac = sys.argv[2] if len(sys.argv) > 2 else None
    piper = Piper(lessac) if lessac else None
    rng = np.random.default_rng(7)
    os.makedirs(out, exist_ok=True)

    def write(rel, x):
        p = os.path.join(out, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        sf.write(p, x, SR, subtype="PCM_16")

    # The TV stream: also the background for the noisy positives.
    tv_path = os.path.join(out, "tv.wav")
    if not os.path.exists(tv_path):
        parts = []
        for i, text in enumerate(TV * 3):
            engine, voice = TV_VOICES[i % len(TV_VOICES)]
            if engine == "piper" and piper is None:
                continue
            rate = [170, 190, 210][i % 3]
            parts.append(normalise(synth(engine, voice, text, rate, piper), 0.4))
            parts.append(np.zeros(int(SR * 0.3), dtype=np.float32))
        tv = np.concatenate(parts)
        write("tv.wav", room(tv, rng, 45))
    tv, _ = sf.read(tv_path, dtype="float32")

    meta = {"speakers": []}
    for sid, engine, voice, accent in SPEAKERS:
        if engine == "piper" and piper is None:
            continue
        print(sid, flush=True)
        base = f"spk/{sid}"
        for i, rate in enumerate(ENROL_RATES):
            x = synth(engine, voice, PHRASE, rate, piper)
            if i % 2:
                x = perturb(x, 0.95 if i % 4 == 1 else 1.05)
            write(f"{base}/enrol/{i}.wav", room(x, rng))
        for i, text in enumerate(TALK):
            write(f"{base}/talk/{i}.wav", room(synth(engine, voice, text, 190, piper), rng))
        k = 0
        for rate in TEST_RATES:
            for f in (0.92, 1.08):
                x = perturb(synth(engine, voice, PHRASE, rate, piper), f)
                write(f"{base}/test/clean-{k}.wav", room(x, rng))
                write(f"{base}/test/tv-{k}.wav", mix(room(x, rng), tv, rng, 10.0))
                k += 1
        for i, text in enumerate(WITH_COMMAND):
            write(f"{base}/test/command-{i}.wav", room(synth(engine, voice, text, 190, piper), rng))
        for i, text in enumerate(NEGATIVES):
            write(f"{base}/neg/{i}.wav", room(synth(engine, voice, text, [170, 200][i % 2], piper), rng))
        meta["speakers"].append({"id": sid, "engine": engine, "voice": voice, "accent": accent})
    with open(os.path.join(out, "meta.json"), "w") as f:
        json.dump(meta, f, indent=1)


if __name__ == "__main__":
    main()
