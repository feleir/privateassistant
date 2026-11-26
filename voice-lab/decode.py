"""Decodes recordings with the wake-word model itself, as a plain recogniser: how does the model hear this speaker?

Run:  ~/.cache/privateassistant-wake-venv/bin/python -I voice-lab/decode.py MODEL_DIR a.wav [b.wav ...]
"""
import sys

import numpy as np
import sherpa_onnx
import soundfile as sf

ENC = "encoder-epoch-12-avg-2-chunk-16-left-64.onnx"
DEC = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
JOIN = "joiner-epoch-12-avg-2-chunk-16-left-64.onnx"


def recognizer(model, method="greedy_search", paths=4):
    return sherpa_onnx.OnlineRecognizer.from_transducer(
        tokens=f"{model}/tokens.txt", encoder=f"{model}/{ENC}", decoder=f"{model}/{DEC}", joiner=f"{model}/{JOIN}",
        num_threads=1, decoding_method=method, max_active_paths=paths, model_type="zipformer2",
    )


def decode(rec, x, sr=16000):
    s = rec.create_stream()
    s.accept_waveform(sr, x)
    # Trailing silence flushes the streaming encoder's look-ahead.
    s.accept_waveform(sr, np.zeros(int(sr * 0.6), dtype=np.float32))
    s.input_finished()
    while rec.is_ready(s):
        rec.decode_stream(s)
    # The result spells the word-start mark "▁" as a space; the keyword file needs it back.
    return ["▁" + t[1:] if t.startswith(" ") else t for t in rec.get_result_all(s).tokens]


if __name__ == "__main__":
    model = sys.argv[1]
    for method in ("greedy_search", "modified_beam_search"):
        rec = recognizer(model, method)
        for f in sys.argv[2:]:
            x, sr = sf.read(f, dtype="float32")
            if x.ndim > 1:
                x = x[:, 0]
            print(method, f.split("/")[-1], " ".join(decode(rec, x, sr)))
