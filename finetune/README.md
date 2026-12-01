# Fine-tuning: FunctionGemma and the talker

Scripts to train the assistant's two language models on a MacBook (Apple silicon) and convert them for the app:
**FunctionGemma 270M**, the command tier (`.litertlm`, LiteRT-LM), and **the talker**, Qwen3-0.6B (`.gguf`,
llama.cpp). Results and decisions are in [docs/MODEL-PLAN.md](../docs/MODEL-PLAN.md) and
[docs/TALKER.md](../docs/TALKER.md). No weights or generated data are committed; everything below writes under
`~/.cache/privateassistant-finetune/`.

## Current (1 December 2026)

- **FunctionGemma v8** is pinned (`87e2ecbe…5dee0`, int8, `commandData = 8`): data v8 (`what_to_watch`, expanded
  `search_tv` and `tv_near_miss`, round 6's recipe), cleared every part of its pre-set bar over v7 and benchmarked on
  the tablet on 1 December (60/60 right, 0.5 s median, +213 MB RSS). It replaced v7 (`3b6070a6…7e40`), which replaced
  v6 (`ca91e617…c513`) ([docs/MODEL-PLAN.md](../docs/MODEL-PLAN.md), "FunctionGemma data v8").
- **The talker** is `talker-v2.gguf` (`6ebaac3f…920b`): round 2 of the commands under "The talker".
- Both are published on Hugging Face (`Feleir/privateassistant-functiongemma-home`,
  `Feleir/privateassistant-talker-qwen3-0.6b-gguf`; the BERT command model, which stays in the APK, as
  `Feleir/privateassistant-command-bert-l4-h256`), and the app downloads them from the upload's commit, checked
  against their SHA-256 ([docs/PUBLISHING-MODELS.md](../docs/PUBLISHING-MODELS.md), "After the upload"). By hand
  instead: [docs/TESTING.md](../docs/TESTING.md), "Installing the command tier" and "Installing the talker".

## Files

| File | What it does |
|---|---|
| `generate_data.sh` | FunctionGemma training conversations (JSONL) from the app's own prompt builder and tools on random homes (`llmeval/.../TrainingData.kt`). The built-in evaluation templates are always held out (any request matching one, with any names, is dropped); further files passed are held out too. `--format compact`: the short prompt and compact command lines |
| `train.py` | LoRA (`--lora-r`, default 16) or `--full` fine-tuning with transformers + peft, one example per model turn, loss on that turn only. `--freeze-embeddings`, `--bucket N` (pads batch shapes so the MPS allocator's cache stops growing; same loss), `--save-every N`. Never applies a non-finite step, and stops if the weights stop being finite. `--device cpu\|cuda\|mps` |
| `dev_eval.py` | Exact match of a checkpoint's compact answers on a dev split, per kind of request, with transformers (before conversion) |
| `convert_functiongemma.py` | FunctionGemma checkpoint → `.litertlm` the way Google's FunctionGemma notebook does it (litert-torch's Gemma 3 270M, int8, KV cache 1,024). `--prefill 32,64,128,256` writes four prefill signatures. Runs on macOS arm64 |
| `talker_*.py`, `talker_*.sh` | The talker's data, teacher, training, conversion and evaluation ("The talker" below) |
| `render.py`, `convert.py`, `make_notebook.py` → `colab_finetune.ipynb` | The native tool-call format and other models ("Native format and other models" below) |
| `publish_hf.py`, `model-cards/` | Stages the three models (and optionally data v6) for Hugging Face with their cards and licence files, and checks every SHA-256 against the app's pins. A dry run by default; `--upload` uploads (first done on 29 November 2026; [docs/PUBLISHING-MODELS.md](../docs/PUBLISHING-MODELS.md)) |

## Setup on macOS

Use an arm64 Python 3.12: an x86_64 Intel Homebrew Python runs under Rosetta with no MPS and no current torch
wheels, and 3.15 has no torch wheels. Two virtualenvs, because TensorFlow's LLVM collides with litert-converter's.
Each has a requirements file, the `pip freeze` of the venv the shipped models were made in (every package pinned,
the ones below included):

```
~/.local/bin/uv python install 3.12
PY="$(~/.local/bin/uv python find --managed-python 3.12)"
# training: torch 2.10.0, transformers 5.24.0, peft 0.22.0, accelerate, jinja2, sentencepiece
"$PY" -m venv ~/.cache/privateassistant-finetune-venv
~/.cache/privateassistant-finetune-venv/bin/pip install -r finetune/requirements-train.txt
# FunctionGemma conversion (no TensorFlow): torch 2.10.0, transformers 5.24.0, litert-torch 0.10.0,
# litert-lm-builder 0.18.1, jax and jaxlib 0.8.3, sentencepiece
"$PY" -m venv ~/.cache/privateassistant-convert-venv
~/.cache/privateassistant-convert-venv/bin/pip install -r finetune/requirements-convert.txt
```

`generate_data.sh` needs JDK 17 (21 works). Scoring (`llmeval`) runs on the Mac: litertlm-jvm ships macOS arm64
natives. FunctionGemma's base, `google/functiongemma-270m-it`, is gated: accept the Gemma licence on Hugging Face and
log in (`huggingface-cli login`) first.

**The GPU lock.** When another job trains on the same Mac's MPS (the talker, or the teacher), take the shared lock
around every MPS run: `until mkdir ~/.cache/privateassistant-finetune/gpu.lock 2>/dev/null; do sleep 60; done`, and
`rm -rf` it afterwards. `talker_train.sh` and `talker_teacher.sh` take it themselves.

## FunctionGemma: a training round

The model answers in the compact format `CompactCalls.parse` reads (`tool key=value`, one per line, or `none`,
`ask(question)`, `chat`, `reply`), from `CompactFormat.shortPrompt` (the home's names, no tool declarations):

```
<bos><start_of_turn>developer
Home commands: answer with command lines (tool key=value), or none, ask(question) or chat.
Lights: Sofa Globe, Leo's Room Cabinet Lights, Island Arc Lamp, Living Room Bulb
Light groups: Accent Lights
Rooms: Leo's Room, Living Room
Scenes: Away, Morning, Cosy Evening, Good Night
There is one TV.
TV apps: Netflix, Crunchyroll, BBC iPlayer, Tubi
Routines: Goodnight, Good morning, Lights at sunset, Wake-up light, Coming Home, Story Time<end_of_turn>
<start_of_turn>user
Now: Wednesday 14 October 2026, 08:24
Request: light up the lights in the living room<end_of_turn>
<start_of_turn>model
```
target: `control_lights target="Living Room" action=on<end_of_turn>`

LiteRT-LM's built-in FunctionGemma template renders a system instruction with no tools as the same `developer`
turn, so the tablet sees exactly the trained text. Targets are written by `CompactFormat.write`, the inverse of the
parser (round trip unit-tested over every tool).

Round 6's commands (data v6); a new round renames `6` and adds any new blind set to `H`. Round 7 (data v7) ran them so,
with `evaluation/blind6/cases.json` in `H`, the targets split of the data v7 kinds, no int4 file, and `llmeval
--command-data 6` for fg-v6 and `7` for fg-v7 (the tools each file is given, as in the app):

```
F=~/.cache/privateassistant-finetune; V=~/.cache/privateassistant-finetune-venv/bin/python
# 1. data: 24,000 training and 1,500 dev requests; every blind set and the TV-names set held out (as requests and,
#    from data v6, as earlier turns); then a 150-a-kind split of the round's target kinds from a seed-3 file
H="evaluation/blind1/cases.json evaluation/blind2/cases.json evaluation/blind3/cases.json evaluation/blind4/cases.json evaluation/blind5/cases.json nlu/data/tv-names-test.json"
finetune/generate_data.sh 24000 $F/compact6-train.jsonl 1 --format compact $H
finetune/generate_data.sh 1500 $F/compact6-dev.jsonl 2 --format compact $H
finetune/generate_data.sh 30000 $F/compact6-targets-all.jsonl 3 --format compact $H
#    (kept: routine_greeting, tv_alone, comparison, routine_words, tv_named_lights, routine, the first 150 of each,
#    as compact6-targets-dev.jsonl; then a check that no request or earlier turn equals a blind sentence)

# 2. train from the base checkpoint (under the GPU lock): about 2–3 h on an M2
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.8 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 $V finetune/train.py \
    --base google/functiongemma-270m-it --data $F/compact6-train.jsonl --out $F/runs/fg-v6 \
    --full --freeze-embeddings --lr 3e-5 --schedule cosine --batch 2 --grad-accum 16 --epochs 1 \
    --attn eager --device mps --save-every 100 --bucket 32

# 3. exact match on this round's and the last round's dev splits, before converting
$V finetune/dev_eval.py --model $F/runs/fg-v6 --data $F/compact6-dev.jsonl
$V finetune/dev_eval.py --model $F/runs/fg-v6 --data $F/compact5-dev.jsonl

# 4. convert: int8, KV cache 1,024, four prefill sizes (about 1.3 min, 9.3 GB peak, 300,822,656 bytes); and, tried
#    in round 6, dynamic int4 (160,820,032 bytes with --context 512, which proved too small: docs/MODEL-PLAN.md)
C=~/.cache/privateassistant-convert-venv/bin/python
$C finetune/convert_functiongemma.py --model $F/runs/fg-v6 --out $F/runs/fg-v6-litertlm-mp --name functiongemma-home --prefill 32,64,128,256
$C finetune/convert_functiongemma.py --model $F/runs/fg-v6 --out $F/runs/fg-v6-litertlm-int4 --name functiongemma-home \
    --prefill 32,64,128,256 --quant dynamic_int4_block32 --context 512

# 5. score the pinned file and the new ones the same way: model alone and whole stack, the readable sets, the blind
#    sets (whole stack, totals only; record each use in the set's README) and the dev splits per kind
./gradlew :llmeval:installDist
L=llmeval/build/install/llmeval/bin/llmeval; M=$F/runs/fg-v6-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm
$L --model $M --format short --label fg-v6 --out $F/runs/llmeval6-fg-v6-builtin
$L --model $M --format short --rules on --label fg-v6 --out $F/runs/llmeval6-fg-v6-stack
$L --model $M --format short --rules on --label fg-v6 --cases nlu/data/tv-names-test.json \
    --home nlu/data/tv-names-quirks.json --out $F/runs/llmeval6-fg-v6-stack-tvnames
$L --model $M --format short --rules on --label fg-v6 --cases nlu/data/remarks-dev.json --out $F/runs/llmeval6-fg-v6-stack-remarks
for b in 5 2 3 4; do $L --model $M --format short --rules on --label fg-v6 --cases evaluation/blind$b/cases.json \
    --home evaluation/blind$b/home.json --out $F/runs/llmeval6-fg-v6-stack-blind$b; done
# the dev splits on the converted file (dev_eval.py's measures; works for a file with no checkpoint, such as fg-v4's)
for s in compact6-dev compact6-targets-dev compact5-dev; do $L --dev-split $F/$s.jsonl --model $M --out $F/runs/dev6-fg-v6-$s; done
```

The bar a round must clear is in [docs/MODEL-PLAN.md](../docs/MODEL-PLAN.md), "How a new model is judged". A file
that clears it is pinned in `ModelCatalog.COMMAND_TIER` (SHA-256 and size) and installed as `files/models/command.litertlm`.

**Differences from Google's recipe** (gemma-cookbook, "Finetune FunctionGemma 270M for Mobile Actions"), each
measured on the M2:
- `--freeze-embeddings`: the tied 262k-token embedding is 168M of the 270M weights. Training it too needs ~10 GB of
  MPS memory with AdamW in float32. The other 100M weights train fully.
- float32 on MPS, not bfloat16; no TRL (`train.py`'s own loop does the same completion-only loss).
- lr 3e-5 rather than 1e-5: a new output format with frozen embeddings.
- batch 2 × grad-accum 16 with `--bucket 32` from round 3 on: data v3's six-line answers ran out of MPS memory at
  4 × 8, and without bucketing the allocator's cache grew with every new batch shape.
- Conversion is Google's own (int8, KV cache 1,024, `function_gemma` model type), with four prefill signatures:
  LiteRT-LM pads each prompt chunk to a signature, so with only 256 a 35-token request cost a 256-token prefill.

### Measured rounds

| Round | Data | Requests, steps | Per step | Time | MPS memory, peak footprint | Notes |
|---|---|---|---|---|---|---|
| v1 (25 Nov) | v1 | 20,000, 625 | 12.5 s | 2 h 5 min | 4–8.6 GB, 13.9 GB | batch 4 × 8, prefill 256 only, 284 MB |
| v2 (26 Nov) | v2 | 24,000, 750 | 9.2 s | 1 h 55 min | 6.3 GB, 14.4 GB | a first attempt was lost to a Metal "GPU Hang" with NaN steps |
| v3 (27 Nov) | v3 | 24,000, 750 | 9.7 s | 2 h 2 min | 3.3–4.6 GB, 10.3 GB | batch 2 × 16, `--bucket 32`, watermark 0.8 |
| v4 (27 Nov) | v4 | 24,000, 750 | 17.8 s | 3 h 42 min | 3.5–4.5 GB, 10.1 GB | shared Mac; pinned until 29 Nov |
| v5 (28 Nov) | v5 | 24,000, 750 | 13.1 s | 2 h 44 min | 4.2–4.4 GB, 10.2 GB | not shipped |
| v6 (29 Nov) | v6 | 24,000, 750 | 10.2 s | 2 h 7 min | 3.9–4.5 GB, 10.4 GB | int8 (`ca91e617…c513`), replaced by v7; int4 + KV 512 file 160.8 MB, not shipped |
| v7 (29 Nov) | v7 | 24,000, 750 | 10.3 s | 2 h 8 min | 3.7–5.5 GB, 10.4 GB | int8 (`3b6070a6…7e40`, `commandData = 7`), replaced by v8 |
| v8 (1 Dec) | v8 | 24,000, 750 | 11.75 s | 2 h 27 min | 3.8–4.5 GB, 10.35 GB | **pinned** (int8, `87e2ecbe…5dee0`, `commandData = 8`): adds `what_to_watch`; cleared every criterion over v7 |

The data versions held out the built-in cases and every blind set that existed: sets 1–2 for v2, 1–3 from v3, and
the TV-names set from v5, all five from v6. Blind set 4 did not exist when v5's data was made. From v6 a held-out
sentence also drops an example that has it as an earlier turn, and a check after generating found no request or
earlier turn equal to a blind sentence.

## The talker

The talker ([docs/TALKER.md](../docs/TALKER.md)) is fine-tuned on its two jobs in the exact text the app's llama.cpp
engine sends (`ChatFormat.CHATML_NO_THINK`: `ModelReplyWriter.SYSTEM_PROMPT` + `render`,
`ModelLookupAnswerer.INSTRUCTIONS` + `request`), and shipped as a GGUF Q8_0 like Qwen's own file.

| File | What it does |
|---|---|
| `llmeval --reply-data N --out F` | Reply-writer inputs from the real tools on `TrainingData`'s random homes: singles, combinations, failures, questions back, status, lists, alarms, reminders, weather and kitchen answers. Requests equal to a `ReplyCases` request are dropped |
| `llmeval --check-replies F --out F` / `--check-lookups` | The app's `ReplyGuard` / `LookupGuard` on every candidate target |
| `talker_wiki.py` | Article leads from Wikimedia's dump (`wikimedia/wikipedia` 20231101.en, CC BY-SA), with a kitchen / general / other topic; the fixture's articles are never used. A local BM25 search over the leads stands in for Wikipedia's search |
| `talker_teacher.py`, `talker_teacher.sh` | A local teacher, Qwen3-4B GGUF (`TEACHER=` another GGUF), in llama-server on Metal under the GPU lock: reply candidates, answered and unanswered questions per article, and a judge ("does this text answer this question?") |
| `talker_pairs.py` | Round 1's question + text pairs and their labels: own (answer), nearmiss (same subject), other (another category's article), search (the local search's top hit, labelled by the judge) |
| `talker_round2.py` | Round 2's lookups: every intro as the app reads it, round 1's lookups rewritten to it, same-name and broader pages, number questions, the local top-3 search ranked as `LookupRanking` ranks, and the labels |
| `talker_data.py` | The training rows (`prompt`, `target` ending in `<|im_end|>`); the instructions come from `llmeval --print-prompts` ("The prompts" below) |
| `talker_train.sh` | `train.py` LoRA under the GPU lock, then `talker_convert.sh` |
| `talker_convert.sh` | Merged checkpoint → GGUF Q8_0 with llama.cpp b12756's `convert_hf_to_gguf.py`, leaving out the tied `lm_head.weight` so the file has Qwen's 310 tensors and size |
| `talker_merge.py` | Merges a step-N adapter on the CPU, to convert a checkpoint |
| `talker_eval.py`, `talker_score.py`, `talker_evaluate.sh` | The app's prompts and sampler through llama-server's raw `/completion`: the fixture (3 runs), `ReplyCases` (`llmeval --writer --llama-url`) and the dev splits, scored by the app's guards |
| `talker_latency.py` | The tablet reply-time estimate: request tokens at 71 a second plus reply tokens at 20.7, with a constant matched to the untrained model |

**Tools and the teacher**, once:

```
T=~/.cache/privateassistant-finetune/talker; D=$T/data
# llama.cpp b12756 for macOS (llama-server, and the converter's source) and the converter's own pinned venv
gh release download b12756 --repo ggml-org/llama.cpp -p 'llama-b12756-bin-macos-arm64.tar.gz' -D $T/llama.cpp
mkdir -p $T/llama.cpp/bin && tar xzf $T/llama.cpp/llama-b12756-bin-macos-arm64.tar.gz -C $T/llama.cpp/bin
curl -L https://github.com/ggml-org/llama.cpp/archive/refs/tags/b12756.tar.gz | tar xz -C $T/llama.cpp
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv $T/gguf-venv
$T/gguf-venv/bin/pip install -r $T/llama.cpp/llama.cpp-b12756/requirements/requirements-convert_hf_to_gguf.txt
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv $T/data-venv && $T/data-venv/bin/pip install pyarrow
# the teacher: Qwen/Qwen3-4B-GGUF at bc64014, SHA-256 7485fe6f…34fdf5
curl -L -o $T/teacher/Qwen3-4B-Q4_K_M.gguf https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/bc640142c66e1fdd12af0bd68f40445458f3869b/Qwen3-4B-Q4_K_M.gguf
# the prompts, as the app gives them
./gradlew -q :llmeval:installDist && llmeval/build/install/llmeval/bin/llmeval --print-prompts build/prompts
```

The app's llama.cpp is v1.1.0; it loads files converted by b12756, whose CPU backend is the same
([docs/MODEL-PLAN.md](../docs/MODEL-PLAN.md), "The llama.cpp engine").

### Round 1: `talker-v1.gguf`

Round 2 builds on round 1's outputs (the replies, the articles, the checked lookups), so a full rebuild runs both.

```
# 1. reply inputs (train seed 11, dev seed 2024) and acknowledgements
llmeval/build/install/llmeval/bin/llmeval --reply-data 6000 --seed 11 --out $D/reply-cases.jsonl
llmeval/build/install/llmeval/bin/llmeval --reply-data 400 --seed 2024 --out $D/reply-dev-cases.jsonl && head -200 $D/reply-dev-cases.jsonl > $D/reply-dev200.jsonl
#    (1,600 of the 6,000 went to the teacher: single 650, combined 650, failure 250, partial 300, lookup 350, ask 200, shuffled, first 1,600)
python3 -I finetune/talker_data.py ack-cases $D/ack-cases.jsonl
llmeval/build/install/llmeval/bin/llmeval --check-replies $D/ack-cases.jsonl --out $D/ack-checked.jsonl

# 2. article leads: shards 0 and 1 (the oldest, best-known pages) and 3 and 17 of 20231101.en
for i in 00000 00001 00003 00017; do curl -L -o $T/wiki-dump/train-$i.parquet \
  https://huggingface.co/datasets/wikimedia/wikipedia/resolve/b04c8d1ceb2f5cd4588862100d08de323dccfbaa/20231101.en/train-$i-of-00041.parquet; done
$T/data-venv/bin/python -I finetune/talker_wiki.py dump $D/wiki-a.jsonl $T/wiki-dump/train-0000{0,1}.parquet --kitchen 900 --general 850 --other 200
$T/data-venv/bin/python -I finetune/talker_wiki.py dump $D/wiki-b.jsonl $T/wiki-dump/train-000{03,17}.parquet --kitchen 550 --general 0 --other 100
#    (merged into wiki-articles.jsonl with ids w00000…, .corpus files concatenated; 650 of them, kitchen 650 /
#    general 450 / other 150 shuffled, went to the teacher, which was stopped after 401)

# 3. the teacher, under the GPU lock (questions -> pairs -> judge -> replies)
TEACHER=$T/teacher/Qwen3-4B-Q4_K_M.gguf CTX=8192 finetune/talker_teacher.sh \
    questions $D/wiki-questions-in650.jsonl $D/wiki-questions-out.jsonl \
    sh "python3 -I finetune/talker_pairs.py pairs $D/wiki-questions-out.jsonl $D/pairs-all.jsonl --random-share 0.35 &&
        python3 -I finetune/talker_pairs.py to-search $D/wiki-questions-out.jsonl $D/search-in.jsonl --count 300 &&
        python3 -I finetune/talker_wiki.py local-search $D/wiki-articles.jsonl $D/search-in.jsonl $D/search-out.jsonl &&
        python3 -I finetune/talker_pairs.py searched $D/search-out.jsonl $D/pairs-search.jsonl &&
        python3 -I finetune/talker_pairs.py judge-in $D/pairs-all.jsonl $D/pairs-search.jsonl $D/judge-in.jsonl" - \
    judge $D/judge-in.jsonl $D/judge-out.jsonl \
    replies $D/reply-teacher-in2400.jsonl $D/reply-teacher-out.jsonl

# 4. checked targets -> training rows
python3 -I finetune/talker_pairs.py assemble $D/pairs-all.jsonl $D/pairs-search.jsonl $D/judge-out.jsonl $D/lookups.jsonl
llmeval/build/install/llmeval/bin/llmeval --check-lookups $D/lookups.jsonl --out $D/lookups-checked.jsonl
python3 -I finetune/talker_data.py lookups $D/lookups-checked.jsonl $D/lookup-train.jsonl $D/lookup-dev.jsonl --max-other 400
llmeval/build/install/llmeval/bin/llmeval --check-replies $D/reply-teacher-out.jsonl --out $D/reply-checked.jsonl
python3 -I finetune/talker_data.py replies $D/reply-checked.jsonl $D/reply-train.jsonl
python3 -I finetune/talker_data.py replies $D/ack-checked.jsonl $D/ack-train.jsonl
python3 -I finetune/talker_data.py merge $D/talker-train.jsonl $D/reply-train.jsonl $D/ack-train.jsonl $D/lookup-train.jsonl

# 5. LoRA r 32 / alpha 64, all projections, lr 2e-4 cosine, 2 epochs of 16 rows, eager attention, batch 4; then GGUF Q8_0
finetune/talker_train.sh $D/talker-train.jsonl $T/runs/talker-v1

# 6. evaluation on the Mac (CPU llama-server, context 1536, ubatch 64), Qwen's untrained Q8_0 file as the baseline
finetune/talker_evaluate.sh /path/to/Qwen3-0.6B-Q8_0.gguf base
finetune/talker_evaluate.sh $T/runs/talker-v1.gguf talker-v1
~/.cache/privateassistant-finetune-venv/bin/python finetune/talker_latency.py $T/eval/writer-base/writer-cases.json $T/eval/writer-talker-v1/writer-cases.json
# a step-N adapter instead: merge on the CPU, then convert
~/.cache/privateassistant-finetune-venv/bin/python finetune/talker_merge.py --base Qwen/Qwen3-0.6B \
    --adapter $T/runs/talker-v1/step-300/adapter --out $T/runs/talker-v1/step-300/merged
finetune/talker_convert.sh $T/runs/talker-v1/step-300/merged $T/runs/talker-v1/step-300.gguf
```

Measured: the teacher at 4.8 tokens a second per slot on a busy Mac (401 articles' questions 1 h, 1,688 judge calls
45 min, 1,600 reply cases 55 min); training 3,871 rows, 484 steps, 21.3 s a step, 2 h 52 min, 4.0–5.5 GB of MPS
memory; conversion under a minute, 639,446,976 bytes.

### Round 2: `talker-v2.gguf` (shipped)

The lookups move to the text the app sends (the intro's first paragraph without brackets) and gain related but wrong
pages and number questions; the replies are round 1's. `talker_round2.py`'s seeds are fixed in the code, and so is
its port of `LookupRanking`: a frozen copy of the English pack's ranking words (`lookup.json`), so that a rerun after a
pack edit gives the same data. `python3 -I finetune/talker_round2.py check-pack` (and a warning at the start of every
command) says when the pack no longer matches the copy.

```
# 1. every intro in the four shards, as WikipediaSearch.introText makes it (539,237)
$T/data-venv/bin/python -I finetune/talker_round2.py intros $D/r2-intros.jsonl $T/wiki-dump/train-000{00,01,03,17}.parquet
# 2. round 1's checked lookups on the new text: kept, or answers on a changed text to judge again
python3 -I finetune/talker_round2.py transform $D/r2-intros.jsonl $D/lookups-checked.jsonl $D/r2-keep.jsonl $D/r2-rejudge.jsonl
# 3. subjects with a same-name page (film, adaptation, company, product, game) or a broader page; number articles
python3 -I finetune/talker_round2.py bases $D/r2-intros.jsonl $D/wiki-articles.jsonl $D/r2-bases.jsonl $D/r2-numbers.jsonl --bases 260 --numbers 200
# 4. the teacher under the GPU lock: questions, number questions, the pairs (and the local top-3 search), the judge
TEACHER=$T/teacher/Qwen3-4B-Q4_K_M.gguf CTX=8192 finetune/talker_teacher.sh \
    questions $D/r2-bases.jsonl $D/r2-bases-q.jsonl \
    numbers $D/r2-numbers.jsonl $D/r2-numbers-q.jsonl \
    sh "python3 -I finetune/talker_round2.py pairs $D/r2-intros.jsonl $D/r2-bases-q.jsonl $D/r2-numbers-q.jsonl \
          $D/wiki-questions-out.jsonl $D/lookups-checked.jsonl $D/r2-pairs.jsonl \
          --corpus $D/wiki-articles.jsonl --corpus $D/wiki-articles.jsonl.corpus --search 900 &&
        cat $D/r2-rejudge.jsonl $D/r2-pairs.jsonl > $D/r2-judge-in.jsonl" - \
    judge $D/r2-judge-in.jsonl $D/r2-judge-out.jsonl
# 5. labels, the app's guard, training rows (capped per kind), merged with round 1's replies and acknowledgements
python3 -I finetune/talker_round2.py assemble $D/r2-judge-out.jsonl $D/r2-pairs.jsonl.own $D/r2-keep.jsonl $D/r2-lookups.jsonl
llmeval/build/install/llmeval/bin/llmeval --check-lookups $D/r2-lookups.jsonl --out $D/r2-lookups-checked.jsonl
python3 -I finetune/talker_data.py lookups $D/r2-lookups-checked.jsonl $D/r2-lookup-train.jsonl $D/r2-lookup-dev.jsonl --max-other 150 \
    --caps "answer own 700,answer rejudge 507,decline samename 550,decline search 450,decline nearmiss 400"
python3 -I finetune/talker_data.py merge $D/talker-train-r2.jsonl $D/reply-train.jsonl $D/ack-train.jsonl $D/r2-lookup-train.jsonl
# 6. round 1's recipe (seed 0, train.py's default), then GGUF Q8_0
finetune/talker_train.sh $D/talker-train-r2.jsonl $T/runs/talker-v2
# 7. evaluation as round 1, on the new dev split, with the replay's answers; v1 on the same dev split
LOOKUP_DEV=$D/r2-lookup-dev.jsonl finetune/talker_evaluate.sh $T/runs/talker-v2.gguf talker-v2 8195
PARTS=lookupdev LOOKUP_DEV=$D/r2-lookup-dev.jsonl finetune/talker_evaluate.sh $T/runs/talker-v1.gguf v1-r2dev 8194
~/.cache/privateassistant-finetune-venv/bin/python finetune/talker_latency.py $T/eval/writer-final/writer-cases.json $T/eval/writer-talker-v2/writer-cases.json
cp $T/eval/talker-v2-top3-answers.jsonl llmeval/tools/general-questions-talker-v2-answers.jsonl
LOOKUP_REPLAY=$PWD/llmeval/tools/general-questions-talker-v1-answers.jsonl ./gradlew :llmeval:test --tests '*LookupReplayTest*' --rerun
cp llmeval/build/reports/lookup-replay.md replay-v1.md     # then the same with ...-talker-v2-answers.jsonl -> replay-v2.md
python3 -I finetune/talker_score.py replay replay-v1.md replay-v2.md
```

`--rerun`: Gradle does not see a changed `LOOKUP_REPLAY` and would otherwise report the previous replay.

Measured: the teacher took 35 min for 390 articles' questions, 11 min for 200 articles' number questions and 92 min
for 4,842 judge calls; training 5,085 rows, 636 steps, 16.0 s a step, 2 h 50 min, 3.5–4.9 GB of MPS memory; conversion
under a minute, 639,446,976 bytes, SHA-256 `6ebaac3f…920b`. A file that clears the bars is pinned in
`ModelCatalog.TALKER` once it is uploaded to the talker's Hugging Face repository (`publish_hf.py`), with the
upload's pinned address; before that it is copied onto the tablet by hand.

### The prompts: `llmeval --print-prompts`

The instructions are not Kotlin literals: the parts a language translates are in
`core/src/main/resources/lang/<tag>/prompts.properties`, and the app's code puts them together. The training scripts
ask the app for them:

```
./gradlew -q :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --print-prompts build/prompts [--language en]
# build/prompts/reply.system.txt   ModelReplyWriter.SYSTEM_PROMPT
# build/prompts/lookup.system.txt  ModelLookupAnswerer.INSTRUCTIONS, with replies.properties' lookup.decline in it
# build/prompts/chat.system.txt    CompactEngine.CHAT_PROMPT (llmeval's --chat-model)
```

Each file is the exact text, UTF-8, with no new line added (`PromptFilesTest` checks them against the golden copies
the app's tests hold). `talker_data.py` reads them from `TALKER_PROMPTS` (default `build/prompts`), and
`talker_eval.py` and `llmeval/tools/lookup_top3.py` import them from it. Both are byte for byte what rounds 1 and 2
trained on. `DECLINE` in `talker_data.py` is the same sentence as `lookup.decline` in `replies.properties`.

The requests' labels are the same in every language and are not part of the pack: `Question:` and `Text:`
(`ModelLookupAnswerer.QUESTION`, `TEXT`), and `Request:`, `Results:`, `done:`, `failed:`, `Reply:`
(`ModelReplyWriter.Labels`). FunctionGemma's data never reads the sources: `TrainingData` renders every prompt
through the app's code, in the pack `--language` chooses.

## Native format and other models

The first pipeline (24 November) trained on the app's native tool calls, with ~1,050 tokens of tool declarations in
every prompt. The app no longer uses that format, but the scripts still work:

- `render.py` renders a conversation exactly as LiteRT-LM shows it to a model (`--show 2` prints examples,
  `--count-tokens` lengths);
- `convert.py` converts any merged checkpoint with Google's `litert-torch export_hf` (int8, 2,048-token context,
  `--model-type function_gemma`, `--template-from FILE.litertlm`). It imports TensorFlow, so run it on Linux or Colab
  (`colab_finetune.ipynb`, made by `make_notebook.py`), with `pip install "litert-torch==0.10.0"
  "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" tensorflow-cpu` and `--lightweight`.
- Two traps it handles: FunctionGemma's Hugging Face Jinja template must not be shipped inside the `.litertlm` (it
  breaks every conversation; LiteRT-LM's built-in formatter is used instead), and tool results are rendered from the
  object the app sends, not from a JSON string.

## Version pins that matter (found the hard way)

- `litert-lm-builder==0.18.1`: 0.19 and 0.20 removed `TfLiteModelType`, which litert-torch 0.10 uses when packaging.
- `jax==0.8.3`: with jax 0.12 the Gemma (GELU) models fail with `failed to legalize operation 'vhlo.fma_v1'`.
- `torch` 2.10–2.14: torchao 0.18 (pulled by litert-torch) needs `torch.nn.functional.ScalingType`, missing in 2.9.
- `tensorflow-cpu` (for `convert.py` only): imported unconditionally by litert-torch's exporter registry. Never
  install it in the FunctionGemma conversion venv.
- `--lightweight` (`convert.py`) converts a 270M–600M model in about 2 minutes; the default path ran out of memory on
  a 15 GB machine.
- llama.cpp b12756's converter venv (transformers 4.57.6, torch 2.11) for the talker: transformers 5 re-saves
  `tokenizer_config.json` in a form 4.57 cannot read, so `talker_convert.sh` uses the base's config and tokenizer
  files.
