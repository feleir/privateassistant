# Memory: where it goes and how to save it

Research of 28 November 2026, measured on the Mac (M2) with the app's own settings. Mac figures for the sherpa-onnx
speech models run about 1.35× the tablet's. Scripts and logs were kept outside the repo.

**Built the same night** (section 6, with the tablet's before/after table): the benchmark double count fixed, T2
(with the madvise patch), T3, T5, S2, S5 and F4. **T1 was measured on the tablet and left off:** Q4_K_M and Q5_K_M
both miss the 1.2 s first-word bar for lookups, so the talker stays Q8_0.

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

The unexplained 2.5 GB PSS in TALKER.md "Costs" has a likely cause in the test code. `LlamaEngineBenchmark` builds its own `LlamaCppEngine`, while `AppGraph.keepTalkerLoaded()` loads the app's talker in the same process when lookups are on. That puts **two talkers in memory, about 1 GB extra**. Fixed: the benchmarks now hold the app's talker off (section 6).

The same probably inflates the "FunctionGemma alone 653 → 1,887 MB" figure. The talker loads in the background during `DeviceBenchmark#languageModel`, and FunctionGemma alone accounts for only about 0.45–0.65 GB of RSS on the Mac. Confirmed on the tablet: FunctionGemma's own run adds about 0.2 GB (section 6).

## 2. The options

| # | Option | Saved | Cost | Effort | Confidence |
|---|---|---|---|---|---|
| T1, **measured, left off** | Talker **Q4_K_M** | **−267 MiB** (file 397 MB) | Mac: reading −19%, writing +21%. The tablet must confirm first word ≤1.2 s | S (file swap) | high on quality, low on speed |
| T1b, **measured, left off** | Q5_K_M / Q6_K | −222 / −174 MiB | Mac reading −36%; Q6_K's 10-run invention rate 1.3 is over the bar | S | medium |
| T1c | Q4_0 | −282 MiB | fastest (Mac reading +20%), but 20 wrong dev answers spoken instead of 14 | S | medium |
| T2, **built** | Talker **mmap with repacking kept** | **−158 MiB** (−122 at Q4_K_M) | no speed cost. RSS/PSS show ~600 MiB of clean file pages until reclaimed. Optionally `madvise(DONTNEED)` the mapping after load | S (`Config(mmap = true)`); M for the madvise | high on the saving, medium on load time |
| T3, **built** | Talker **context 1,024** (or 768) | −56 / −84 MiB | none; states rebuild once (2.3 s) | S | high |
| T4 | q8_0 KV cache at context 1,024 | −108 MiB in total (with T3) | Mac reading −16%; quality unchanged | S, plus a JNI type parameter | medium |
| T5, **built** | Drop the in-memory state blobs; restore from file | −26 MB | 16–70 ms when switching prompts | S | high |
| T6 | ubatch 32 | −19 MiB | slower reading (unmeasured) | S | low |
| T7 | **Unload the talker when idle** (lookups-only mode) | **−0.5 to −1 GB while idle** | first lookup after idle +2–5 s, or the fallback answer | M | medium |
| F1 | FunctionGemma int4 (dynamic_int4_block32) | −113 MB of the file-backed cache, file −140 MB; anonymous unchanged | **Tried with round 6 (29 Nov), not shipped:** file 160,820,032 bytes against 300,822,656; model alone −49 built-in cases and −4 points of dev exact match; whole stack 2 more wrong actions than fg-v4 on blind sets 2–4, 5 more than v6 int8 on sets 2–5 | M | high: not with this recipe |
| F2 | FunctionGemma KV 512 | −19 MB per conversation | **Too small (29 Nov):** fg-v6 int8's longest conversation is 437 tokens on blind set 5's home (15 rooms, 32 lights), and the int4 + KV 512 file filled all 512 there | S | high: not without a bound on the home's size |
| F3 | Fewer prefill signatures | ~0 RAM measured; −5.6 MB file each | slower commands | – | high: not worth it |
| F4, **built** | Move the LiteRT cache to `noBackupFilesDir` | 0 steady; avoids a rebuild spike | none | S | medium |
| S1 | Split long Piper sentences at commas (≤~4 s a part) | −50 to −130 MB of peak | none; also the latency idea in TALKER.md | S–M | medium |
| S2, **built** | Release the bundled Piper after wake teaching when a tablet voice is chosen | ~110–150 MB, in that case only | none | S | high |
| S3 | One spotter for both wake and barge-in | −31 MB | barge-in beam 4 against 32; re-measure | M | medium |
| S4 | int8 wake model files | ~−9 MB a copy | wake accuracy must be re-measured | M | low |
| S5, **built** | Unload the Moonshine fallback after N minutes idle | −127 MB | 1.7 s load when next needed | S | high |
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

## 4. What is done and what is left

Done on 28–29 November 2026 (section 6): the benchmark double count fixed; T2 (with the madvise patch), T3, T5, S2,
S5 and F4 built; T1 (Q4_K_M, Q5_K_M), F1 (FunctionGemma int4) and F2 (KV 512) measured and not shipped. Left, in the
order they would pay: T7 (unload the talker after about 10 minutes idle when "Word replies" is off, reload at the wake
word, before keeping Parakeet resident), S1 (split long Piper sentences), T4 (q8_0 KV cache), S3 (one spotter for wake
and barge-in), Q4_0 on the tablet (fast, but more wrong answers spoken), and an int4 FunctionGemma file with KV 1,024
if memory calls for it.

## 5. To measure on the tablet when it's free

Use `R=dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner` and `U=$(adb shell am get-current-user)`.

```sh
# Idle snapshot of the running app (no instrumentation)
P=$(adb shell pidof dev.privateassistant.app)
adb shell dumpsys meminfo -d $P > meminfo-idle.txt
adb shell run-as dev.privateassistant.app --user $U cat /proc/$P/status | grep -E 'VmRSS|VmHWM|RssAnon|RssFile|VmSwap'
adb shell run-as dev.privateassistant.app --user $U cat /proc/$P/smaps > smaps-idle.txt   # sum Rss/Anonymous/Swap per mapping on the Mac
adb shell cat /sys/block/zram0/comp_algorithm /sys/block/zram0/mm_stat /sys/block/zram0/backing_dev /proc/meminfo
adb logcat -d | grep -E "XNNPack weight cache|Talker|CommandTier"

# FunctionGemma alone (-e talker off, the default: the app's talker is held unloaded) or beside the talker (-e talker on)
adb logcat -c
adb shell am instrument --user $U -w -e class dev.privateassistant.app.DeviceBenchmark#languageModel -e limit 60 -e talker off $R
adb logcat -d -s Talker:I Bench:I

# Talker quants in the app's engine. The benchmark holds the app's talker unloaded itself (settings untouched); ctx, mmap
# and drop default to the app's settings. (Done on 28 November: section 6.)
~/.cache/privateassistant-finetune/talker/llama.cpp/bin/llama-b12756/llama-quantize --allow-requantize \
  ~/.cache/privateassistant-finetune/talker/runs/talker-v2.gguf talker-v2-Q4_K_M.gguf Q4_K_M 4
llmeval/tools/tablet-llama.sh push talker-v2-Q4_K_M.gguf
adb shell am force-stop --user $U dev.privateassistant.app
for t in load replies lookup; do adb shell am instrument --user $U -w -e class dev.privateassistant.app.LlamaEngineBenchmark#$t -e model talker-v2-Q4_K_M.gguf -e libs apk -e ctx 1024 $R; done
# ...the same with -e model ../../talker.gguf (Q8_0) at -e ctx 1024 and 1536

# Raw speed: quants, q8_0 KV, mmap (shell user, app files untouched)
WHERE=tmp llmeval/tools/tablet-llama.sh install llama-b12774
WHERE=tmp llmeval/tools/tablet-llama.sh push talker-v2-Q4_K_M.gguf     # also Q5_K_M and talker-v2.gguf
WHERE=tmp llmeval/tools/tablet-llama.sh bench talker-v2-Q4_K_M.gguf -ub 64
WHERE=tmp llmeval/tools/tablet-llama.sh bench talker-v2.gguf -ub 64 -ctk q8_0 -ctv q8_0 -fa on
WHERE=tmp llmeval/tools/tablet-llama.sh bench talker-v2.gguf -ub 64 -lm mmap
adb shell rm -r /data/local/tmp/pa-llama-bench
```

## 6. Built and measured on the tablet (28 November, late)

All on the tablet (MT8189, Android 16, user 10), with the owner's settings: lookups and "Word replies with the talker"
on, Parakeet as the offline recogniser (the primary one: `speechEngine` is `moonshine`), Cori, FunctionGemma v4,
the talker `talker-v2.gguf` Q8_0. Raw outputs were kept outside the repo.

### What was built

| # | What | Where |
|---|---|---|
| Benchmarks | `LlamaEngineBenchmark` holds the app's talker unloaded in its process (`AppGraph.holdTalkerOff`, settings untouched) and takes the app's engine settings by default; `DeviceBenchmark#languageModel` and `#heatLoop` take `-e talker off` (default, FunctionGemma alone) or `on` (the app's talker loaded first). Memory lines now show anon, file and swapped | `AppTalker.kt`, `AppGraph.keepTalkerLoaded` |
| T3 | Talker context 1,024. 768 was not taken: replies have no cap on their results, and 768 saves only 28 MiB more. A request that does not fit still fails before any work, and the fixed sentences are said | `LlamaCppEngine.Config`, `EngineConfigTest` |
| T5 | No state blobs in memory: a switch of prompts restores from the file, 11–46 ms (`FILE`); `KEPT` unchanged; a copy stays in memory (`MEMORY`) only when its file could not be written | `LlamaCppEngine.ensurePrefix` |
| T2 | `mmap = true`, repacking kept, **plus the madvise patch**: `LlamaNative.dropMappedPages` drops the model file's mapped pages after the load (`Config.dropMapped`), so the 600 MB llama.cpp read in with `MAP_POPULATE` is not left in RSS and PSS. After a load the app writes one token (as on the wake word), since the first request after a load measured about 1 s slower | `pa_llama.c`, `LlamaCppEngine`, `AppGraph` |
| S2 | After teaching's example sentences, the bundled voice borrowed while a tablet voice is chosen is released; the answering voice stays | `Speaker.releaseBorrowedVoice`, `VoiceSlot.releaseUnless`, `WakeTeacher` |
| S5 | The offline recogniser loaded as Android's fallback is released after 5 minutes unused, on the microphone thread between turns; not when it is the primary recogniser | `IdleRelease`, `VoiceController.micLoop` |
| F4 | LiteRT-LM's cache in `noBackupFilesDir/litert`; caches of replaced models there, and every LiteRT cache in `cacheDir`, are deleted. On this tablet that freed **4.8 GB of flash** (12 caches of models no longer used, Gemma 4's among them, and the current one, rebuilt once in the new folder) | `LiteRtCache`, `LiteRtLlmEngine`, `AppGraph` |

S2 and S5 do nothing with the owner's present settings (Cori answers; Parakeet is the primary recogniser), so they
were checked by unit tests only.

### The app at rest: before and after

The same tablet and session, `dumpsys meminfo -d` and `/proc/<pid>/status`, MB. "Before" is the build as installed
today (the benchmark fix alone changes nothing at rest); each column is 10 minutes after a start, with FunctionGemma's
cache already built.

| | Before, as found (1 h 05 running) | Before, 10 min after a start | **After, 10 min after a start** | Change (10 min) |
|---|---|---|---|---|
| RSS | 1,277 | 2,436 | **2,208** | **−228** |
| RssAnon | 1,057 | 2,089 | **1,845** | **−244** |
| RssFile | 200 | 327 | **342** | +15 |
| VmSwap (zram) | 1,045 | 18 | **18** | |
| Anonymous in all (RssAnon + VmSwap) | 2,102 | 2,107 | **1,864** | **−243** |
| TOTAL PSS (with swapped) | 2,208 | 2,343 | **2,109** | **−234** |
| Native heap (PSS) | 1,006 + 999 swapped | 2,010 | **1,767** | **−243** |

The tablet found at 1 h had swapped half of the app out to zram (SwapFree 0.7 of 3.6 GB); zram does not compress
these weights (section 3.2), so "anonymous in all" is the figure to compare across the two.

- **−243 MB anonymous at rest**, as the parts predict: the talker's load −211 MB (context and mmap, below) and its
  state blobs −26 MB.
- F4's case was seen too: the same old build, 10 minutes after a start that rebuilt FunctionGemma's cleared cache,
  held 2,267 MB anonymous in all, 160 MB more than with the cache in place, and peaked at 2.63 GB.
- In use, after a lookup run and 60 commands, the gap stays about the same: the benchmarks below.

### The talker alone, and beside FunctionGemma

`LlamaEngineBenchmark#load` with the app's talker held off: what loading it adds to the process, MB.

| Talker settings | Anon | File | RSS | Load |
|---|---|---|---|---|
| Q8_0, context 1,536, no mmap (before) | +968 | 0 | +969 | 1.5 s |
| Q8_0, context 1,024, no mmap | +908 | 0 | +907 | 1.5 s |
| Q8_0, 1,024, mmap, pages kept | +756 | +604 | +1,360 | 1.2 s |
| **Q8_0, 1,024, mmap, pages dropped (shipped)** | **+757** | **0** | **+757** | **1.3 s** |
| Q4_K_M, 1,024, no mmap | +648 | 0 | +648 | 1.3–2.9 s |
| Q4_K_M, 1,024, mmap, pages kept | +521 | +371 | +892 | 1.1–2.5 s |
| Q5_K_M, 1,024, no mmap | +692 | 0 | +688 | 1.2–3.0 s |

In use, after the 30 lookups the shipped talker holds 20–50 MB of the file again (the embedding rows it read).

`DeviceBenchmark#languageModel`, 60 cases, the process's memory before → after (MB):

| | Before the changes | After |
|---|---|---|
| FunctionGemma alone (`-e talker off`) | RSS 1,416 → 1,615, anon 1,030 → 1,064 | RSS 1,401 → 1,620, anon 1,016 → 1,063 |
| FunctionGemma and the talker (`-e talker on`) | RSS 2,394 → 2,612, anon 2,010 → 2,058 | RSS 2,154 → 2,372, anon 1,769 → 1,820 |

FunctionGemma's own run adds about 0.2 GB of RSS (mostly its file-backed cache), not the 1.2 GB of the old figure
("653 → 1,887 MB"): that was the talker loading in the background during the run, as section 1 suspected. 60 of 60
right, 0.4–0.5 s median, either way.

### Talker quantisation on the tablet

Context 1,024. Lookups: `#lookup` over the 30 Wikipedia questions; replies: `#replies` over the 125 `ReplyCases`.

| | Lookups, first word median / p90 | Whole answer median / p90 | Replies median / p90 | Pass `ReplyGuard` |
|---|---|---|---|---|
| Q8_0, context 1,536, no mmap (before) | 1.17 / 1.93 s | 1.46 / 2.28 s | 1.06 / 1.73 s | 118 |
| Q8_0, 1,024, no mmap | 1.18 / 1.90 s | 1.48 / 2.24 s | 1.08 / 1.77 s | 118 |
| **Q8_0, 1,024, mmap (shipped)** | **1.15–1.16 / 1.86–1.90 s** | **1.45–1.48 / 2.20–2.24 s** | **1.09 / 1.77 s** | **118** |
| Q4_K_M | 1.29–1.38 / 2.13–2.15 s ✗ | 1.59–1.69 / 2.41–2.48 s | 1.11 / 1.88 s | 120 |
| Q5_K_M | 1.69 / 2.68 s ✗ | 2.04 / 3.15 s | 1.30 / 2.37 s ✗ | 120 |

- **Decision: Q8_0 stays.** Q4_K_M meets the replies bar and the Mac quality bars, but misses the lookup bar (first
  word ≤ 1.2 s) in all three runs, bracketed by Q8_0 runs at 1.15 and 1.16 s. It reads the request about 7% slower on
  this chip (67 against 72 tokens/s), and the lookup's first word is mostly reading. Q5_K_M is slower still.
- The files are kept on the owner's Mac beside `talker-v2.gguf` and published beside it in the talker's Hugging Face
  repository (`Feleir/privateassistant-talker-qwen3-0.6b-gguf`), but not pinned by the app:
  `talker-v2-q4km.gguf` 396,704,704 bytes, SHA-256 `59071372038b21c0a0bbf59e9b6348c6a5f92d382b78b2fc6dbf9f3fb176a457`;
  `talker-v2-q5km.gguf` 444,414,912 bytes, `c7afff52df4af5dd5f843fd8d5efa05f419cba2667209d08457249e5a7392369`.
- What is left for the talker: T7 (unload when idle) and T4 (q8_0 KV), neither tried here; Q4_0 is the fast quant
  the Mac found, at the cost of more wrong answers spoken.
- Not answered: whether zram writes back to flash (section 3.2). `/sys/block/zram0/*` is not readable from the adb
  shell on this Fire OS build; `/proc/meminfo` shows 3.6 GB of swap.

## 7. Shipped-stack verification on the tablet (30 November 2026)

Measured on the same tablet (MT8189, Android 16, user 10) with the shipped models installed together: **FunctionGemma
v7** (`command.litertlm`, 301 MB, `3b6070a6…7e40`), **talker-v2** (`talker.gguf`, 639 MB, Q8_0, context 1,024, mmap,
pages dropped), command model iteration 13, and Parakeet TDT 0.6B v2 as the offline recogniser.

| Benchmark / snapshot | Result | Memory (MB) |
|---|---|---|
| **App at rest** (~57 min uptime, everything loaded) | System `MemAvailable` 2,161 / `MemTotal` 7,387 MB; `SwapFree` 1,540 / 3,669 MB | **TOTAL PSS 2,103** (Native Heap PSS 1,782, SwapPss 40); RSS 1,598 (anon 1,329, file 243, shmem 27), VmSwap 568 |
| **FunctionGemma v8 alone** (`DeviceBenchmark#languageModel -e limit 60 -e talker off`, 1 Dec) | **60 / 60 right (100%)**; median **0.5 s**, slowest tenth > **0.5 s**; load **0.2 s**, load+instructions **0.6 s**; reads **410 tok/s**, writes **36.2 tok/s**, first word **0.4 s**; thermal 0 | before RSS 1,460 (anon 1,027, file 412, swapped 24, PSS 1,285) → after RSS 1,673 (peak 2,135; anon 1,075, file 576, swapped 24, PSS 1,502) |
| **FunctionGemma v7 alone** (`DeviceBenchmark#languageModel -e limit 60 -e talker off`, 30 Nov) | **60 / 60 right (100%)**; median **0.5 s**, slowest tenth > 0.6 s; load **0.2 s**, load+instructions **0.6 s**; reads **422 tok/s**, writes **35.2 tok/s**, first word **0.4 s**; thermal 0 | before RSS 1,465 (anon 1,034, file 409, swapped 24, PSS 1,284) → after RSS 1,677 (peak 2,425; anon 1,084, file 572, swapped 24, PSS 1,114) |
| **FunctionGemma v7 beside the talker** (`-e limit 60 -e talker on`) | **60 / 60 right (100%)**; median **0.5 s**, slowest tenth > **0.5 s**; load **0.2 s**, load+instructions **0.6 s**; reads **424 tok/s**, writes **35.7 tok/s**, first word **0.4 s**; thermal 0 | before RSS 2,227 (anon 1,794, file 411, swapped 24, PSS 2,047) → after RSS 2,433 (peak 2,478; anon 1,837, file 575, swapped 24, PSS 2,258) |
| **Talker replies** (`LlamaEngineBenchmark#replies`, 125 `ReplyCases`, shipped config) | **118 / 125 pass `ReplyGuard`** (94 reworded, 109 < 2 s); median **1.16 s**, p90 **1.91 s**; first word median 0.51 s, p90 0.70 s; reads 69 tok/s, writes 18.0 tok/s; load 2.47 s | after RSS 2,246 (peak 2,796; anon 1,799, file 426, swapped 24), PSS 2,067 |
| **Talker lookups** (`LlamaEngineBenchmark#lookup`, 30 questions, shipped config) | first word median **1.17 s**, p90 1.96 s; whole answer median **1.49 s**, p90 2.35 s | after RSS 2,265 (peak 2,829; anon 1,800, file 444, swapped 24), PSS 1,683 |

**Flash footprint** on the tablet: APK ~416 MB, `files/models/command.litertlm` 301 MB (287 MiB),
`files/models/talker.gguf` 639 MB (610 MiB), `no_backup/litert` cache 273 MB (260 MiB), `files/llama-state` 26 MiB —
about 1.24 GB of model and cache storage beyond the APK. FunctionGemma v7 matches v4's 0.5 s median latency and
+0.2 GB RSS footprint with zero thermal throttling, both alone and beside the resident talker.
