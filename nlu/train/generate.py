"""Generates labelled training and validation utterances.

    python generate.py --out data/generated --seed 13

Writes train.jsonl and val.jsonl, one {"intent", "words", "labels"} object per line. Validation
uses a held-out part of every name list and a different random stream, so its score says how
well the model handles names and sentences it has not seen.

"Other" (hand to the language model) is drawn from templates.OTHER and from the CLINC150 corpus
of real assistant requests (CC BY 3.0), minus the CLINC intents this assistant handles itself.
"""
import argparse
import json
import os
import random

import names as N
from grammar import render
from templates import CHAT, INTENTS, OTHER, OTHER_DEVICES, POST, PRE, QUESTIONS

# How many sentences each intent gets, relative to the template weights inside it.
COUNTS = {
    "lights_on": 3000, "lights_off": 3200, "lights_toggle": 700, "lights_set_brightness": 3000,
    "lights_brighter": 2400, "lights_dimmer": 2400, "lights_white": 1800, "lights_color": 1800,
    "scene_activate": 2400, "followup_target": 1800, "undo": 1200, "home_status": 1200,
    "timer_start": 2600, "timer_cancel": 700, "timer_status": 700, "time_time": 700, "time_date": 600,
    "weather": 2000, "news": 700, "tv_open_app": 1200, "tv_on": 700, "tv_off": 800,
    "tv_volume_up": 900, "tv_volume_down": 900, "tv_set_volume": 700, "tv_play": 600, "tv_pause": 700,
}
DEFAULT_COUNT = 300  # the remaining TV keys
COUNTS.update({"alarm_set": 1200, "alarm_cancel": 500, "reminder_set": 1500, "list_add": 1200, "list_remove": 500,
               "list_show": 500, "run_routine": 800})
OTHER_GENERATED = 9000

# CLINC150 intents that overlap with what this assistant does itself; they are not "other".
CLINC_EXCLUDE = {"time", "weather", "smart_home", "timer", "date", "change_volume", "next_song"}
CLINC_LABELS = None  # names come from the dataset card; only the ids above matter
# ... and alarm, reminder, reminder_update, shopping_list(_update), todo_list(_update): the new intents.
CLINC_EXCLUDE_IDS = {4, 5, 10, 32, 95, 150, 118, 83, 76, 53, 43, 125, 48, 65}

TV_WORDS = ["tv", "tv", "tv", "television", "telly", "tv box", "mi box", "smart tv"]
AMOUNTS = ["a bit", "a little", "a little bit", "slightly", "a touch", "a tad", "a lot", "much", "way", "loads",
           "a fair bit", "a smidge", "a lot more", "a bit more", "a little more", "some more", "even more", "lots"]
DAYS = ["today", "tomorrow", "tomorrow", "tonight", "tomorrow morning", "this afternoon", "this evening",
        "for tomorrow", "for today", "right now", "later today", "tomorrow afternoon", "tomorrow night"]
ALL_TARGETS = ["lights", "lights", "light", "all the lights", "all lights", "everything", "every light",
               "all of the lights", "the whole house", "all the lamps", "the lamps", "the house lights", "everything"]
APP_VARIANTS = N.APPS + ["netflix", "youtube", "you tube", "disney plus", "disney+", "prime video", "spotify"]


TASKS = ["call mum", "take the bins out", "buy milk", "water the plants", "pick up the kids", "feed the cat",
         "book the dentist", "pay the rent", "take my pills", "check the oven", "ring grandma", "send the email",
         "move the car", "charge my phone", "defrost the chicken", "walk the dog", "lock the back door",
         "put the washing out", "renew the insurance", "phone the plumber", "collect the parcel", "do my homework"]
ITEMS = ["milk", "eggs", "bread", "butter", "apples", "coffee", "batteries", "toilet roll", "bin bags", "cheese",
         "tomatoes", "pasta", "rice", "washing up liquid", "dog food", "bananas", "orange juice", "light bulbs",
         "call the bank", "fix the gate", "oat milk", "teabags", "sugar", "onions", "nappies", "shampoo"]
LISTS = ["shopping", "shopping", "grocery", "to do", "todo", "to-do", "packing", "christmas", "hardware", "chores"]
ROUTINES = ["goodnight", "good night", "good morning", "morning", "bedtime", "leaving home", "leaving", "arriving home",
            "welcome home", "wake up", "movie", "dinner", "away", "holiday", "school run", "weekend", "evening"]


class Pools:
    def __init__(self, held_out):
        pick = 1 if held_out else 0
        self.held_out = held_out
        self.rooms = N.split(N.ROOMS, 1)[pick]
        self.fixtures = N.split(N.FIXTURES, 2)[pick]
        self.adj = N.split(N.ADJ, 3)[pick]
        self.groups = N.split(N.GROUPS, 4)[pick]
        self.scenes = N.split(N.SCENES, 5)[pick]
        self.places = N.split(N.PLACES, 6)[pick]
        self.labels = N.split(N.LABELS, 7)[pick]
        self.devices = N.split(OTHER_DEVICES, 8)[pick]


def make_gens(pools):
    p = pools

    def room(r):
        k = r.random()
        if k < 0.08:
            return N.nonce(r) + r.choice([" room", "", " den", " suite"])
        if k < 0.35 and not p.held_out:
            return r.choice(N.COMMON_ROOMS)
        return r.choice(p.rooms)

    def light(r):
        k = r.random()
        if k < 0.25:
            return f"{room(r)} {r.choice(p.fixtures)}"
        if k < 0.45:
            return f"{r.choice(p.adj)} {r.choice(p.fixtures)}"
        if k < 0.55:
            return r.choice(p.fixtures)
        if k < 0.68:
            return f"{N.nonce(r)} {r.choice(p.fixtures)}" if r.random() < 0.6 else N.nonce(r)
        if k < 0.78:
            return f"{r.choice(p.adj)} {room(r)} {r.choice(p.fixtures)}"
        if k < 0.88:
            return f"{r.choice(p.adj)} {N.nonce(r)}"
        return f"{r.choice(p.fixtures)} {r.randint(1, 6)}"

    def target(r):
        k = r.random()
        if k < 0.36:
            return room(r) + r.choice(["", "", "", " lights", " light", " lamps", " lighting"])
        if k < 0.74:
            return light(r)
        if k < 0.84:
            return r.choice(p.groups)
        return r.choice(ALL_TARGETS)

    def scene(r):
        k = r.random()
        if k < 0.75:
            return r.choice(p.scenes)
        if k < 0.88:
            return N.nonce(r)
        return f"{r.choice(p.adj)} {r.choice(p.scenes)}"

    def level(r):
        k = r.random()
        if k < 0.75:
            return N.percent(r, 1, 100)
        return r.choice(N.LEVEL_WORDS)

    def volume(r):
        return N.percent(r, 0, 100) if r.random() < 0.7 else N.number(r, r.randint(0, 100))

    def vol_amount(r):
        n = r.randint(1, 10)
        return r.choice([f"by {N.number(r, n)}", f"{N.number(r, n)} steps", f"{N.number(r, n)}", "a bit", "a lot",
                         "a little", f"by {N.number(r, n)} steps"])

    def amount(r):
        if r.random() < 0.15:
            return r.choice(["by ", ""]) + N.percent(r, 5, 50)
        return r.choice(AMOUNTS)

    def place(r):
        return r.choice(p.places) if r.random() < 0.9 else N.nonce(r)

    def question(r):
        return " ".join(w for w, _ in render(r.choice(QUESTIONS), r, gens))

    def chat(r):
        return " ".join(w for w, _ in render(r.choice(CHAT), r, gens))

    gens = {
        "T": target, "T2": target, "LIGHTS": lambda r: r.choice(["lights", "lights", "light", "lamps", "lighting", "all the lights"]), "ROOM": room, "LIGHT": light, "S": scene, "ST": scene, "A": lambda r: r.choice(APP_VARIANTS),
        "P": place, "D": lambda r: r.choice(DAYS), "L": level, "V": volume, "M": amount, "VM": vol_amount,
        "DUR": N.duration, "DURA": N.duration_adjective, "LAB": lambda r: r.choice(p.labels),
        "TONE": lambda r: r.choice(N.WHITES), "COL": lambda r: r.choice(N.COLORS), "TV": lambda r: r.choice(TV_WORDS),
        "TIME": N.clock_time, "PRE": lambda r: r.choice(PRE), "POST": lambda r: r.choice(POST),
        "PER": lambda r: r.choice(N.PEOPLE), "X": lambda r: r.choice(p.devices),
        "QUESTION": question, "CHAT": chat,
        "TASK": lambda r: r.choice(TASKS), "ITEM": lambda r: r.choice(ITEMS) if r.random() < 0.9 else N.nonce(r),
        "LIST": lambda r: r.choice(LISTS), "R": lambda r: r.choice(ROUTINES) if r.random() < 0.85 else N.nonce(r),
    }
    return gens


# ---- speech-recognition style noise ------------------------------------------------------------

MISHEARD = {
    "switch": ["twitch", "which", "witch", "stitch", "swish", "twish", "sweet"],
    "turn": ["run", "tone", "torn", "tern", "burn", "learn", "churn", "ton", "urn", "earn"],
    "dim": ["didn't", "dimmed", "deem", "dem", "din", "then", "damn"],
    "set": ["sat", "said", "sit", "sect", "sad"],
    "off": ["of", "of", "off off"],
    "pause": ["paws", "pours", "pulse", "pause it", "cause"],
    "lights": ["lice", "lies", "likes", "lightes", "light"],
    "weather": ["whether", "wether"],
    "timer": ["time", "tyler", "timor"],
    "brighter": ["brighten", "writer", "brider"],
    "dimmer": ["dinner", "dimer", "simmer"],
    "volume": ["volumes", "valium"],
    "what's": ["was", "whats", "plus", "watts"],
    "whats": ["was", "what's", "watts"],
    "on": ["an", "own"],
    "scene": ["seen", "sin"],
    "mute": ["mute it", "newt"],
    "news": ["noose", "views"],
}
CONTRACTIONS = {"whats": "what's", "its": "it's", "dont": "don't", "im": "i'm", "id": "i'd", "lets": "let's",
                "cant": "can't", "were": "we're", "hows": "how's", "thats": "that's", "doesnt": "doesn't"}
FILLERS = ["um", "uh", "er", "erm", "like", "uhh", "hmm"]


def misspell(word, r):
    if len(word) < 4:
        return word
    i = r.randrange(1, len(word) - 1)
    op = r.random()
    if op < 0.4:
        return word[:i] + word[i + 1:]
    if op < 0.8:
        return word[:i] + r.choice("aeioulnrst") + word[i + 1:]
    return word[:i] + word[i] + word[i:]


def noisy(words, r, meaning_safe=False):
    """Applies a few speech-recognition-like errors. Labels move with their words.

    With meaning_safe (used for "other"), only errors that cannot turn the sentence into a command
    are applied: dropping "don't" from "don't turn off the lamp" would label a command as "other".
    """
    w = [list(x) for x in words]
    for x in w:
        if x[0] in CONTRACTIONS and r.random() < 0.5:
            x[0] = CONTRACTIONS[x[0]]
    if not meaning_safe and len(w) >= 3 and w[0][1] == "O" and r.random() < 0.12:
        w = w[1:]
    if not meaning_safe and r.random() < 0.14:
        for x in w:
            if x[1] == "O" and x[0] in MISHEARD:
                x[0] = r.choice(MISHEARD[x[0]])
                break
    if r.random() < 0.08:
        w.insert(r.randrange(0, len(w) + 1), [r.choice(FILLERS), "O"])
    if r.random() < 0.08:
        slot = [x for x in w if x[1] != "O" and x[1][2:] in ("target", "scene", "label", "place")]
        if slot:
            x = r.choice(slot)
            x[0] = misspell(x[0], r)
    if r.random() < 0.04 and len(w) > 1:
        i = r.randrange(len(w))
        lab = w[i][1]
        w.insert(i + 1, [w[i][0], "O" if lab == "O" else "I-" + lab[2:]])
    if not meaning_safe and r.random() < 0.05:
        w = [x for x in w if not (x[0] == "the" and x[1] == "O")] or w
    if r.random() < 0.25 and w:
        w[-1][0] += r.choice([".", "?", "!", ","])
    if r.random() < 0.06 and len(w) > 2:
        i = r.randrange(1, len(w))
        w[i - 1][0] += r.choice([",", "."])
    if r.random() < 0.3 and w:
        w[0][0] = w[0][0][:1].upper() + w[0][0][1:]
    # A punctuation mark glued to a word stays with it; train.py's tokenizer splits it off.
    return [tuple(x) for x in w]


def sample(intent, templates, n, r, gens):
    total = sum(wt for wt, _ in templates)
    out = []
    for _ in range(n):
        x = r.uniform(0, total)
        for wt, t in templates:
            x -= wt
            if x <= 0:
                break
        words = render(t, r, gens)
        if intent == "other":
            words = [(w, "O") for w, _ in words]
        if not words:
            continue
        if r.random() < 0.6:
            words = noisy(words, r, meaning_safe=intent == "other")
        out.append({"intent": intent, "words": [w for w, _ in words], "labels": [l for _, l in words]})
    return out


def clinc(path, splits, r, limit):
    try:
        import pyarrow.parquet as pq
    except ImportError:
        return []
    rows = []
    for s in splits:
        f = os.path.join(path, f"{s}.parquet")
        if os.path.exists(f):
            rows += pq.read_table(f).to_pylist()
    texts = sorted({x["text"] for x in rows if x["intent"] not in CLINC_EXCLUDE_IDS})
    r.shuffle(texts)
    out = []
    for t in texts[:limit]:
        words = t.split()
        lab = [(w, "O") for w in words]
        if r.random() < 0.3:
            lab = noisy(lab, r, meaning_safe=True)
        out.append({"intent": "other", "words": [w for w, _ in lab], "labels": ["O"] * len(lab)})
    return out


def build(seed, held_out, scale, clinc_dir, clinc_splits, clinc_limit):
    random.seed(seed)  # names.number_words uses the module-level generator
    r = random.Random(seed)
    gens = make_gens(Pools(held_out))
    data = []
    for intent, templates in INTENTS.items():
        data += sample(intent, templates, int(COUNTS.get(intent, DEFAULT_COUNT) * scale), r, gens)
    data += sample("other", OTHER, int(OTHER_GENERATED * scale), r, gens)
    if clinc_dir:
        data += clinc(clinc_dir, clinc_splits, r, clinc_limit)
    seen, unique = set(), []
    for d in data:
        key = " ".join(d["words"]).lower()
        if key in seen:
            continue
        seen.add(key)
        unique.append(d)
    r.shuffle(unique)
    return unique


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--seed", type=int, default=13)
    ap.add_argument("--scale", type=float, default=1.0)
    ap.add_argument("--clinc", default=None, help="folder with CLINC150 'plus' parquet files")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    train = build(args.seed, False, args.scale, args.clinc, ["train", "validation"], 12000)
    val = build(args.seed + 1000, True, args.scale * 0.12, args.clinc, ["test"], 1500)
    train_keys = {" ".join(d["words"]).lower() for d in train}
    val = [d for d in val if " ".join(d["words"]).lower() not in train_keys]
    for name, rows in (("train", train), ("val", val)):
        with open(os.path.join(args.out, f"{name}.jsonl"), "w") as f:
            for d in rows:
                f.write(json.dumps(d) + "\n")
    counts = {}
    for d in train:
        counts[d["intent"]] = counts.get(d["intent"], 0) + 1
    print(f"train {len(train)}, val {len(val)}")
    print(" ".join(f"{k}={v}" for k, v in sorted(counts.items())))


if __name__ == "__main__":
    main()
