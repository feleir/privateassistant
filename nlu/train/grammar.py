"""A tiny template language for generating labelled utterances.

    (turn|switch) on (the |)[T] (please|)

* ``(a|b|)`` picks one alternative at random (an empty one means "nothing"); they nest.
* ``[X]`` inserts a value drawn from the slot generator ``X`` and labels its words with that slot.
* ``<X>`` inserts a value from generator ``X`` without labelling it (filler, politeness, people).

Rendering returns a list of ``(word, label)`` pairs with BIO labels at the level of
space-separated words; train.py aligns them to WordPiece tokens.
"""
import random
import re

_TOKEN = re.compile(r"\(|\)|\||\[[A-Za-z_0-9]+\]|<[A-Za-z_0-9]+>|[^()|\[\]<>]+")


class Template:
    def __init__(self, text):
        self.text = text
        self.tokens = _TOKEN.findall(text)
        self.pos = 0
        self.tree = self._seq()
        if self.pos != len(self.tokens):
            raise ValueError(f"unbalanced template: {text}")

    # seq := item*   item := literal | slot | '(' seq ('|' seq)* ')'
    def _seq(self):
        items = []
        while self.pos < len(self.tokens) and self.tokens[self.pos] not in ("|", ")"):
            tok = self.tokens[self.pos]
            self.pos += 1
            if tok == "(":
                alts = [self._seq()]
                while self.tokens[self.pos] == "|":
                    self.pos += 1
                    alts.append(self._seq())
                if self.tokens[self.pos] != ")":
                    raise ValueError(f"unbalanced template: {self.text}")
                self.pos += 1
                items.append(("alt", alts))
            elif tok.startswith("["):
                items.append(("slot", tok[1:-1]))
            elif tok.startswith("<"):
                items.append(("plain", tok[1:-1]))
            else:
                items.append(("lit", tok))
        return items

    def render(self, rng, gens):
        out = []
        self._render(self.tree, rng, gens, out)
        # Pieces are joined first so "i(d| would)" can make one word "id"; a word takes the
        # label of the slot its first character came from.
        chars, labels = [], []
        for text, label in out:
            chars.extend(text)
            labels.extend([label] * len(text))
        words, i = [], 0
        prev_label = "O"
        while i < len(chars):
            if chars[i].isspace():
                i += 1
                continue
            j = i
            while j < len(chars) and not chars[j].isspace():
                j += 1
            label = labels[i]
            word = "".join(chars[i:j])
            if label == "O":
                words.append((word, "O"))
            else:
                # A new value starts after a different label or after an unlabelled gap.
                cont = prev_label == label and i > 0 and labels[i - 1] == label
                words.append((word, ("I-" if cont else "B-") + label))
            prev_label = label
            i = j
        return words

    def _render(self, items, rng, gens, out):
        for kind, value in items:
            if kind == "lit":
                out.append((value, "O"))
            elif kind == "alt":
                self._render(rng.choice(value), rng, gens, out)
            elif kind == "slot":
                # Spaces around a value keep it apart from neighbouring literals.
                out.append((" ", "O"))
                out.append((gens[value](rng), SLOT_OF.get(value, value.lower())))
                out.append((" ", "O"))
            elif kind == "plain":
                out.append((gens[value](rng), "O"))


# Generator name -> slot label. Several generators can fill one slot type.
SLOT_OF = {
    "T": "target", "T2": "target", "LIGHTS": "target", "ST": "target", "ROOM": "target", "LIGHT": "target",
    "S": "scene", "SD": "scene", "A": "app", "P": "place", "D": "day",
    "L": "level", "V": "level", "M": "amount", "VM": "amount",
    "DUR": "duration", "DURA": "duration", "LAB": "label", "TONE": "tone", "COL": "color", "TV": "device",
    "TIME": "time", "TASK": "task", "ITEM": "item", "LIST": "list", "R": "routine", "RN": "routine", "CROOM": "target", "ALLT": "target",
    "ATIME": "time", "ATIME2": "time", "ADAY": "day", "WDAY": "day", "ADAYS": "day", "REP": "repeat", "REPA": "repeat",
    "ALAB": "label", "SNZ": "duration", "SNZM": "duration", "ABT": "task", "TODO": "item", "TLIST": "list",
    "TLISTV": "list", "TLISTN": "list", "ONE": "target",
}

_cache = {}


def render(template, rng, gens):
    t = _cache.get(template)
    if t is None:
        t = _cache[template] = Template(template)
    return t.render(rng, gens)
