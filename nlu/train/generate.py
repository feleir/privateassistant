"""Generates labelled training and validation utterances.

    python generate.py --out data/generated --seed 13

Writes train.jsonl and val.jsonl, one {"intent", "words", "labels"} object per line. Validation
uses a held-out part of every name list and a different random stream, so its score says how
well the model handles names and sentences it has not seen.

"Other" (hand to the language model) is drawn from templates.OTHER and from the CLINC150 corpus
of real assistant requests (CC BY 3.0), minus the CLINC intents this assistant handles itself.
"Nothing" (answer at once, do nothing) is drawn from templates.NOTHING.
"""
import argparse
import json
import os
import random
import re

import names as N
from grammar import render
from templates import CHAT, DEVICE_SCENES, EXCEPT_OTHER, FOOD_SAFETY_OTHER, INTENTS, NEG, NOTHING, OOPS, OTHER, OTHER_DEVICES, PEOPLE_TO_ASK, POST, PRE, QUESTIONS, REMARKS, TV_OTHER, TV_QUERIES, VOCATIVES

# How many sentences each intent gets, relative to the template weights inside it.
COUNTS = {
    "lights_on": 3800, "lights_off": 4400, "lights_toggle": 700, "lights_set_brightness": 3000,
    "lights_brighter": 2400, "lights_dimmer": 2400, "lights_white": 1800, "lights_color": 1800,
    "scene_activate": 2800, "followup_target": 1800, "undo": 1200, "home_status": 1200,
    "timer_start": 2600, "timer_cancel": 700, "timer_status": 700, "time_time": 700, "time_date": 600,
    "weather": 2000, "news": 700, "tv_open_app": 1200, "tv_on": 700, "tv_off": 800,
    "tv_volume_up": 900, "tv_volume_down": 900, "tv_set_volume": 700, "tv_play": 600, "tv_pause": 700,
}
DEFAULT_COUNT = 300  # the remaining TV keys
COUNTS.update({"alarm_set": 2000, "alarm_cancel": 800, "alarm_cancel_all": 400, "alarm_list": 800, "alarm_stop": 600,
               "alarm_snooze": 600, "reminder_set": 2200, "reminder_list": 500, "reminder_cancel": 600,
               "reminder_cancel_all": 300, "list_add": 2200, "list_remove": 1000, "list_show": 800, "list_clear": 500,
               "run_routine": 900})
COUNTS["tv_open_app"] = 2200
COUNTS.update({"correct_target": 1600, "correct_other": 600, "correct_less": 600, "ask": 900})
OTHER_GENERATED = 9000
# "Everything except" and "the other rooms" (templates.EXCEPT_OTHER), added on top as `other`.
EXCEPT_COUNT = 1900
# Food-safety questions (templates.FOOD_SAFETY_OTHER), added on top as `other` for iteration 13 (FunctionGemma data v5's
# food_safety). 0 gives iteration 12's data exactly.
FOOD_SAFETY_COUNT = 600
# Remarks and refused or reported wishes about the lights, the TV and other devices (templates.REMARKS), added on top as
# `nothing` for iteration 13. 0 gives the data without them, every other sentence the same.
REMARK_COUNT = 600
# With them, as many again of the plain commands they look like (the intents' own templates), from another stream of
# their own: remarks alone pulled "turn on <an unusual name>", "pause the tv" and "dim the lamp" towards `nothing`.
REMARK_POSITIVE_COUNT = 1500
REMARK_POSITIVE_INTENTS = ["lights_on", "lights_off", "lights_brighter", "lights_dimmer", "lights_color", "scene_activate",
                           "tv_on", "tv_off", "tv_pause", "tv_volume_up", "tv_volume_down"]
NOTHING_GENERATED = 3200
# Questions about what the TV is doing and searches on it (templates.TV_OTHER), to be added on top as `other` (FunctionGemma
# data v7's tv_status and search_tv), with plain commands they look like (lists read, the TV on, apps opened, status
# questions) from another stream of their own, as iteration 13 did for its remarks. Off (0 and empty): the shipped
# iteration 13's data exactly. Tried for iteration 14 on 29 November 2026 and not shipped (docs/NLU.md, iteration 14):
# with TV_OTHER_COUNT = 600 and TV_POSITIVES = {"list_show": 400, "tv_on": 200, "tv_off": 150, "tv_open_app": 400,
# "home_status": 200, "tv_play": 150} (variant b) the three TV misroutes were fixed and every set's total held, but
# "dim the lamp" stopped asking which lamp. TV_SEEDS are the two streams' offsets from the seed.
TV_OTHER_COUNT = 0
TV_POSITIVES = {}
TV_SEEDS = (31, 37)

# Intents whose words are never labelled. "Nothing", "ask" and corrections keep their labels even
# though the app does not use them: a name is tagged the same way whatever the sentence asks, which
# keeps the tagger sure of "turn off the hall" (unlabelled, they cost it confidence on every name).
UNLABELLED = {"other"}
# Intents whose meaning a dropped or misheard word can change ("no, the bedroom" is not "the
# bedroom"; "don't turn off the hall" is not "turn off the hall"): only meaning-safe noise.
MEANING = UNLABELLED | {"correct_target", "undo"}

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
# Other TV apps, so the model learns where an app's name sits rather than a fixed list: the name is
# copied from the sentence, and the app checks it against the TV's own apps. Split like the other
# names, so validation has apps it never saw.
TV_APPS = """twitch|crunchyroll|hulu|max|hbo max|apple tv|apple tv plus|paramount plus|peacock|bbc iplayer|iplayer|
itvx|itv x|channel 4|all 4|my5|channel 5|now tv|now|britbox|mubi|curiosity stream|pluto tv|tubi|vimeo|dazn|
espn|sky go|sky sports|discovery plus|youtube kids|youtube music|amazon music|apple music|tidal|deezer|
soundcloud|audible|pocket casts|tiktok|facebook|google photos|amazon photos|steam link|xbox cloud gaming|
geforce now|stadia|vlc|jellyfin|emby|infuse|mx player|rakuten tv|starz|showtime|shudder|funimation|
the weather channel|ted|red bull tv|fubo|sling|philo|pbs kids|bbc sport|bbc news|sky news|cnn|
amazon prime video|prime video|disney plus hotstar|zee5|sonyliv|viki|kanopy|hoopla|plex tv|lovefilm""".replace("\n", "").split("|")


TASKS = ["call mum", "take the bins out", "buy milk", "water the plants", "pick up the kids", "feed the cat",
         "book the dentist", "pay the rent", "take my pills", "check the oven", "ring grandma", "send the email",
         "move the car", "charge my phone", "defrost the chicken", "walk the dog", "lock the back door",
         "put the washing out", "renew the insurance", "phone the plumber", "collect the parcel", "do my homework"]
ITEMS = ["milk", "eggs", "bread", "butter", "apples", "coffee", "batteries", "toilet roll", "bin bags", "cheese",
         "tomatoes", "pasta", "rice", "washing up liquid", "dog food", "bananas", "orange juice", "light bulbs",
         "call the bank", "fix the gate", "oat milk", "teabags", "sugar", "onions", "nappies", "shampoo"]
LISTS = ["shopping", "shopping", "grocery", "to do", "todo", "to-do", "packing", "christmas", "hardware", "chores"]
ROUTINES = ["goodnight", "good night", "good morning", "morning", "bedtime", "leaving home", "leaving", "arriving home",
            "welcome home", "wake up", "movie", "dinner", "away", "holiday", "school run", "weekend", "evening",
            "wake up light", "wake-up light", "sunset", "lights at sunset", "sunset lights", "night", "home"]
# Routine names that do not sound like a scene, for "run the wake up light" without the word "routine".
ROUTINE_NAMES = ["wake up light", "wake-up light", "lights at sunset", "sunset lights", "school run", "leaving home",
                 "morning lights", "bedtime lights", "arriving home", "holiday lights"]

# Alarms and reminders. Times and days are labelled as said; the tools read them (ClockWords).
DAY_REL = ["tomorrow", "tomorrow", "today", "tonight", "tomorrow morning", "this afternoon", "this evening",
           "tomorrow night", "tomorrow afternoon", "this morning", "later today", "tomorrow evening"]
WEEKDAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
DAY_POSS = ["tomorrow's", "tomorrows", "today's", "tonight's", "friday's", "monday's", "saturday's", "sunday's",
            "the morning", "weekend"]
REPEATS = ["every day", "daily", "every weekday", "on weekdays", "weekdays", "at weekends", "on weekends",
           "every weekend", "on the weekend", "every morning", "each day", "monday to friday", "every {d}",
           "on {d}s", "every {d} and {e}", "on {d}s and {e}s", "{d}s and {e}s", "every single day"]
REPEAT_ADJ = ["daily", "weekday", "weekend", "everyday", "every day"]
ALARM_LABELS = ["gym", "work", "school", "pills", "medicine", "meds", "the train", "the bus", "yoga", "football",
                "swimming", "flight", "the meeting", "school run", "dentist", "church", "running", "class"]
REMINDER_ABOUT = ["mum", "the dentist", "dentist", "the bins", "bins", "the bank", "call the bank", "the oven", "oven",
                  "the plants", "plants", "the rent", "rent", "bread", "the bread", "call mum", "the parcel", "the car",
                  "my pills", "pills", "the meeting", "the plumber", "grandma", "the cat", "the washing", "the vet",
                  "the school", "the insurance", "the laundry", "dinner", "the kids", "the chicken"]
TASK_VERBS = {
    "call": ["mum", "dad", "the bank", "the vet", "sam", "grandma", "the school", "the doctor", "the garage", "tom back",
             "the council", "my sister"],
    "phone": ["the bank", "the dentist", "the plumber", "the landlord", "the gp"],
    "ring": ["grandma", "the office", "dad", "the hairdresser"],
    "text": ["anna", "my brother", "the babysitter"],
    "take": ["the bins out", "the bread out", "the chicken out", "my pills", "the washing out", "the cake out",
             "the recycling out", "the dog out", "the kids to football"],
    "check": ["the oven", "the rice", "the post", "the potatoes", "the tyres", "the washing"],
    "turn": ["the oven off", "the heating down", "the iron off", "the hob off"],
    "pick up": ["the kids", "the prescription", "the dry cleaning", "a parcel"],
    "buy": ["bread", "milk", "a birthday card", "stamps", "flowers"],
    "book": ["the dentist", "a taxi", "the mot", "a table"],
    "pay": ["the rent", "the gas bill", "the window cleaner", "the council tax"],
    "bring": ["the washing in", "the bins in", "the chairs in"],
    "put": ["the washing on", "the kettle on", "the dinner on", "the bins out"],
    "start": ["dinner", "the dishwasher", "the washing", "cooking"],
    "feed": ["the cat", "the dog", "the fish", "the baby"],
    "water": ["the plants", "the garden", "the tomatoes"],
    "stir": ["the soup", "the risotto", "the sauce"],
    "leave": ["for the station", "for work", "for school"],
}
TASK_FIXED = ["the plumber is coming", "the cake is in", "the bins go out", "the dentist", "the laundry", "my mum",
              "the meeting", "the match starts", "flip the pancakes", "hang the washing", "move the car",
              "lock the back door", "go to bed", "do my homework", "send the email", "charge my phone",
              "renew the insurance", "defrost the chicken", "walk the dog", "collect the parcel", "drink some water"]
SHOPPING_ITEMS = [i for i in ITEMS if i not in ("call the bank", "fix the gate")] + ["pears", "flour", "olive oil", "kitchen roll", "tea bags", "yoghurt", "chicken",
                               "carrots", "ketchup", "crisps", "cereal", "wine", "beer", "soap", "toothpaste",
                               "foil", "cling film", "nappies", "cat food", "potatoes", "lemons"]
QUANTITIES = ["two pints of", "a pint of", "a loaf of", "a dozen", "a bag of", "a box of", "a bottle of", "some",
              "more", "a packet of", "a tin of", "6", "two", "three"]
TODO_ITEMS = ["call the plumber", "fix the gate", "mow the lawn", "clean the gutters", "book a haircut",
              "pay the electricity bill", "renew the car insurance", "email the school", "phone the vet", "wash the car",
              "sort out the garage", "return the library books", "defrost the freezer", "change the smoke alarm battery",
              "send the birthday card", "paint the fence", "clean the windows", "tidy the shed", "service the boiler",
              "write to the council", "pay the bill", "book the mot", "order a new kettle", "fix the tap",
              "change the bed", "change the light bulb in the hall", "change the hoover bag", "change the car oil",
              "turn the mattress", "set up the printer", "check the smoke alarm", "make a dentist appointment"]
SHOP_LISTS = ["shopping", "shopping", "shopping", "grocery", "groceries", "food", "shop", "supermarket", "packing",
              "christmas", "hardware"]
TODO_LISTS = ["to do", "to-do", "todo", "to do", "to-do", "tasks", "jobs", "chores", "task"]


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
        self.apps = N.split(TV_APPS, 15)[pick]
        self.items = N.split(SHOPPING_ITEMS, 9)[pick]
        self.todo = N.split(TODO_ITEMS, 10)[pick]
        self.tasks = N.split(TASK_FIXED + TASKS, 11)[pick]
        self.about = N.split(REMINDER_ABOUT, 12)[pick]
        self.alarm_labels = N.split(ALARM_LABELS, 13)[pick]
        verbs = N.split(sorted(TASK_VERBS), 14)[pick]
        self.task_verbs = {v: TASK_VERBS[v] for v in verbs}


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

    def app(r):
        k = r.random()
        if k < 0.45:
            return r.choice(APP_VARIANTS)
        if k < 0.9:
            return r.choice(p.apps)
        return N.nonce(r) + r.choice(["", "", " tv", " plus", " play", " go"])

    def place(r):
        return r.choice(p.places) if r.random() < 0.9 else N.nonce(r)

    def question(r):
        return " ".join(w for w, _ in render(r.choice(QUESTIONS), r, gens))

    def chat(r):
        return " ".join(w for w, _ in render(r.choice(CHAT), r, gens))

    def alarm_time(r):
        k = r.random()
        if k < 0.55:
            return N.clock_time(r)
        h = r.randint(1, 12)
        m = r.choice([0, 0, 15, 30, 45, 5, 10, 20, 40, 50, 25, 35])
        if k < 0.7:
            return (f"{h}:{m:02d}" if m else str(h)) + r.choice(["am", "pm", " am", " pm", " a.m.", " p.m.", "", ""])
        if k < 0.8:
            return r.choice(["twenty past", "ten past", "five past", "twenty to", "ten to", "five to", "quarter past",
                             "half past", "quarter to", "twenty five past"]) + " " + N.number(r, h)
        if k < 0.87:
            return r.choice(["noon", "midday", "midnight", "12 noon"])
        if k < 0.94:
            return f"{r.randint(13, 23)}:{m:02d}"
        return N.number_words(h) + " " + r.choice(["in the morning", "in the evening", "this afternoon", "at night", "tonight"])

    def alarm_time_short(r):
        h = r.randint(1, 12)
        m = r.choice([0, 0, 0, 15, 30, 45])
        return r.choice([f"{h}am", f"{h} am", f"{h} o'clock", f"{h}:{m:02d}", N.number_words(h) + " o'clock",
                         N.number_words(h) + (" " + N.number_words(m) if m else " am"), str(h), f"{h}pm"])

    def repeat(r):
        d, e = r.sample(WEEKDAYS, 2)
        return r.choice(REPEATS).format(d=d, e=e)

    def snooze(r):
        n = r.choice([2, 3, 5, 5, 10, 10, 15, 20, 30])
        return r.choice([f"{N.number(r, n)} minutes", f"{N.number(r, n)} minutes", f"{n} mins", N.number(r, n),
                         "a few minutes", "a couple of minutes", "half an hour", "a minute"])

    def task(r):
        if r.random() < 0.7:
            verb = r.choice(sorted(p.task_verbs))
            return f"{verb} {r.choice(p.task_verbs[verb])}"
        return r.choice(p.tasks)

    def shopping_item(r):
        def one():
            if r.random() < 0.06:
                return N.nonce(r)
            item = r.choice(p.items)
            return f"{r.choice(QUANTITIES)} {item}" if r.random() < 0.12 else item
        k = r.random()
        if k < 0.72:
            return one()
        if k < 0.9:
            return f"{one()}{r.choice([' and ', ', ', ' '])}{one()}"
        return f"{one()}{r.choice([', ', ' '])}{one()}{r.choice([' and ', ', and ', ', '])}{one()}"

    gens = {
        "T": target, "T2": target, "LIGHTS": lambda r: r.choice(["lights", "lights", "light", "lamps", "lighting", "all the lights"]), "ROOM": room, "LIGHT": light, "S": scene, "ST": scene, "A": app,
        "P": place, "D": lambda r: r.choice(DAYS), "L": level, "V": volume, "M": amount, "VM": vol_amount,
        "DUR": N.duration, "DURA": N.duration_adjective, "LAB": lambda r: r.choice(p.labels),
        "TONE": lambda r: r.choice(N.WHITES), "COL": lambda r: r.choice(N.COLORS), "TV": lambda r: r.choice(TV_WORDS),
        "TIME": N.clock_time, "PRE": lambda r: r.choice(PRE), "POST": lambda r: r.choice(POST),
        "PER": lambda r: r.choice(N.PEOPLE), "X": lambda r: r.choice(p.devices),
        "QUESTION": question, "CHAT": chat,
        "TASK": lambda r: r.choice(TASKS), "ITEM": lambda r: r.choice(ITEMS) if r.random() < 0.9 else N.nonce(r),
        "LIST": lambda r: r.choice(SHOP_LISTS) if r.random() < 0.85 else r.choice(TODO_LISTS), "R": lambda r: r.choice(ROUTINES) if r.random() < 0.85 else N.nonce(r),
        "RN": lambda r: r.choice(ROUTINE_NAMES),
        "CROOM": lambda r: r.choice(N.COMMON_ROOMS) + r.choice(["", "", "", " lights", " light"]),
        "ALLT": lambda r: r.choice(["everything", "everything", "all the lights", "all lights", "every light"]),
        "ATIME": alarm_time, "ATIME2": alarm_time_short, "ADAY": lambda r: r.choice(DAY_REL),
        "WDAY": lambda r: r.choice(WEEKDAYS), "ADAYS": lambda r: r.choice(DAY_POSS), "REP": repeat,
        "REPA": lambda r: r.choice(REPEAT_ADJ), "ALAB": lambda r: r.choice(p.alarm_labels), "SNZ": snooze,
        "SNZM": lambda r: N.number(r, r.choice([2, 3, 5, 5, 10, 10, 15, 20])) if r.random() < 0.9 else "a few",
        "ABT": lambda r: r.choice(p.about), "TASK": task, "ITEM": shopping_item, "TODO": lambda r: r.choice(p.todo),
        "TLIST": lambda r: r.choice(TODO_LISTS), "TLISTV": lambda r: "to do",
        "TLISTN": lambda r: r.choice(["tasks", "jobs", "chores", "to dos", "things to do"]),
        # Unlabelled: the wrong target in "not the kitchen, the bedroom", and openers.
        "ONE": lambda r: r.choice(p.adj) if r.random() < 0.6 else room(r), "TW": target, "OOPS": lambda r: r.choice(OOPS), "NEG": lambda r: r.choice(NEG),
        "VOC": lambda r: r.choice(VOCATIVES), "PER2": lambda r: r.choice(PEOPLE_TO_ASK),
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


def sample(intent, templates, n, r, gens, meaning_safe=None):
    total = sum(wt for wt, _ in templates)
    out = []
    for _ in range(n):
        x = r.uniform(0, total)
        for wt, t in templates:
            x -= wt
            if x <= 0:
                break
        words = render(t, r, gens)
        if intent in UNLABELLED:
            words = [(w, "O") for w, _ in words]
        if not words:
            continue
        if r.random() < 0.6:
            words = noisy(words, r, meaning_safe=intent in MEANING if meaning_safe is None else meaning_safe)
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


def build(seed, held_out, scale, clinc_dir, clinc_splits, clinc_limit, held_out_sentences=frozenset()):
    random.seed(seed)  # names.number_words uses the module-level generator
    r = random.Random(seed)
    gens = make_gens(Pools(held_out))
    data = []
    for intent, templates in INTENTS.items():
        data += sample(intent, templates, int(COUNTS.get(intent, DEFAULT_COUNT) * scale), r, gens)
    data += sample("other", OTHER, int(OTHER_GENERATED * scale), r, gens)
    data += sample("nothing", NOTHING, int(NOTHING_GENERATED * scale), r, gens)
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
    # Added on top, from their own random stream, so the sentences above stay exactly as they were.
    dr = random.Random(seed + 7)
    for d in device_named(dr, gens, scale):
        key = " ".join(d["words"]).lower()
        if key in seen:
            continue
        seen.add(key)
        unique.insert(dr.randrange(len(unique) + 1), d)
    er = random.Random(seed + 11)
    for d in sample("other", EXCEPT_OTHER, int(EXCEPT_COUNT * scale), er, gens):
        key = " ".join(d["words"]).lower()
        if key in seen:
            continue
        seen.add(key)
        unique.insert(er.randrange(len(unique) + 1), d)
    fr = random.Random(seed + 13)
    for d in sample("other", FOOD_SAFETY_OTHER, int(FOOD_SAFETY_COUNT * scale), fr, gens):
        key = " ".join(d["words"]).lower()
        if key in seen:
            continue
        seen.add(key)
        unique.insert(fr.randrange(len(unique) + 1), d)
    # Meaning-safe noise: dropping "i wouldn't" or "but i said no" would leave a command labelled "nothing".
    mr = random.Random(seed + 17)
    for d in sample("nothing", REMARKS, int(REMARK_COUNT * scale), mr, gens, meaning_safe=True):
        key = " ".join(d["words"]).lower()
        if key in seen:
            continue
        seen.add(key)
        unique.insert(mr.randrange(len(unique) + 1), d)
    pr = random.Random(seed + 29)
    total = sum(COUNTS.get(i, DEFAULT_COUNT) for i in REMARK_POSITIVE_INTENTS)
    for intent in REMARK_POSITIVE_INTENTS:
        n = int(REMARK_POSITIVE_COUNT * COUNTS.get(intent, DEFAULT_COUNT) / total * scale)
        for d in sample(intent, INTENTS[intent], n, pr, gens):
            key = " ".join(d["words"]).lower()
            if key in seen:
                continue
            seen.add(key)
            unique.insert(pr.randrange(len(unique) + 1), d)
    tv_streams(seed, gens, scale, seen, unique, held_out_sentences)
    return unique


def normalise(text):
    """As llmeval's TrainingData.normalise: lower case, letters and digits, single spaces."""
    return " ".join(re.sub(r"[^a-z0-9 ]", " ", text.lower()).split())


def load_held_out(paths):
    """Every request and earlier turn of the evaluation case files given (the blind sets), normalised."""
    out = set()
    for path in paths:
        with open(path) as f:
            for case in json.load(f):
                for said in [case.get("say", "")] + list(case.get("before", [])):
                    if said:
                        out.add(normalise(said))
    return out


HELD_OUT_DROPPED = {"tv": 0}


def tv_streams(seed, gens, scale, seen, unique, held_out_sentences):
    """Iteration 14's sentences, each stream from its own generator, inserted like the others. A sentence equal to a
    held-out one (the blind sets, case and punctuation aside) is dropped and counted, never looked at."""
    named = dict(gens, Q=lambda rng: rng.choice(TV_QUERIES))

    def add(rows, rng):
        for d in rows:
            text = " ".join(d["words"])
            key = text.lower()
            if key in seen:
                continue
            if normalise(text) in held_out_sentences:
                HELD_OUT_DROPPED["tv"] += 1
                continue
            seen.add(key)
            unique.insert(rng.randrange(len(unique) + 1), d)

    tr = random.Random(seed + TV_SEEDS[0])
    add(sample("other", TV_OTHER, int(TV_OTHER_COUNT * scale), tr, named), tr)
    qr = random.Random(seed + TV_SEEDS[1])
    for intent, count in TV_POSITIVES.items():
        n = int(count * scale)
        add(sample(intent, INTENTS[intent], n, qr, gens), qr)


# Rooms, groups and scenes named after a device in them (names.DEVICE_NAMES; the owner's "TV"): lights requests
# whose target is "the tv lights", "the tv area" and the like, never the device word alone, and scenes said with
# "scene" or "mode". The share of each lights intent's sentences, and the number of scene sentences.
DEVICE_SHARE = 0.07
DEVICE_SCENE_COUNT = 500
DEVICE_INTENTS = ["lights_on", "lights_off", "lights_toggle", "lights_set_brightness", "lights_brighter", "lights_dimmer",
                  "lights_white", "lights_color", "home_status", "followup_target", "correct_target"]


def device_named(r, gens, scale):
    def device_room(rng):
        return rng.choice(N.DEVICE_NAMES) + rng.choice([" area", " area", " corner", " room", " end", " wall"])

    def device_target(rng):
        if rng.random() < 0.25:
            return device_room(rng) + rng.choice(["", "", " lights", " light"])
        return rng.choice(N.DEVICE_NAMES) + rng.choice([" lights", " lights", " lights", " light", " lamps", " lamp", " lighting", " spots"])

    named = dict(gens, T=device_target, ROOM=device_room, SD=lambda rng: rng.choice(N.DEVICE_NAMES))
    out = []
    for intent in DEVICE_INTENTS:
        templates = [t for t in INTENTS[intent] if "[T]" in t[1] or "[ROOM]" in t[1]]
        out += sample(intent, templates, int(COUNTS[intent] * DEVICE_SHARE * scale), r, named)
    out += sample("nothing", [t for t in NOTHING if "[T]" in t[1]], int(NOTHING_GENERATED * DEVICE_SHARE * scale), r, named)
    out += sample("scene_activate", DEVICE_SCENES, int(DEVICE_SCENE_COUNT * scale), r, named)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--seed", type=int, default=13)
    ap.add_argument("--scale", type=float, default=1.0)
    ap.add_argument("--clinc", default=None, help="folder with CLINC150 'plus' parquet files")
    ap.add_argument("--held-out", nargs="*", default=[], help="evaluation case files (the blind sets): no new sentence may equal one")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    held = load_held_out(args.held_out)
    train = build(args.seed, False, args.scale, args.clinc, ["train", "validation"], 12000, held)
    val = build(args.seed + 1000, True, args.scale * 0.12, args.clinc, ["test"], 1500, held)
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
    every = [normalise(" ".join(d["words"])) for d in train + val]
    print(f"held out: {len(held)} sentences; iteration 14's sentences dropped as equal to one: {HELD_OUT_DROPPED['tv']}; "
          f"any training or validation sentence equal to one: {sum(1 for x in every if x in held)}")
    print(" ".join(f"{k}={v}" for k, v in sorted(counts.items())))


if __name__ == "__main__":
    main()
