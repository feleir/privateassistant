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
- **Loaded while it has a job:** at start, when the file is installed and either lookups or "Word replies with the
  talker" is on. Unloaded when neither is on. Both instruction prompts are processed once ever (about 2.3 s) and
  then restored from files in under 0.1 s after a restart (`files/llama-state`).
- **Wake word:** an idle talker is swapped out by Android. On the wake word it reads one token, at most every
  2 minutes, so its memory is back before the request arrives.
- **Wikipedia answers** (`ModelLookupAnswerer`, 3 s budget):
  - **checked answer:** spoken as "Wikipedia says: …";
  - **"The article doesn't say.":** "Sorry, I couldn't find an answer to that." Wikipedia's top hit is often
    unrelated (a film for "al dente"), and reading its first line would sound like an answer;
  - **fails the check, late, or no talker:** the first sentence of the summary, as before.
- **Replies** (`ModelReplyWriter`, 2 s budget): only when Settings → Advanced → "Word replies with the talker" is on.
  It is **off** until the fine-tune, because untrained only 57% of replies pass the guard, and the rest would cost
  about a second for nothing.
- **Acknowledgements** ("thanks", "cheers", "great, thanks"; the owner's decision, 27 November 2026): FunctionGemma
  answers `reply` (data v4), never a tool and never a lookup. The talker gets the same `ModelReplyWriter` request with
  **no results**: `ReplyInput(request, steps = [], outcome = REPLIED)`, rendered as `Request: thanks\nResults:\nReply:`
  under the usual `SYSTEM_PROMPT`, and writes one short sentence ("You're welcome.", "Any time.", "Glad to help.").
  The same guard applies, so with nothing in the input a reply may not name a light or room, state on or off, give a
  number, ask a question or use a negative word ("Any time." and "Glad to help." pass; "No problem" and "Anything else?"
  are refused). Refused, late, off or
  missing: `ACKNOWLEDGEMENT_REPLY`, "You're welcome." The conversation ends after it (no follow-up window).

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
  - a Wikipedia answer is the lookup (up to 3 s) plus about 1.5 s of talker;
  - a talker reply adds about 1.1 s at the median.
  - The answer is not yet streamed into speech, so the first sentence can't start while the rest is written. That
    is the next latency saving.
