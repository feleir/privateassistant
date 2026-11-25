"""Fine-tunes a small BERT encoder for joint intent classification and slot tagging.

    python train.py --data data/generated --base google/bert_uncased_L-4_H-256_A-4 --out runs/l4h256

The intent comes from the [CLS] vector; every WordPiece token gets a BIO slot label (the first
piece of a word carries the word's label, later pieces continue it). Saves model.pt with the
weights, the label lists and the encoder configuration, and prints validation and dev scores.
"""
import argparse
import json
import math
import os
import random
import re
import time

import numpy as np
import torch
from torch import nn
from transformers import AutoModel, AutoTokenizer

MAX_LEN = 40
# Intents whose slots the app never uses; their tags are not scored.
NO_SLOTS = {"other", "nothing", "ask", "correct_other", "correct_less"}


class JointModel(nn.Module):
    def __init__(self, base, n_intents, n_slots, dropout=0.1):
        super().__init__()
        self.encoder = AutoModel.from_pretrained(base, add_pooling_layer=False) if isinstance(base, str) else base
        h = self.encoder.config.hidden_size
        self.drop = nn.Dropout(dropout)
        self.intent = nn.Linear(h, n_intents)
        self.slot = nn.Linear(h, n_slots)

    def forward(self, ids, mask):
        x = self.encoder(input_ids=ids, attention_mask=mask).last_hidden_state
        x = self.drop(x)
        return self.intent(x[:, 0]), self.slot(x)


def is_punct(piece):
    return not any(c.isalnum() for c in piece.replace("##", ""))


def encode(tok, words, labels, slot_index):
    """WordPiece ids and per-token slot label ids for one labelled sentence."""
    enc = tok(words, is_split_into_words=True, truncation=True, max_length=MAX_LEN)
    pieces = tok.convert_ids_to_tokens(enc["input_ids"])
    out, prev = [], None
    for piece, wid in zip(pieces, enc.word_ids()):
        if wid is None or is_punct(piece):
            out.append(slot_index["O"])
        else:
            lab = labels[wid]
            if wid == prev and lab != "O":
                lab = "I-" + lab[2:]
            out.append(slot_index[lab])
        prev = wid
    return enc["input_ids"], out


def load_jsonl(path):
    with open(path) as f:
        return [json.loads(l) for l in f]


_MARK = re.compile(r"\[([^\]]+)\]\((\w+)\)")


def load_dev(path):
    """Hand-written dev set: intent<TAB>text with [words](slot) marks."""
    rows = []
    with open(path) as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            intent, text = line.split("\t")
            words, labels, pos = [], [], 0
            for m in _MARK.finditer(text):
                for w in text[pos:m.start()].split():
                    words.append(w)
                    labels.append("O")
                for i, w in enumerate(m.group(1).split()):
                    words.append(w)
                    labels.append(("B-" if i == 0 else "I-") + m.group(2))
                pos = m.end()
            for w in text[pos:].split():
                words.append(w)
                labels.append("O")
            rows.append({"intent": intent, "words": words, "labels": labels})
    return rows


def batches(items, size, shuffle, rng):
    idx = list(range(len(items)))
    if shuffle:
        rng.shuffle(idx)
        # Similar lengths together (within pools of 50 batches) waste less time on padding.
        pool = size * 50
        idx = [j for p in range(0, len(idx), pool) for j in sorted(idx[p:p + pool], key=lambda k: len(items[k][0]))]
        starts = list(range(0, len(idx), size))
        rng.shuffle(starts)
    else:
        starts = list(range(0, len(idx), size))
    for i in starts:
        chunk = [items[j] for j in idx[i:i + size]]
        n = max(len(c[0]) for c in chunk)
        ids = torch.zeros(len(chunk), n, dtype=torch.long)
        mask = torch.zeros(len(chunk), n, dtype=torch.long)
        slots = torch.full((len(chunk), n), -100, dtype=torch.long)
        intents = torch.tensor([c[2] for c in chunk])
        for k, (a, s, _) in enumerate(chunk):
            ids[k, :len(a)] = torch.tensor(a)
            mask[k, :len(a)] = 1
            slots[k, :len(s)] = torch.tensor(s)
        yield ids, mask, slots, intents


def spans(pieces, labels):
    """(slot, text) spans from token labels, the same way the Kotlin decoder reads them."""
    out, cur, cur_slot = [], [], None
    for p, l in zip(pieces, labels):
        if l == "O" or p in ("[CLS]", "[SEP]"):
            if cur:
                out.append((cur_slot, cur))
            cur, cur_slot = [], None
            continue
        kind, slot = l[:1], l[2:]
        if kind == "B" or slot != cur_slot or (not cur and kind == "I"):
            if cur:
                out.append((cur_slot, cur))
            cur, cur_slot = [p], slot
        else:
            cur.append(p)
    if cur:
        out.append((cur_slot, cur))
    joined = {}
    for slot, ps in out:
        text = " ".join(ps).replace(" ##", "")
        joined[slot] = (joined[slot] + " " + text) if slot in joined else text
    return joined


IGNORED = {"the", "a", "an", "my", "our", "light", "lights", "lamp", "lamps", "lighting", "brightness", "scene", "mode",
            "white", "by", "percent", "per", "cent", "%", ".", ",", "?", "!"}


def normalise(slots):
    out = {}
    for k, v in slots.items():
        words = [w for w in v.split() if w not in IGNORED]
        if words:
            out[k] = " ".join(words)
    return out


@torch.no_grad()
def evaluate(model, tok, items, intents, slot_names, rows=None, threshold_report=False):
    model.eval()
    correct = exact = 0
    probs_all, ok_all, gold_other, pred_other = [], [], [], []
    results = []
    # Sorted by length and batched without padding inside a batch, so results equal one-by-one runs.
    order = sorted(range(len(items)), key=lambda i: len(items[i][0]))
    outputs = [None] * len(items)
    i = 0
    while i < len(order):
        j = i
        while j < len(order) and j - i < 128 and len(items[order[j]][0]) == len(items[order[i]][0]):
            j += 1
        x = torch.tensor([items[order[k]][0] for k in range(i, j)])
        li, ls = model(x, torch.ones_like(x))
        for n, k in enumerate(range(i, j)):
            outputs[order[k]] = (li[n], ls[n])
        i = j
    for k, (ids, s, it) in enumerate(items):
        li0, ls0 = outputs[k]
        pi = torch.softmax(li0, -1)
        ps = torch.softmax(ls0, -1)
        intent = int(pi.argmax())
        slot_pred = ps.argmax(-1).tolist()
        # As the Kotlin decoder: per token, the probability of the chosen slot type (B- and I- together).
        types = [n if n == "O" else n[2:] for n in slot_names]
        tok_conf = [float(sum(ps[t, j] for j in range(len(types)) if types[j] == types[int(ps[t].argmax())]))
                    for t in range(1, len(ids) - 1)]
        conf = min([float(pi.max())] + tok_conf)
        pieces = tok.convert_ids_to_tokens(ids)
        gold = spans(pieces, [slot_names[i] for i in s])
        got = spans(pieces, [slot_names[i] for i in slot_pred])
        # "device" only marks the words naming the TV; the hand-written sets do not mark it.
        gold.pop("device", None)
        got.pop("device", None)
        # Words the app ignores in a value anyway ("the", "lights", "scene") do not make it wrong.
        gold, got = normalise(gold), normalise(got)
        good_intent = intent == it
        good = good_intent and (gold == got or intents[it] in NO_SLOTS)
        correct += good_intent
        exact += good
        probs_all.append(conf)
        ok_all.append(good)
        gold_other.append(intents[it] == "other")
        pred_other.append(intents[intent] == "other")
        results.append((intents[it], intents[intent], conf, gold, got))
    n = len(items)
    stats = {"intent_acc": correct / n, "exact": exact / n}
    if threshold_report:
        curve = []
        for t in [0.0, 0.3, 0.5, 0.6, 0.7, 0.8, 0.85, 0.9, 0.95, 0.97, 0.99]:
            acted = [i for i in range(n) if not pred_other[i] and probs_all[i] >= t]
            in_domain = [i for i in range(n) if not gold_other[i]]
            wrong = [i for i in acted if not ok_all[i]]
            wrong_on_other = [i for i in acted if gold_other[i]]
            curve.append({
                "threshold": t,
                "coverage": len([i for i in acted if not gold_other[i]]) / max(1, len(in_domain)),
                "accuracy_when_acting": 1 - len(wrong) / max(1, len(acted)),
                "acted_on_other": len(wrong_on_other) / max(1, sum(gold_other)),
            })
        stats["curve"] = curve
    stats["results"] = results
    return stats


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True)
    ap.add_argument("--dev", default=None)
    ap.add_argument("--base", default="google/bert_uncased_L-4_H-256_A-4")
    ap.add_argument("--out", required=True)
    ap.add_argument("--epochs", type=float, default=4)
    ap.add_argument("--lr", type=float, default=1e-4)
    ap.add_argument("--batch", type=int, default=64)
    ap.add_argument("--seed", type=int, default=13)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--init", default=None,
                    help="model.pt of an earlier run with the same labels, to continue training from")
    ap.add_argument("--train-embeddings", action="store_true",
                    help="also fine-tune the word embeddings (slow: Adam then updates the whole 30k-word table every step)")
    args = ap.parse_args()

    random.seed(args.seed)
    np.random.seed(args.seed)
    torch.manual_seed(args.seed)
    torch.set_num_threads(args.threads)
    torch.use_deterministic_algorithms(True)

    train_rows = load_jsonl(os.path.join(args.data, "train.jsonl"))
    val_rows = load_jsonl(os.path.join(args.data, "val.jsonl"))
    dev_rows = load_dev(args.dev) if args.dev else []
    intents = sorted({r["intent"] for r in train_rows})
    slot_types = sorted({l[2:] for r in train_rows for l in r["labels"] if l != "O"})
    slot_names = ["O"] + [f"{p}-{s}" for s in slot_types for p in "BI"]
    intent_index = {n: i for i, n in enumerate(intents)}
    slot_index = {n: i for i, n in enumerate(slot_names)}

    tok = AutoTokenizer.from_pretrained(args.base)

    def prep(rows):
        out = []
        for r in rows:
            if r["intent"] not in intent_index:
                continue
            ids, s = encode(tok, r["words"], r["labels"], slot_index)
            out.append((ids, s, intent_index[r["intent"]]))
        return out

    train, val, dev = prep(train_rows), prep(val_rows), prep(dev_rows)
    model = JointModel(args.base, len(intents), len(slot_names))
    if args.init:
        ck = torch.load(args.init, weights_only=False)
        if ck["intents"] != intents or ck["slots"] != slot_names:
            raise SystemExit("--init has different labels")
        model.load_state_dict(ck["state"])
    if not args.train_embeddings:
        # Frozen pretrained word vectors keep what BERT knows about words the generator never used.
        model.encoder.embeddings.word_embeddings.weight.requires_grad_(False)
    params = sum(p.numel() for p in model.parameters())
    print(f"{args.base}: {params / 1e6:.1f}M parameters, {len(intents)} intents, {len(slot_names)} slot labels, "
          f"{len(train)} train / {len(val)} val / {len(dev)} dev")

    steps = int(math.ceil(len(train) / args.batch) * args.epochs)
    no_decay = ["bias", "LayerNorm.weight"]
    groups = [
        {"params": [p for n, p in model.named_parameters() if p.requires_grad and not any(x in n for x in no_decay)], "weight_decay": 0.01},
        {"params": [p for n, p in model.named_parameters() if p.requires_grad and any(x in n for x in no_decay)], "weight_decay": 0.0},
    ]
    opt = torch.optim.AdamW(groups, lr=args.lr, foreach=True)
    warm = max(1, int(steps * 0.06))
    sched = torch.optim.lr_scheduler.LambdaLR(opt, lambda s: min((s + 1) / warm, max(0.0, (steps - s) / (steps - warm))))
    ce = nn.CrossEntropyLoss()
    ce_slot = nn.CrossEntropyLoss(ignore_index=-100)
    rng = random.Random(args.seed)
    step, start = 0, time.time()
    log = []
    epoch = 0
    while step < steps:
        model.train()
        for ids, mask, slots, it in batches(train, args.batch, True, rng):
            li, ls = model(ids, mask)
            loss = ce(li, it) + ce_slot(ls.reshape(-1, ls.shape[-1]), slots.reshape(-1))
            opt.zero_grad()
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            step += 1
            if step >= steps:
                break
        epoch += 1
        v = evaluate(model, tok, val, intents, slot_names)
        d = evaluate(model, tok, dev, intents, slot_names) if dev else {"intent_acc": 0, "exact": 0}
        entry = {"epoch": epoch, "loss": float(loss.detach()), "val_intent": v["intent_acc"], "val_exact": v["exact"],
                 "dev_intent": d["intent_acc"], "dev_exact": d["exact"], "minutes": (time.time() - start) / 60}
        log.append(entry)
        print(json.dumps(entry), flush=True)
        # Saved after every epoch, so an interrupted run still leaves a usable model.
        os.makedirs(args.out, exist_ok=True)
        torch.save({"state": model.state_dict(), "intents": intents, "slots": slot_names, "base": args.base,
                    "config": model.encoder.config.to_dict(), "epoch": epoch}, os.path.join(args.out, "model.pt"))
        tok.save_pretrained(args.out)
    if dev:
        d = evaluate(model, tok, dev, intents, slot_names, threshold_report=True)
        with open(os.path.join(args.out, "dev-errors.txt"), "w") as f:
            for (gi, pi, conf, gold, got), row in zip(d["results"], dev_rows):
                if gi != pi or (gi not in NO_SLOTS and gold != got):
                    f.write(f"{' '.join(row['words'])}\n   want {gi} {gold}\n   got  {pi} {got} ({conf:.2f})\n")
        print("dev curve:")
        for c in d["curve"]:
            print("  " + json.dumps(c))
    with open(os.path.join(args.out, "log.json"), "w") as f:
        json.dump({"args": vars(args), "params": params, "epochs": log}, f, indent=1)


if __name__ == "__main__":
    main()
