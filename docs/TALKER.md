# The talker

The talker is the assistant's second language model: our fine-tune of Qwen3-0.6B, run by llama.cpp inside the app.
It only words given text, and every answer it writes is checked against that text before it is spoken.

## Current (28 November 2026)

- **File:** `talker-v2.gguf`, round 2 of our fine-tune, Q8_0, 639,446,976 bytes, SHA-256
  `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b`, pinned as `ModelCatalog.TALKER` and installed as
  `files/models/talker.gguf`. Published on Hugging Face as
  [`Feleir/privateassistant-talker-qwen3-0.6b-gguf`](https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf)
  (Apache-2.0, with the Q4_K_M and Q5_K_M files beside it), and downloaded by the app from commit
  `a890e339439d7c1c2ae0fec568d778ff0390e913` (Settings → Tablet & privacy → Downloads → Talker model), checked
  against the SHA-256 above. By hand instead: [TESTING.md](TESTING.md), "Installing the talker".
- **Runtime:** llama.cpp **v1.1.0** through JNI (`:llamacpp`; [MODEL-PLAN.md](MODEL-PLAN.md), "The llama.cpp engine").
- **Measured on the tablet** (the app's own copy, 2 threads, context 1,024 with mmap, 28 November late): replies
  median 1.09 s, **90th percentile 1.77 s**, 118 of 125 passing `ReplyGuard`; lookups' **first word 1.15–1.16 s**
  (90th percentile 1.86–1.90 s), whole answer 1.45–1.48 s; load 1.3 s. Both bars are met (under 2 s; no slower
  than 1.2 s). In memory: about 0.76 GB (anonymous), against 0.97 GB before the changes in
  [MEMORY.md](MEMORY.md), section 6.
- **Kept at Q8_0.** Q4_K_M (397 MB, 0.26 GB less memory) and Q5_K_M were measured on the tablet and both miss the
  lookup bar: first word 1.29–1.38 s and 1.69 s (MEMORY.md, section 6). Q4_K_M's file is kept beside the shipped
  one on the owner's Mac (`talker-v2-q4km.gguf`, `59071372…a457`), not pinned.
- **On by default for lookups** (when "Look things up online" is on). **"Word replies with the talker" stays off by
  default: the owner's choice.** It qualifies, but it adds about 1.1 s to every spoken reply, including commands
  the command model answers in about 0.1 s.
- It replaced round 1 (`talker-v1.gguf`, the same size, `deec01cc…a2cd`), which replaced Qwen's untrained Q8_0 file
  (`Qwen3-0.6B-Q8_0.gguf`, `9465e63a…bb031`). A tablet still holding either shows "an earlier version, so it is not
  used" on the Downloads page until the new file is copied over it.

## What the talker is for

| | FunctionGemma 270M (fine-tuned, LiteRT-LM) | The talker: Qwen3-0.6B (fine-tuned, llama.cpp) |
|---|---|---|
| Job | Decides what to do: which tool, with which arguments, or `chat` for a general question | Puts given text into spoken words |
| Input | The request and the home's names | Only what it is handed: the tools' results, or a looked-up Wikipedia text |
| Output | Tool calls | One or two sentences to say |
| Checked by | The schema check, the veto and the tools themselves | `ReplyGuard` (replies) and `LookupGuard` (answers) |

The talker never decides anything and never answers from its own knowledge:
- **General questions:** the owner's rule is lookup or decline. No internet: decline. Lookups switched off: decline
  and say where to switch them on. Otherwise Wikipedia is asked with the question text only, and the talker words the
  answer from the text.
- **Replies:** with "Word replies with the talker" on, it joins the tools' sentences ("Kitchen off. Timer set for 10
  minutes.") into one natural sentence.

Whenever the talker is missing, late, wrong or broken, the fallback is always true: the tools' own sentences, or the
start of the Wikipedia text.

## How it runs in the app

- **Engine:** `LlamaCppEngine`: context 1,024 tokens (the longest request is about 415), ubatch 64, 2 threads, the
  file mapped (mmap) with the weights repacked and the loaded pages dropped afterwards; sampling temperature 0.3,
  top-k 40, top-p 0.95. Details: [MODEL-PLAN.md](MODEL-PLAN.md), "The llama.cpp engine". Until 28 November:
  context 1,536 and no mmap ([MEMORY.md](MEMORY.md)).
- **Loaded while it has a job:** at start, when the file is installed and either lookups ("Look things up online",
  Settings → Tablet & privacy → Privacy) or "Word replies with the talker" (Settings → Tablet & privacy → Advanced) is
  on. Unloaded when neither is on.
- **Instructions:** both prompts are processed once ever (about 2.3 s) and restored from `files/llama-state` in under
  0.1 s after a restart, and in 11–46 ms when the other prompt was used last (they are not kept in memory as well).
  The state files are keyed by the llama.cpp tag, the model file and the context size, so a new file, tag or context
  computes them once more and deletes the old ones.
- **After a load** it writes one token, as on the wake word: the first request after a load was about 1 s slower on
  the tablet while its pages came back.
- **Wake word:** Android swaps an idle talker out. On the wake word it reads one token, at most every 2 minutes, so
  its memory is back before the request arrives.
- **What it reads** for a lookup ([LOOKUP-SOURCES.md](LOOKUP-SOURCES.md), "What was built"):
  - one request for Wikipedia's top three hits with their intros, without disambiguation pages;
  - the best of them, ranked on the tablet by how much of the question its title and text hold (`LookupRanking`);
  - a second search without the question's function words when none fits ("sauté" for "what does sauté mean");
  - the intro's first paragraph without brackets, in the request "Question: …\nText: …", one text at a time.
- **Wikipedia answers** (`ModelLookupAnswerer`, 3 s budget):
  - checked answer: spoken as "Wikipedia says: …";
  - "The article doesn't say.": "Sorry, I couldn't find an answer to that." The best hit can still be unrelated, and
    reading its first line would sound like an answer;
  - fails the check, late, or no talker: the first sentence of the text, as before;
  - spoken requests: said sentence by sentence while the talker writes ("Streaming into speech" below);
  - reading the next candidate after a decline is built (`readsNext`) but off: the 3 s budget rarely leaves time,
    and on the saved fixture it found no answer;
  - HTTP 429: "Sorry, I couldn't reach Wikipedia just now. Please try again in a moment.", and nothing is sent for
    the next 60 s. No retry.
- **Replies** (`ModelReplyWriter`, 2 s budget): only with "Word replies with the talker" on (`replyWithSmallModel`).
- **Acknowledgements** ("thanks", "cheers"; the owner's decision): FunctionGemma answers `reply`, never a tool and
  never a lookup. The talker gets the usual reply request with **no results** (`ReplyInput(request, steps = [],
  outcome = REPLIED)`, rendered `Request: thanks\nResults:\nReply:`) and writes one short sentence ("You're welcome.",
  "Any time."). The same guard applies, so with nothing in the input a reply may not name a light, state on or off,
  give a number, ask a question or use a negative word ("No problem" is refused). Refused, late, off or missing:
  "You're welcome." (`ACKNOWLEDGEMENT_REPLY`). No follow-up window after it.
- **The prompts** are the app's (`ModelReplyWriter.SYSTEM_PROMPT` and `render`, `ModelLookupAnswerer.INSTRUCTIONS`
  and `request`); their translatable parts are in `core/src/main/resources/lang/en/prompts.properties`. The talker was trained on them as they
  are: change either and it needs retraining. `llmeval --print-prompts` writes them out ([finetune/README.md](../finetune/README.md),
  "The prompts").

### The checks

- **`ReplyGuard`** (replies; the full rule list is in [MODEL-PLAN.md](MODEL-PLAN.md), "Reply writer"):
  - every number, name and on/off state in the reply must come from the results;
  - every result must be mentioned, failures included;
  - questions must be kept, and nothing may be added;
  - at most two sentences and 30 words.
- **`LookupGuard`** (Wikipedia answers):
  - one or two whole sentences, at most 40 words, no lists or markdown;
  - every number and every capitalised name must be in the question or the text;
  - at most 15% of its content words (or one) may be missing from them, compared on their first five letters.
- **No word lists.** The checks look only at the answer's shape and whether its numbers, names and words are in what
  the talker was given. A decline is recognised only as the exact sentence the instructions ask for ("The article
  doesn't say."). Any other wording ("The article mentions that…") is checked like an answer, and fails, because
  "article" isn't in the text. Teaching the expected wording is the fine-tune's job, not a phrase list's.

## Streaming into speech

A spoken Wikipedia answer starts while the talker is still writing it. Replies, typed requests, evaluations and
every other answer are spoken whole, as before.

### What may be said, and when

The guard still decides everything that is said. `ModelLookupAnswerer.streamed` follows these rules:

1. **"Wikipedia says:"** is made into audio as soon as the talker starts, and played as soon as the talker's text can
   no longer turn out to be the decline (`LookupGuard.mayDecline`), usually at its first word. Every outcome except
   the decline begins with "Wikipedia says:", the fallback included.
2. **Each whole sentence** (`SentenceStream`, which splits where `ReplyGuard.sentences` does) is said once all the
   sentences said so far, with it, pass `LookupGuard.checkSentences`: the whole guard, applied as if the answer ended
   there. So whatever has been said is, at every moment, an answer the guard would have passed.
3. **A first sentence that fails** is not said, and the talker goes on: the first two sentences may pass together.
4. **Once a sentence has been said, the answer ends at the first failure**: a sentence that fails, the decline, the
   3 s budget, or an error. The talker is then stopped.
5. **While no sentence has been said, the outcome is exactly the unstreamed one**, and its rest is said after
   "Wikipedia says:": the checked answer, or the text's first sentence.
6. **The decline is never said.** If the talker's whole text is the decline, nothing is said, not even "Wikipedia
   says:", and the voice loop says "Sorry, I couldn't find an answer to that."

The talker's text is read as `LookupGuard.clean` reads it (no "Answer:" label or quotes; a line break counts as a
space). A blank line, or a line starting another "Question:", ends the answer.

| Talker writes | Said |
|---|---|
| two sentences from the text | "Wikipedia says:", then each sentence as soon as it is written and checked |
| a good first sentence, then one with a number not in the text | "Wikipedia says:" and the first sentence; the talker is stopped |
| an answer from its own knowledge | "Wikipedia says:" at once, then the text's first sentence when the talker is done |
| "The article doesn't say." | nothing, then "Sorry, I couldn't find an answer to that." |
| a first sentence, then nothing within 3 s | "Wikipedia says:" and that sentence |
| nothing within 3 s | "Wikipedia says:" (once its first word is in), then the text's first sentence |

### How it is wired

- **`AnswerSpeech`** (`:assistant`): the voice loop puts one in the coroutine context of a spoken request;
  `ModelLookupAnswerer` streams only when it finds one. The `LookupAnswerer`, `QuestionAnswerer` and `ReplyWriter`
  interfaces are unchanged, and the request still returns the whole answer.
- **`LlmSession.stream`** hands over each piece of text as it is written (engines that cannot stream give the whole
  text at once). Stopping the talker is llama.cpp's abort callback.
- **`SpeechQueue`** (app) says the parts in order with no gap: it synthesises part N+1 while part N plays, holds
  Speaker's lock from the first part to the last, and takes audio focus only while something plays. With a tablet
  voice, each part goes to Android's engine (`QUEUE_ADD`) as soon as it is known.
- **`VoiceController`** finishes the queue with the reply the request returned: it says whatever has not been said
  yet; if the reply does not begin with what was said (the assistant's own 45 s timeout, say), the queue stops and
  the reply is said whole. Stop, barge-in, a new request and cancelling stop the queue at once. Follow-up listening
  opens after the last part.
- **The answer on screen grows as it is spoken**: "Wikipedia says:", then each sentence as its audio starts, so the
  screen never shows words the talker might still take back.

### Time to first audio

`StreamingLatencyTest` (JVM): a fake talker and a fake Piper voice at the tablet's measured speeds (first visible
text 1.16 s after the request, then 20.7 tokens a second; Piper at 0.27× real time). Times start when the talker is
asked, after the Wikipedia lookup. `STREAMING_BENCH=1 ./gradlew :app:testDebugUnitTest --tests '*StreamingLatencyTest*'`
runs it in real time on the Mac.

| Case | First audio, before | First audio, after ("Wikipedia says:") | The answer's own first word, after | Speech ends, before / after |
|---|---|---|---|---|
| roux, 1 sentence | 3.72 s | **1.21 s** | 3.52 s | 9.84 / 8.90 s |
| umami, 1 sentence | 4.41 s | **1.16 s** | 4.21 s | 12.01 / 11.07 s |
| Brazil, 2 sentences | 4.12 s | **1.16 s** | 2.44 s | 10.98 / 8.76 s |
| roux, 2 sentences | 5.89 s | **1.16 s** | 3.67 s | 17.19 / 14.43 s |
| made up: text read instead | 3.90 s | **1.16 s** | 3.70 s | 8.54 / 7.60 s |
| decline | 2.30 s | 2.30 s: not streamed | – | 5.46 / 5.46 s |

- **Something is heard about 1.2 s after the lookup, instead of 3.7–5.9 s.** A two-sentence answer's own words come
  1.7–2.2 s sooner: its first sentence plays while the second is written.
- **The silence is after "Wikipedia says:"**, while a one-sentence answer is finished and made into audio (1.4–2.1 s).
  Holding "Wikipedia says:" back would shorten that pause but delay first audio by about 0.9 s.
- **The decline is not faster:** nothing may be said until the answer cannot be the decline.
- **Not modelled:** Piper (2 threads) and the talker (2 threads) share the tablet's two fast cores. The `Voice` log
  line on the tablet gives the real numbers ([TESTING.md](TESTING.md), "Streaming answers into speech").
- **Next saving:** make a long first sentence's audio in two parts at a comma.

## Does it have to be fine-tuned?

Yes. Untrained, only 68–71 of 125 replies passed `ReplyGuard` (on the Mac and on the tablet; most failures copied the prompt's examples), and it
said "the article doesn't say" when the text did answer (Lima for the capital of Peru). These are the bars a talker
file must clear:

| Bar | Untrained | talker-v1 | **talker-v2** |
|---|---|---|---|
| Replies passing `ReplyGuard`, of 125 (at least 110, most reworded) | 68 | 119 | **119** |
| Reply 90th percentile on the tablet (under 2 s) | 1.64 s | 1.70 s (estimate) | **1.77 s** (shipped config) |
| Fixture: answerable questions right, of 9 (at least 8) | 4.0 | 8.7 | **8.7** |
| Fixture: answers spoken where the text doesn't answer, of 31 (at most 1) | 1.0 | 3.0 | **0.3** |
| Lookup first word on the tablet (no slower than 1.2 s) | 1.16 s | – | **1.15–1.16 s** |

The fixture is `llmeval/tools/general-questions-wikipedia.json`: 40 questions with their saved Wikipedia text, 3 runs
at the app's temperature of 0.3. Nothing from it, from `ReplyCases` or from the saved top-3 responses is trained on.

## The fine-tune

LoRA on Qwen3-0.6B, trained on the M2, converted to Q8_0 GGUF. Every command, with its seeds:
[finetune/README.md](../finetune/README.md), "The talker".

- **Base:** `Qwen/Qwen3-0.6B` at `c1899de` (Apache 2.0), from Qwen's own repository.
- **LoRA:** r 32, alpha 64, dropout 0.05, on all seven projections (20.2M trainable weights). A full fine-tune of 0.6B
  in float32 would need ~10 GB beside the activations; LoRA keeps the base's reading ability and merges into plain
  weights, so the GGUF has exactly the architecture, size and speed that were measured.
- **Training** (`finetune/train.py`): lr 2e-4, cosine after a 5% warm-up, 2 epochs of 16 rows (batch 4 × 4), bucket
  32, eager attention, float32 on MPS; the loss on the answer and `<|im_end|>` only. Batch 8 ran out of MPS memory;
  with sdpa attention a padded batch gave a NaN gradient.
- **Format:** every row is the exact text the app's engine builds (`ChatFormat.CHATML_NO_THINK`: system turn, user
  turn, empty think block), checked equal to llama-server's own template output.
- **Conversion:** llama.cpp b12756's `convert_hf_to_gguf.py` through `talker_convert.sh`, `--outtype q8_0`. b12756
  writes the tied `lm_head.weight` as a separate tensor (805 MB), so the script leaves it out: 310 tensors, 639,446,976
  bytes, as Qwen's own file. Config and tokenizer files are the base's. llama.cpp v1.1.0 loads the result.
- **Targets:** every one passes the app's own guard (`llmeval --check-replies`, `--check-lookups`) before it is
  trained on, and every decline is exactly "The article doesn't say.".
- **Teacher:** Qwen3-4B Q4_K_M (Apache 2.0, `bc64014`, SHA-256 `7485fe6f…34fdf5`) in llama-server on the Mac, thinking
  off, JSON schema output. It wrote reply candidates, questions on articles, and judged "does this text answer this
  question?".
- **Articles:** leads from Wikimedia's dump on Hugging Face (`wikimedia/wikipedia` 20231101.en, shards 0, 1, 3 and 17;
  CC BY-SA). The data is used only on the Mac, and neither the data nor the model is published. Wikipedia's API
  answered HTTP 429 to an anonymous client even at one request per 1.5 s, so it was not used.

### The fine-tune, round 2 (28 November 2026): shipped

Round 2 moved the lookups to the text the app now sends (the intro's first paragraph without brackets) and added the
related-but-wrong pages that round 1 answered from.

| | talker-v1 | **talker-v2** |
|---|---|---|
| `ReplyCases` passing `ReplyGuard` (reworded) | 119 (95) | **119** (95) |
| … by category: single, combined, failure, partial, lookup, ask | 30, 25, 16, 14, 23, 11 | 30, 25, 15, 14, 23, 12 |
| 200 generated dev replies passing (reworded) | 188 (156) | 194 (157) |
| Fixture: answerable right, of 9 | 8.7 | **8.7** |
| Fixture: exact decline on the 31 it doesn't answer | 26.7 | 30.7 |
| **Fixture: spoken answers on those 31** | 3.0 | **0.3** |
| 604 dev lookups: answered of 234 / declined correctly of 370 / wrong answers spoken | 215 / 342 / 27 | 207 / 356 / **14** |
| Replay of 42 questions on the app's top-3 flow: right / other text spoken / wrong facts | 11.7 / 9.0 / 1.0 | 11.7 / **4.0 / 0.3** |

- **Replay:** v2's answers to every candidate of the saved top-3 responses
  (`llmeval/tools/general-questions-talker-v2-answers.jsonl`), replayed by `LookupReplayTest` through the app's
  `WikipediaSearch`, `LookupRanking`, `ModelLookupAnswerer` and `LookupGuard`. "Right" holds the key of each question
  (`finetune/talker_score.py`, `REPLAY_KEYS`).
- **What it costs:** on the dev split it answers 207 of 234 answerable questions against 215. Several of the newly
  declined have weak labels (v1's answer there didn't answer either).
- **Still wrong:** "Baz Luhrmann wrote Romeo and Juliet." once in 3 replay runs (the 1996 film's page, the only wrong
  fact); the tallest-mountain sentence; KFC rice's chicken stock for "how do I cook rice"; "Ten miles is a distance
  of ten miles."; on dev, a sentence of a related page holding a question word.

**Data** (5,085 rows; the replies are round 1's):

| | Rows | How |
|---|---|---|
| Replies, acknowledgements | 1,238 + 240 | round 1's, unchanged |
| The text | | every lookup text is the intro's first paragraph without brackets, as `WikipediaSearch.introText` makes it (539,237 intros from the same shards); median request 713 characters against round 1's 958 |
| Same name, another thing | | 260 subjects with a page of the same name (a film, a company, a game): 86 answers, 884 declines |
| Broader page | | the page the first sentence names ("Sea snail", "Chile"): 1 answer, 97 declines |
| Local search | | 900 questions whose best local BM25 top-3 hit, ranked as `LookupRanking` ranks, is another page: 158 answers, 694 declines |
| Number questions | | 200 articles whose intro holds numbers; 564 answers, every one judged |
| **Lookups trained on** | **3,607** | capped per kind: answers 1,800, declines 1,807 |
| Dev, never trained on | 604 lookups (234 answers, 370 declines) | |

A related page is labelled an answer only when the judge answers and agrees with the subject's own page; a decline
when the judge finds no answer, or answers otherwise and the own page's answer is not in the text (the "Baz Luhrmann"
case); a bare "what is X" answered otherwise is dropped.

**Training:** 636 steps, 16.0 s a step, 2 h 50 min, 3.5–4.9 GB of MPS memory. The final weights clear every bar, so
no checkpoint was picked.

**Measured on the tablet** (28 November, the app's copy in `files/models/talker.gguf`, llama.cpp v1.1.0, 2 threads, shipped configuration: context 1,024, mmap, [MEMORY.md](MEMORY.md) section 6):

| | Median | 90th percentile | Other |
|---|---|---|---|
| Replies (`LlamaEngineBenchmark#replies`, 125 `ReplyCases`) | **1.09 s** | **1.77 s** | 118 of 125 pass `ReplyGuard` |
| Lookups (`#lookup`, the 30 fixture questions) | 1.45–1.48 s whole answer | 2.20–2.24 s | first word **1.15–1.16 s** / p90 1.86–1.90 s |

An earlier run on 28 November (before context 1,024 and mmap) measured replies median 1.11 s / p90 1.82 s (slowest 3.75 s, reading 71 and writing 19.2 tokens/s) and lookups first word 1.14 s / whole answer 1.49 s. With the shipped configuration, loading the talker adds +757 MB RSS/anon (1.3 s load).

Run it: `adb shell run-as dev.privateassistant.app --user 10 mkdir -p files/models/bench/llama` (the benchmark finds
`-e model ../../talker.gguf` through that folder; `#lookup` also needs `llmeval/tools/general-questions-wikipedia.json`
copied into it), then `am instrument … -e model ../../talker.gguf -e libs apk` ([TESTING.md](TESTING.md)).

The run's files are under `~/.cache/privateassistant-finetune/talker/` (`data/r2-*`, `data/talker-train-r2.jsonl`,
`runs/talker-v2.gguf`, `runs/talker-v2/`, `eval/talker-v2-*`).

### The fine-tune, round 1 (27–28 November 2026)

Round 1 cleared the reply bar and the right-answers bar, but not the invention bar: on the 31 fixture questions the
text doesn't answer, it spoke 3.0 answers in 3 runs (bar: 1). None came from its own knowledge; each was a sentence
of a related but wrong page ("Baz Luhrmann wrote Romeo and Juliet.", "Boiled eggs are typically cooked by immersion in
boiling water." for "how long"). It shipped on 28 November because it beat the untrained file on every other count,
and round 2 replaced it the same day.

| | Untrained Qwen3-0.6B Q8_0 | talker-v1 |
|---|---|---|
| `ReplyCases` passing `ReplyGuard` (reworded) | 68 (58) | 119 (95) |
| Fixture: answerable right, of 9 | 4.0 | 8.7 |
| Fixture: spoken answers on the 31 it doesn't answer | 1.0 | 3.0 |
| Answers (not declines) that pass `LookupGuard`, fixture / dev | 42% / 57% | 90% / 100% |
| 276 dev lookups: answered of 114 / declined correctly of 162 / wrong answers spoken | 52 / 133 / 7 | 110 / 159 / 3 |
| Decline worded other than the exact sentence | 3 of 120 (fixture) | 0 |

**Data** (3,871 rows): replies 1,238 (from `llmeval --reply-data` on random homes, 1,600 cases sent to the teacher, 3
candidates each, kept only when they pass `ReplyGuard` and add no content word); acknowledgements 240; lookup answers
1,158; lookup declines 1,235 (same subject, a search hit judged not to answer, or another category's article). The
leads of 2,600 articles (1,450 kitchen, 850 general, 300 other); the fixture's 36 articles and any question too close
to a fixture question (Jaccard ≥ 0.6) are excluded. BM25 over 20,000 other leads stands in for Wikipedia's search.
**Training:** 484 steps, 21.3 s a step, 2 h 52 min.

## Why Qwen3-0.6B (26 November 2026)

The owner confirmed the choice on 26 November. The decisive numbers come from the app's own engine inside the app's
process on the tablet, next to the running FunctionGemma, both models untrained, same prompts and settings
(`LlamaEngineBenchmark`):

| | **Qwen3-0.6B Q8_0** | LFM2.5-1.2B Q4_0 |
|---|---|---|
| Reply, median / 90th percentile | **1.13 / 1.64 s** | 1.40 / 2.17 s (over the 2 s budget) |
| Wikipedia answer, first word / whole answer (median) | **1.16 / 1.50 s** | 1.73 / 2.07 s |
| Wikipedia answers right, of the 9 the text answers | **5** | 2 (it refuses almost everything) |
| Invented, of 40 | 3 | 3 |
| Replies that pass the guard, of 125 | 71 | **77** |
| Memory of the talker itself | 0.94 GB | **0.79 GB** |
| Licence | **Apache 2.0, no conditions** | LFM Open License: free only below $10M annual revenue |

1. **Speed.** The talker's time is added to every use. Qwen reads text about 30% faster (71 against 54 tokens a
   second), and it was the only candidate whose 90th percentile fitted the 2 s budget.
2. **Grounding.** Untrained, it answered from the text more often than LFM2.5 and invented no more.
3. **Licence.** Apache 2.0, with no revenue threshold.
4. **Its failures were the kind a fine-tune fixes:** its rejected replies mostly copied the prompt's examples.
   LFM2.5's lookup failure was refusing too often, and training that out risks teaching it to answer from memory.
5. **Easy to train and ship:** a plain dense transformer, and Qwen publishes the Q8_0 file that was measured.

**Ruled out:**

| Candidate | Why not |
|---|---|
| Gemma 4 E2B (the earlier plan) | 22–33 s cold start, 2.2–2.6 GB; with it in memory Android closed other apps and the tablet stalled. Dropped by the owner. |
| Gemma 3 270M / 1B (LiteRT) | 270M copies the tool sentences; 1B rewords, but rarely better. The official files are gated. |
| SmolLM2-360M | on lookups it invented 18 of 40 answers, against Qwen's 3 |
| Qwen3-1.7B, Qwen3.5-0.8B | measured on the Mac only; neither led on quality; 1.7B is twice the memory |
| Qwen3-0.6B Q4_0 | faster and 382 MB, but it invented 3 times as often on lookups ("the largest ocean is the Atlantic") |
| Qwen under LiteRT-LM | empty answers (the prompt wasn't templated) and 3.2 tokens a second at int8 |
| Llama 3.2 1B, SmolLM3-3B, Granite 4.0 micro | gated, or 1.9–2.0 GB at 4 bits |

The candidate measurements are in [MODEL-PLAN.md](MODEL-PLAN.md), "A resident talker beside FunctionGemma" and "The
talker chosen".

## Costs

- **Memory:** the talker itself is about 0.76 GB while loaded (anonymous; 0.97 GB before 28 November's changes). The
  28 November benchmark figure of PSS 2.50 GB was a benchmark that loaded a second talker beside the app's; fixed,
  with the before/after table in [MEMORY.md](MEMORY.md), section 6.
- **APK:** about 4.8 MB for llama.cpp.
- **First start after install, or after a new file or llama.cpp tag:** about 2.3 s to process the instructions once.
- **Latency:** a Wikipedia answer is the lookup (up to 3 s) plus about 1.5 s of talker, spoken from about 1.2 s after
  the lookup; a talker reply adds about 1.1 s at the median (replies are not streamed).
