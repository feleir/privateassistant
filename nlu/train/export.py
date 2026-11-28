"""Writes the trained model in the format the Kotlin encoder reads, plus parity fixtures.

    python export.py --run runs/l4h256 --assets ../assets/nlu/en --fixtures ../src/test/resources/parity

--assets is the language pack's folder, nlu/assets/<nlu> with <nlu> from its pack.properties (nlu/en for English).

model.bin: 8 bytes "PANLU\\1\\0\\0", a little-endian uint32 header length, a UTF-8 JSON header,
then the tensors, each 4-byte aligned. Matrices are int8 with one float32 scale per row
(symmetric, per output channel); biases and layer norms stay float32.

The fixtures hold WordPiece ids for a few hundred sentences and the logits of a NumPy forward pass
over the *quantised* weights, which the Kotlin tests must reproduce. This script also reports how
much quantisation changes the predictions against the float model.
"""
import argparse
import json
import math
import os
import struct

import numpy as np
import torch
from transformers import AutoTokenizer

from train import JointModel, load_dev, load_jsonl

MAGIC = b"PANLU\x01\x00\x00"


def quantise(w):
    w = w.astype(np.float32)
    scale = np.abs(w).max(axis=1) / 127.0
    scale[scale == 0] = 1.0
    q = np.clip(np.round(w / scale[:, None]), -127, 127).astype(np.int8)
    return q, scale.astype(np.float32)


def collect(state, layers, max_len):
    """(name, array, quantise?) in the order the Kotlin loader expects them by name."""
    p = "encoder."
    out = [
        ("word", state[p + "embeddings.word_embeddings.weight"], True),
        ("position", state[p + "embeddings.position_embeddings.weight"][:max_len], True),
        ("type", state[p + "embeddings.token_type_embeddings.weight"][:1], False),
        ("emb_ln.g", state[p + "embeddings.LayerNorm.weight"], False),
        ("emb_ln.b", state[p + "embeddings.LayerNorm.bias"], False),
    ]
    for i in range(layers):
        L = f"{p}encoder.layer.{i}."
        for short, name in (("q", "attention.self.query"), ("k", "attention.self.key"), ("v", "attention.self.value"),
                            ("o", "attention.output.dense"), ("ff1", "intermediate.dense"), ("ff2", "output.dense")):
            out.append((f"l{i}.{short}.w", state[L + name + ".weight"], True))
            out.append((f"l{i}.{short}.b", state[L + name + ".bias"], False))
        out.append((f"l{i}.ln1.g", state[L + "attention.output.LayerNorm.weight"], False))
        out.append((f"l{i}.ln1.b", state[L + "attention.output.LayerNorm.bias"], False))
        out.append((f"l{i}.ln2.g", state[L + "output.LayerNorm.weight"], False))
        out.append((f"l{i}.ln2.b", state[L + "output.LayerNorm.bias"], False))
    out += [("intent.w", state["intent.weight"], True), ("intent.b", state["intent.bias"], False),
            ("slot.w", state["slot.weight"], True), ("slot.b", state["slot.bias"], False)]
    return [(n, a.detach().numpy().astype(np.float32), q) for n, a, q in out]


def write(path, header, tensors):
    blobs, entries, offset = [], [], 0

    def add(data):
        nonlocal offset
        pad = (-offset) % 4
        if pad:
            blobs.append(b"\0" * pad)
            offset += pad
        start = offset
        blobs.append(data)
        offset += len(data)
        return start

    deq = {}
    for name, arr, q in tensors:
        if q:
            qa, scale = quantise(arr)
            e = {"name": name, "shape": list(arr.shape), "dtype": "i8", "offset": add(qa.tobytes())}
            e["scales"] = add(scale.astype("<f4").tobytes())
            deq[name] = qa.astype(np.float32) * scale[:, None]
        else:
            e = {"name": name, "shape": list(arr.shape), "dtype": "f32", "offset": add(arr.astype("<f4").tobytes())}
            deq[name] = arr
        entries.append(e)
    header = dict(header, tensors=entries)
    h = json.dumps(header, separators=(",", ":")).encode()
    with open(path, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack("<I", len(h)))
        f.write(h)
        # Tensor offsets count from the first byte after the header.
        f.write(b"".join(blobs))
    return deq


def erf(x):
    # Abramowitz and Stegun 7.1.26, the same formula as the Kotlin encoder (error below 1.5e-7).
    sign = np.sign(x)
    a = np.abs(x)
    t = 1.0 / (1.0 + 0.3275911 * a)
    y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * np.exp(-a * a)
    return sign * y


def layer_norm(x, g, b, eps):
    m = x.mean(-1, keepdims=True)
    v = ((x - m) ** 2).mean(-1, keepdims=True)
    return (x - m) / np.sqrt(v + eps) * g + b


def forward(w, cfg, ids):
    """NumPy reference of the Kotlin forward pass (same weights, same order of operations)."""
    h = cfg["hidden"]
    heads = cfg["heads"]
    dh = h // heads
    x = w["word"][ids] + w["position"][: len(ids)] + w["type"][0]
    x = layer_norm(x, w["emb_ln.g"], w["emb_ln.b"], cfg["eps"])
    for i in range(cfg["layers"]):
        def lin(name, v):
            return v @ w[f"l{i}.{name}.w"].T + w[f"l{i}.{name}.b"]
        q, k, v = lin("q", x), lin("k", x), lin("v", x)
        ctx = np.zeros_like(x)
        for hh in range(heads):
            s = slice(hh * dh, (hh + 1) * dh)
            sc = q[:, s] @ k[:, s].T / math.sqrt(dh)
            sc = np.exp(sc - sc.max(-1, keepdims=True))
            sc /= sc.sum(-1, keepdims=True)
            ctx[:, s] = sc @ v[:, s]
        x = layer_norm(x + lin("o", ctx), w[f"l{i}.ln1.g"], w[f"l{i}.ln1.b"], cfg["eps"])
        f = lin("ff1", x)
        f = 0.5 * f * (1 + erf(f / math.sqrt(2)))
        x = layer_norm(x + lin("ff2", f), w[f"l{i}.ln2.g"], w[f"l{i}.ln2.b"], cfg["eps"])
    return x[0] @ w["intent.w"].T + w["intent.b"], x @ w["slot.w"].T + w["slot.b"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True)
    ap.add_argument("--assets", required=True)
    ap.add_argument("--fixtures", required=True)
    ap.add_argument("--data", required=True, help="generated data folder, for parity sentences and the quantisation check")
    ap.add_argument("--dev", required=True)
    args = ap.parse_args()

    ck = torch.load(os.path.join(args.run, "model.pt"), weights_only=False)
    c = ck["config"]
    cfg = {"layers": c["num_hidden_layers"], "hidden": c["hidden_size"], "heads": c["num_attention_heads"],
           "intermediate": c["intermediate_size"], "vocab": c["vocab_size"], "max_positions": c["max_position_embeddings"],
           "eps": c["layer_norm_eps"], "max_len": 40}
    header = {"config": cfg, "intents": ck["intents"], "slots": ck["slots"], "base": ck["base"]}
    os.makedirs(args.assets, exist_ok=True)
    state = ck["state"]
    deq = write(os.path.join(args.assets, "model.bin"), header, collect(state, cfg["layers"], cfg["max_len"]))
    tok = AutoTokenizer.from_pretrained(args.run)
    vocab = [t for t, _ in sorted(tok.get_vocab().items(), key=lambda kv: kv[1])]
    with open(os.path.join(args.assets, "vocab.txt"), "w") as f:
        f.write("\n".join(vocab) + "\n")

    # Sentences for parity: the dev set, validation samples, and awkward text for the tokenizer.
    val = load_jsonl(os.path.join(args.data, "val.jsonl"))
    sents = [" ".join(r["words"]) for r in load_dev(args.dev)]
    sents += [" ".join(r["words"]) for r in val[:300]]
    sents += ["Turn ON the Café lights!!", "what's the weather in São Paulo?", "set the kitchen to 40%...",
              "it's   2:30\tnow", "naïve résumé coöperate", "日本 tokyo", "ŝtrange ünïcode ß", "a" * 120,
              "don't-stop", "50/50 brightness", " nbsp here", "emoji 💡 lamp", "", "   "]
    model = JointModel(ck["base"], len(ck["intents"]), len(ck["slots"]))
    model.load_state_dict(state)
    model.eval()
    fixtures, agree, n = [], 0, 0
    for s in sents:
        ids = tok(s, truncation=True, max_length=cfg["max_len"])["input_ids"]
        li, ls = forward(deq, cfg, np.array(ids))
        with torch.no_grad():
            x = torch.tensor([ids])
            fi, fs = model(x, torch.ones_like(x))
        same = int(np.argmax(li)) == int(fi[0].argmax()) and (np.argmax(ls, -1) == fs[0].argmax(-1).numpy()).all()
        agree += bool(same)
        n += 1
        fixtures.append({"text": s, "ids": ids, "intent_logits": [round(float(v), 5) for v in li],
                         "slot_argmax": np.argmax(ls, -1).tolist(), "slot_logits_first": [round(float(v), 5) for v in ls[0]]})
    os.makedirs(args.fixtures, exist_ok=True)
    with open(os.path.join(args.fixtures, "parity.json"), "w") as f:
        json.dump(fixtures, f)
    size = os.path.getsize(os.path.join(args.assets, "model.bin"))
    print(f"model.bin {size / 1e6:.2f} MB; int8 and float models agree on {agree} of {n} parity sentences")


if __name__ == "__main__":
    main()
