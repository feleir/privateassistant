"""Synthetic takes for training and testing a fixed-phrase wake model: "hey computer" said by many Piper voices,
accented ones included, plus confusers (sentences with "computer", "hey", similar sounds, Spanish talk).

Voices are split, never shared between the two:
  train  most L2-ARCTIC speakers, LibriTTS-R 0-799, VCTK 0-89, CMU Arctic 0-13, Spanish es_ES sharvard/davefx/carlfm/
         mls_9972 and es_MX ald, German thorsten, French siwis, Italian paola
  test   L2-ARCTIC NJS and MBMPS (first language Spanish) and TNI, YKWK, THV, ZHAA, NCC (one per other language),
         LibriTTS-R 800-903, VCTK 90-108, CMU Arctic 14-17, es_MX claude, es_AR daniela, es_ES mls_10246, pt_BR faber
The confuser sentences are split as well (TRAIN_NEG / TEST_NEG). How each take is phonemised (piper_synth.py): English
phonemes; the voice's own language's rules on the English text (non-English voices); or Spanish rules on the text.

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/make_synth.py OUT_DIR [JOBS]
Writes OUT_DIR/{train,test}/{pos,neg}/<voice>-<speaker>-<k>.wav (16 kHz, unpadded) and OUT_DIR/{train,test}.json.
"""
import json
import os
import sys
import zlib
from multiprocessing import Pool

import numpy as np
import soundfile as sf

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from piper_synth import PiperVoice  # noqa: E402

PIPER = os.path.expanduser("~/.cache/privateassistant-wake/dl/piper")
L2_TEST = {"NJS", "MBMPS", "TNI", "YKWK", "THV", "ZHAA", "NCC"}
PHRASES = ["hey computer", "hey, computer", "hey computer!", "hey computer.", "hey computer?", "Hey computer"]

# Sentences the model must not wake on. No "<short word> computer" pair on its own: that is how an accented "hey
# computer" sounds to a model, and teaching it as a negative would teach the model to miss the very speaker it is for.
TRAIN_NEG = [
    "computer", "hey", "computers", "the computer is over there", "my computer is broken again",
    "can you turn off the computer please", "she works with computers all day", "the computer screen is too bright",
    "they computed the bill twice", "he can compute it in his head", "the commuter train was late",
    "hey Peter, how are you", "hey, come here please", "hey there, nice to see you", "hey, wait for me",
    "hay is for horses", "okay, let's go", "a cup of tea would be lovely", "I put it next to the computer",
    "we bought a laptop and a printer", "the company is in the city", "come and eat, it's ready",
    "complete the form before Monday", "a component is missing", "the computer lab is closed",
    "your computer needs an update", "is the computer on", "computing is fun", "they will compete tomorrow",
    "pass me the salt please", "what time is dinner", "turn the oven down a little", "the kettle is boiling",
    "heavy rain is expected tonight", "the weather is nice today", "hey, hey, slow down",
    "the computer and the phone are charging", "I left my keys on the table",
]
TEST_NEG = [
    "the computer is really slow today", "put the computer on the table", "I bought a new computer yesterday",
    "hey, can you hear me", "hey you, come and see this", "the computer room is upstairs",
    "my computer needs more memory", "they computerised the whole office", "a commuter bike", "hey, it's me",
    "where is the computer charger", "the kids play games on the computer", "can we eat at seven",
]
SPANISH_TALK = [
    "oye, ¿has visto las llaves?", "la cena está casi lista", "pon la mesa, por favor", "¿qué hora es?",
    "el ordenador está encendido", "la computadora no funciona", "hay que comprar leche y pan",
    "mañana va a llover", "¿me pasas la sal?", "ya voy, un momento", "qué rico huele esto", "apaga la tele",
    "el niño está dormido", "vamos a comer a las dos", "¿dónde está mi teléfono?", "hoy hace mucho calor",
]

# (voice dir, language of its own rules, train speaker ids or None for all, test speaker ids)
VOICES = [
    ("en_US-l2arctic-medium", "en-us", "l2", "l2"),
    ("en_US-libritts_r-medium", "en-us", range(0, 800, 2), range(800, 904, 2)),
    ("en_GB-vctk-medium", "en-gb-x-rp", range(0, 90), range(90, 109)),
    ("en_US-arctic-medium", "en-us", range(0, 14), range(14, 18)),
    ("es_ES-sharvard-medium", "es", [0, 1], []),
    ("es_ES-davefx-medium", "es", [0], []),
    ("es_ES-carlfm-x_low", "es", [0], []),
    ("es_ES-mls_9972-low", "es", [0], []),
    ("es_MX-ald-medium", "es-419", [0], []),
    ("de_DE-thorsten-medium", "de", [0], []),
    ("fr_FR-siwis-medium", "fr", [0], []),
    ("it_IT-paola-medium", "it", [0], []),
    ("es_MX-claude-high", "es-419", [], [0]),
    ("es_AR-daniela-high", "es-419", [], [0]),
    ("es_ES-mls_10246-low", "es", [], [0]),
    ("pt_BR-faber-medium", "pt-br", [], [0]),
]


def jobs(split):
    """(voice, own language, speaker, takes of the phrase) for every speaker in the split."""
    out = []
    for v, lang, tr, te in VOICES:
        cfg = json.load(open(f"{PIPER}/{v}/{v}.onnx.json"))
        ids = cfg.get("speaker_id_map") or {}
        sel = tr if split == "train" else te
        if sel == "l2":
            sel = [i for n, i in ids.items() if (n in L2_TEST) == (split == "test")]
        sel = list(sel)
        # Fewer takes per speaker for the big sets, more for the single-speaker voices; all non-native voices weigh more.
        n = 6 if len(sel) > 50 else 14 if len(sel) > 10 else 40
        if not v.startswith("en_") or "l2arctic" in v:
            n = int(n * 1.5)
        out += [(v, lang, sid, n) for sid in sel]
    return out


VOICE_CACHE = {}


def one(args):
    v, lang, sid, n, split, out = args
    if v not in VOICE_CACHE:
        VOICE_CACHE.clear()
        VOICE_CACHE[v] = PiperVoice(f"{PIPER}/{v}")
    pv = VOICE_CACHE[v]
    rng = np.random.default_rng(zlib.crc32(f"{v}/{sid}/{split}".encode()))
    native_en = v.startswith("en_") and "l2arctic" not in v
    rows = []

    def write(kind, k, x, text, phon):
        name = f"{v}-{sid}-{k}.wav"
        sf.write(f"{out}/{split}/{kind}/{name}", x, 16000, subtype="PCM_16")
        rows.append({"file": f"{kind}/{name}", "voice": v, "speaker": sid, "text": text, "phon": phon})

    def prosody():
        return dict(length=float(rng.uniform(0.8, 1.35)), noise=float(rng.uniform(0.4, 0.9)), noise_w=float(rng.uniform(0.5, 1.0)))

    for k in range(n):
        r = rng.random()
        # Native English voices: mostly English phonemes, a third read with Spanish rules (a strong Spanish accent).
        # Non-native voices: half English phonemes, half their own language's rules.
        if native_en:
            phon = "es" if r < 0.33 else lang
        else:
            phon = lang if r < 0.5 else ("en-us" if r < 0.85 else "es")
        text = PHRASES[rng.integers(len(PHRASES))]
        write("pos", k, pv.say(text, sid=sid, phon_lang=phon, **prosody()), text, phon)
    negs = TRAIN_NEG if split == "train" else TEST_NEG
    for k in range(max(3, n // 2)):
        text = negs[rng.integers(len(negs))]
        phon = lang if (native_en or rng.random() < 0.5) else "en-us"
        write("neg", k, pv.say(text, sid=sid, phon_lang=phon, **prosody()), text, phon)
    if lang.startswith("es"):
        for k in range(8):
            text = SPANISH_TALK[rng.integers(len(SPANISH_TALK))]
            write("neg", 1000 + k, pv.say(text, sid=sid, phon_lang=lang, **prosody()), text, lang)
    return rows


def main():
    out = sys.argv[1]
    n_jobs = int(sys.argv[2]) if len(sys.argv) > 2 else 3
    for split in ("train", "test"):
        for kind in ("pos", "neg"):
            os.makedirs(f"{out}/{split}/{kind}", exist_ok=True)
        todo = [(v, lang, sid, n, split, out) for v, lang, sid, n in jobs(split)]
        with Pool(n_jobs) as pool:
            rows = [r for rs in pool.imap_unordered(one, todo, chunksize=4) for r in rs]
        with open(f"{out}/{split}.json", "w") as f:
            json.dump(rows, f, indent=0)
        print(split, sum(r["file"].startswith("pos") for r in rows), "positives,",
              sum(r["file"].startswith("neg") for r in rows), "negatives", flush=True)


if __name__ == "__main__":
    main()
