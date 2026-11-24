# Critique of `arch-proposals.md`

Reviewer stance: skeptical, from shipping on-device assistants on low-end Android. Research only. No repository code was changed, nothing was downloaded beyond Hugging Face API metadata, and nothing was trained or run.

## Evidence I checked

**Documents**
- `agent-ad77dca47e90f4082/docs/LLM-EVAL.md`. It changed during this review: commit `7c3cb26` added the blind-set results for the grounding check.
- `agent-a4ef7fab35d606768/docs/NLU.md`. Its results section is still `RESULTS_PLACEHOLDER`.
- `finetune/README.md`.
- `docs/PLAN.md` and `docs/STATUS.md`.

**Code**
- `EvalRunner.kt` and `EvalSuite.kt`.
- `core/EntityResolver.kt`, `Model.kt` and the tool classes in `core/`.
- `app/build.gradle.kts` and `gradle/libs.versions.toml`.
- `app/voice/SpeechModels.kt` and `Speaker.kt`.

**Logs and binaries**
- The BERT evaluation log `scratchpad/eval-l4h256b.txt`.
- The sherpa-onnx 1.13.8 AAR in the Gradle cache, and the onnxruntime-android AAR in `scratchpad/ortcheck`.

**Hugging Face API:** metadata only (licences and file lists).

Items I could not verify are marked **[unverified]**.

---

## 1. Issues

### Numbers

**1. Blocker. The document is stale. Its headline target is already met by the measured grounding check, so A, F and G are being compared against the wrong baseline.**

*Evidence.* LLM-EVAL now reports blind v4-guarded results:
- right answers rise from 69% to 77%;
- wrong actions fall from 15% to 5%;
- wrong actions on do-nothing cases fall from 34/80 to 14/80 (negative 7/60, ambiguous 7/20);
- malformed calls are 0%.

Summing the per-category table gives 16/302 = 5.3% wrong and 233/302 = 77% right.

Compare that with the document's estimates:
- A: "15% → 3–6%" (§1A, table);
- G: "2–5%, correct ≥ v4-guarded";
- §5 still argues from "the 16% blind wrong-action number". 16% is the *original* prompt; v4 is 15%.

So the cheap word-match guard already delivers the midpoint of A's range. A's marginal value over the guard is unknown and could be about 0–2 points.

*Fix.* Re-baseline every estimate against **v4-guarded at 5.3% wrong / 77% right**. Each proposal must state its gain *over the guard*. Report results as paired per-case differences, for example McNemar on the same 302 cases, not as headline percentages.

---

**2. Major. The "34 of 45" decomposition is right, but the conclusion drawn from it is overstated, and the floor is ignored.**

*Recomputed from LLM-EVAL's v4 table.*
- Wrong actions per category: lights 7, scenes 1, tv 1, timers 0, info 0, follow-up 0, noisy 1, negative 18, ambiguous 16.
- Total: 44 of 302 = 14.6%. Of these, 34/44 (77%) are on the 80 do-nothing cases, so the claim holds.

*What follows from it.*
- On actionable cases the wrong-action rate is 10/222 = 4.5%. Lights alone are 7/71 = 10%. "Only a few percent" understates the lights problem.
- An abstention layer that catches **every** do-nothing error but nothing else bottoms out at 10/302 = **3.3%**. So the "3%" end of A's range needs a perfect do-nothing detector plus help on actionable cases.
- A detector that catches 75% of the 34 lands at (10 + 8.5)/302 ≈ **6%**.
- The guard caught 20 of 34 *and* cut actionable wrong actions from 10 to 2.

*Fix.* Quote A's achievable range as roughly **3.5–6% on its own, and 2–4% stacked on the guard** (est). Attack the lights actionable errors separately, by looking at the 7 failures; they are blind cases, so read them on blind-2 instead.

---

**3. Major. The latency premise in §0.2 is wrong for the current engine. Prompt length is not the biggest lever.**

*Evidence.* LLM-EVAL's Method section says the instructions and tools are processed once into a base conversation (`prefillPrefaceOnInit`), and each request runs on a `clone()`.
- Per-request prefill is therefore only the request, about 40 tokens. The doc measures ~160 tok/s on x86, so the request prefill is about 0.5 s on the tablet (est).
- Its own breakdown of a 5–8 s command:
  - request ~0.5 s;
  - tool call ~20 tokens, 3–4 s;
  - reply ~15 tokens, 2–3 s;
  - "speaking the tool's own message instead of a second model turn would save ~40%".
- The levers are therefore **decode tokens** and **skipping the second turn**, not the 1,155-token preface.

The preface matters for three other reasons:
- the context limit (the `ekv1024` failure);
- the one-off 9–14 s prefill after each model load or rename;
- KV memory.

*Fix.* Restate the lever in priority order:
1. Drop the second model turn for actions. This is free, and it works with any model.
2. Shorten the output format.
3. Shorten the preface, for the context limit and cold start.

Note that `clone()` on the tablet is still unverified. If it fails, §0.2 becomes true.

---

**4. Major. The B (270M) speed and memory estimates are optimistic against the only measurement that exists.**

*Evidence.*
- **Decode speed.** LLM-EVAL measured the 2-step FunctionGemma at **30.7 tok/s against 8–11 tok/s for E2B** under the same load. That is about 3×, not the "6–8×" the doc relies on. Scaled to the tablet's 5–8 tok/s for E2B, that gives about 15–25 tok/s.
- **Memory.** The measured peak RSS is **1.2 GB** (JVM process, 2048 context). The "~0.5 GB RSS" figure comes from the `ekv1024` file, which **never created a conversation**.

*Fix.*
- Use 0.5–1.5 s per command for B (est), with DSL output and no second turn.
- Use 0.5–1.2 GB RSS until it is measured on the tablet with the speech models loaded.
- Separate JVM overhead from model RSS by measuring on the device. Desktop JVM RSS is not a guide either way.

---

**5. Major. The C (T5) latency and size estimates hold only for the ONNX Runtime int8 path. The pure-Kotlin path the doc offers as the escape hatch is much slower.**

*Evidence.* The existing pure-Kotlin BERT (4 layers, 256 wide) runs at a **16 ms median on x86 JVM, one thread** (`eval-l4h256b.txt`).
- T5-small's encoder is 6 layers, 512 wide (d_ff 1024), roughly 6× the FLOPs per token.
- Its decoder adds cross-attention and 10–15 sequential steps.
- Scaled, that is about 100 ms (encoder) + 100–200 ms (decode) on x86 JVM, and roughly 2–3× more on an A78 under ART: about **0.4–0.9 s** (est).
- The "60–200 ms" figure is an ONNX Runtime int8 number, and int8 dynamic quantisation of T5 is known to lose accuracy because of activation outliers **[unverified for this task]**.

The "4× fewer parameters than 270M" claim is also misleading:
- Gemma 270M has about 170M embedding parameters (262k vocabulary) and about 100M transformer parameters.
- T5-small has about 16M embedding parameters and about 60M transformer parameters.
- Encoder compute differs by about 1.5–2×. Per-token decode cost does differ a lot (about 6×), mostly because of Gemma's 262k-way output layer.

*Fix.* Give two latency rows for C:
- ONNX Runtime int8: 60–250 ms (est), with a float-versus-int8 parity check on dev;
- pure Kotlin fp32: 0.4–0.9 s (est).

Drop "4× fewer parameters" as an accuracy or speed argument.

---

**6. Major. The BERT figures are from non-held-out sets, and BERT has no blind score at all.**

*Evidence.*
- "~98% precision at 74% coverage" blends two sets:
  - built-in: 71.2% coverage at 100%, but NLU.md says those phrasings "were folded into the generator", so it is not a test;
  - handwritten: 76.1% at 98.2%, with 3 wrong actions.
- NLU.md's results are still a placeholder, and the BERT blind run has not been done. Training was still running (`runs/l4h256d`, 14:36).
- "The 26% BERT doesn't handle" is therefore not a blind-set fact either.

*Fix.* Before choosing any second tier, run BERT on the blind set once, report coverage and precision there, and freeze the numbers. Every "C replaces BERT" or "A on BERT" claim depends on that number.

---

**7. Minor. Several summary-table cells are invented, not derived.**
- C's "2–6% blind wrong" has no basis in §1C, which only gives 1–2% *on built-in*.
- H's "5–10% without A" was never measured: no FunctionGemma JSON fine-tune exists.
- F's "60% → 85–90% on follow-ups" uses **E2B's** follow-up score (15/25). The BERT planner already passes **37/41 handwritten follow-ups** (32 handled by the command model).
- The two A targets disagree: the kill criterion allows "≤ 8 points of correct actions lost", while the day 3–4 target is "< 3 points of coverage lost".

*Fix.*
- Mark these cells "no basis", or derive them.
- Baseline F against the BERT + `or_last` planner, not against E2B.
- Pick one A target.

---

**8. Minor. Small factual slips.**
- `LFM3-1.7B-LiteRT` was *created* on 29 October 2026. 20 November is its `lastModified`. Its licence is "other".
- "Whether a Gemma 4 E2B GGUF exists" is listed as unverified. It does exist: `ggml-org/gemma-4-E2B-it-GGUF`, `unsloth/gemma-4-E2B-it-GGUF` and `google/gemma-4-E2B-it-qat-q4_0-gguf` (checked).
- Licences confirmed: Gemma 4 E2B Apache-2.0, ungated; FunctionGemma "gemma", manually gated; Granite 4.0 350M Apache-2.0; LFM2.5-350M "other"; flan-t5-small Apache-2.0 at 76.96M params; `onnx-community/flan-t5-small-ONNX` ships encoder, decoder, decoder-with-past and merged int8 files.

*Fix.* Correct these. G's runtime question becomes "is llama.cpp's speed on the A78 acceptable", not "does a file exist".

---

### Hidden costs

**9. Major. Constrained decoding for an encoder-decoder in Kotlin on ONNX Runtime is doable, but it is not "trivial".**

*What exists.* ONNX Runtime's Android Java API runs sessions only. It has no `generate()` for T5. ONNX Runtime GenAI's encoder-decoder support is Whisper-oriented; whether it supports T5 is **[unverified]**.

*What the decode loop must do.*
- Run `encoder_model` once.
- Then run `decoder_with_past` per step. For T5-small that means 6 layers × (self K, V + cross K, V) as inputs; the merged export uses a `use_cache_branch` If-node.
- Allocate an `OnnxTensor` per step in Java; IOBinding is poorly exposed there.
- Copy cross-attention K and V from the first step.
- Mask logits with a trie over **SentencePiece pieces, not words**. Home names split differently depending on the leading `▁`, so the trie must be built over tokenised name variants.
- Keep a parity test against Python.

*Known T5 tokeniser gaps.* The SentencePiece vocabulary has no `{`, `}` or `<`, and probably other symbols **[unverified for `|`]**. The example DSL uses `|` (`ask(kitchen|kitchen island)`).

*Fix.*
- Design the DSL from tokens T5 can emit, checked by round-tripping every DSL string through the tokeniser in a unit test.
- Budget 4–6 days for the Android decode loop, not 2–3.
- Reuse BERT's Kotlin parity-fixture approach.

---

**10. Major. A second ONNX Runtime library is a verified conflict, not a hypothetical one.**

*Evidence.*
- The sherpa-onnx v1.13.8 AAR ships `jni/arm64-v8a/libonnxruntime.so` (22 MB, version string 1.28.2). `libsherpa-onnx-jni.so` and `-c-api.so` both have `NEEDED libonnxruntime.so`.
- `onnxruntime-android` 1.32.0 ships its own `libonnxruntime.so` (36 MB) plus `libonnxruntime4j_jni.so`.
- The two files have the same name, so Android Gradle Plugin's native-library merge fails with a duplicate path unless `pickFirst` is used. One process can load only one copy.
- The 1.32 Java binding will very likely not work against 1.28. So `pickFirst` must keep 1.32, and sherpa then runs on a newer runtime than it was built for. ONNX Runtime's C API is versioned and backward-compatible, so this probably works **[unverified on device]**.
- `libs.versions.toml` already declares `onnxruntime = 1.32.0` but nothing uses it. Remove it, or own the decision.

*Fix.* If C goes the ONNX Runtime route:
- add `packaging.jniLibs.pickFirsts += "lib/arm64-v8a/libonnxruntime.so"`, pinned to the newer runtime;
- run the speechcheck suite (KWS, VAD, Moonshine, Piper) against it in CI;
- re-check on every sherpa upgrade.

The alternatives:
- build sherpa-onnx against the same ONNX Runtime version;
- go pure Kotlin and accept the latency in issue 5.

---

**11. Major. The DSL is a second API surface that the document costs at "1–2 days".**

*Evidence.* The tool set has already grown past the nine tools the DSL examples and LLM-EVAL cover.
- `core/` now has: lights, scene, tv, tv_app, status, weather, news, time, timer, alarm, reminder, list and run_routine.
- NLU.md already has intents pointing at "provisional" tool names that do not match yet.
- Reminder text and list items are free text, which is the weakest case for trie-constrained decoding.

Every new tool or argument would need:
- new DSL syntax;
- a change to the per-home grammar generator;
- a change to the DSL → `ToolCall` mapper;
- a training-data renderer and tests;
- retraining every model that emits the DSL.

*Fix.* Don't hand-design a DSL. **Derive it mechanically from `ToolSpec` JSON schemas**: `tool arg=value …`, with enums from the schema and names from the home graph. The grammar, the mapper and the renderer then each become one generic function, and adding a tool needs no DSL work. Version the format, and refuse to load a model trained on another version.

---

**12. Major. Training data spread across 2–3 models will drift. The document makes this worse, not better.**

*Evidence.* There are already two independent generators:
- BERT: Python `nlu/train/templates.py`, 61k train + 7k validation, intent and BIO labels;
- FunctionGemma: Kotlin `llmeval/.../TrainingData.kt`, about 35 kinds of tool-call conversation.

The table that maps between them is `intents.json`. The document's "convert the existing 67k set to the DSL" step is not a format conversion: BERT's labels are intents plus spans, so producing DSL means re-running `CommandPlanner`'s mapping and `SlotValues` offline. B and C would add a third format. Each new tool then needs edits in three places, and hard negatives must be kept consistent across them.

*Fix.* One canonical generator should emit `(home, state, utterance, canonical tool calls | NONE | ASK(candidates))`. Derive every model's format from it: BIO for BERT, FunctionGemma turns, schema-derived DSL. Derive `intents.json` from it too. Add a CI check that every registered tool appears in the generator.

---

**13. Minor. APK size and storage.**

*Evidence.*
- The APK is already 340 MB, of which 210 MB is speech models (STATUS).
- C over ONNX Runtime adds about 14 MB net of native library (36 MB minus 22 MB after `pickFirst`), plus about 80–120 MB of int8 model. `decoder_model_merged` avoids shipping both decoder graphs.
- B adds about 290 MB (`.litertlm`) or about 290 MB GGUF plus llama.cpp's native libraries.
- E2B is a 2.6 GB download.
- None of this is a blocker for a sideloaded private build. Update time and storage on a 64 GB tablet are real costs, though.

*Fix.* Bundle only the always-needed models (KWS, VAD, ASR, BERT). Make B, C or E2B verified downloads, which the download machinery already supports. Don't add C to the APK until it wins.

---

### Constraint violations

**14. Major. The document is inconsistent about which hand-written text processing it accepts. It condemns the one guard that is measured to work, and misses the rules already in the BERT path.**

*Acceptable as configuration or data. None of these reads the user's words to decide meaning.*
- Per-intent thresholds, including a reversibility tier. These are decision costs on model confidence, and should be stored in `intents.json` and fitted from data.
- Output grammars or tries built from the home graph. They constrain what a model can emit; they do not parse input.
- The DSL → `ToolCall` mapper. It parses *model output*, not speech.
- ASR hotword lists. These are vocabulary, not intents.
- The tablet's default room.

*Rule-based text processing on the utterance.*
- **Already in the stack, and the document never mentions it:**
  - `EntityResolver` does filler-word stripping, `ALL_WORDS`, `HERE_WORDS`, `TV_WORDS` and Levenshtein matching on the user's span;
  - `SlotValues` and `ClockWords.kt` (253 lines) turn "an hour and a half" into 5400 s by hand-written parsing.
- **LLM-EVAL's grounding check** (four-letter prefix match of the target in the utterance) is in the same category, but it can only *veto* an action, never create one.
- **D's "user-taught phrase" store** is fine as long as the lookup stays an embedding nearest neighbour with a distance threshold, not an exact-string table.

The document calls the guard forbidden while it recommends keeping BERT + `CommandPlanner`, whose `EntityResolver` does the same kind of matching.

*Fix.* Write the rule down explicitly for the owner:
- "Models decide meaning. Code may validate, normalise values, and veto, but never choose an action from the words."
- Then decide case by case:
  - the guard: veto-only, so allowed as an interim interlock, with a removal criterion ("remove when the learned linker matches its blind-2 wrong-action rate");
  - `EntityResolver`'s fuzzy match: to be replaced by F's linker;
  - `SlotValues`: number and time normalisation, so arguably allowed.

Until F's linker exists, ship the guard: it is the only measured 15% → 5% change.

---

**15. Minor. B and C's trie "plus `unknown(…)`" still contains a hidden rule: free text inside `unknown` is mapped back to entities somewhere.**

*Fix.* `unknown` must map only to ASK or NONE, never to fuzzy resolution. Otherwise `EntityResolver` comes back by the side door.

---

### T5 against the 270M decoder

**16. Major. "C replaces the FunctionGemma tier" is asserted, not justified. The plan is rigged in C's favour.**

*Evidence.*
- **Same weakness as H.** The document's strongest argument against H is correlated errors from shared synthetic data (§0.3). C and B are trained on **the same 67k generator** as BERT, so the argument applies to them equally, and the document says so for C ("T5 learns the generator's grammar").
- **Free values.** BERT already tags the span and `SlotValues` converts it, so free values are not a C advantage. Asking T5-small to emit "5400" from "an hour and a half" is arithmetic it is bad at; emitting the span puts the hand-written converter back.
- **Composition is the only structural advantage.** Nobody counted how often compound requests occur. The blind set has no "compound" category, and the built-in set has a "two rooms" kind only.
- **World knowledge favours Gemma.** Gemma 270M is pretrained on trillions of tokens; FunctionGemma is already tuned for function calling. The document concedes that C is worse on "world-knowledge phrasings", which are exactly the leftovers a second tier receives.
- **The plan's order.** It runs B only "if C failed" (day 9), so B never gets a fair head-to-head.

*Fix.*
- Train both on the identical canonical data (issue 12) through the bridge on the M2. The marginal cost of the second run is about half a day.
- Compare them on blind-2 and on the real-speech set (issue 22), using:
  - coverage at a fixed wrong-action rate;
  - the compositional subset;
  - the paraphrase and world-knowledge subset.
- Count compound requests in real use before weighting them.
- Prefer B on ties: its runtime (LiteRT-LM) and its pipeline already exist.

---

### Proposal A (abstention)

**17. Major. The harness cannot measure A's main claim, and "always ask" is still gameable under the proposed decision rule.**

*Evidence.* `EvalRunner` scores a do-nothing case as passed when `gotEffects.isEmpty()` and nothing was scheduled. That has three consequences:
- an ASK, a refusal, a silent failure and a *false confirmation* ("I've turned it off" with no call) all score the same;
- an ASK on an actionable case is merely "not passed";
- there is no second turn, so nothing checks whether the question would have led to the right action.

The day-10 rule counts "acted on or asked correctly" as correct, but "asked correctly" has no labels.

*Fix.* Add to `EvalCase`:
- `askCandidates`: the acceptable clarification sets;
- for each ASK case, a scripted user answer ("the island one").

Then score:
- `ACT_RIGHT`, `ASK_RIGHT` (the candidates contain the right answer, and the scripted answer leads to the right action);
- `ASK_UNNEEDED`, on a clear command (this costs, it is not free);
- `NONE_RIGHT`, `WRONG_ACTION`, `FALSE_CONFIRM`.

Report **the ask rate on clear commands** next to wrong actions, and cap it, for example at ≤ 5% (a product decision). Penalise false confirmations as harshly as wrong actions.

---

**18. Major. Per-intent conformal thresholds tuned to "≤ 1% wrong" are statistically impossible with these set sizes.**

*Evidence.*
- Dev has 23 do-nothing cases, and A's kill criterion is "< 5% wrong on dev do-nothing", which is ≤ 1 error in 23. The 95% interval on 0/23 is 0–15%.
- Blind do-nothing is 80 cases, so one case is 1.25 points.
- Blind-2 would be about 150 cases with about 45 do-nothing.
- Per-intent thresholds across about 50 intents give about 3 calibration examples per intent.
- Split conformal's guarantee assumes the calibration data is exchangeable with deployment. Synthetic or hand-written text is not exchangeable with real ASR output in a kitchen.

*Expected coverage cost* (est, from the BERT sweep): on the handwritten set, moving the threshold from 0.90 to 0.93 removed the last 3 wrong actions and cost **11 points of coverage** (76% → 65%). At the final tier, lost coverage becomes questions to the user. With the guard already in place, I would expect pushing from 5% to ≤ 3% wrong to cost **5–12 points of acted-on clear commands** (est).

*Fix.*
- Use **one global temperature plus three reversibility tiers**, not per-intent thresholds.
- Report intervals.
- Calibrate on a pooled set of at least 300 natural utterances, recorded speech where possible.
- Drop "guaranteed coverage" language.
- Make conformal prediction a later refinement, not a week-1 deliverable.

---

**19. Minor. BERT already abstains on every negative and ambiguous case (0/16 built-in, 0/40 handwritten): it sends them on.**

*Evidence.* A's "BERT `none`/`ask` classes" therefore doesn't remove a single one of the 34 E2B errors unless BERT *terminates* those cases instead of forwarding them, and that is a new and riskier behaviour: a confident `none` on a real command becomes silence.

*Fix.* Measure BERT's `none` precision on blind-2 before letting it end a turn. Until then, use it as a feature passed to E2B or the guard ("BERT thinks this is not a command").

---

### Gaps

**20. Blocker. The app has never run its voice loop on the tablet. NLU architecture is not the critical path.**

*Evidence.*
- STATUS lists these as untested on a device: Bluetooth GATT, the microphone service, audio, permissions, Casambi authentication, TV certificates, and the E2B download.
- STATUS item 9: "Language model speed on the Kompanio 540 is unmeasured."
- PLAN §6's next steps are install, fix hardware issues, then measure.
- The 2-week plan reaches the tablet only on day 10, and assumes a ported "winner" exists by then.

*Fix.* Days 1–2 are tablet bring-up and measurement (issue 28). Every estimate in the document is ±2× until then.

---

**21. Major. The end-to-end voice latency budget is missing. The NLU choice is a small term in it.**

*Evidence (est unless stated).*
- **End of speech:** VAD `minSilenceDuration = 0.7f` (`SpeechModels.kt`), so 0.7 s before ASR starts.
- **ASR:** Moonshine Tiny is offline and runs after that, about 0.2–0.6 s for a 2–3 s utterance on A78 / A55 **[unverified]**.
- **NLU:** BERT about 30–70 ms; C 0.06–0.9 s depending on the route; B 0.5–1.5 s; E2B 5–8 s.
- **Action:** a Casambi BLE write or a TV TLS call, about 0.1–0.5 s **[unverified]**.
- **TTS:** `Speaker.kt` calls `tts.generate(text)` on the whole reply before playback (VITS/Piper, `numThreads = 2`), so roughly 0.3–1 s before the first audio.

The fast path is therefore about **1.5–2.5 s end to end**. BERT against C is a difference of about 50–800 ms inside that; E2B is the outlier. PLAN's own target is "under 1 s from end of speech" on the fast path, which the 0.7 s VAD hangover alone nearly uses up. The day-10 "median command latency ≤ 1 s" doesn't say what it measures.

*Fix.* Define latency as **end of speech → action executed** and **end of speech → first audio**, and instrument both on the tablet. The cheaper levers are:
- an adaptive endpoint (shorter silence when BERT is already confident on the partial transcript; this needs streaming ASR, which supports E1);
- acting *before* speaking;
- streaming TTS by sentence, or a short earcon in place of speech for simple actions.

---

**22. Major. All speech evaluation is synthetic, and the proposed ASR-gap test (E) inherits that.**

*Evidence.*
- STATUS: 45/48 spoken commands, "measured with synthetic speech from the bundled voice". The same Piper family is used for TTS, the test audio and the proposed data augmentation.
- Section E's "if under ~3 points, park E" would measure Piper → Moonshine, which says nothing about real accents, distance, children, a running TV or reverberation.
- Multi-user and accents are not addressed at all. There is no speaker identity either, so anyone in earshot, or the TV, can command the home.

*Fix.* Before any model choice:
- record **200–300 real utterances** from every household member at 1 m and 3 m, with and without the TV on. That is one evening's work, labelled with the case schema.
- This becomes the real-speech test set. Run the E gap measurement on it, not on Piper.
- Never train on it. Use part of it only for calibration (issue 18).

---

**23. Major. Correcting mistakes by voice is missing, and the only BERT wrong actions measured are exactly this case.**

*Evidence.* NLU.md: all three handwritten-set wrong actions are "**no, go back**" after a lights command, read as the TV's Back key. Nothing in A–H handles "no, the other one", "not that one", "I said the hall", or "stop" during TTS. STATUS item 8 says there is no barge-in. Corrections come when the user is already annoyed, so this is where the product feels broken.

*Fix.*
- Add `correction` / `reject_last` intents conditioned on dialogue state (F's state segment is the right vehicle).
- Map them to undo-plus-ASK using the runner-up candidate. Keep the A or G candidate list in dialogue state for this.
- Add a follow-up eval category of correction pairs.
- Barge-in needs echo cancellation, which PLAN §4.3 already calls for.

---

**24. Major. Cold start, memory pressure and thermals are absent or treated as "as today".**

*Evidence.*
- **Cold start.** PLAN says the LLM "is loaded on demand and released after idle". LLM-EVAL gives a one-off instruction prefill of about 9–14 s after each model load, on top of mapping a 2.6 GB file. The first E2B query after idle is therefore about 10–20 s (est). G's "1.2–2 s" and every E2B figure assume a warm model.
- **Memory.** On 8 GB the budget includes:
  - Android 16 plus the launcher (this app);
  - resident KWS, VAD and ASR, "a few hundred MB";
  - E2B 1.5–2 GB;
  - B's 0.5–1.2 GB (issue 4);
  - two LLM runtimes' arenas if llama.cpp is added for G.
  The low-memory killer would take other apps first, but E2B load and unload thrash is what users notice.
- **Thermals.** Only 2× A78. Sustained E2B decode, or G's K prefills, at 4 threads will throttle a fanless tablet in its case **[unverified]**. KWS runs continuously.
- **Battery.** A tablet on permanent charge at elevated temperature ages its battery faster (PLAN §4.3 mentions a charge limiter).

*Fix.* On the tablet, measure:
- E2B cold load time plus preface time, and keep-warm RSS;
- a 30-minute loop of one command every 20 s, logging latency drift and `thermal_status` (via `PowerManager.getCurrentThermalStatus`);
- idle power draw with KWS running.

Then decide on a keep-warm policy for E2B. Pin LLM threads to the big cores, using 2 threads rather than 4 mixed, and measure both.

---

**25. Minor. Runtime sprawl is not costed as a whole.**

*Evidence.* Depending on which proposals win, the stack could contain:
- sherpa-onnx's ONNX Runtime;
- the ONNX Runtime AAR (C);
- LiteRT-LM (E2B, B);
- llama.cpp via JNI (B's grammar, G's log-probabilities);
- pure-Kotlin BERT.

That is up to four native inference stacks on a 2-big-core device, each with its own thread pool. They would oversubscribe the cores during ASR or TTS overlap.

*Fix.* Cap it at **two**: sherpa's ONNX Runtime plus *one* LLM runtime. If G or B's grammar needs llama.cpp, move E2B to llama.cpp (the GGUF exists) and drop LiteRT-LM, rather than running both. Use one shared thread budget.

---

**26. Minor. Home size and prompt growth.**

*Evidence.* The training homes have 2–7 rooms with 1–3 lights each (LLM-EVAL). B and C put home names in the input ("60–150 tokens"). A real home with 25 lights, 10 scenes and 30 TV apps needs about 200–400 tokens of names, which pushes C's encoder cost and B's prefill up, and is out of the training distribution.

*Fix.* Add big homes to the generator. Measure B and C latency at 400 input tokens. Consider giving the model the *linked* candidates (F) rather than every name.

---

### The 2-week plan

**27. Major. The plan is not realistic for one person on an M2. Several days hold a week of work, and the end state cannot be reached.**

*Evidence.*
- **Day 1:** blind-set 2 (150 labelled cases with acceptable tool calls, by "a different author", but there is one person), plus harness outcomes, plus `BridgeLlmEngine`. That is about 3 days.
- **Days 3–4, adversarial mining over 200–500k sentences "with a local big model".** Even labelling only the disagreements is likely 5–20k items × about 50 output tokens at about 20–40 tok/s for a 4B model on an M2, which is 2–14 h per round. Three rounds plus retraining doesn't fit. The M2's RAM is unknown: an 8 GB M2 cannot run a 4B labeller next to training.
- **Days 6–7, C:** DSL design and conversion for 13 tools including free-text reminders and lists, T5 fine-tuning and Python trie decoding. Feasible only if the DSL is schema-derived (issue 11).
- **Day 10, "tablet reality check of the winner at int8":** the Android port of C (4–6 days, issue 9) or B (convert.py needs Linux or Colab, then app integration) does not exist yet. The tablet itself has never run the voice loop (issue 20).
- **Scope.** A, F, linker training, C, G and B, each with its own data, are six research threads in 10 days.

*Fix.* A reordered plan.

**Week 1**

| Day | Work | Output |
|---|---|---|
| 1–2 | Tablet bring-up on the existing build. Instrument end-of-speech → action and → first audio. Measure E2B cold load and warm latency, RSS with speech loaded, and the 30-minute thermal loop. Check `clone()`. | Real numbers. |
| 3 | Record the real-speech set (issue 22). Add the harness outcomes from issue 17 and paired comparison. Score BERT on blind once and freeze it. | Real-speech set, new outcomes, frozen BERT blind score. |
| 4 | Put the grounding guard behind a flag in `Assistant` (veto only). Drop the second model turn for actions. Re-measure on the tablet. | Likely the largest real improvement of the fortnight (est). |
| 5 | `BridgeLlmEngine`, and the single canonical generator with `NONE` / `ASK` and hard negatives (issue 12). No mining yet. | Shared data for every model. |

**Week 2**

| Day | Work | Output |
|---|---|---|
| 6–7 | Train FunctionGemma (or Gemma 3 270M) without declarations, and flan-t5-small, on *the same* data on the M2, both overnight. Score both through the bridge on dev, handwritten, blind-2 (written by the owner's partner or a cloud model with placeholder names) and the real-speech transcripts. | Head-to-head B versus C. |
| 8 | BERT retrained with `none`/`ask` from the same generator. One temperature, three reversibility tiers. Risk–coverage curves for all three. | Comparable curves. |
| 9 | Decision. If B wins, it runs on the existing LiteRT-LM path; Linux or Colab conversion is a known step. If C wins, schedule the ONNX Runtime or Kotlin port as the next fortnight's work. | Command-tier choice. |
| 10 | Buffer and write-up. | |

Cut from the fortnight: G, D, the F linker, conformal sets, adversarial mining at scale, E1/E3, and LFM3.

---

**28. Minor. The final decision rule spends the frozen blind set as a model-selection set.**

*Evidence.* The original blind set has already scored four E2B variants plus Qwen and FunctionGemma. The rule picks "the cheapest stack" across several candidates on it, which is selection on test. With 302 cases, 3% means 9 wrong, so 3% against 5% is about 6 cases and within noise.

*Fix.* Select on blind-2 plus the real-speech set. Use the original blind set once, for the chosen stack only, and report a confidence interval.

---

## 2. Revised ranking

1. **Ship what is measured, then measure the device** (not a proposal in the document, but it outranks all of them):
   - the grounding guard as a veto-only interim interlock (blind wrong actions 15% → 5%, right answers 69% → 77%);
   - no second model turn for actions;
   - tablet bring-up and end-to-end latency, cold start, RSS and thermal numbers;
   - a real recorded speech set.
2. **A, narrowed:**
   - `ASK`/`NONE` as trained outputs from one canonical generator;
   - the harness outcomes from issue 17 (`asked`, ask rate on clear commands, false confirmations);
   - one temperature plus reversibility tiers;
   - no per-intent conformal prediction yet;
   - measured as a gain *over the guard*.
3. **B, the owner's plan made safer:**
   - FunctionGemma or Gemma 3 270M, fine-tuned without declarations on a schema-derived output format, with `none`/`ask`, on LiteRT-LM;
   - it keeps one LLM runtime, reuses the existing pipeline, and has Gemma's world knowledge for the leftovers;
   - adopt it only if it matches guarded E2B on blind-2 and real speech.
4. **C as B's head-to-head competitor**, trained in Python on the same data in the same week. It replaces B only if it wins on coverage at a fixed wrong-action rate on blind-2 and real speech, with the ONNX Runtime conflict and decode-loop port budgeted (issues 9 and 10).
5. **F-lite:** a dialogue and device-state input segment, plus correction intents (issue 23). Baseline it against the BERT planner's 37/41 handwritten follow-ups, not E2B's 15/25. The learned linker that replaces `EntityResolver` and the guard comes after.
6. **E2 / E1:** decide using the real-speech gap, not the Piper gap. On current evidence (synthetic only), I'd rank it above G and D.
7. **G:** research only. Do it if the stack moves to llama.cpp anyway, where the GGUF exists. Count K realistically (3 intents × 3 entities + 2 = 11 candidates, not 6) and budget for a cold model.
8. **D:** later, for user-taught shortcuts.
9. **H as specified** (JSON with full declarations, no abstention): no. **E3:** no.

---

## 3. What I agree with

- The main failure is acting when nothing should happen (34 of 44 blind wrong actions on 80 do-nothing cases). `ASK`/`NONE` must be trained outputs, and the harness must score "asked" separately from "did nothing".
- Constrained decoding turns malformed output into *valid wrong* output. Every grammar needs an explicit escape that the model is trained to use.
- Build `BridgeLlmEngine` so that every candidate is scored by the same judge, on the same homes, on the M2, before any Android port.
- Keep the blind set blind and write a second one. The data strategy (hard negatives, TV dialogue, names that don't exist, natural-language calibration data, never fitting on synthetic validation) is sound.
- Reject E3 and the hardcoded ASR phrase-list grammar. Plan on the CPU (no MT8189 NPU artefacts). Watch the licences: xLAM and Hammer are CC-BY-NC, and FunctionGemma is under the gated Gemma Terms while Gemma 4 E2B is Apache-2.0.

---

## Not verified

- Every tablet latency, RSS and thermal figure, including mine. They are scaled from x86 measurements and the Raspberry Pi 5 figures.
- Whether `clone()` prefix reuse works on the tablet.
- Moonshine Tiny's speed on the MT8189.
- Casambi and TV round-trip times.
- Whether sherpa-onnx (built against ONNX Runtime 1.28.2) runs correctly on 1.32.0 after `pickFirst`.
- Whether ONNX Runtime GenAI supports T5.
- Which DSL symbols the T5 vocabulary lacks beyond the known `{`, `}` and `<`.
- How much int8 costs T5 accuracy on this task.
- The M2's RAM.
- Compound-request frequency in real use.
- BERT's blind-set score: it has not been run.
