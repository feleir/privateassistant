"""Piper voices (rhasspy/piper-voices on Hugging Face) run directly with ONNX Runtime, phonemised by espeak-ng.

Running the voice ourselves lets the phonemes and the voice be chosen separately, which is how accented takes are
made without hand-written accent spellings:
  - English phonemes (espeak-ng en-us / en-gb) in a non-native voice (Spanish, German, ...): the voice's own
    acoustics on English sounds it never learnt;
  - the phrase read with another language's espeak-ng rules ("hey computer" read as Spanish gives "ˈeɪ kˌomputˈeɾ"),
    in that language's voices and in English ones;
  - the multi-speaker sets: L2-ARCTIC (24 speakers whose first language is Arabic, Mandarin, Hindi, Korean, Spanish or
    Vietnamese), LibriTTS-R (904), VCTK (109), CMU Arctic (18).

Usage (library):  v = PiperVoice(dir); x = v.say("hey computer", sid=3, phon_lang="es", length=1.1)  -> 16 kHz float32
"""
import functools
import glob
import json
import os
import re
import subprocess

import numpy as np

ESPEAK = "/opt/homebrew/bin/espeak-ng"
SR = 16000


@functools.lru_cache(maxsize=4096)
def phonemes(text, lang):
    """espeak-ng IPA for one clause (no punctuation inside)."""
    out = subprocess.run([ESPEAK, "-q", "--ipa", "-v", lang, text], capture_output=True, text=True, check=True).stdout
    return " ".join(out.split())


def clause_phonemes(text, lang):
    """Phonemes for a sentence, keeping its punctuation between clauses as Piper's own phonemiser does."""
    out = []
    for part, punct in re.findall(r"([^,.!?;:]+)([,.!?;:]?)", text):
        if part.strip():
            out.append(phonemes(part.strip(), lang) + punct)
    return " ".join(out)


class PiperVoice:
    def __init__(self, voice_dir, threads=1):
        import onnxruntime as ort
        onnx = glob.glob(os.path.join(voice_dir, "*.onnx"))[0]
        with open(onnx + ".json") as f:
            self.cfg = json.load(f)
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        so.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(onnx, so, providers=["CPUExecutionProvider"])
        self.map = self.cfg["phoneme_id_map"]
        self.name = os.path.basename(onnx)[:-5]
        self.lang = self.cfg["espeak"]["voice"]
        self.speakers = self.cfg.get("num_speakers", 1)
        self.speaker_ids = self.cfg.get("speaker_id_map") or {}
        self.sr = self.cfg["audio"]["sample_rate"]
        self.inputs = {i.name for i in self.sess.get_inputs()}

    def ids(self, ph):
        pad, out = self.map["_"][0], [self.map["^"][0], self.map["_"][0]]
        for c in ph:
            if c in self.map:
                out += [self.map[c][0], pad]
        return out + [self.map["$"][0]]

    def say(self, text, sid=0, phon_lang=None, length=1.0, noise=0.667, noise_w=0.8):
        ph = clause_phonemes(text, phon_lang or self.lang)
        ids = np.array([self.ids(ph)], dtype=np.int64)
        feed = {"input": ids, "input_lengths": np.array([ids.shape[1]], dtype=np.int64),
                "scales": np.array([noise, length, noise_w], dtype=np.float32)}
        if "sid" in self.inputs:
            feed["sid"] = np.array([sid], dtype=np.int64)
        y = self.sess.run(None, feed)[0].reshape(-1).astype(np.float32)
        return resample(y, self.sr, SR)


def resample(x, src, dst):
    if src == dst:
        return x
    from math import gcd
    from scipy.signal import resample_poly
    g = gcd(int(src), int(dst))
    return resample_poly(x, dst // g, src // g).astype(np.float32)
