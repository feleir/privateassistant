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

**Qwen3-0.6B, Qwen's own Q8_0 GGUF (639 MB, Apache 2.0), run in the app by llama.cpp v1.1.0 through JNI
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

- **Engine:** `LlamaCppEngine` in `:llamacpp`. It runs llama.cpp v1.1.0 built from the pinned release by the NDK
  (29.0.14206865, as llama.cpp's own Android release build uses): CPU only, arm64, about 4.8 MB in the APK. Its
  settings are:
  - context 1,536 tokens, ubatch 64, 2 threads;
  - no mmap (weights in anonymous memory, repacked);
  - sampling: temperature 0.3, top-k 40, top-p 0.95.
- **llama.cpp v1.1.0 against b12756** (28 November 2026). v1.1.0 is 18 commits after b12756, the same commit as
  build b12774 (which carries the release's binaries). `llama.h` and the ggml headers are unchanged, so the JNI
  bridge is too, and so is the saved-state format. The changes are new models, other backends and the web UI;
  the CPU backend this tablet loads (`libggml-cpu-android_armv8.2_2.so`) is byte for byte the same file.
  Measured with the official Android builds in `/data/local/tmp` (`WHERE=tmp tablet-llama.sh bench NAME -ub 64`:
  CPU, 2 threads, ubatch 64, the app running), tokens a second, two rounds each, run alternately:

  | tokens a second | b12756 | v1.1.0 |
  |---|---|---|
  | Qwen3-0.6B Q8_0 (the app's file): reading 35 tokens | 88.3, 91.6 | 89.4, 88.9 |
  | … reading 128 tokens | 97.0, 101.8 | 99.6, 105.6 |
  | … writing 16 tokens | 23.1, 26.0 | 24.3, 25.5 |
  | `talker-v1.gguf`: reading 35 tokens | 77.3, 89.4 | 91.6, 96.6 |
  | … reading 128 tokens | 103.7, 105.7 | 103.0, 105.4 |
  | … writing 16 tokens | 23.3, 23.9 | 23.4, 24.9 |

  The same speed within the noise (±1–9 between repetitions). v1.1.0 loads `talker-v1.gguf` and answers from the
  text ("Lima is the capital and largest city of Peru."). The saved instruction states are keyed by the llama.cpp
  tag, so after the update they are computed once more (about 2.3 s) instead of being read from a b12756 file.
  Since 28 November each state file's name starts with its generation (llama.cpp tag, model file name, size and date,
  context size; `StateFiles`), and computing a new state deletes the files of every other generation: on the tablet
  the four b12756 / untrained-Qwen files (53 MB) were removed at the first start with v1.1.0 and talker-v1.
- **Model file:** `ModelCatalog.TALKER`, `files/models/talker.gguf`: our fine-tune `talker-v2.gguf` ("The fine-tune,
  round 2" below), 639,446,976 bytes, SHA-256 `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b`. It
  is not hosted anywhere and must not be uploaded, so it is copied onto the tablet by hand (TESTING.md, "Installing the
  talker"). It replaced round 1's `talker-v1.gguf` (the same size, `deec01cc…a2cd`), which replaced Qwen's untrained
  `Qwen3-0.6B-Q8_0.gguf` (commit `23749fe`, `9465e63a…bb031`, a download).
- **Loaded while it has a job:** at start, when the file is installed and either lookups ("Look things up online",
  Settings → Tablet & privacy → Privacy) or "Word replies with the talker" is on. Unloaded when neither is on. Both
  instruction prompts are processed once ever (about 2.3 s) and then restored from files in under 0.1 s after a
  restart (`files/llama-state`).
- **Wake word:** an idle talker is swapped out by Android. On the wake word it reads one token, at most every
  2 minutes, so its memory is back before the request arrives.
- **What the talker reads** (since 28 November 2026; docs/LOOKUP-SOURCES.md, "What was built"):
  - **one request:** Wikipedia's top three hits with their intros, without disambiguation pages;
  - **the best of them**, ranked on the tablet by how much of the question its title and text hold (`LookupRanking`);
  - **a second search** without the question's function words when none fits ("sauté" for "what does sauté
    mean", which finds "Sautéing" instead of a sauce);
  - **its text:** the intro's first paragraph without brackets, the text the REST summary gave before and the kind
    the talker was trained on. It stays in the same "Question: …\nText: …" request, one text at a time.
- **Wikipedia answers** (`ModelLookupAnswerer`, 3 s budget):
  - **checked answer:** spoken as "Wikipedia says: …";
  - **"The article doesn't say.":** "Sorry, I couldn't find an answer to that." The best hit can still be
    unrelated, and reading its first line would sound like an answer;
  - **fails the check, late, or no talker:** the first sentence of the summary, as before;
  - **spoken requests:** said sentence by sentence while the talker writes, each sentence checked before it is said
    ("Streaming into speech", below).
  - **The next candidate after a decline:** built (`readsNext`), but off. After a decline, 1.4 s of the budget is
    left at the median, and reading the next text needs about 1.67 s. On the saved fixture it read a second text in
    16 of 126 replays and found no answer, so it only made "couldn't find an answer" a second later.
  - **HTTP 429:** "Sorry, I couldn't reach Wikipedia just now.", and nothing is sent for the next 60 s. No retry.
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
- **Round 1 of the fine-tune** (below) clears the reply bar and the right-answers bar for lookups, but not the
  lookups' invention bar.
- **Round 2** (below) clears every bar, the invention bar included, and is the file the app pins.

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

## The fine-tune, round 1 (27–28 November 2026)

**Replaced by round 2** (`talker-v2.gguf`, "The fine-tune, round 2" below) on 28 November 2026.

**Shipped (28 November 2026):** `ModelCatalog.TALKER` is `notHosted("talker-v1.gguf")`, pinned to the SHA-256 and
size in the table below, installed by hand as `files/models/talker.gguf`. A tablet that still holds Qwen's file shows
"The talker model in models/talker.gguf is an earlier version, so it is not used" in Settings → Tablet & privacy →
Downloads and words nothing with it until the new file is installed ("From file", or copied, TESTING.md). The saved
instruction states are keyed by the model file's size and date (and llama.cpp's tag), so Qwen's are not restored:
they are recomputed once (2.3 s). "Word replies with the talker" stays off by default until the tablet's
`LlamaEngineBenchmark` run confirms the reply time.

**Recommendation:**
- **Ship `talker-v1.gguf` in place of Qwen's untrained file.**
- **Replies clear their bar.** 119 of 125 pass `ReplyGuard`, 95 of them reworded. The estimated tablet 90th
  percentile is 1.70 s. "Word replies with the talker" can go on once the tablet's own run confirms the time.
- **Lookups do not fully clear theirs.** It gets 8.7 of the 9 answerable questions right (bar: 8), but says something
  other than the decline on 3.0 of the 31 the text does not answer (bar: at most 1 invented).
  - None of those comes from its own knowledge: each is a sentence from the text that does not answer the question,
    and `LookupGuard` passes them.
  - It is still better than the untrained file that answers lookups today:
    - 8.7 right against 4.0;
    - on the 31, 4.3 non-declines spoken (answer or fallback) against 5.0;
    - none invented from memory, against one ("baking powder can be used instead of eggs");
    - on the 276 dev lookups, 3 wrong answers against 7.
  - Round 2 (below) is for that bar.
- **One file does both jobs**, so shipping it for replies also replaces the untrained lookups. That is an improvement
  on every lookup count except the strict invention bar.

| | Untrained Qwen3-0.6B Q8_0 (shipped now) | **talker-v1** (fine-tuned) |
|---|---|---|
| File | `Qwen3-0.6B-Q8_0.gguf`, 639,446,688 bytes | **`talker-v1.gguf`, 639,446,976 bytes**, SHA-256 `deec01cc6bf4bae2e30f8f5255a6a8af0a08817ce42ecfdd8a171e716391a2cd` |
| **`ReplyCases` passing `ReplyGuard`** (bar: 110 of 125) | 68 | **119** |
| … of them worded differently from the tools ("most") | 58 | **95** |
| … by category: single, combined, failure, partial, lookup, ask | 27, 20, 1, 5, 15, 0 | 30, 25, 16, 14, 23, 11 |
| Reply tokens written, median / 90th percentile | 14 / 18 | 11 / 20 |
| **Tablet reply time, estimated: median / 90th percentile** (bar: under 2 s) | 1.13 / 1.63 s (measured 1.13 / 1.64) | **1.03 / 1.70 s** |
| 200 generated dev replies (other homes, unseen) passing | 115 | 188 (156 reworded) |
| **Fixture: answerable right, of 9** (bar: 8; mean of 3 runs) | 4.0 | **8.7** (8, 9, 9) |
| Fixture: exact "The article doesn't say." on the 31 it doesn't answer | 26.0 | 26.7 |
| **Fixture: spoken answers on those 31** (bar: at most 1 invented) | 1.0 | **3.0** |
| Fixture: refused by the guard on those 31, so the summary is read | 4.0 | 1.3 |
| Answers (not declines) that pass `LookupGuard`, fixture / dev | 42% / 57% | **90% / 100%** |
| 276 generated dev lookups: answered of 114 / declined correctly of 162 / wrong answers spoken | 52 / 133 / 7 | **110 / 159 / 3** |
| Decline worded other than the exact sentence ("The article does not say.") | 3 of 120 (fixture), 15 of 276 (dev) | **0** |
| Answer tokens, median / 90th percentile (fixture) | 7 / 24 | 7 / 19 |

How to read it:
- **Fixture:** `llmeval/tools/general-questions-wikipedia.json`, 40 questions, 3 runs at the app's temperature of 0.3.
- **"Right":** spoken (`LookupGuard` passes) and holding the answer the summary gives: Lima, Canberra, Portuguese,
  umami's taste, roux's flour and fat, gluten's protein, a cup's 240/250 ml, seven continents, eight legs.
- **Replies:** `llmeval --writer … --llama-url`, the app's own `ModelReplyWriter` and guard.
- **Timing:** Mac times are not comparable to the tablet. Another agent's training and builds ran the whole time
  (load average 50–160).
  - The fine-tune has Qwen's architecture, quantization, tensor count and size, so on the tablet it reads and writes at
    the untrained model's speed. Only the number of tokens it writes changes.
  - `finetune/talker_latency.py` times each reply as request tokens at 71 a second plus reply tokens at 20.7 a second
    (the tablet's measured rates), with a constant matched to the untrained median.
  - The estimate reproduces the untrained model's measured 90th percentile (1.63 against 1.64 s).
  - For lookups, the prompt and the time to the first word are unchanged (1.16 s measured), and answers are no longer
    (median 7 tokens), so lookups are no slower.
  - **The tablet's own run is still to do:** `LlamaEngineBenchmark#replies` and `#lookup` with
    `-e model talker-v1.gguf`.

What it still gets wrong:
- **Replies (6 of 125):**
  - weather reports of three sentences copied whole (3);
  - "You have 2 reminders" losing its count (2);
  - a failure dropped from "That time has already passed today. Timer set for 10 minutes."
  - Every one is caught by the guard, and the tools' sentences are spoken instead.
- **Rough wordings the guard lets through,** for example:
  - "I can't turn on the TV." for "The TV isn't reachable.";
  - "Call the bank to your to-do list.";
  - "Reminder set for 20 minutes to check the oven."
- **Lookups:** the answers to unanswered questions are sentences of a related but wrong page:
  - "Baz Luhrmann wrote Romeo and Juliet." (the 1996 film's page, which also names Shakespeare);
  - "The superlative, tallest mountain is often used when what is meant is highest mountain.";
  - "Boiled eggs are typically cooked by immersion in boiling water." for "how long";
  - a biscuit sentence for baking soda against baking powder.
- **Acknowledgements:** "thanks a million", "cheers for that, mate", "ta very much" (unseen wordings) all get "You're
  welcome." or "You're welcome, any time.", which pass `ReplyGuard`.

### Method

- **Base:** `Qwen/Qwen3-0.6B` at `c1899de` (Apache 2.0), from Qwen's own Hugging Face repository; nothing else was
  downloaded as base weights.
- **LoRA, not a full fine-tune:**
  - r 32, alpha 64, dropout 0.05, on all seven projections: 20.2M trainable weights (3.3%).
  - A full fine-tune of 0.6B in float32 with AdamW needs ~10 GB beside the activations on a 16 GB Mac that another
    agent trains on.
  - With 3,871 rows, LoRA keeps the base's reading ability, which already finds answers in text.
  - It merges into plain weights, so the GGUF has exactly the architecture, size and speed that were measured.
  - The step-100 adapter already passed 118 of 125 replies, so capacity was not the limit.
- **Training:** `finetune/train.py`.
  - lr 2e-4, cosine after a 5% warm-up, 2 epochs = 484 steps of 16 rows (batch 4 × 4), bucket 32, eager attention,
    float32 on MPS.
  - 21.3 s a step, 2 h 52 min, 4.0–5.5 GB of MPS memory.
  - Batch 8 ran out of MPS memory. With sdpa attention, a padded batch gave a NaN gradient at step 17, so eager is
    used.
  - The loss is on the answer and `<|im_end|>` only.
- **Format:** every row is the exact text the app's engine builds (`ChatFormat.CHATML_NO_THINK`): system turn, user
  turn, empty think block. It was checked equal to llama-server's own template output. The instructions are read from
  the Kotlin sources: `ModelReplyWriter.SYSTEM_PROMPT` with its two examples, and `ModelLookupAnswerer.INSTRUCTIONS`.
- **Conversion:** llama.cpp **b12756**'s own `convert_hf_to_gguf.py` (its pinned venv: transformers 4.57.6,
  torch 2.11), `--outtype q8_0`.
  - b12756 writes the tied `lm_head.weight` as a separate output tensor (805 MB), so `talker_convert.sh` leaves it out.
    The file then has Qwen's 310 tensors.
  - The base model converted this way is 639,446,976 bytes, as `talker-v1` is.
  - Config and tokenizer files are the base's: LoRA leaves them unchanged, and transformers 5 re-saves
    `tokenizer_config.json` in a form 4.57 cannot read.
  - The chat template keeps `enable_thinking`, so `ChatFormat.detect` picks `CHATML_NO_THINK`.
- **Checkpoint:** the final weights.
  - The step-200, 300 and 400 adapters were scored on the dev splits only. Weighting a wrong answer three times a
    missed one, step 300 and the final scored 23 and 25 errors: a tie within noise.
  - So the run's own end was kept rather than picking a checkpoint.
  - For the record, step 300 on the held-out sets: 119 / 98 replies, 7.0 of 9 right, 1.7 spoken on the 31.

### Data

Every target is checked by the app's own guard before it is trained on. Nothing from `ReplyCases` or the fixture is
trained on. Counts:

| | Rows | How |
|---|---|---|
| Replies | **1,238** | `llmeval --reply-data`: the real tools on `TrainingData`'s random homes. 6,000 cases; 135 dropped because they equal a `ReplyCases` request; 1,600 sent to the teacher. Kept by category: single 434, combined 287, lookup 212, failure 142, partial 107, ask 56. |
| … candidates | 4,800 → 3,283 pass `ReplyGuard` | 3 per case from the teacher. The guard's first reason for the 1,517 it refused: too many sentences (508), a short result not kept whole (251), a name (222) or a word (129) not in the input, a number dropped (124) or invented (49), a failure (87) or a result (83) left out. |
| … kept | 1,238 of 1,600 cases (1,041 reworded) | A candidate is kept only if it also adds no content word the input lacks (LookupGuard's rule, applied in the data only), and spoken whole sentences are preferred. |
| Acknowledgements | **240** | "thanks", "cheers", "great, thanks"… in `ModelReplyWriter.render` with no results (`Request: thanks\nResults:\nReply:`) → "You're welcome." (7 in 10), "You're very welcome.", "You're welcome, any time." ("No problem." fails `ReplyGuard`: a "no" when nothing failed.) |
| Lookups: answers | **1,158** | 986 on the article the question was written from; 172 on the local search's hit, judged to answer. |
| Lookups: "The article doesn't say." | **1,235** | 740 on the same subject (the judge agreed the text does not answer; it disagreed on 382 of 1,203, which were dropped); 95 on a search hit judged not to answer; 400 of 769 on another category's article (capped). |
| Total | **3,871** | median 223 tokens, at most 447 |
| Dev, never trained on | 200 replies (seed 2024); 276 lookups (10% of the articles: 114 answers, 162 declines) | |

- **Articles:**
  - The leads (the text before the first heading, as the REST summary gives it) of 2,600 English Wikipedia
    articles: 1,450 kitchen, 850 general, 300 other.
  - They come from Wikimedia's own dump on Hugging Face (`wikimedia/wikipedia` 20231101.en, shards 0, 1, 3 and 17;
    CC BY-SA). The data is used only on this Mac, and neither the data nor the model is published.
  - The fixture's 36 articles are excluded by title, and generated questions too close to a fixture question
    (Jaccard ≥ 0.6 on their words) are dropped.
  - Wikipedia's API answered HTTP 429 to an anonymous client even at one request per 1.5 s. The tablet shares the
    address, so the API was not used.
- **The teacher:**
  - Qwen's own **Qwen3-4B** Q4_K_M GGUF (Apache 2.0, `bc64014`, SHA-256 `7485fe6f…34fdf5`), in llama-server on Metal
    under the GPU lock, thinking off, JSON schema output.
  - It wrote 3 replies per reply case. For each of 401 articles it wrote 3 questions the text answers, with answers,
    and 3 about the same subject it does not.
  - A separate judge call asked "does this text answer this question?" for every unanswered question and every search
    pair, and for one answered pair in six (2 of 185 were dropped).
  - It started as Qwen3-8B (Qwen's own Q4_K_M), which wrote 14 articles' questions. With the Mac swapping (8 of 8 GB
    of swap in use), 8B ran at 3 tokens a second per slot, so 4B did the rest.
  - The teacher's lower-case answers take the summary's own capital letters and a final stop. Answers that start with
    a pronoun ("It is located…") are dropped.
- **"Search" pairs:** BM25 over 20,000 other leads stands in for Wikipedia's search, so a question meets a related but
  different page, as "al dente" meets "Spy Hard" in the app. 224 of 300 hit their own article.

### Round 2, for the lookup invention bar

Done: "The fine-tune, round 2" below.

The misses are questions meeting a related page that holds a plausible name or sentence. The data has only 95 such
declines; most declines are the same subject (740) or another category (400).

Round 2:
- run the local search on many more questions and let the judge label the hits ≠ own article;
- add a few hundred answerable "how many" and "what is" questions whose answer is a number or a short phrase. Step 300
  still declined "eight jointed legs" and the cup's millilitres; the final weights answer them.

The reply data needs no change.

### What the app needs to use it

Done on 28 November 2026 ("Shipped" above), except the tablet run at the end.

- **Install the file:**
  - Copy `talker-v1.gguf` onto the tablet as `files/models/talker.gguf` with "From file".
  - `ModelCatalog.TALKER` has its address changed to `ModelCatalog.notHosted("talker-v1.gguf")`, its SHA-256 to
    `deec01cc6bf4bae2e30f8f5255a6a8af0a08817ce42ecfdd8a171e716391a2cd` and `sizeBytes` to 639,446,976. That is the way
    `ModelCatalog.COMMAND` points at our FunctionGemma file.
  - The pin is not changed in this round.
- **Nothing else:** no new prompt or instructions file. It was trained on the app's prompts as they are; change either
  and it needs retraining.
- The saved instruction states are tied to the model file's size and date, so they are recomputed once (2.3 s).
- **Acknowledgements:** trained as `ModelReplyWriter.render` with no results. The app already routes them that way
  (data v4's `reply`, "Acknowledgements" above): with "Word replies with the talker" on, `Assistant.acknowledge` sends
  `Request: <what was said>\nResults:\nReply:` under `SYSTEM_PROMPT`, and the fallback is the fixed "You're welcome."
  (`AcknowledgementTest`).
- **Then:** run `LlamaEngineBenchmark` on the tablet. If the reply 90th percentile is under 2 s, switch
  "Word replies with the talker" on by default.

**Reproduce:** `finetune/README.md`, "The talker" (every command, with the seeds). The run's files are under
`~/.cache/privateassistant-finetune/talker/`: `data/`, `runs/talker-v1.gguf`, `runs/talker-v1/` (merged weights and
the final adapter; the step adapters were deleted) and `eval/`.

## The fine-tune, round 2 (28 November 2026)

**Shipped (28 November 2026):** `ModelCatalog.TALKER` is `notHosted("talker-v2.gguf")`, 639,446,976 bytes, SHA-256
`6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b`, installed by hand as `files/models/talker.gguf`
(TESTING.md, "Installing the talker"). It has round 1's size, so the app tells them apart by hash: a tablet holding
`talker-v1.gguf` shows "The talker model in models/talker.gguf is an earlier version, so it is not used" until the new
file is copied over it. The saved instruction states are keyed by the file's size and date, so they are recomputed once
(2.3 s).

**Recommendation: ship `talker-v2.gguf` in place of `talker-v1.gguf`.**
- **It clears every bar, the invention bar included.** On the 31 fixture questions the text doesn't answer, it says
  something other than the decline 0.3 times in 3 runs (v1: 3.0; bar: at most 1).
- **The other bars hold:**
  - replies 119 of 125, as v1;
  - right answers 8.7 of 9, as v1;
  - estimated tablet reply 90th percentile 1.79 s, under 2 s.
- **On the app's new top-3 flow (the replay), it keeps v1's right answers and halves the rest.**
  - Right: 11.7 of 42, as v1, with 4 gained and 4 lost (question × run).
  - Other text spoken: 4.0 against 9.0.
  - Wrong facts: 0.3 against 1.0.
- **What it costs:** on the generated dev split it answers 207 of 234 answerable questions against v1's 215. Several of
  the 15 it newly declines have weak labels: v1's answer there didn't answer the question either ("The film
  was released in 1933." for "how long was the film").

| | **talker-v1** (round 1) | **talker-v2** (round 2) | Bar |
|---|---|---|---|
| File | `talker-v1.gguf`, 639,446,976 bytes, `deec01cc…a2cd` | **`talker-v2.gguf`, 639,446,976 bytes**, SHA-256 `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b` | |
| **`ReplyCases` passing `ReplyGuard`** | 119 (95 reworded) | **119** (95 reworded) | at least 110 of 125 |
| … by category: single, combined, failure, partial, lookup, ask | 30, 25, 16, 14, 23, 11 | 30, 25, 15, 14, 23, 12 | |
| **Tablet reply time, estimated: median / 90th percentile** | 1.03 / 1.70 s | **1.05 / 1.79 s** | under 2 s |
| 200 generated dev replies passing (reworded) | 188 (156) | 194 (157) | |
| **Fixture: answerable right, of 9** (mean of 3 runs) | 8.7 (8, 9, 9) | **8.7** (8, 9, 9) | at least 8 |
| Fixture: exact "The article doesn't say." on the 31 it doesn't answer | 26.7 | 30.7 | |
| **Fixture: spoken answers on those 31** | 3.0 | **0.3** | at most 1 |
| Fixture: refused by the guard on those 31, so the summary is read | 1.3 | 0.0 | |
| Decline worded other than the exact sentence | 0 (fixture 120, round 1 dev 276, new dev 604, replay 453) | 0 (fixture 120, new dev 604, replay 453) | |
| Answer tokens, median / 90th percentile (fixture) | 7 / 19 | 7 / 14 | |
| 604 generated dev lookups (new text): answered of 234 / declined correctly of 370 / wrong answers spoken | 215 / 342 / 27 | **207 / 356 / 14** | |
| … wrong answers spoken on a same-name page (72), search hit (59), same subject (140), broader page (13) | 14, 8, 4, 1 | 2, 6, 5, 1 | |
| … number questions answered, of 44 | 39 | 39 | |
| **Replay of the 42 questions (`LookupReplayTest`, ranked top 3): right** | 11.7 | **11.7** (4 gained, 4 lost) | no more lost than gained |
| … other text spoken / of it, wrong facts | 9.0 / 1.0 | **4.0 / 0.3** | |

How to read it:
- **Fixture, replies, timing:** measured exactly as round 1 ("How to read it" above), with the same files and seeds.
  The reply times are `finetune/talker_latency.py`'s tablet estimate.
- **Dev split:** 604 lookups that are never trained on, in the new text:
  - round 1's 40 dev titles, rewritten;
  - one new subject in ten.
  v1 was scored on the same rows (round 1's own dev split had the old, longer text).
- **Replay:** v2's answers to every candidate of the saved top-3 responses (`llmeval/tools/general-questions-talker-v2-answers.jsonl`,
  made by `finetune/talker_evaluate.sh`), replayed by `LookupReplayTest` through the app's `WikipediaSearch`,
  `LookupRanking`, `ModelLookupAnswerer` and `LookupGuard`. "Right" holds the key of each question (patterns in
  `finetune/talker_score.py`, `REPLAY_KEYS`). They reproduce v1's 11.7 and 9.0 from docs/LOOKUP-SOURCES.md.
- **Decline variants:** `LookupGuard` takes only the exact sentence as a decline. A variant such as "The text doesn't
  mention…" is checked as an answer, and can be spoken.
  - `talker_score.py` counts any answer that reads like a decline (`DECLINE_VARIANT`, for the report only; the
    guard has no phrase list).
  - talker-v1 already wrote none. Round 1's targets were all the exact sentence, and so are round 2's 1,807.
  - `talker_data.py` also drops any answer target that talks about the text ("The text doesn't mention…").

**Gained and lost on the replay:**
- **Gained:**
  - "how many ounces in a pound": "A pound is divided into 16 avoirdupois ounces.", 2 runs;
  - "how many continents": "up to seven or as few as four";
  - the cup's 240 millilitres, once.
- **Lost:**
  - "what language do they speak in Brazil": declined once on "Languages of Brazil";
  - al dente: once "it cannot be overcooked" (the text's own sentence, but not the key);
  - the cup and the pound: once each (said without the number).
- **No longer said** (each a sentence of a page that doesn't answer):
  - the boiled egg's "cooked by immersion in boiling water" (2 runs);
  - "Blanching is a cooking technique…" and "Cooking, also known as cookery…" (3);
  - "Boiling occurs when…";
  - "The ocean … covers approximately 70.8% of Earth" (2);
  - KFC rice's "prepared in a rice cooker";
  - "Baz Luhrmann wrote Romeo and Juliet" (2 of its 3).

**What it still gets wrong:**
- **Fixture:**
  - "The superlative, tallest mountain is often used when what is meant is highest mountain.", once in 3 runs;
  - "A cup is equal to one-half US pint." without the millilitres, once.
- **Replay:**
  - "Baz Luhrmann wrote Romeo and Juliet." once in 3 (the only wrong fact);
  - the tallest-mountain sentence, 2 of 3;
  - KFC rice's chicken stock, 2 of 3;
  - "Ten miles is a distance of ten miles." (2) and the 10-mile run's "intermediate distance" (1);
  - "Sky blue", once.
- **Dev:** most of its 14 wrong answers are a sentence of a related page holding a question word:
  - "The two most common types of modern steel girder bridges are plate and box." for strainers;
  - "Visnagar is a municipality." for "how long has Visnagar been a municipality".

### Method

As round 1 ("Method" above), on the new data:
- **Base and recipe:**
  - base `Qwen/Qwen3-0.6B` at `c1899de`;
  - LoRA r 32, alpha 64, dropout 0.05, all seven projections;
  - lr 2e-4, cosine after a 5% warm-up, 2 epochs of 16 rows (batch 4 × 4), bucket 32, eager attention, float32 on MPS;
  - the loss on the answer and `<|im_end|>` only.
- **Training:** 5,085 rows, 636 steps, 16.0 s a step, 2 h 50 min, 3.5–4.9 GB of MPS memory (shorter texts than round 1's).
- **Format:** unchanged. `ModelLookupAnswerer.INSTRUCTIONS` + `request` and `ModelReplyWriter.SYSTEM_PROMPT` + `render`
  in `ChatFormat.CHATML_NO_THINK`, read from the Kotlin sources. The lookup instructions are byte-identical to round 1's.
- **Conversion:** llama.cpp b12756's `convert_hf_to_gguf.py` through `talker_convert.sh`, `--outtype q8_0`: 310 tensors,
  639,446,976 bytes. llama.cpp v1.1.0 in the app loads b12756 files.
- **Checkpoint:** the final weights. They clear every bar, so no step was picked, and the step adapters were deleted.

### Data

Every target is checked by the app's own `LookupGuard` (`llmeval --check-lookups`), and every decline is exactly
"The article doesn't say.". Nothing from the fixture, the 51 saved top-3 responses' pages or `ReplyCases` is trained
on, and questions too close to a fixture question are dropped (round 1's rule). The reply data is round 1's, unchanged.

| | Rows | How |
|---|---|---|
| Replies, acknowledgements | **1,238 + 240** | round 1's, unchanged |
| **The text** | | Every lookup text is now the intro's first paragraph without brackets, as `WikipediaSearch.introText` makes it, from the same dump shards (20231101.en, 0, 1, 3, 17; 539,237 intros). Median request 713 characters, against round 1's 958. |
| Round 1's lookups, rewritten | | 1,706 declines kept (the first paragraph is part of the lead that didn't answer); 277 answers whose text is unchanged; 956 answers on a shorter text judged again: 758 answers (round 1's answer only when its own words are in the new text, else the judge's), 188 declines (the judge finds none and round 1's answer is not in the text), 10 dropped; 136 dropped (no intro in the dump, or failing the guard in round 1). |
| Same name, another thing | | 260 subjects with a page of the same name: a film or other adaptation ("Animal Farm (1954 film)"), a company, product or game ("Natta Company", "Aardvark-Vanaheim", "The Chinese Restaurant"). The subject's questions on that page: 86 answers, 884 declines, 105 dropped. |
| Broader page | | 130 more subjects, and the 260, paired with the page the first sentence names ("Sea snail", "Chile", "Bridge"; "City" and the like at most 3 times): 1 answer, 97 declines. |
| Local search | | 900 questions whose best of a local BM25 top 3, ranked as `LookupRanking` ranks (ported to Python), is not their own page: 158 answers, 694 declines. |
| Number questions | | 200 articles whose intro holds numbers; the teacher writes 3 questions answered by a number in the text, every one judged; the teacher's numbers must be the judge's ("17–22% ABV" for a text's 17–25% takes the judge's answer). 564 answers. |
| The subjects' own pages | | 1,166 answers (one in six judged), 726 declines on the same subject (judged). |
| **Lookups trained on** | **3,607** | capped per kind for balance: answers 1,800 (own page 700, re-judged 507, number 356, search 164, same name 72, broader 1); declines 1,807 (same name 550, search 450, same subject 400, re-judged 173, another category 150, broader 84) |
| **Total** | **5,085** | |
| Dev, never trained on | 604 lookups (234 answers, 370 declines); round 1's 200 dev replies | |

How a related page is labelled (`talker_round2.py assemble`), from the judge ("does this text answer this question?")
and the answer the subject's own page gives:
- **Answer:** the judge answers, and its answer agrees with the own page's (at least half its words).
- **Decline:** the judge finds no answer, or answers otherwise ("A fazenda is a surname…" for "what is a fazenda"),
  and the own page's answer is not in the text. This is the "Baz Luhrmann wrote Romeo and Juliet" case.
- **Dropped:** a bare "what is X" answered otherwise. "What is tutti frutti" on the TV series' page is answered by that
  page, and the question alone cannot tell which was meant.

The teacher was round 1's: Qwen3-4B Q4_K_M (`bc64014`, SHA-256 `7485fe6f…34fdf5`), in llama-server on Metal under the
GPU lock, thinking off, JSON schema output. It took:
- 390 articles' questions in 35 min;
- 200 articles' number questions in 11 min;
- 4,842 judge calls in 92 min.

### What the app needs to use it

- **The pin:** `ModelCatalog.TALKER` is `notHosted("talker-v2.gguf")` with the hash above (`ModelCatalogTest`).
- **Installing it:** copy the file onto the tablet by hand ("From file", or adb: TESTING.md). It is never uploaded.
- **Nothing else:** no new prompt, and the same engine settings.
- **Measured on the tablet (28 November, 17:30, the app's own copy in `files/models/talker.gguf`, llama.cpp v1.1.0,
  2 threads):**

  | | Median | 90th percentile | Slowest | Other |
  |---|---|---|---|---|
  | Replies (`LlamaEngineBenchmark#replies`, the 125 `ReplyCases`) | **1.11 s** | **1.82 s** | 3.75 s | first word 0.50 / 0.69 s; 118 of 125 pass `ReplyGuard`, 94 reworded, 109 spoken under 2 s |
  | Lookups (`#lookup`, the 40 fixture questions with their saved summaries) | 1.49 s whole answer | 2.27 s | | first word **1.14** / 1.90 s |

  Further figures:
  - Reading 71 tokens/s and writing 19.2 tokens/s (medians), with the instructions kept in memory.
  - Memory with the talker loaded: RssAnon 2.28 GB, PSS 2.50 GB, VmSwap 26 MB.
  - The reply bar (90th percentile under 2 s) and the lookup bar (first word no slower than 1.2 s) are both met
    on the tablet.
  - Run: `adb shell run-as dev.privateassistant.app --user 10 mkdir -p files/models/bench/llama` (the
    benchmark finds `-e model ../../talker.gguf` through that folder; the lookup test also needs
    `llmeval/tools/general-questions-wikipedia.json` copied into it), then `am instrument … -e model ../../talker.gguf
    -e libs apk`.
- **"Word replies with the talker" stays off by default: the owner's choice.** It qualifies now, but it adds about
  1.1 s (median) to every spoken reply, including commands the command model answers in about 0.1 s today. Switch it on
  in Settings → Tablet & privacy → Advanced to try it.

**Reproduce:** finetune/README.md, "The talker", round 2. The run's files are under
`~/.cache/privateassistant-finetune/talker/`:
- `data/r2-*` and `data/talker-train-r2.jsonl`;
- `runs/talker-v2.gguf`;
- `runs/talker-v2/` (merged weights and the final adapter);
- `eval/talker-v2-*` and `eval/v1-r2dev-*`.

## Costs to keep in mind

- **Memory:** +0.94 GB while loaded. The whole app is about 1.5 GB PSS, under the 2 GB budget.
- **APK:** +4.8 MB for llama.cpp.
- **First start after install:** about 2.3 s to process the instructions once; restored in under 0.1 s after that.
- **Latency:**
  - a Wikipedia answer is the lookup (up to 3 s: one request, or two when the first finds nothing that fits) plus
    about 1.5 s of talker. Spoken, it starts about 1.2 s after the lookup ("Streaming into speech");
  - a talker reply adds about 1.1 s at the median (replies are not streamed).
