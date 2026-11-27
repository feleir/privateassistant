# The talker: Qwen3-0.6B

Decision record. The owner confirmed it on 26 November 2026. The measurements behind it are in
`docs/MODEL-PLAN.md`:
- "The talker chosen, and the llama.cpp engine" (in the app, on the tablet);
- "A resident talker beside FunctionGemma" (the candidates);
- "Reply writer" (Gemma 3).

## What the talker is for

The assistant has two language models, each with one kind of job.

| | FunctionGemma 270M (fine-tuned, LiteRT-LM) | The talker: Qwen3-0.6B (llama.cpp) |
|---|---|---|
| Job | Decides what to do: which tool, with which arguments, or `chat` for a general question | Puts given text into spoken words |
| Input | The request and the home's names | Only what it is handed: the tools' results, or a looked-up Wikipedia summary |
| Output | Tool calls | One or two sentences to say |
| Checked by | The veto and the tools themselves | `ReplyGuard` (replies) and `LookupGuard` (answers) |

The talker never decides anything and never answers from its own knowledge:
- **General questions:** the owner's rule is lookup or decline. No internet: decline. Lookups switched off: decline and
  say where to switch them on. Otherwise Wikipedia is asked with the question text only, and the talker words the
  answer from the summary.
- **Replies:** the talker joins the tools' sentences ("Kitchen off. Timer set for 10 minutes.") into one natural
  sentence, so the wording isn't hard-coded.

Every talker answer is checked against what it was given before it is spoken (below). Whenever the talker is missing,
late, wrong or broken, the fallback is always true: the tools' own sentences, or the start of the Wikipedia summary.

## The decision

**Qwen3-0.6B, Qwen's own Q8_0 GGUF (639 MB, Apache 2.0), run in the app by llama.cpp b12756 through JNI
(`:llamacpp`), loaded at start and kept loaded beside FunctionGemma.** LFM2.5-1.2B is the fallback choice.

### Why Qwen3-0.6B

The decisive numbers come from the app's own engine, inside the app's process on the tablet, next to the running
FunctionGemma. Both models got the same prompts and settings (`LlamaEngineBenchmark`).

| | **Qwen3-0.6B Q8_0** | LFM2.5-1.2B Q4_0 |
|---|---|---|
| Reply, median / 90th percentile | **1.13 / 1.64 s** | 1.40 / 2.17 s (over the 2 s budget) |
| Wikipedia answer, first word / whole answer (median) | **1.16 / 1.50 s** | 1.73 / 2.07 s |
| Wikipedia answers right, of the 9 the summary answers | **5** | 2 (it refuses almost everything) |
| Correct "the article doesn't say", of 31 | 28 | 28 |
| Invented, of 40 | 3 | 3 |
| Replies that pass the guard, of 125 | 71 | **77** |
| Memory of the talker itself | 0.94 GB | **0.79 GB** |
| Whole app with the talker (PSS) | 1.44–1.56 GB, under the ~2 GB budget | 1.27–1.34 GB |
| Licence | **Apache 2.0, no conditions** | LFM Open License: free only below $10M annual revenue |

1. **Speed.** The talker speaks after the tools have run or after Wikipedia has answered, so its time is added to every
   use. Qwen is about 25% faster at the median, and it is the only candidate whose 90th percentile fits the 2 s
   budget. It reads text about 30% faster (71 against 54 tokens a second), and each lookup means reading a summary.
2. **Grounding.** Untrained, it answers from the text more often than LFM2.5 (5 of 9 against 2) and invents no more.
3. **Licence.** Apache 2.0, with no revenue threshold and nothing to buy later.
4. **Its failures are the kind a fine-tune fixes.** Its rejected replies mostly copy the prompt's examples (22 of 53
   copy "Floor Lamp"). A fine-tuned model needs no examples. LFM2.5's lookup failure is refusing too often, and
   training that out risks teaching it to answer from memory.
5. **It is easy to train and ship.** It is a plain dense transformer that every training tool supports. It should
   train in about half LFM2.5's time on the M2. Qwen publishes the Q8_0 file that was measured, so our fine-tune
   converts to the same format with no requantization question.

What LFM2.5 does better: its untrained replies are worded more often and more naturally (73 reworded against 58), and
it uses 0.15 GB less memory. If the fine-tuned Qwen cannot match it on replies, LFM2.5 gets the same fine-tune.

### What was ruled out, and why

| Candidate | Why not |
|---|---|
| **Gemma 4 E2B** (the earlier plan) | Too heavy to keep loaded: 22–33 s cold start, unloaded after 2 minutes idle. With it in memory, Android closed other apps and the tablet stalled. Dropped by the owner; its files are deleted on start. |
| **Gemma 3 270M / 1B** (LiteRT) | 270M copies the tool sentences word for word; 1B rewords, but rarely better ("Okay! The kitchen has been turned off…"). The official files are gated behind a Hugging Face login the app doesn't have. The Gemma 3 270M reply model this replaces is deleted on start. |
| **SmolLM2-360M** | Small (0.52 GB) and quick, but on lookups it invented 18 of 40 answers (cooking times, conversions and facts from memory, or copies of irrelevant text), against Qwen's 3. |
| **Qwen3-1.7B, Qwen3.5-0.8B** | Measured on the Mac only. Neither led on quality; 1.7B is twice the memory. |
| **Qwen3-0.6B Q4_0** | Faster and 382 MB, but it invented 3 times as often on lookups ("the largest ocean is the Atlantic"). Qwen publishes only Q8_0. |
| **Qwen under LiteRT-LM** | Empty answers (the prompt wasn't templated) and 3.2 tokens a second at int8, so the runtime is llama.cpp instead. |
| **Llama 3.2 1B, SmolLM3-3B, Granite 4.0 micro** | Gated, or 1.9–2.0 GB at 4 bits: over the memory budget. |

## How it runs in the app

- **Engine:** `LlamaCppEngine` in `:llamacpp`. It runs llama.cpp b12756 built from the pinned release by the NDK
  (29.0.14206865): CPU only, arm64, about 4.8 MB in the APK. Its settings are:
  - context 1,536 tokens, ubatch 64, 2 threads;
  - no mmap (weights in anonymous memory, repacked);
  - sampling: temperature 0.3, top-k 40, top-p 0.95.
- **Model file:** `ModelCatalog.TALKER`, `files/models/talker.gguf`. It is an optional download from
  `huggingface.co/Qwen/Qwen3-0.6B-GGUF`, pinned to commit `23749fe` and SHA-256 `9465e63a…bb031`. To be replaced by
  our fine-tune, which is not hosted anywhere and will be installed from a file.
- **Loaded while it has a job:** at start, when the file is installed and either lookups ("Look things up online",
  Settings → Tablet & privacy → Privacy) or "Word replies with the talker" is on. Unloaded when neither is on. Both
  instruction prompts are processed once ever (about 2.3 s) and then restored from files in under 0.1 s after a
  restart (`files/llama-state`).
- **Wake word:** an idle talker is swapped out by Android. On the wake word it reads one token, at most every
  2 minutes, so its memory is back before the request arrives.
- **Wikipedia answers** (`ModelLookupAnswerer`, 3 s budget):
  - **checked answer:** spoken as "Wikipedia says: …";
  - **"The article doesn't say.":** "Sorry, I couldn't find an answer to that." Wikipedia's top hit is often
    unrelated (a film for "al dente"), and reading its first line would sound like an answer;
  - **fails the check, late, or no talker:** the first sentence of the summary, as before.
  - **spoken requests:** said sentence by sentence while the talker writes, each sentence checked before it is said
    ("Streaming into speech", below).
- **Replies** (`ModelReplyWriter`, 2 s budget): only when Settings → Tablet & privacy → Advanced → Language model →
  "Word replies with the talker" is on (`replyWithSmallModel`). It is **off** until the fine-tune, because untrained
  only 57% of replies pass the guard, and the rest would cost about a second for nothing.
- **Acknowledgements** ("thanks", "cheers", "great, thanks"; the owner's decision, 27 November 2026): FunctionGemma
  answers `reply` (data v4), never a tool and never a lookup. The talker gets the same `ModelReplyWriter` request with
  **no results**: `ReplyInput(request, steps = [], outcome = REPLIED)`, rendered as `Request: thanks\nResults:\nReply:`
  under the usual `SYSTEM_PROMPT`, and writes one short sentence ("You're welcome.", "Any time.", "Glad to help.").
  The same guard applies, so with nothing in the input a reply may not name a light or room, state on or off, give a
  number, ask a question or use a negative word ("Any time." and "Glad to help." pass; "No problem" and "Anything else?"
  are refused). Refused, late, off or missing: `ACKNOWLEDGEMENT_REPLY`, "You're welcome." The conversation ends after it (no follow-up window).

### The checks

- **`ReplyGuard`** (replies):
  - every number, name and on/off state in the reply must come from the results;
  - every result must be mentioned, failures included;
  - questions must be kept, and nothing may be added;
  - at most two sentences and 30 words.
- **`LookupGuard`** (Wikipedia answers):
  - one or two whole sentences, at most 40 words, no lists or markdown;
  - every number and every capitalized name must be in the question or the summary;
  - at most 15% of its content words (or one) may be missing from them, compared on their first five letters.

  On Qwen's own untrained answers, it passes the right ones (umami, roux, Brazil, the continents). It refuses the two
  invented from memory: sauté "over low heat until tender", and blanching "to remove some of the color and
  nutrients".
- **No word lists.** The checks look only at the answer's shape and whether its numbers, names and words are in what
  the talker was given. A decline is recognised only as the exact sentence the instructions ask for ("The article
  doesn't say."). Any other wording, such as "The article mentions that…", is checked like an answer; it fails,
  because "article" isn't in the text, and the summary is read instead. Teaching the model the expected wording is
  the fine-tune's job, not a phrase list's.

## Streaming into speech

A spoken Wikipedia answer starts while the talker is still writing it. Before this, the talker wrote the whole
answer, then Piper made the whole answer's audio, and only then did anything play. Replies, typed requests,
evaluations and every other answer are unchanged.

### What may be said, and when

The guard still decides everything that is said. Each part is said only once it has passed as much of the guard as
can be applied at that point. `ModelLookupAnswerer.streamed` follows these rules:

1. **"Wikipedia says:"** is made into audio as soon as the talker starts, and kept for later answers. It is played as
   soon as the talker's text can no longer turn out to be the decline (`LookupGuard.mayDecline`), usually at its first
   word. This is safe because every outcome except the decline begins with "Wikipedia says:": a checked answer, and
   the fallback (the summary) too. The early source applies only when the fallback really does begin that way.
2. **Each whole sentence** (`SentenceStream`, which splits where `ReplyGuard.sentences` does) is said once **all** the
   sentences said so far, with it, pass `LookupGuard.checkSentences`. That is the whole guard (shape, length, at most
   two sentences, numbers, names, at most 15% new words), applied as if the answer ended there. So whatever has been
   said is, at every moment, an answer the guard would have passed on its own.
3. **A first sentence that fails** is not said, and the talker goes on: the first two sentences may pass together,
   as a whole answer would (the 15% share is the only check that can improve with more words).
4. **Once a sentence has been said, the answer ends at the first failure.** That can be a sentence that fails, the
   decline, the 3 s budget running out, or an error. What was said is the answer, and the talker is stopped, since
   nothing it writes after a failure can be used.
5. **While no sentence has been said, the outcome is exactly the unstreamed one** (the same `judge` on the whole
   text), and its rest is said after "Wikipedia says:": the checked answer, or the summary. A third sentence
   with nothing said settles it early, since no answer can have three.
6. **The decline is never said.** "The article doesn't say." in any position is never an answer sentence, even where
   the article happens to contain its words. If the talker's whole text is the decline, nothing at all is said, not
   even "Wikipedia says:" (rule 1), and the voice loop says "Sorry, I couldn't find an answer to that." The decline
   followed by more text is not a decline (the rule in "The checks"), so it ends as it did before: the summary.

The talker's text is read as `LookupGuard.clean` reads it: no "Answer:" label or quotes, and a line break counts as a
space. A blank line, or a line starting a further "Question:", ends the answer; the talker is then stopped
instead of writing on.

| Talker writes | Said |
|---|---|
| two sentences from the text | "Wikipedia says:", then each sentence as soon as it is written and checked |
| a good first sentence, then one with a number not in the text | "Wikipedia says:" and the first sentence; the second is not said, and the talker is stopped |
| an answer from its own knowledge | "Wikipedia says:" at once, then the summary's first sentence when the talker is done |
| "The article doesn't say." | nothing, then "Sorry, I couldn't find an answer to that." |
| a first sentence, then nothing within 3 s | "Wikipedia says:" and that sentence |
| nothing within 3 s | "Wikipedia says:" (once its first word is in), then the summary |

### How it is wired

- **`AnswerSpeech`** (`:assistant`): the voice loop puts one in the coroutine context of a spoken request.
  `ModelLookupAnswerer` streams only when it finds one. So nothing else changes, and the `LookupAnswerer`,
  `QuestionAnswerer` and `ReplyWriter` interfaces stay as they were. The request still returns the whole answer.
- **`LlmSession.stream`** hands over each piece of text as it is written. Its default (for engines that cannot
  stream) gives the whole text at once. `LlamaCppEngine` passes on its generation loop's pieces. Stopping the talker
  is the existing cancellation: llama.cpp's abort callback.
- **`SpeechQueue`** (app) says the parts in order with no gap between them:
  - one maker synthesises part N+1 while one player plays part N;
  - it holds Speaker's lock from its first part to its last, so nothing else speaks in between;
  - it takes audio focus only while something plays.
  - With a tablet voice, each part goes to Android's engine (`QUEUE_ADD`) as soon as it is known.
- **`VoiceController`** finishes the queue with the reply the request returned:
  - It says whatever of the reply has not yet been said (all of it, when nothing was streamed: then
    `Speaker.speak`, exactly as before).
  - If the reply does not begin with what was said (the assistant's own 45 s timeout, say), the queue stops and
    the reply is said whole.
  - Stop, barge-in, a new request and cancelling the request all stop the queue at once, mid-sentence.
  - Follow-up listening opens after the last part has been said.
  - The TV is turned down for the same phases as before, since streaming only moves the switch from THINKING to
    SPEAKING earlier.
- **The answer on screen grows as it is spoken.** It shows "Wikipedia says:", then each sentence as its audio
  starts. The answer screen already shows the answer while it is being said (the SPEAKING phase), so showing the
  whole answer before it is heard would put words on screen that the talker might still take back. Holding the screen
  until the end would leave "One moment…" up while the tablet is already talking. When the sentences fill more than
  three lines at the large size, the text may step down to the smaller size once as it grows.

### Time to first audio

Measured with `StreamingLatencyTest` (JVM): a fake talker and a fake Piper voice at the tablet's measured speeds.
- **Talker:** first visible text 1.16 s after the request (the median, reading the summary included), then 20.7
  tokens a second (docs/MODEL-PLAN.md).
- **Piper:** synthesis at 0.27× real time (0.2–0.35× measured), about 2.7 words a second.
- Times start when the talker is asked, that is, after the Wikipedia lookup.
- **Mac, real time:** real threads; the talker writes from its own thread, as the JNI loop does.
  `STREAMING_BENCH=1 ./gradlew :app:testDebugUnitTest --tests '*StreamingLatencyTest*'`.
- **Tablet model:** the same run in virtual time. It is the estimate for the tablet, before CPU sharing (below).

| Case | First audio, before | First audio, after ("Wikipedia says:") | The answer's own first word, after | Speech ends, before / after | Silence between parts, after |
|---|---|---|---|---|---|
| roux, 1 sentence | 3.72 s (Mac 3.97) | **1.21 s** (1.25) | 3.52 s (3.74) | 9.84 / 8.90 s | 1.38 s |
| umami, 1 sentence | 4.41 s (4.59) | **1.16 s** (1.18) | 4.21 s (4.35) | 12.01 / 11.07 s | 2.11 s |
| continents, 1 sentence | 4.22 s (4.65) | **1.16 s** (1.19) | 4.02 s (4.26) | 11.45 / 10.51 s | 1.92 s |
| Brazil, 2 sentences | 4.12 s (4.32) | **1.16 s** (1.20) | 2.44 s (2.57) | 10.98 / 8.76 s | 0.34 s |
| roux, 2 sentences | 5.89 s (6.19) | **1.16 s** (1.17) | 3.67 s (3.83) | 17.19 / 14.43 s | 1.57 s |
| made up: summary instead | 3.90 s (4.02) | **1.16 s** (1.17) | 3.70 s (3.85) | 8.54 / 7.60 s | 1.60 s |
| decline | 2.30 s (2.35) | 2.30 s (2.35): not streamed | – | 5.46 / 5.46 s | – |

What this means on the tablet:
- **Something is heard about 1.2 s after the lookup, instead of 3.7–5.9 s.** The answer's own words come 0.2 s sooner
  for a one-sentence answer, and 1.7–2.2 s sooner for a two-sentence one: its first sentence plays while the second
  is written and made. Speech ends 0.9–2.9 s sooner.
- **The silence is after "Wikipedia says:".** For a one-sentence answer, it lasts while the sentence is finished and
  made into audio (1.4–2.1 s at 0.27× real time; about 1.0 s at 0.2× up to 2.6 s at 0.35×). Between sentences
  there is no gap: the next is made while one plays. This is a choice: holding "Wikipedia says:" back until the first
  sentence has passed would shorten that pause to about 0.4–0.9 s, but first audio would then come about 0.9 s
  later.
- **The decline is not faster:** nothing may be said until it is certain the answer is not the decline.
- **The 3 s budget:** a long two-sentence answer (2.9 s at these speeds) can run out of time. Unstreamed, it then
  falls back to the summary; streamed, its first sentence has already been said and is kept.
- **CPU sharing is not modelled.** Piper (2 threads) making the first sentence overlaps the talker (2 threads)
  writing the second, on the tablet's 2 fast and 6 slow cores. The talker may slow a little while Piper works.
  The `Voice` log line on the tablet (TESTING.md, "Streaming answers into speech") gives the real numbers.
- **Next saving:** make a long first sentence's audio in two parts at a comma, so its first half plays sooner.

## Does it have to be fine-tuned?

**For the replies, yes; for Wikipedia answers, it is already useful but much better trained.**

- **Replies:** untrained, only 71 of 125 replies pass the guard, and 22 of the failures copy the prompt's examples.
  The guard falls back safely, but a second's wait for a fixed sentence half the time is not worth it. So the setting
  stays off until the fine-tune passes its bar (below).
- **Wikipedia answers:** untrained, the guard keeps it safe: at worst it falls back to the summary, as before.
  - It is more useful than reading the summary: it says the article doesn't answer instead of reading out an
    unrelated page.
  - But it still says "the article doesn't say" when the article does (Lima for the capital of Peru, Canberra).
    That is the main thing the fine-tune fixes.
  - So it is on for lookups now, untrained.

**The fine-tune** (LoRA on Qwen3-0.6B, the recipe used for FunctionGemma, trained on the M2):
- **Data**, two jobs, in the exact prompts the app sends (`ModelReplyWriter.SYSTEM_PROMPT` and `render`,
  `ModelLookupAnswerer.INSTRUCTIONS` and `request`):
  - replies: tool results to natural replies that pass `ReplyGuard`, covering failures, questions back, lists of
    alarms and multi-step requests;
  - lookups: question and summary to a grounded answer, or to "The article doesn't say." when the summary doesn't
    answer (including unrelated top hits). Every target is checked by `LookupGuard`.
  - Nothing from the evaluation sets is trained on.
- **The bar to switch replies on:**
  - at least 110 of the 125 `ReplyCases` pass `ReplyGuard`, with most of them reworded;
  - the 90th percentile under 2 s on the tablet.
- **The bar for lookups:**
  - at least 8 of the 9 answerable fixture questions right;
  - no more than 1 invented of 40;
  - no slower than now (first word 1.2 s).
- If Qwen misses the reply bar, the same data goes to LFM2.5-1.2B, and the better of the two is kept.

## Costs to keep in mind

- **Memory:** +0.94 GB while loaded. The whole app is about 1.5 GB PSS, under the 2 GB budget.
- **APK:** +4.8 MB for llama.cpp.
- **First start after install:** about 2.3 s to process the instructions once; restored in under 0.1 s after that.
- **Latency:**
  - a Wikipedia answer is the lookup (up to 3 s) plus about 1.5 s of talker. Spoken, it starts about 1.2 s after the
    lookup ("Streaming into speech");
  - a talker reply adds about 1.1 s at the median (replies are not streamed).
