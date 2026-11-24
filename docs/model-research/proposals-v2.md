# On-device language understanding: alternative architectures (v2)

v2, 24 November 2026. It revises v1 after the independent critique (`scratchpad/arch-critique.md`) and the merged `docs/LLM-EVAL.md`.

Research only:
- no repository code was changed;
- nothing was downloaded;
- nothing was trained.

**Labels**
- **(est)**: my estimate, not a measurement.
- **(unverified)**: I could not check it.
- **(measured)**: quoted from LLM-EVAL.md, the BERT evaluation log or STATUS.md. These were measured on the x86 container unless stated, never on the tablet.

**Every tablet figure in this document is ±2× until the tablet has been measured.**

---

## Changes after critique

| # | Issue | Verdict | Change in v2 |
|---|---|---|---|
| 1 | Stale baseline; the guard already gives 5% wrong | Accepted | Everything is re-baselined to **E2B v4 + guard: 77% right, 5.3% wrong (16/302), 0% malformed** (measured). Each proposal states its gain over that. Comparisons are paired per case (McNemar). |
| 2 | "34 of 45" conclusion overstated; floor ignored | Accepted | Floor arithmetic added (§0). The guard's residual is 14 do-nothing errors and 2 actionable ones. A's range is now 2–4% stacked on the guard (est). |
| 3 | Prompt length is not the main latency lever, because of `clone()` | Accepted | Lever order is now: (1) drop the second model turn, (2) fewer output tokens, (3) shorter preface, for context, cold start and KV memory. It is caveated on `clone()` working on the tablet. |
| 4 | B's speed and memory optimistic | Accepted | Uses the measured 30.7 against 8–11 tokens/s (about 3×) and 1.2 GB peak RSS. B is now 0.5–1.5 s and 0.5–1.2 GB (est). |
| 5 | C's latency only holds for ONNX Runtime; the parameter argument misleads | Accepted | Two rows: ONNX Runtime int8 60–250 ms, pure Kotlin fp32 0.4–0.9 s (est). The "4× fewer parameters" argument is dropped. An int8 parity check is required. |
| 6 | BERT has no blind score | Accepted | Scoring BERT on blind once is a precondition (plan, day 3). "26% leftovers" is marked as not a blind-set fact. |
| 7 | Invented table cells | Accepted | Cells with no basis are marked so. F is baselined against the BERT planner (37/41 handwritten follow-ups). There is one A target. |
| 8 | Factual slips | Accepted | Gemma 4 E2B GGUFs exist (`ggml-org/…`, `unsloth/…`, `google/…-qat-q4_0-gguf`, per the critique). LFM3 was created 29 October. `onnx-community/flan-t5-small-ONNX` exists. |
| 9 | T5 constrained decoding is not trivial | Accepted | Budget is 4–6 days. The trie is built over SentencePiece pieces. The format may only use tokens T5 can emit, with a round-trip test. |
| 10 | ONNX Runtime conflict with sherpa-onnx | Accepted (confirmed) | §C documents the `libonnxruntime.so` clash (1.28.2 against 1.32.0) and the options. `libs.versions.toml` declares `onnxruntime 1.32.0` but nothing uses it. |
| 11 | Hand-designed DSL is a second API surface | Accepted | The output format is **derived mechanically from `ToolSpec` schemas**, and versioned. |
| 12 | Data drift across generators | Accepted | §3: one canonical generator, every model format derived from it. |
| 13 | APK size | Accepted | Only always-needed models are bundled. B, C and E2B are verified downloads. |
| 14 | Inconsistent about text rules | Accepted | §4 sets out the proposed written principle and evaluates it honestly, including the guard's measured cost. v1 wrongly called the guard forbidden while keeping `EntityResolver`. |
| 15 | `unknown(…)` hides fuzzy matching | Accepted | `unknown` maps only to ASK or NONE. |
| 16 | Plan rigged for C over B | Accepted | B and C are trained on identical data and compared head to head. Ties go to B, whose runtime and pipeline exist. |
| 17 | Harness cannot measure ASK | Accepted | New outcome classes, scripted clarification answers, ask-rate cap, false confirmations (§1A). |
| 18 | Per-intent conformal impossible at these sizes | Accepted | One global temperature and three reversibility tiers, with intervals. Conformal prediction is deferred. |
| 19 | BERT already forwards all negatives | Accepted | BERT's `none` is a *feature* or veto input until its precision is measured; it does not end the turn. |
| 20 | The tablet is the critical path | Accepted | Days 1–2 of the plan are tablet bring-up. |
| 21 | No end-to-end latency budget | Accepted | §5 budget; two defined metrics. |
| 22 | Speech evaluation is synthetic only | Accepted | A recorded real-speech set (200–300 utterances) comes before any model choice. |
| 23 | No voice error recovery | Accepted | §6: `reject_last` / `correction` intents and runner-up candidates. |
| 24 | Cold start, memory, thermals | Accepted | Measured on day 1–2; keep-warm policy; core pinning. |
| 25 | Runtime sprawl | Accepted | At most **two** native inference stacks: sherpa's ONNX Runtime plus one LLM runtime. |
| 26 | Big homes | Accepted | Big homes are added to the generator; latency is measured at 400 input tokens. |
| 27 | Plan unrealistic for one person | Accepted, with one amendment | The plan is rewritten (§8). Amendment: even the critique's version overfills week 2, so scope is cut further and C's Android port moves to the next fortnight. |
| 28 | Blind set spent on selection | Accepted | Select on blind-2 and real speech. The original blind set is used once, with an interval. |
| – | "C's free-value advantage" (critique 16) | Partly rebutted | Agreed that T5 should not do arithmetic: the output carries the value *span* and `SlotValues` normalises it, which the principle allows. A small advantage for C remains on spans BERT's BIO tags split badly, but it has not been measured. |

---

## 0. Baseline and what is left to fix

**Baseline: Gemma 4 E2B with prompt v4 plus the word-match guard.** Blind set, 302 cases (measured, LLM-EVAL):

| Measure | Value |
|---|---|
| Right | 77% (233/302) |
| Wrong actions | 5.3% (16/302) |
| Wrong actions, negative | 7/60 |
| Wrong actions, ambiguous | 7/20 |
| Wrong actions, actionable | 2/222 (lights 1, noisy 1) |
| Malformed | 0% |

**Cost of the guard on the blind set (measured):** follow-ups fell from 15/25 right to 12/25. The guard probably vetoes some legitimate follow-ups or indirect references; the failures were not read.

**What is left**

1. **14 of the 16 residual wrong actions are do-nothing requests that name a real device.** For example: "I'll do the kitchen myself", or "the lamp" when two lamps exist. Word matching cannot catch these by construction. They need a model that understands negation, intent and ambiguity, or an ASK.
2. **About 23% of cases are not right but not wrong either.** These are refusals, vetoes, missed follow-ups and no-ops. They are the largest pool of value.
3. **Floor:** with every residual do-nothing error caught, wrong actions cannot fall below 2/302 = 0.7%. A realistic gain over the guard is from 5.3% to **2–4%** (est). Fixing the 14 errors raises "right" by at most 4.6 points.
4. **Noise:** with 302 cases, 5% against 3% is about 6 cases, which is within run-to-run noise (temperature 0.3, ±2 points). So use paired comparisons, blind-2 and real speech.
5. **BERT on the blind set has not been run.** BERT's 74% coverage at 98% blends a non-held-out set (built-in: 71% at 100%) with the handwritten set (76% at 98.2%, 3 wrong, all "no, go back"). How BERT behaves on the blind set is unknown.

**Latency levers, corrected**

The instructions are prefilled once and reused via `clone()`, so a request prefills only about 40 tokens. LLM-EVAL's breakdown of a 5–8 s E2B command on the tablet (est) is:
- the request, about 0.5 s;
- the tool call, about 20 tokens, 3–4 s;
- the reply turn, 2–3 s.

The levers, in order:
1. **Skip the second model turn for actions** and speak the tool's message instead. This saves about 40%, needs no new model and works with any model.
2. **Fewer output tokens**, using a compact schema-derived call format.
3. **A shorter preface.** This matters for the context limit (the `ekv1024` failure), the one-off 9–14 s prefill after each load or rename, and KV memory.

If `clone()` turns out not to work on the tablet, lever 3 becomes the biggest.

---

## 1. Alternatives

### A. Trained ASK / NONE outputs and a reversibility-tiered policy

**How it works**
1. **ASK and NONE come from the canonical generator (§3) as trained outputs**, for BERT, for B or C, and as tools or instructions for E2B. NONE covers negations, reported speech, TV dialogue, complaints and "I'll do it myself". ASK carries the candidate set.
2. **One global temperature per model and three reversibility tiers.** Thresholds live in `intents.json` and are fitted from data.
   - Tier 1, undoable: brightness, colour, volume.
   - Tier 2, disruptive: all off, TV power, scenes.
   - Tier 3, destructive: cancelling a timer or alarm, removing a list item.
3. **BERT's `none` is a feature, not a verdict.** It is passed to E2B or the veto ("the command model thinks this is not a command"). It ends a turn only once its precision on blind-2 and real speech is known.
4. **Conformal sets are deferred.** The calibration sets are too small (23 dev do-nothing cases; about 3 examples per intent), and synthetic text is not exchangeable with real speech.

**Harness changes** (prerequisite)
- Add to `EvalCase`:
  - `askCandidates`;
  - a scripted user answer for ASK cases.
- Outcome classes:
  - `ACT_RIGHT`;
  - `ASK_RIGHT`: the candidates contain the right answer, and the scripted answer leads to it;
  - `ASK_UNNEEDED`: an ASK on a clear command, which counts as a cost;
  - `NONE_RIGHT`;
  - `WRONG_ACTION`;
  - `FALSE_CONFIRM`: "I've turned it off" with no call, penalised like a wrong action.
- Report the **ask rate on clear commands**, capped at a product value (I suggest at most 5%), and McNemar against the baseline.

**Expected gain over the guard (est):** wrong actions from 5.3% to 2–4%.
- Pushing below 3% probably costs 5–12 points of acted-on clear commands, which turn into questions. That figure is extrapolated from BERT's own sweep: moving the threshold from 0.90 to 0.93 on the handwritten set removed 3 wrong actions and cost 11 points of coverage (measured).
- **Single target:** wrong actions at most 3% *and* ASK_UNNEEDED at most 5% on blind-2. If both cannot be met, the owner picks the trade-off from the curve.

**Latency and memory:** about 0.

**Effort:** harness, 2 days; data and training, carried in §3; policy, 1 day.

**Licensing:** none. **Where it runs:** everything on the M2.

**Biggest risk:** too many questions, and silence on real commands if NONE is trusted too early.

**Cheap experiment:** after the harness change, re-score the existing E2B v4-guarded run on the built-in and dev sets with the new outcome classes. This needs no new model. It shows how many of the guard's "passes" are false confirmations or unneeded refusals.

---

### B. A 270M decoder fine-tuned without declarations, emitting schema-derived calls (the owner's tier 2, made safer)

**How it works**
- Base: FunctionGemma 270M (Gemma Terms, gated) or Gemma 3 270M (Gemma Terms; a `.litertlm` exists).
- Train on the canonical data (§3), with **no tool declarations** in the prompt.
- The input holds:
  - a one-line dialogue and device state;
  - the home's names, or only the linked candidates once F exists;
  - the utterance.
- The output is the schema-derived call format: `tool arg=value …`, enums from `ToolSpec`, names from the home, plus `none`, `ask(...)` and `chat`.
- `chat` hands off to E2B.
- **On LiteRT-LM there is no home-graph grammar.** Whether LiteRT-LM accepts a custom grammar, rather than its own function-call constraint, is unverified. So malformed or invented output is caught by a **validator that vetoes** (§4) and turns it into ASK. It is not prevented.
- Grammar-constrained decoding would need llama.cpp. Under the two-runtime cap, that means moving E2B to llama.cpp as well (the GGUFs exist).
- Optional variant: keep FunctionGemma's native call syntax so LiteRT-LM's parser still applies. Whether its parser needs the tools declared is unverified.

**Gain over the guard (est):** blind-2 wrong actions **no basis yet**. The aim is to match the guard (at most about 5%) at much lower latency.
- B and C will share the generator's blind spots (correlated errors).
- Gemma's pretraining is B's edge on paraphrases and world knowledge in the leftovers.
- Prior art is only self-reported: `distil-labs/distil-home-assistant-functiongemma` claims 96.7% on its own six-tool set.

**Latency and memory on the Kompanio 540 (est)**
- Measured decode was about 3× E2B (30.7 against 8–11 tokens/s on the loaded container). That gives about 15–25 tokens/s on the tablet.
- About 10–15 output tokens and no second turn: **0.5–1.5 s.**
- At 400 input tokens for a big home, add 0.3–0.8 s.
- Peak RSS 1.2 GB was measured for the JVM process with a 2048 context, so plan for **0.5–1.2 GB** until it is measured on the device.
- About 290 MB download.

**Effort:** 1–1.5 weeks, given the existing `finetune/` pipeline. Training on the M2 is cheaper without declarations (about 150-token prompts instead of about 1,300). Conversion needs Linux or Colab (`convert.py`). App integration reuses `LiteRtLlmEngine`.

**Biggest risk:** confident wrong output with no grammar. It needs the veto and calibration of the sequence probability.

**Experiment:** in §8 (days 6–7), head to head with C.

---

### C. Flan-T5-small encoder-decoder emitting the same schema-derived format: B's direct competitor

**How it works**
- Same canonical data, same output format and same validator as B.
- `google/flan-t5-small` (77M, Apache-2.0).
- Constrained decoding with a trie over **SentencePiece pieces** of the tokenised name variants.
- The format must use only symbols T5's vocabulary has: no `{`, `}` or `<`, and `|` is unverified. A unit test round-trips every format string through the tokeniser.
- Values are emitted as **spans** and normalised by `SlotValues`; T5 does no arithmetic.

**Gain over the guard:** no basis yet. Its one structural advantage is bidirectional encoding and copying of spans. Compound requests are its other edge, but how often they occur is uncounted, so record it on the real-speech set.

**Latency and memory (est)**

| Route | Latency | Notes |
|---|---|---|
| ONNX Runtime int8 | 60–250 ms | Needs a float-versus-int8 parity check on dev; T5 activation outliers can hurt int8 (unverified for this task) |
| Pure Kotlin fp32, like the BERT | 0.4–0.9 s | BERT is 16 ms median on x86 JVM; T5-small is about 6× the encoder work, plus 10–15 decoder steps, and ART on an A78 is 2–3× slower |

File size about 80–120 MB at int8; RSS about 0.1–0.3 GB (est).

**The ONNX Runtime conflict (confirmed by the critique, from the AARs)**
- sherpa-onnx 1.13.8 ships `libonnxruntime.so` 1.28.2, which its JNI libraries link against.
- `onnxruntime-android` 1.32.0 ships its own `libonnxruntime.so`.
- The packaging merge fails without `pickFirst`. One process loads only one copy.
- Options:
  1. `pickFirst` the 1.32 copy, then run the speechcheck suite (KWS, VAD, Moonshine, Piper) on it in CI, and re-check on every sherpa upgrade. It is probably compatible through ONNX Runtime's versioned C API (unverified on the device).
  2. Build sherpa-onnx against 1.32.
  3. Go pure Kotlin and accept 0.4–0.9 s.
  4. Call ONNX Runtime through sherpa's own copy via a small JNI shim (unverified feasibility).

**Effort**
- Training and Python decoding on the M2: 1–2 days.
- The Android decode loop: 4–6 days. That covers the encoder once, `decoder_with_past` per step with 6 layers of self and cross K/V, a per-step `OnnxTensor` in Java, trie masking and a parity fixture against Python.
- The dependency decision above.

**Licensing:** Apache-2.0.

**Where it runs:** everything on the M2.

**Biggest risk:** the port plus the runtime conflict, for a gain that may not beat B.

**Rule:** C replaces B only if it is clearly better on blind-2 and real speech, measured as coverage at a fixed wrong-action rate. **Ties go to B.**

---

### D. Nearest-neighbour lookup on BERT's own vectors (later)

For user-taught phrases ("movie time"), and as a second out-of-domain signal.
- The lookup must stay embedding distance with a threshold, never an exact-string table.
- Off-the-shelf embeddings are weak on negation, so it is a supplement only.
- Effort 2–3 days, about 0 ms extra on reused BERT vectors.
- **Deferred.**

### E. Speech side

**E2 (n-best) and E1 (name biasing):** decide from the **real-speech gap**: real recordings → Moonshine → BERT or E2B, compared with clean text. Do not decide from Piper round-trips.
- sherpa-onnx hotwords are for transducers; whether they work with Moonshine is unverified.
- E1 implies a streaming zipformer transducer. That would also enable an adaptive endpoint (§5).
- If the real gap is more than about 3 points, E1/E2 rank above G and D.

**E3 (end-to-end speech-to-command) and a hard-coded ASR phrase grammar: no.**

### F. Dialogue and device state as input; corrections; learned linker later

**F-lite**
- A state segment for BERT, B and C, for example: `last: lights kitchen off 12s; on: kitchen 60, hall; tv: on netflix playing; tablet_room: kitchen`.
- Correction intents (§6).
- **Baseline:** the BERT + `or_last` planner's **37/41** handwritten follow-ups (measured), not E2B's 15/25.
- Gain over that baseline: no basis yet. The plausible target is the remaining 4 cases plus corrections.

**Learned linker (later)**
- A cross-encoder scores entities against the utterance.
- It is meant to replace both `EntityResolver`'s fuzzy matching and the guard (§4).
- **Removal criterion for the guard:** the linker's blind-2 wrong-action rate is at most the guard's, and it loses fewer follow-ups.

### G. E2B as a scorer over candidates (research only)

- K is realistically about 11: 3 intents × 3 entities + `none` + `ask`. That is about 275 tokens of prefill, **2–3.5 s warm (est)**, and 10–20 s cold.
- It needs log-probabilities. Whether LiteRT-LM exposes them is unverified; llama.cpp does, and the Gemma 4 E2B GGUF exists.
- Do it only if the stack moves to llama.cpp anyway, under the two-runtime cap.

### H. The compound plan as originally specified

JSON calls with full declarations and no abstention class: **not recommended.** B is H with the fixes.

---

## 2. Summary table (re-baselined; est unless marked)

| | Gain over guard (blind wrong 5.3%) | Command latency, tablet (warm) | Extra RAM | Effort | Licence |
|---|---|---|---|---|---|
| Baseline: E2B v4 + guard | (measured) 77% right / 5.3% wrong | 5–8 s; about 3–5 s without the second turn | 1.5–2 GB | done; needs wiring | Apache-2.0 |
| A | to 2–4% wrong, at ≤ 5% unneeded asks | 0 | 0 | 3 d + data | – |
| B | no basis; aim = parity at lower latency | 0.5–1.5 s | 0.5–1.2 GB | 1–1.5 wk | Gemma Terms |
| C (ONNX Runtime) | no basis | 60–250 ms | 0.1–0.3 GB | 1.5–2 wk incl. port | Apache-2.0 |
| C (Kotlin) | no basis | 0.4–0.9 s | 0.1–0.3 GB | 1.5–2 wk | Apache-2.0 |
| F-lite | no basis; baseline 37/41 | +5–30 ms | 0 | 3–4 d | – |
| G | no basis | 2–3.5 s warm | +runtime | 1–1.5 wk | Apache-2.0 |
| D, E1/E2 | depends on the real-speech gap | 0–100 ms | small | 2–5 d | MIT / Apache |

**Runtime cap: two native stacks**
- sherpa's ONNX Runtime, plus **one** LLM runtime: LiteRT-LM today, or llama.cpp if grammars or log-probabilities become essential, in which case E2B moves there too.
- C via ONNX Runtime shares sherpa's runtime (after `pickFirst`) and does not count as a third.
- Pure-Kotlin BERT, and C if ported to Kotlin, add no native stack.
- One shared thread budget. LLM threads are pinned to the 2 big cores; compare 2 threads with 4 mixed.

**Packaging:** bundle KWS, VAD, ASR and BERT. B, C and E2B are verified downloads, and C stays out of the APK until it wins.

---

## 3. One shared data generator

**Problem:** there are two generators today:
- Python `nlu/train/templates.py`: intents plus BIO spans, 61k + 7k;
- Kotlin `llmeval/.../TrainingData.kt`: real tool calls on random homes, about 35 kinds, including do-nothing kinds.
`intents.json` maps between them. Adding B or C would make a third format.

**Proposal: one canonical record.**
```
{ home, state (dialogue + devices), utterance, spans[{slot, start, end}],
  outcome: CALLS[canonical ToolCall…] | NONE(reason) | ASK(candidates, scripted_answer) }
```

**Where the parts come from**
- **Phrase source:** keep `templates.py`'s phrase grammar, which already produces spans.
- **Do-nothing kinds:** fold in `TrainingData.kt`'s, for example missing rooms, "it" with no context, ambiguous names and "don't touch X".
- **Label compiler:** a JVM tool runs `CommandPlanner` + `SlotValues` + the real `ToolSpec`s to turn (intent, spans, home, state) into canonical `ToolCall`s. Tools are executed against a recording home, as `EvalRunner` does, to check them.
- **The ground truth for a call is therefore the app's own code path, not a second hand-written mapping.** This runs on the M2 with JDK 17.

**Exporters**, each one function, all derived:
- BIO + intent, for BERT;
- schema-derived call text, for B and C;
- FunctionGemma or E2B turns, for any LLM fine-tune;
- `intents.json` itself, generated from the same table.

**Content requirements**
- Hard negatives, 15–20% of the data: negation, reported speech, TV dialogue, complaints, state questions, non-existent names (→ `ASK`/`NONE`, never the nearest name), and duplicate-word ambiguity.
- Corrections (§6).
- **Big homes:** up to 25 lights, 10 scenes, 30 apps.
- This home's real names mixed 50/50 with generic name pools.

**Paraphrase from a large model** is optional and offline: a local model on the M2 if its RAM allows (unverified), or a cloud model that sees only placeholder names. It runs **one round** at a few thousand items, not 200–500k.

**CI checks**
- Every registered tool and argument appears in the generator.
- Every exporter round-trips.
- T5 tokeniser round-trip of the call format.

**Effort:** 3–4 days.

---

## 4. The proposed principle: "Models decide meaning; code may validate, normalise values and veto"

**What it allows**
- Validators against `ToolSpec`.
- Value normalisation: `SlotValues`, `ClockWords` for "an hour and a half" → 5400 s.
- Output grammars and tries built from the home graph.
- Parsing *model output* (the call-format mapper).
- ASR vocabulary lists.
- Reversibility thresholds.
- **Vetoes that can only block an action or turn it into ASK.**

**What it forbids:** code that *chooses* an action or target from the words. For example, `EntityResolver`'s fuzzy match choosing a light from a span is in a grey zone: the model picked the span, but code picked the entity.

**Honest evaluation**

*For it:*
- It is clear, testable in review (can this code path *create* an action?), and matches the project's intent.
- It legitimises the one change measured to work on the blind set: wrong actions 15% → 5%, right answers 69% → 77%.
- A veto fails safe. Its worst outcome is a question or a refusal, never a wrong switch.

*Against it, or its costs:*
- **Vetoes are not free.** The guard cost 3 follow-ups on the blind set (15 → 12, measured). Every false veto looks to the user like the assistant being dumb, and it never shows up as a "wrong action".
- **A word-match veto is still a hand-written reading of the user's words.** It can be tuned into a parser by accretion: more stop-words, more synonyms for "all". That needs a code-review rule: a veto may only test whether the target is *grounded*, never add meanings.
- **The rule is easy to bend.** `EntityResolver` deciding *which* light, or `unknown("…")` mapped back through fuzzy match, re-introduces rule-based choice by the side door. Hence `unknown` maps only to ASK or NONE.
- **It is not language-agnostic.** The four-letter prefix match works for English names ("hall" grounds "Hallway"). It will fail on aliases ("the big lamp"), descriptions and ASR misspellings ("bed room"), which is exactly where the learned linker is needed.

**My recommendation to the owner**
- Adopt the principle in writing.
- Ship the guard now, behind a flag, as an *interim* veto, with:
  - a documented removal criterion (the learned linker matches its blind-2 wrong-action rate with fewer lost follow-ups);
  - a log of every veto in diagnostics, so false vetoes can be counted on real use.
- Treat `EntityResolver`'s fuzzy choice as technical debt to be replaced by F's linker.
- The owner decides.

---

## 5. End-to-end voice latency

**Two metrics, both instrumented on the tablet:**
- **(a)** end of speech → action executed;
- **(b)** end of speech → first audio.

**Budget for a light command (est unless marked)**

| Stage | Today | Lever |
|---|---|---|
| End-of-speech detection | 0.7 s (measured config: VAD `minSilenceDuration = 0.7f`) | Adaptive endpoint: shorter silence once a partial transcript is confidently complete. Needs streaming ASR (E1). |
| ASR, Moonshine Tiny, offline after VAD | 0.2–0.6 s (unverified) | Streaming transducer overlaps ASR with speech |
| Understanding | BERT 30–70 ms; B 0.5–1.5 s; C 0.06–0.9 s; E2B 5–8 s (3–5 s without the second turn) | §0 levers; keep E2B warm |
| Action: Casambi BLE write or TV TLS call | 0.1–0.5 s (unverified) | Act before speaking |
| TTS: Piper, whole reply then playback (`Speaker.kt`, 2 threads) | 0.3–1 s to first audio | Earcon or one-word reply for simple actions; sentence-streaming for long replies |

**Totals**
- **BERT fast path, today:** about 1.3–2.5 s to the action, about 1.6–3 s to first audio.
- **PLAN's "under 1 s" target:** the 0.7 s VAD hangover alone nearly uses it up. Hitting it needs the adaptive endpoint plus acting before speaking.
- **Choice of understanding tier:** BERT against B or C is a difference of 0.05–1.5 s inside that budget. E2B is the outlier.
- **Cold start (est):** the first E2B query after idle is 10–20 s (model mapping plus a 9–14 s preface prefill). This needs a keep-warm decision on measured RSS.

---

## 6. Voice error recovery

**Evidence:** all 3 BERT wrong actions on the handwritten set are "no, go back" after a lights command, read as the TV's Back key (measured, NLU.md).

**Proposal**
1. **New intents**, conditioned on the state segment (F-lite):
   - `reject_last`: "no", "not that", "wrong one", "go back" after a non-TV command;
   - `correction`: "I said the hall", "no, the bedroom";
   - `stop`.
   Training pairs come from the canonical generator, with state, so "go back" means the TV's Back key only when the TV was the last target.
2. **Policy:** `reject_last` → undo (the snapshot already exists) plus an ASK built from the **runner-up candidates** kept in dialogue state. `correction` → undo plus re-run with the new target.
3. **Eval:** add a `correction` category of paired cases, using `before` + `expectRestored` and the new ASK outcomes.
4. **Barge-in** ("stop" while it is speaking) needs echo cancellation (PLAN §4.3). It is out of scope for the fortnight, but it is the next voice item after tablet bring-up.

---

## 7. Ranked recommendation (v2)

1. **Ship what is measured, then measure the device:**
   - the guard as a flagged, logged, interim veto;
   - no second model turn for actions;
   - tablet bring-up: end-to-end latency, cold start, RSS, thermals, `clone()`;
   - a real recorded speech set.
2. **The shared generator (§3), and A narrowed:** trained ASK/NONE, the new outcome classes, one temperature plus three tiers, all measured over the guard.
3. **B: the owner's tier 2, fine-tuned without declarations on schema-derived output, on LiteRT-LM.** Adopt it if it matches the guarded E2B's wrong-action rate on blind-2 and real speech, at under 1.5 s.
4. **C, trained on the same data the same week.** It replaces B only if clearly better. Its port and the ONNX Runtime decision belong to the following fortnight.
5. **F-lite and corrections (§6).**
6. **E1/E2, if the real-speech gap is more than about 3 points.**
7. G (research only), D (later). H as specified and E3: no.

---

## 8. Plan: one person, one MacBook M2, two weeks

M2 RAM is unknown. If it is 8 GB, run training and evaluation one at a time and skip local large-model paraphrasing. Each line is sized for about one working day (est).

**Week 1: device and measurement first**

| Day | Work | Output |
|---|---|---|
| 1 | Install the existing build on the tablet. Walk through TESTING.md for voice, lights and TV. Fix only blockers. | Voice loop running, or a list of what blocks it |
| 2 | Instrument metrics (a) and (b). Measure BERT, E2B warm and cold, `clone()`, RSS with the speech models loaded, and a 30-minute loop (one command per 20 s, logging `getCurrentThermalStatus`). Compare 2 and 4 threads. | The real numbers that replace §5's estimates |
| 3 | Record the **real-speech set**: 200–300 utterances from each household member, at 1 m and 3 m, TV on and off, about one evening. Label it with the case schema. Score BERT on the original blind set once and freeze it. | Real-speech set; BERT blind score |
| 4 | Wire the guard behind a flag, with veto logging. Skip the second turn for actions. Re-measure on the tablet. Run the real-speech gap (transcripts against clean text). | Probably the biggest real gain of the fortnight (est); E decision |
| 5 | Harness: new outcome classes, `askCandidates` and scripted answers, paired McNemar report, `BridgeLlmEngine` (desktop only). | Harness can score ASK and any model |

**Week 2: one shared dataset, one head-to-head**

| Day | Work | Output |
|---|---|---|
| 6–7 | Canonical generator (§3): label compiler, exporters, hard negatives, corrections, big homes. Write **blind-2**: about 150 cases, at least 30% do-nothing or ambiguous. One person cannot be "a different author", so use a partner, or a cloud model given placeholder names and the case schema only, then review by hand. | Shared data; blind-2 |
| 8 | Start overnight runs on the M2: FunctionGemma or Gemma 3 270M (B) and flan-t5-small (C) on identical data; retrain BERT with ASK/NONE. | Three checkpoints |
| 9 | Score all three through the bridge on dev, handwritten, blind-2 and the real-speech transcripts: coverage at fixed wrong actions, ask rate on clear commands, compound and paraphrase subsets. | Head-to-head B vs C; BERT curve |
| 10 | Decision and write-up. If B wins, convert it on Colab or Linux and put it on the tablet next fortnight through the existing engine. If C wins, schedule the ONNX Runtime or Kotlin port and the `pickFirst`/speechcheck validation. Score the chosen stack once on the original blind set, with a 95% interval. | Command-tier choice |

**Cut from the fortnight:** G, D, the learned linker, conformal sets, multi-round mining, E1/E3, LFM3, barge-in, and any Android port of C.

**Slip rule:** if days 1–2 uncover hardware blockers (Casambi authentication, TV certificates, microphone), they take priority. Week 2 then shrinks to the shared generator plus BERT with ASK/NONE.

**Decision rule** (on blind-2 plus real speech, never the original blind set), in this order:
1. Wrong actions at most the guarded E2B's.
2. Unneeded-ask rate at most 5%.
3. Metric (a) median at most 1.5 s on the tablet for commands.
4. Lowest runtime count and effort.

---

## 9. Not verified

**Tablet and device**
- Every tablet latency, RSS and thermal figure.
- Whether `clone()` works on the tablet.
- Moonshine Tiny's speed.
- Casambi and TV round-trip times.
- Whether MT8189 has an NPU. Hugging Face has none of the MediaTek builds for it, only mt6991 and mt6993.

**Runtimes and libraries**
- Whether LiteRT-LM supports custom grammars or log-probabilities.
- Whether LiteRT-LM's FunctionGemma parser needs declared tools.
- Whether sherpa-onnx 1.13.8 runs on ONNX Runtime 1.32 after `pickFirst`.
- Whether ONNX Runtime GenAI supports T5.
- Whether sherpa hotwords work with Moonshine.

**Models**
- The int8 accuracy cost for T5.
- Which T5 vocabulary symbols are missing beyond `{`, `}` and `<`.
- The licence terms and quality of LFM2.5, LFM3 and the Qwen3.5 small models.
- Self-reported model-card accuracy figures.

**Other**
- The M2's RAM.
- How often compound requests occur in real use.
- Why the guard lost 3 blind follow-ups: the failures were not read, to keep the set blind.
