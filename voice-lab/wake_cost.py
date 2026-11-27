"""CPU cost of each always-on wake detector on the Mac, one thread, fed in the app's 100 ms pieces.

Prints the real-time factor (audio seconds per CPU second; process time, so other load on the Mac matters less) and
the share of one core each needs. The tablet estimate in docs/WAKE-WORD.md scales these by the MT8189's single-core
speed relative to the M2.

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/wake_cost.py [OWW_HEAD.onnx]
"""
import os
import sys
import time

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import wake_eval as we  # noqa: E402
import wake_trials as wt  # noqa: E402

SR = we.SR


def cpu(fn):
    t = time.process_time()
    fn()
    return time.process_time() - t


def main():
    x = wt.stream_audio(we.librispeech("test-clean")[:40])[: SR * 180]
    secs = len(x) / SR
    rows = []
    for paths in (4, 16, 32):
        k = we.Kws([(we.STANDARD, 0.25)], "k", paths=paths)
        rows.append((f"sherpa-onnx KWS 3.3M, beam {paths}", secs / cpu(lambda: k.run(x))))
    k8 = we.Kws([(we.STANDARD, 0.25)], "k", paths=16, int8=True)
    rows.append(("sherpa-onnx KWS 3.3M int8, beam 16", secs / cpu(lambda: k8.run(x))))
    if len(sys.argv) > 1:
        import onnxruntime as ort
        f = we.OwwFeatures(threads=1)
        so = ort.SessionOptions()
        so.intra_op_num_threads = 1
        head = ort.InferenceSession(sys.argv[1], so, providers=["CPUExecutionProvider"])

        def stream():
            # As openWakeWord's streaming code: every 80 ms, mel for the new audio, one embedding, one head call.
            mel_hist = np.ones((76, 32), np.float32)
            emb_hist = np.zeros((16, 96), np.float32)
            step = 1280
            for i in range(0, len(x) - 480 - step, step):
                m = f.melspec(x[i:i + step + 480])[-8:]
                mel_hist = np.concatenate([mel_hist[8:], m])
                e = f.emb.run(None, {"input_1": mel_hist[None, :, :, None]})[0].reshape(96)
                emb_hist = np.concatenate([emb_hist[1:], e[None]])
                head.run(None, {head.get_inputs()[0].name: emb_hist[None]})
        rows.append(("openWakeWord (mel + embedding + head), streaming", secs / cpu(stream)))
    ms = we.Moonshine(threads=1)
    seg = x[: SR * 2]
    n = 10
    t = cpu(lambda: [ms.text(seg) for _ in range(n)])
    print(f"Moonshine Tiny check of a 2 s window: {1000 * t / n:.0f} ms CPU")
    for name, rtf in rows:
        print(f"{name}: {rtf:.0f}x real time, {100 / rtf:.1f} % of one core")


if __name__ == "__main__":
    main()
