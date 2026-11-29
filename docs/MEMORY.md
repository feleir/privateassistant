# Memory: where it goes and how to save it

Research of 28 November 2026, measured on the Mac (M2) with the app's own settings; nothing here is built yet.
Mac figures for the sherpa-onnx speech models run about 1.35× the tablet's. The tablet commands at the end confirm
the rest. Scripts and logs were kept outside the repo.

## 1. Where the memory goes

| Model | Its share | Kind | Source |
|---|---|---|---|
| **Talker** (Q8_0, context 1,536) | **~994 MiB** | anonymous | llama.cpp's buffer report on the Mac |
| … weights | 762 MiB | | the 158 MiB embedding is held twice: once plain, once repacked as the output layer |
| … KV cache, compute buffer, saved states | 168, 38.5, 26 MiB | | |
| **FunctionGemma** | ~300 MB file-backed + 175–350 MB anonymous | | Mac llmeval run |
| … XNNPACK weight cache | 273 MB | file-backed | one copy shared by all 5 signatures |
| … model file | ~28 MB resident (282 MB on a cold load) | file-backed | |
| … KV and runtime | 37.7 MB KV per conversation, plus arenas and ~135 MB of freed memory the allocator keeps | anonymous | |
| **Piper voice** | +151 MB loaded, **+280 MB after a 7.6 s sentence** | anonymous | onnxruntime's arena keeps the peak of the longest sentence |
| **Wake spotters** | 31 MB each, two copies of the same files | | plus ~25 MB onnxruntime set-up |
| **Two Silero VADs** | 9 MB | | |
| **Moonshine Tiny** | +127 / +143 MB when loaded | | tablet figures; only loaded as the fallback, since Android speech is the default |
| **Command model (BERT)** | ~21 MB | | code reading |
| **JVM / UI** | heap ~50, graphics ~90, icon cache ≤24 MB | | |

The sherpa-onnx speech figures above come from the Mac, which runs about 1.35× the tablet's numbers, judging by Moonshine.

The unexplained 2.5 GB PSS in TALKER.md "Costs" has a likely cause in the test code. `LlamaEngineBenchmark` builds its own `LlamaCppEngine`, while `AppGraph.keepTalkerLoaded()` loads the app's talker in the same process when lookups are on. That puts **two talkers in memory, about 1 GB extra**.

The same probably inflates the "FunctionGemma alone 653 → 1,887 MB" figure. The talker loads in the background during `DeviceBenchmark#languageModel`, and FunctionGemma alone accounts for only about 0.45–0.65 GB of RSS on the Mac. This needs a tablet check (section 5).

## 2. The options

| # | Option | Saved | Cost | Effort | Confidence |
|---|---|---|---|---|---|
| T1 | Talker **Q4_K_M** | **−267 MiB** (file 397 MB) | Mac: reading −19%, writing +21%. The tablet must confirm first word ≤1.2 s | S (file swap) | high on quality, low on speed |
| T1b | Q5_K_M / Q6_K | −222 / −174 MiB | Mac reading −36%; Q6_K's 10-run invention rate 1.3 is over the bar | S | medium |
| T1c | Q4_0 | −282 MiB | fastest (Mac reading +20%), but 20 wrong dev answers spoken instead of 14 | S | medium |
| T2 | Talker **mmap with repacking kept** | **−158 MiB** (−122 at Q4_K_M) | no speed cost. RSS/PSS show ~600 MiB of clean file pages until reclaimed. Optionally `madvise(DONTNEED)` the mapping after load | S (`Config(mmap = true)`); M for the madvise | high on the saving, medium on load time |
| T3 | Talker **context 1,024** (or 768) | −56 / −84 MiB | none; states rebuild once (2.3 s) | S | high |
| T4 | q8_0 KV cache at context 1,024 | −108 MiB in total (with T3) | Mac reading −16%; quality unchanged | S, plus a JNI type parameter | medium |
| T5 | Drop the in-memory state blobs; restore from file | −26 MB | 16–70 ms when switching prompts | S | high |
| T6 | ubatch 32 | −19 MiB | slower reading (unmeasured) | S | low |
| T7 | **Unload the talker when idle** (lookups-only mode) | **−0.5 to −1 GB while idle** | first lookup after idle +2–5 s, or the fallback answer | M | medium |
| F1 | FunctionGemma int4 (dynamic_int4_block32) | −113 MB of the file-backed cache, file −140 MB; anonymous unchanged | **Tried with round 6 (29 Nov), not shipped:** file 160,820,032 bytes against 300,822,656; model alone −49 built-in cases and −4 points of dev exact match; whole stack 2 more wrong actions than fg-v4 on blind sets 2–4, 5 more than v6 int8 on sets 2–5 | M | high: not with this recipe |
| F2 | FunctionGemma KV 512 | −19 MB per conversation | **Too small (29 Nov):** fg-v6 int8's longest conversation is 437 tokens on blind set 5's home (15 rooms, 32 lights), and the int4 + KV 512 file filled all 512 there | S | high: not without a bound on the home's size |
| F3 | Fewer prefill signatures | ~0 RAM measured; −5.6 MB file each | slower commands | – | high: not worth it |
| F4 | Move the LiteRT cache to `noBackupFilesDir` | 0 steady; avoids a rebuild spike | none | S | medium |
| S1 | Split long Piper sentences at commas (≤~4 s a part) | −50 to −130 MB of peak | none; also the latency idea in TALKER.md | S–M | medium |
| S2 | Release the bundled Piper after wake teaching when a tablet voice is chosen | ~110–150 MB, in that case only | none | S | high |
| S3 | One spotter for both wake and barge-in | −31 MB | barge-in beam 4 against 32; re-measure | M | medium |
| S4 | int8 wake model files | ~−9 MB a copy | wake accuracy must be re-measured | M | low |
| S5 | Unload the Moonshine fallback after N minutes idle | −127 MB | 1.7 s load when next needed | S | high |
| S6 | Lower the onnxruntime arena | — | not exposed in sherpa-onnx 1.13.8's Kotlin or Python API; needs a patched native build | L | high: not worth it |
| N1 | Command model matrices kept int8 | −9.5 MB | Kotlin kernel work | M | medium |

**What T1 + T2 + T3 + T5 add up to:** the talker drops from ~994 MiB to about 534 MiB of anonymous memory, **about −480 MB**, with no measured quality cost. With T4 as well, it is ~485 MiB.

## 3. Answers to the questions

**1. Talker quantisation.** Results from the repo's own harness: `talker_evaluate.sh` with a scratch `TALKER_DIR`, the app's prompts and guards. A Q8_0 re-run reproduced the 28 November numbers exactly, so the harness is deterministic.

| | ReplyCases (≥110) | Right of 9 (≥8), 3 / 10 runs | Spoken on the 31 (≤1), 3 / 10 runs | 604 dev lookups: answered / wrong spoken | 200 dev replies |
|---|---|---|---|---|---|
| Q8_0 (shipped) | 119 | 8.7 / 8.7 | 0.3 / **0.6** | 207 / 14 | 194 |
| Q6_K | 121 | 9.0 / 9.0 | 1.3 / **1.3** ✗ | 208 / 14 | 193 |
| Q5_K_M | 121 | 9.0 / 9.0 | 0.7 / 0.8 | 212 / 14 | 191 |
| **Q4_K_M** | **122** | 9.0 / 9.0 | 1.0 / **0.9** | 217 / **14** | 193 |
| Q4_0 | 120 | – / 8.8 | – / 1.0 | 214 / **20** | 192 |
| Q8_0 + q8_0 KV, context 1,024 | 120 | 9.0 | 0.7 | 208 / 12 | – |
| Q4_K_M + q8_0 KV, context 1,024 | 120 | 9.0 | 1.0 | 214 / 15 | – |

- The invention bar hinges on one borderline question (f09, "tallest mountain"), which even Q8_0 speaks 6 times in 10 runs.
- Q6_K additionally said "Baz Luhrmann wrote Romeo and Juliet" 5 times in 10.
- Q4_K_M and Q6_K both have dotprod repack kernels for the MT8189, which has no i8mm.

**2. mmap.**
- **Why no-mmap was chosen:** per the code comment, "a mapped file would stay counted next to the repacked copy". `--no-repack` keeps the weights file-backed but halves the speed on this chip (MODEL-PLAN.md).
- **What I measured:** llama.cpp's mmap mode still repacks; only the embedding (158 MiB) stays mapped, and get_rows touches only the rows it needs.
- **The catch:** llama.cpp prefetches the whole file with `MAP_POPULATE` and never unmaps the repacked tensors' source pages. RSS showed 1,524 against 1,079 MiB on the Mac.
- **Android reclaim:** clean file pages are simply dropped and re-read from flash. Anonymous pages go to zram, and quantised weights don't compress (lz4 ratio 1.00 on Q8_0, Q4_K_M and FunctionGemma's XNNPACK cache). So **a swapped-out talker still occupies about the same RAM in zram**, unless zram writeback to flash is configured (to check on the tablet).

**3. Context and KV.**
- The worst lookup is 58 instruction tokens + ~277 request tokens (the 1,200-character cap) + 80 output, about 415 tokens. Replies are about 167 + results + 64.
- So 1,024 leaves a 2.5× margin, and 768 is still safe. A request that doesn't fit fails into the fallback.
- FunctionGemma's KV is 36 tensors of [1,1,1024,256] fp32 = 37.7 MB per conversation, with a base plus a clone during a request. Small.

**4. Resident or unload.**
- Resident costs nothing in latency, but swapping saves nothing (above).
- Unloading after N minutes and reloading at the wake word costs a 1.9–4.7 s load. That is hidden behind the user speaking, FunctionGemma and the Wikipedia fetch, but not when replies are worded by the talker.
- Reloading on FunctionGemma's `chat` answer adds 2–5 s to the first lookup after idle, or gives the always-true fallback within the 3 s budget.
- **Recommendation:** unload after ~10 minutes idle only when "Word replies" is off, and reload at the wake word.

**5. FunctionGemma.**
- LiteRT-LM already maps both the `.litertlm` and the XNNPACK weight cache, a 273 MB file named `<name>_<mtime>_<size>.xnnpack_cache` in `cacheDir`. That cache already shares the packed weights across the 5 signatures, so "weight sharing" is done.
- The file holds 268 MB of constants: the embedding is 168 MB and doubles as the output layer in decode.
- 2 against 4 signatures showed no RAM difference.
- A cold load, when the cache is rebuilt, peaks at about 1.0–1.1 GB RSS against ~0.7 GB warm.

**6. Speech.** The two spotters and the two VADs each load their own copy of the same files: 31 MB and ~4.5 MB a copy.
- Sharing the spotter needs the barge-in beam question settled; per-stream keywords are possible.
- Piper "low" voices are the same VITS size, so they save little.
- I didn't find a published int8 Piper voice.

**7. Choosing models together.**
- With T1–T5, the talker is ~0.53 GB, so Parakeet's +682 MB brings the app back to about today's total.
- I'd keep Parakeet resident only together with the idle-unloading talker (T7).
- When Parakeet is the primary recogniser, the Moonshine fallback should never be loaded beside it.
- Let `onTrimMemory` unload the talker first.

**8. Duplicates and caches that grow.**
- The double talker in the benchmarks (section 1).
- Two spotters and two VADs.
- The instruction states kept both in the KV cache and as blobs in `prefixes`; the map is unbounded but holds 2 entries in practice.
- `Speaker.synthesize` loads the bundled Piper for teaching even when a tablet voice is chosen, and keeps it (`Speaker.kt:178-186`).
- Teaching runs up to 5 wake-model copies at once (temporary).
- The Moonshine fallback, once loaded, stays for the life of the mic loop.
- The 10 s `MicRunner` hand-over can briefly hold two loops' models.
- Speaker's `kept` (4 parts, <1 MB) and HeardLog (50 text entries) are bounded and fine.

## 4. Recommended plan

1. **Fix the measurements first:** the benchmarks should unload or reuse `graph.talker`. Then re-take the baseline.
2. **Talker settings:** context 1,024 (T3), drop the in-memory blobs (T5), `mmap = true` (T2). About −240 MiB, no quality cost.
3. **Small fixes:** release Piper after teaching (S2), unload the Moonshine fallback when idle (S5), move the LiteRT cache to `noBackupFilesDir` (F4).
4. **Talker Q4_K_M** (T1), if the tablet speed holds. About −270 MiB more. If reading misses the 1.2 s bar, try Q5_K_M, or Q4_0 knowing it speaks more wrong answers.
5. **Bigger changes:** the idle-unload talker plus a model budget before trying Parakeet (T7, section 3.7); Piper sentence splitting (S1); the madvise patch for T2.
6. **With FunctionGemma round 6:** evaluate dynamic int4 and KV 512 (F1, F2). **Done on 29 November: neither ships.** The int4 file with a 512-token KV cache acted wrongly more often than the int8 file on the blind sets, and 512 tokens did not hold blind set 5's longest conversation (docs/MODEL-PLAN.md, "FunctionGemma data v6"). The shipped v6 is int8 with KV 1,024, the same size and layout as v4, so FunctionGemma's share of memory is unchanged. If memory calls for it later, the next thing to try is int4 with KV 1,024, which separates the two effects. Round 6's weights are kept (`runs/fg-v6`), so these need no retraining.

## 5. To measure on the tablet when it's free

Use `R=dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner`.

```sh
# Idle snapshot of the running app (no instrumentation)
P=$(adb shell pidof dev.privateassistant.app)
adb shell dumpsys meminfo -d $P > meminfo-idle.txt
adb shell run-as dev.privateassistant.app --user 10 cat /proc/$P/status | grep -E 'VmRSS|VmHWM|RssAnon|RssFile|VmSwap'
adb shell run-as dev.privateassistant.app --user 10 cat /proc/$P/smaps > smaps-idle.txt   # sum Rss/Anonymous/Swap per mapping on the Mac
adb shell cat /sys/block/zram0/comp_algorithm /sys/block/zram0/mm_stat /sys/block/zram0/backing_dev /proc/meminfo
adb logcat -d | grep -E "XNNPack weight cache|Talker|CommandTier"

# Is the talker loaded during the FunctionGemma benchmark?
adb logcat -c
adb shell am instrument --user 10 -w -e class dev.privateassistant.app.DeviceBenchmark#languageModel -e limit 60 $R
adb logcat -d -s Talker:I Bench:I

# Talker quants in the app's engine. Switch "Look things up online" off first, so only the benchmark's talker loads.
~/.cache/privateassistant-finetune/talker/llama.cpp/bin/llama-b12756/llama-quantize --allow-requantize \
  ~/.cache/privateassistant-finetune/talker/runs/talker-v2.gguf talker-v2-Q4_K_M.gguf Q4_K_M 4
llmeval/tools/tablet-llama.sh push talker-v2-Q4_K_M.gguf
adb shell am force-stop --user 10 dev.privateassistant.app
for t in load replies lookup; do adb shell am instrument --user 10 -w -e class dev.privateassistant.app.LlamaEngineBenchmark#$t -e model talker-v2-Q4_K_M.gguf -e libs apk -e ctx 1024 $R; done
# ...the same with -e model ../../talker.gguf (Q8_0) at -e ctx 1024 and 1536

# Raw speed: quants, q8_0 KV, mmap (shell user, app files untouched)
WHERE=tmp llmeval/tools/tablet-llama.sh install llama-b12774
WHERE=tmp llmeval/tools/tablet-llama.sh push talker-v2-Q4_K_M.gguf     # also Q5_K_M and talker-v2.gguf
WHERE=tmp llmeval/tools/tablet-llama.sh bench talker-v2-Q4_K_M.gguf -ub 64
WHERE=tmp llmeval/tools/tablet-llama.sh bench talker-v2.gguf -ub 64 -ctk q8_0 -ctv q8_0 -fa on
WHERE=tmp llmeval/tools/tablet-llama.sh bench talker-v2.gguf -ub 64 -lm mmap
adb shell rm -r /data/local/tmp/pa-llama-bench
```
