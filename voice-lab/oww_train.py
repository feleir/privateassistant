"""Trains openWakeWord classifiers for "hey computer" on CPU: synthetic accented takes (make_synth.py), general
negatives, and optionally the owner's takes, held out one at a time.

The model is openWakeWord's own "dnn" head (Flatten -> Linear(1536, 32) -> LayerNorm -> ReLU -> one more 32-wide block
-> sigmoid) on 16 speech embeddings (1.28 s) from its shared melspectrogram and embedding models, trained as its
train.py does (Adam, warm-up then cosine decay, a negative weight that grows during training) but on our own features.

Positives: every training take with random augmentation: a training room (seed 2; the test rooms are seed 1), noise
from LibriSpeech dev-clean (test-clean is the test set), Spanish synthetic talk or fan noise at 0-20 dB, 0.9-1.1x
speed, a random microphone response, and 0-0.25 s of whatever follows; the window ends at the phrase's end.
Negatives: the first 1 000 000 rows of openWakeWord's ACAV100M features (~360 h, multilingual speech, music, noise; the first heads used 500 000),
every window of LibriSpeech dev-clean, and every window of the training confusers (make_synth.py), augmented alike.

Models:  synth      synthetic takes only (no owner audio at all)
         synth-mined, owner-mined   the same with a second round on the negatives the first head still fires on
         owner      synthetic takes + the owner's takes x OWNER_AUG augmentations, weighted up; one model per
                    held-out take (loo-<n>.onnx, never trained on that take) plus all.onnx on every take (the one
                    the tablet would run; used for the negative sets)

Run:  ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/oww_train.py features
      ~/.cache/privateassistant-wake/venv-oww/bin/python -I voice-lab/oww_train.py train synth|owner|synth-mined|owner-mined
Writes ~/.cache/privateassistant-wake/oww/<model>/{all.onnx, loo-*.onnx, meta.json}; features in .../oww/feat/.
"""
import glob
import json
import os
import sys
import time
import zlib

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import wake_eval as we  # noqa: E402

OUT = f"{we.WAKE}/oww"
FEAT = f"{OUT}/feat"
SYNTH = f"{we.WAKE}/synth/train"
ACAV = f"{we.DL}/oww-features/openwakeword_features_ACAV100M_2000_hrs_16bit.npy"
ACAV_ROWS = int(os.environ.get("ACAV_ROWS", "1000000"))
POS_AUG = 4
OWNER_AUG = int(os.environ.get("OWNER_AUG", "300"))
STEPS = int(os.environ.get("STEPS", "30000"))
THRESHOLDS = [0.5, 0.9, 0.99, 0.999]


class Aug:
    def __init__(self, seed=2):
        self.rooms = we.rirs(60, seed=seed)
        self.speech = we.Background.from_files(we.librispeech("dev-clean")[::3], "librispeech-dev", limit_s=3600)
        es = [f for f in sorted(glob.glob(f"{SYNTH}/neg/es_*-1*.wav"))]
        self.spanish = we.Background.from_files(es, "spanish-synth") if es else self.speech

    def eq(self, x, rng):
        from scipy.signal import butter, sosfilt
        hp = butter(2, rng.uniform(80, 300), "highpass", fs=we.SR, output="sos")
        lp = butter(2, rng.uniform(3800, 7600), "lowpass", fs=we.SR, output="sos")
        return sosfilt(lp, sosfilt(hp, x)).astype(np.float32)

    def __call__(self, x, rng, pre=1.6, post=(0.0, 0.25)):
        """The phrase in a room with noise, ending `post` seconds before the clip's end."""
        if rng.random() < 0.5:
            x = we.reverb(x, self.rooms[rng.integers(len(self.rooms))]["h"])
        if rng.random() < 0.5:
            x = we.speed(x, rng.uniform(0.9, 1.1))
        if rng.random() < 0.6:
            x = self.eq(x, rng)
        x = we.scale_to(x, rng.uniform(0.1, 0.9))
        tail = int(we.SR * rng.uniform(*post))
        body = np.concatenate([np.zeros(int(we.SR * pre), np.float32), x, np.zeros(tail, np.float32)])
        ref = np.sqrt(np.mean(x ** 2)) + 1e-9
        floor = we.colored(len(body), rng, rng.uniform(0.5, 2.0))
        body += floor * ref / np.sqrt(np.mean(floor ** 2)) / 10 ** (rng.uniform(25, 50) / 20)
        r = rng.random()
        if r < 0.7:
            bg = (self.speech if r < 0.4 else self.spanish if r < 0.5 else None)
            b = bg.take(len(body), rng) if bg else we.colored(len(body), rng, rng.uniform(0.5, 2.0))
            body += b * ref / (np.sqrt(np.mean(b ** 2)) + 1e-9) / 10 ** (rng.uniform(0, 20) / 20)
        return np.clip(body, -1, 1).astype(np.float32)


def last_window(feats, x):
    """The 16 embeddings (1.28 s) ending at the end of x."""
    e = feats.embeddings(x)
    return e[-16:] if len(e) >= 16 else None


def all_windows(feats, x, stride=2):
    e = feats.embeddings(x)
    if len(e) < 16:
        return np.zeros((0, 16, 96), np.float16)
    return np.lib.stride_tricks.sliding_window_view(e, (16, 96))[::stride, 0].astype(np.float16)


def cmd_features():
    os.makedirs(FEAT, exist_ok=True)
    feats, aug = we.OwwFeatures(threads=2), Aug()
    rows = json.load(open(f"{SYNTH}.json"))
    pos = [r for r in rows if r["file"].startswith("pos/")]
    neg = [r for r in rows if r["file"].startswith("neg/")]
    t0 = time.time()
    if not os.path.exists(f"{FEAT}/synth_pos.npy"):
        P = []
        for i, r in enumerate(pos):
            x = we.load(f"{SYNTH}/{r['file']}")
            for k in range(POS_AUG):
                rng = np.random.default_rng(zlib.crc32(f"{r['file']}/{k}".encode()))
                w = last_window(feats, aug(x, rng))
                if w is not None:
                    P.append(w.astype(np.float16))
            if i % 500 == 0:
                print("pos", i, len(pos), f"{time.time() - t0:.0f} s", flush=True)
        np.save(f"{FEAT}/synth_pos.npy", np.stack(P))
    if not os.path.exists(f"{FEAT}/synth_neg.npy"):
        N = []
        for i, r in enumerate(neg):
            x = we.load(f"{SYNTH}/{r['file']}")
            for k in range(3):
                rng = np.random.default_rng(zlib.crc32(f"{r['file']}/{k}".encode()))
                N.append(all_windows(feats, aug(x, rng, pre=1.0, post=(0.3, 1.0))))
        np.save(f"{FEAT}/synth_neg.npy", np.concatenate(N))
        print("confuser windows", sum(len(n) for n in N), flush=True)
    if not os.path.exists(f"{FEAT}/libri_dev.npy"):
        N = []
        chapters = sorted({os.path.dirname(f) for f in we.librispeech("dev-clean")})[::2]  # about 2.7 h
        for c in chapters:
            x = np.concatenate([we.load(f) for f in sorted(glob.glob(c + "/*.flac"))])
            N.append(all_windows(feats, x, stride=3))
        np.save(f"{FEAT}/libri_dev.npy", np.concatenate(N))
        print("dev-clean windows", sum(len(n) for n in N), f"{time.time() - t0:.0f} s", flush=True)


def owner_windows(takes, feats, aug, tag):
    out = []
    for tid, x in takes:
        for k in range(OWNER_AUG):
            rng = np.random.default_rng(zlib.crc32(f"{tag}/{tid}/{k}".encode()))
            w = last_window(feats, aug(x, rng) if k else np.concatenate([np.zeros(we.SR * 2, np.float32), x]))
            if w is not None:
                out.append(w.astype(np.float16))
    return np.stack(out)


def acav():
    """The fetched head of the ACAV100M feature file: its header still gives the full shape, so map it by hand."""
    rows = min(ACAV_ROWS, (os.path.getsize(ACAV) - 128) // (16 * 96 * 2))
    return np.memmap(ACAV, dtype="<f2", mode="r", offset=128, shape=(rows, 16, 96))


def train_head(pos, neg_sets, pos_weight=None, steps=STEPS, seed=0, net=None, lr_max=1e-3, max_w=1000.0, share=None):
    """openWakeWord's DNN head trained on (pos, negatives). neg_sets: list of arrays sampled in proportion `share`.
    net: continue training this one (the second, hard-negative round)."""
    import torch
    from torch import nn
    torch.manual_seed(seed)
    torch.set_num_threads(2)
    rng = np.random.default_rng(seed)

    class Block(nn.Module):
        def __init__(self, d):
            super().__init__()
            self.fcn_layer, self.relu, self.layer_norm = nn.Linear(d, d), nn.ReLU(), nn.LayerNorm(d)

        def forward(self, x):
            return self.relu(self.layer_norm(self.fcn_layer(x)))

    class Net(nn.Module):
        def __init__(self, d=32):
            super().__init__()
            self.flatten = nn.Flatten()
            self.layer1, self.relu1, self.layernorm1 = nn.Linear(16 * 96, d), nn.ReLU(), nn.LayerNorm(d)
            self.blocks = nn.ModuleList([Block(d)])
            self.last_layer, self.last_act = nn.Linear(d, 1), nn.Sigmoid()

        def forward(self, x):
            x = self.relu1(self.layernorm1(self.layer1(self.flatten(x))))
            for b in self.blocks:
                x = b(x)
            return self.last_act(self.last_layer(x))

    net = net or Net()
    net.train()
    opt = torch.optim.Adam(net.parameters(), lr=1e-4)
    warm, hold = steps // 5, steps // 3
    neg_w = np.linspace(1, max_w, steps)
    sizes = [len(n) for n in neg_sets]
    share = np.array(share or [0.6, 0.2, 0.2][:len(neg_sets)])
    share = share / share.sum()
    pw = None if pos_weight is None else torch.tensor(pos_weight, dtype=torch.float32)
    for step in range(steps):
        if step < warm:
            lr = lr_max * step / warm
        elif step < warm + hold:
            lr = lr_max
        else:
            lr = 0.5 * lr_max * (1 + np.cos(np.pi * (step - warm - hold) / (steps - warm - hold)))
        for g in opt.param_groups:
            g["lr"] = lr
        pi = rng.integers(0, len(pos), 128)
        xb = [pos[pi]]
        for n, s, sh in zip(neg_sets, sizes, share):
            xb.append(np.asarray(n[np.sort(rng.integers(0, s, int(512 * sh)))]))
        x = torch.from_numpy(np.concatenate(xb).astype(np.float32))
        y = torch.cat([torch.ones(128), torch.zeros(len(x) - 128)])
        p = net(x).squeeze(1).clamp(1e-6, 1 - 1e-6)
        w = torch.cat([pw[pi] if pw is not None else torch.ones(128), torch.full((len(x) - 128,), float(neg_w[step]))])
        # As openWakeWord: only the examples it still gets wrong count (hard examples), negatives weighted up over time.
        wrong = ((y == 1) & (p < 0.9)) | ((y == 0) & (p > 0.1))
        if wrong.sum() == 0:
            continue
        loss = (nn.functional.binary_cross_entropy(p[wrong], y[wrong], reduction="none") * w[wrong]).sum() / w[wrong].sum()
        opt.zero_grad()
        loss.backward()
        opt.step()
    return net


def hard_negatives(net, neg_sets, bar=0.1, cap=60000):
    """Every negative window the head still scores above `bar` (false-wake candidates), at most `cap`."""
    import torch
    net.eval()
    out = []
    with torch.no_grad():
        for n in neg_sets:
            for i in range(0, len(n), 20000):
                x = torch.from_numpy(np.asarray(n[i:i + 20000], dtype=np.float32))
                p = net(x).squeeze(1).numpy()
                out.append(np.asarray(n[i:i + 20000])[p > bar].astype(np.float16))
    h = np.concatenate(out)
    return h[np.random.default_rng(0).permutation(len(h))[:cap]]


def train_mined(pos, negs, seed=0):
    """Two rounds, as openWakeWord's auto_train does in spirit: a first head, then the negatives it still fires on
    are mined and it trains on, with them as a quarter of each batch and the negative weight growing to 3000."""
    net = train_head(pos, negs, seed=seed)
    hard = hard_negatives(net, negs)
    net = train_head(pos, negs + [hard], seed=seed + 1, net=net, lr_max=3e-4, max_w=3000.0, share=[0.45, 0.15, 0.15, 0.25])
    return net, len(hard)


def export(net, path):
    import torch
    net.eval()
    torch.onnx.export(net, torch.zeros(1, 16, 96), path, input_names=["input"], output_names=["score"],
                      dynamic_axes={"input": {0: "batch"}, "score": {0: "batch"}}, opset_version=13, dynamo=False)


def cmd_train(kind):
    os.makedirs(f"{OUT}/{kind}", exist_ok=True)
    pos = np.load(f"{FEAT}/synth_pos.npy")
    negs = [acav(),np.load(f"{FEAT}/libri_dev.npy"), np.load(f"{FEAT}/synth_neg.npy")]
    meta = {"name": kind, "thresholds": THRESHOLDS, "steps": STEPS, "synth_pos": len(pos),
            "neg": {"acav": len(negs[0]), "libri_dev": len(negs[1]), "confusers": len(negs[2])}, "loo": {}}
    t0 = time.time()
    mined = kind.endswith("-mined")
    fit = (lambda P: train_mined(P, negs)[0]) if mined else (lambda P: train_head(P, negs, seed=0))
    if kind.startswith("synth"):
        export(fit(pos), f"{OUT}/{kind}/all.onnx")
    else:
        feats, aug = we.OwwFeatures(threads=2), Aug(seed=3)
        info = json.load(open(f"{we.WAKE}/compare/teach.json"))
        clips = {c["id"]: c["audio"] for c in we.owner_clips()}
        takes = [(i, clips[i]) for i in info["positives"]]
        win = {tid: owner_windows([(tid, x)], feats, aug, "owner") for tid, x in takes}
        meta["owner_aug"] = OWNER_AUG
        for held, _ in [(None, None)] + takes:
            tr = [w for tid, w in win.items() if tid != held]
            own = np.concatenate(tr)
            # Repeated so that the owner's windows are about a quarter of the positives, whatever their count.
            rep = max(1, int(0.33 * len(pos) / len(own)))
            net = fit(np.concatenate([pos] + [own] * rep))
            name = "all.onnx" if held is None else f"loo-{held.replace('/', '_')}.onnx"
            export(net, f"{OUT}/{kind}/{name}")
            if held is not None:
                meta["loo"][held] = name
            print("trained", name, f"{time.time() - t0:.0f} s", flush=True)
    meta["train_seconds"] = time.time() - t0
    with open(f"{OUT}/{kind}/meta.json", "w") as f:
        json.dump(meta, f, indent=1)
    print("done", kind, f"{time.time() - t0:.0f} s")


if __name__ == "__main__":
    if sys.argv[1] == "features":
        cmd_features()
    else:
        cmd_train(sys.argv[2])
