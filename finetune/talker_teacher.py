#!/usr/bin/env python3
"""Candidate targets for the talker's fine-tune (docs/TALKER.md), written by a larger local model.

The teacher is Qwen3-4B (Qwen's own Q4_K_M GGUF, Apache 2.0; the teacher of both rounds) in llama.cpp's llama-server on this computer, thinking
off. It only proposes: every reply candidate is then checked by the app's own ReplyGuard and every answer by
LookupGuard (llmeval --check-replies / --check-lookups), and finetune/talker_data.py keeps only what passes.

  llama-server -m Qwen3-4B-Q4_K_M.gguf -ngl 99 -c 16384 -np 4 --port 8199 --jinja
  python3 -I finetune/talker_teacher.py replies   URL CASES.jsonl OUT.jsonl      # 3 replies per reply case
  python3 -I finetune/talker_teacher.py questions URL ARTICLES.jsonl OUT.jsonl   # questions an article answers and doesn't
  python3 -I finetune/talker_teacher.py numbers   URL ARTICLES.jsonl OUT.jsonl   # round 2: questions answered by a number in the text
  python3 -I finetune/talker_teacher.py judge     URL PAIRS.jsonl OUT.jsonl      # does this text answer this question; answer

Requests run 4 at a time (the server's slots). Output is appended and the script resumes where it stopped.
"""
import json
import os
import sys
import threading
import urllib.request
from concurrent.futures import ThreadPoolExecutor

REPLY_SYSTEM = """You write what the voice assistant on a kitchen tablet says after it carried out a request. You get the user's request and the results of the actions ("done:" or "failed:"). Write 3 different replies, each one or two short, natural spoken sentences, as the assistant speaking to the user.

Rules:
- Use only the facts in the results. Keep every name, number, time, day and item exactly as written (digits stay digits, "7:30" stays "7:30").
- Mention every result. A failed result must be said kindly with a negative ("I couldn't…", "…isn't responding", "Sorry, …").
- If a result asks a question, the reply must end with that question, keeping its question word ("Which", "What", "How long", "When").
- Add nothing: no reasons, no advice, no offers ("let me know…"), no greetings, no "successfully", no new names, no emojis.
- Do not say "on" or "off" unless a result says it. Do not change which thing is on and which is off.
- Capital letters only at the start of a sentence and for names written with capitals in the results.
- At most 30 words. No lists, no markdown, no quotes.
- Make the replies sound natural and varied, not a copy of the results. A short result can stay short ("The kitchen's off.").
- If the request is only thanks, with no results, reply briefly, such as "You're welcome."

Answer with JSON: {"replies": ["...", "...", "..."]}"""

REPLY_SHOTS = [
    ("Request: hob spots off and a timer for twelve minutes\nResults:\ndone: Hob Spots off.\ndone: Timer set for 12 minutes.",
     ["The Hob Spots are off, and your timer is set for 12 minutes.", "Hob Spots off, and I've started a 12-minute timer.", "Done: the Hob Spots are off and a timer's running for 12 minutes."]),
    ("Request: turn on the tv and the arc lamp\nResults:\nfailed: The TV isn't reachable.\ndone: Arc Lamp on.",
     ["The Arc Lamp is on, but I couldn't reach the TV.", "I've turned the Arc Lamp on. Sorry, the TV isn't reachable.", "Arc Lamp's on, but the TV isn't reachable right now."]),
    ("Request: set an alarm\nResults:\nfailed: What time should the alarm be?",
     ["What time should the alarm be?", "Sure, what time should the alarm be?", "What time should I set the alarm for?"]),
    ("Request: what's on the shopping list\nResults:\ndone: On the shopping list: oat milk, lemons and rice.",
     ["You've got oat milk, lemons and rice on the shopping list.", "The shopping list has oat milk, lemons and rice.", "On your shopping list: oat milk, lemons and rice."]),
]

QUESTION_SYSTEM = """You help build test questions for the voice assistant on a kitchen tablet. It looks questions up on Wikipedia and answers only from the article's summary.

Given an article summary, write:
- "answered": 3 questions a person might ask out loud that THIS summary clearly answers, each with a short spoken answer (one or two sentences, at most 30 words) that uses only facts stated in the summary, mostly in its own words. Start the answer with the fact itself; never mention "the article", "the text" or "the summary". Write answers as proper sentences: a capital letter at the start, and names and numbers exactly as the summary writes them (with their capitals).
- "not_answered": 3 questions a person might ask about the same subject that the summary does NOT answer at all (for food: cooking times, temperatures, amounts, substitutes, storage, how to make it; otherwise: numbers, dates, places or reasons the summary does not give). The summary must not contain the answer, not even partly.
Questions are casual and spoken (lower case is fine in questions), about THIS article's subject, and name the subject (never "it" or "this"). Vary how they start (what, how, who, when, where, which, is, does, can). Do not copy the summary's first words into the question, and do not reuse wording from these instructions.

Answer with JSON: {"answered": [{"q": "...", "a": "..."}, ...], "not_answered": ["...", ...]}"""

NUMBER_SYSTEM = """You help build test questions for the voice assistant on a kitchen tablet. It looks questions up on Wikipedia and answers only from the article's summary.

Given an article summary that states numbers, write "answered": 3 questions a person might ask out loud whose answer is a number THIS summary states (how many, how much, how long, how big, how tall, how far, how old, what year, what percentage), each with a short spoken answer: one sentence, at most 25 words, that gives the number exactly as the summary writes it (digits stay digits, words stay words), with its unit, and uses only facts stated in the summary. Start the answer with the fact itself; never mention "the article", "the text" or "the summary". Write answers as proper sentences: a capital letter at the start, and names exactly as the summary writes them.
Questions are casual and spoken (lower case is fine), about THIS article's subject, and name the subject (never "it" or "this"). Each asks for a different number. Do not copy the summary's first words into the question, and do not reuse wording from these instructions.

Answer with JSON: {"answered": [{"q": "...", "a": "..."}, ...]}"""

JUDGE_SYSTEM = """You check answers for the voice assistant on a kitchen tablet. It may only answer from the given text, a Wikipedia summary.
Decide whether the text answers the question directly. It counts only if the text itself states the answer; your own knowledge does not count, and a text about something else does not count.
If it does, write the answer in one or two short spoken sentences (at most 30 words), using only facts the text states, mostly in its words, starting with the fact itself; never mention "the article" or "the text". Keep names and numbers exactly as written.

Answer with JSON: {"answers": true, "answer": "..."} or {"answers": false}"""

REPLY_SCHEMA = {"type": "object", "properties": {"replies": {"type": "array", "items": {"type": "string"}, "minItems": 3, "maxItems": 3}}, "required": ["replies"]}
QUESTION_SCHEMA = {"type": "object", "properties": {
    "answered": {"type": "array", "items": {"type": "object", "properties": {"q": {"type": "string"}, "a": {"type": "string"}}, "required": ["q", "a"]}, "minItems": 1, "maxItems": 3},
    "not_answered": {"type": "array", "items": {"type": "string"}, "minItems": 1, "maxItems": 3}}, "required": ["answered", "not_answered"]}
NUMBER_SCHEMA = {"type": "object", "properties": {
    "answered": {"type": "array", "items": {"type": "object", "properties": {"q": {"type": "string"}, "a": {"type": "string"}}, "required": ["q", "a"]}, "minItems": 1, "maxItems": 3}},
    "required": ["answered"]}
JUDGE_SCHEMA = {"type": "object", "properties": {"answers": {"type": "boolean"}, "answer": {"type": "string"}}, "required": ["answers"]}

MAX_TEXT_CHARS = 1200


def shorten(extract):
    """ModelLookupAnswerer.shorten: the text the talker reads."""
    import re
    t = re.sub(r"\s+", " ", extract).strip()
    if len(t) <= MAX_TEXT_CHARS:
        return t
    head = t[:MAX_TEXT_CHARS]
    ends = [m.end() - 1 for m in re.finditer(r"[.!?](?=\s)", head)]
    if ends and ends[-1] > MAX_TEXT_CHARS // 2:
        return head[: ends[-1] + 1]
    return head.rsplit(" ", 1)[0]


def chat(url, system, shots, user, schema, temperature, max_tokens=400):
    messages = [{"role": "system", "content": system}]
    for u, a in shots:
        messages += [{"role": "user", "content": u}, {"role": "assistant", "content": json.dumps({"replies": a})}]
    messages.append({"role": "user", "content": user})
    body = {
        "messages": messages, "temperature": temperature, "top_p": 0.95, "max_tokens": max_tokens, "cache_prompt": True,
        "chat_template_kwargs": {"enable_thinking": False},
        "response_format": {"type": "json_schema", "json_schema": {"name": "out", "schema": schema}},
    }
    req = urllib.request.Request(url.rstrip("/") + "/v1/chat/completions", data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        text = json.load(r)["choices"][0]["message"]["content"]
    return json.loads(text)


def run(rows, work, out):
    done = set()
    if os.path.exists(out):
        done = {json.loads(l)["id"] for l in open(out) if l.strip()}
    todo = [r for r in rows if r["id"] not in done]
    print(f"{len(done)} done, {len(todo)} to do", file=sys.stderr, flush=True)
    lock = threading.Lock()
    n = [0]
    with open(out, "a") as w, ThreadPoolExecutor(4) as ex:
        def one(r):
            try:
                res = work(r)
            except Exception as e:  # a malformed answer: skipped, retried on the next run
                print(f"{r['id']}: {e}", file=sys.stderr, flush=True)
                return
            with lock:
                w.write(json.dumps(res) + "\n")
                w.flush()
                n[0] += 1
                if n[0] % 50 == 0:
                    print(f"{n[0]} / {len(todo)}", file=sys.stderr, flush=True)
        list(ex.map(one, todo))


def main():
    mode, url, src, out = sys.argv[1:5]
    rows = [json.loads(l) for l in open(src) if l.strip()]
    if mode == "replies":
        def work(r):
            user = r["prompt"].removesuffix("Reply:").rstrip()
            res = chat(url, REPLY_SYSTEM, REPLY_SHOTS, user, REPLY_SCHEMA, 0.8, 300)
            return dict(r, candidates=[str(x) for x in res["replies"]][:3])
    elif mode == "questions":
        def work(r):
            user = f"Title: {r['title']}\nSummary: {shorten(r['extract'])}"
            res = chat(url, QUESTION_SYSTEM, [], user, QUESTION_SCHEMA, 0.7, 600)
            return dict(r, answered=res.get("answered", []), not_answered=res.get("not_answered", []))
    elif mode == "numbers":  # round 2: questions whose answer is a number the text states
        def work(r):
            user = f"Title: {r['title']}\nSummary: {shorten(r['extract'])}"
            res = chat(url, NUMBER_SYSTEM, [], user, NUMBER_SCHEMA, 0.7, 500)
            return dict(r, answered=res.get("answered", []), not_answered=[])
    elif mode == "judge":
        def work(r):
            user = f"Question: {r['question']}\nText: {shorten(r['extract'])}"
            res = chat(url, JUDGE_SYSTEM, [], user, JUDGE_SCHEMA, float(os.environ.get("JUDGE_TEMPERATURE", "0.2")), 200)
            return dict(r, judge=bool(res.get("answers")), judge_answer=res.get("answer", "") if res.get("answers") else "")
    else:
        sys.exit(__doc__)
    run(rows, work, out)


if __name__ == "__main__":
    main()
