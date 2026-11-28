# Fine-tuning the second-stage model

Scripts to fine-tune a small tool-calling model (FunctionGemma 270M by default) on the assistant's own tools and
convert it to `.litertlm`. Results, the exact training format and the reasoning are in
[docs/LLM-EVAL.md](../docs/LLM-EVAL.md). No weights or generated data are committed.

| File | What it does |
|---|---|
| `generate_data.sh` | Writes training conversations (JSONL) with the app's own prompt builder and tools on random homes (`llmeval/.../TrainingData.kt`). The built-in evaluation templates are always held out (any request matching one, with any names, is dropped); pass the blind sets' files to hold them out too. `--format compact`: the short prompt and compact command lines (below). |
| `dev_eval.py` | Exact match of a checkpoint's compact answers on a generated dev split, per kind of request, with transformers (before conversion). |
| `convert_functiongemma.py` | FunctionGemma checkpoint → `.litertlm` the way Google's FunctionGemma notebook does it (litert-torch's Gemma 3 270M, int8, context 1024). **Runs on macOS arm64.** |
| `render.py` | Renders a conversation exactly as LiteRT-LM shows it to the model: the Jinja template stored in the base model's published `.litertlm` (Qwen 3), or the model's Hugging Face template when the file has none (Gemma, FunctionGemma). `--show 2` prints examples, `--count-tokens` lengths. |
| `train.py` | LoRA (r 16, all projections) or `--full` fine-tuning with transformers + peft. One example per model turn, loss on that turn only, logits computed only for it. Saves `adapter/` and a merged checkpoint. `--device cpu|cuda|mps`. |
| `convert.py` | Merged checkpoint → `.litertlm` with Google's `litert-torch export_hf` (the exporter behind the litert-community files): int8 weights, **2048-token context** (the app's instructions alone are ~1150–1250 tokens), optional `--template-from` to ship a published file's template, `--model-type function_gemma` for FunctionGemma. |
| `make_notebook.py` → `colab_finetune.ipynb` | The same steps on a free Colab GPU. |

## Where each step runs

| Step | macOS (Apple silicon) | Linux x86-64 / Colab |
|---|---|---|
| `generate_data.sh` (needs JDK 17; 21 works) | yes | yes |
| `render.py`, `train.py`, merging | yes (`--device mps`, float32) | yes |
| `convert_functiongemma.py` (FunctionGemma) | **yes**, in its own venv (below): since late 2026 `ai-edge-litert` and `litert-converter` ship macOS arm64 wheels | yes |
| `convert.py` (`export_hf`, other models) | not tried since; it imports TensorFlow, whose LLVM collides with litert-converter's on macOS | yes |
| Scoring: `./gradlew :llmeval:run` | yes (litertlm-jvm ships macOS arm64 natives) | yes |

So on a MacBook the whole FunctionGemma path runs locally: generate, train, check on dev, convert, score.
MLX (`mlx-lm lora`) is a faster alternative for training on Apple silicon; feed it the text from `render.py` and fuse
the adapter into Hugging Face safetensors before converting. Not tried here.

### macOS (Apple silicon) setup that works

Use an arm64 Python 3.12 (an x86_64 Intel Homebrew Python runs under Rosetta: no MPS, no current torch wheels;
3.15 has no torch wheels). Checked on an Apple M2 MacBook, 16 GB:

```
~/.local/bin/uv python install 3.12
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-finetune-venv
~/.cache/privateassistant-finetune-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "peft==0.22.0" accelerate jinja2 sentencepiece
finetune/generate_data.sh 200 /tmp/ft-train.jsonl 1
~/.cache/privateassistant-finetune-venv/bin/python finetune/train.py --base Qwen/Qwen3-0.6B --data /tmp/ft-train.jsonl \
    --out /tmp/ft-out --device mps --max-steps 3 --grad-accum 4
```

Measured (Qwen3-0.6B, LoRA, float32 on MPS, ~1700-token turns): about 13 s per turn (3 steps x 4 turns in
2.5 minutes), peak memory footprint 12.5 GB, so the 16 GB machine swaps beside other apps; close them for a real run.
A 4000-conversation epoch (~7000 turns) would take about a day at that speed.

## FunctionGemma 270M as the command tier (compact format)

The model the owner chose for requests the command model passes on (docs/MODEL-PLAN.md). It answers in the compact
format `CompactCalls.parse` reads (`tool key=value`, one per line, or `none`, `ask(question)`, `chat`), from a short
prompt of the home's names (`CompactFormat.shortPrompt`, ~150 tokens, no tool declarations): the same parser,
validation and veto as the full-prompt compact format (`--format compact`, last used with Gemma 4, which the app no
longer has). A `chat` answer goes to general questions (`GeneralQuestions`): declined without the internet or with
lookups off, else looked up on Wikipedia and worded by the talker, Qwen3-0.6B (docs/TALKER.md), not by a model of its
own. FunctionGemma 270M (v3, data v3) and the talker are the app's only language models.

```
# data v2: 24,000 training and 1,500 dev requests on random homes; built-in cases and both blind sets held out
# (round 1 was 20,000 of the v1 generator, into compact-train.jsonl / compact-dev.jsonl)
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact2-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json
finetune/generate_data.sh 1500 ~/.cache/privateassistant-finetune/compact2-dev.jsonl 2 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json

# data v3 and later: blind set 3 (frozen 26 November) is held out too; it judges data v3
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact3-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json

# train (Google's FunctionGemma recipe: full fine-tune, cosine, effective batch 32; see below for what differs)
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.7 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 ~/.cache/privateassistant-finetune-venv/bin/python \
    finetune/train.py --base google/functiongemma-270m-it --data ~/.cache/privateassistant-finetune/compact2-train.jsonl \
    --out ~/.cache/privateassistant-finetune/runs/fg-v2 --full --freeze-embeddings --lr 3e-5 --schedule cosine \
    --batch 4 --grad-accum 8 --epochs 1 --attn eager --device mps --save-every 100

# exact match on the dev split, before converting
~/.cache/privateassistant-finetune-venv/bin/python finetune/dev_eval.py --model ~/.cache/privateassistant-finetune/runs/fg-v2 \
    --data ~/.cache/privateassistant-finetune/compact2-dev.jsonl

# convert on the Mac (separate venv, no TensorFlow)
~/.local/bin/uv python install 3.12
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-convert-venv
~/.cache/privateassistant-convert-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "litert-torch==0.10.0" \
    "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" sentencepiece
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py \
    --model ~/.cache/privateassistant-finetune/runs/fg-v2 --out ~/.cache/privateassistant-finetune/runs/fg-v2-litertlm

# score on the built-in cases, same scorer as --format compact (blind set 2 only for the final decision)
./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model ~/.cache/privateassistant-finetune/runs/fg-v2-litertlm/functiongemma-home_q8_ekv1024.litertlm \
    --format short --label fg-v2 --out runs/fg-v2
```

`--format short` gives the model `CompactFormat.shortPrompt` and parses its lines exactly as `--format compact` does.
A `chat` answer is counted (no calls) and answered by `--chat-model FILE` if given, else by a fixed sentence.

**Differences from Google's recipe** (gemma-cookbook, "Finetune FunctionGemma 270M for Mobile Actions"), all measured
on the M2:
* `--freeze-embeddings`: the tied 262k-token embedding is 168M of the 270M weights. Training it too needs ~10 GB of
  MPS memory with AdamW in float32, more than the 16 GB Mac has beside other work. The other 100M weights train fully.
* float32 on MPS, not bfloat16; no TRL (`train.py`'s own loop does the same completion-only loss).
* lr 3e-5 rather than 1e-5, one epoch of 20,000: a new output format and frozen embeddings; loss fell from 6.8 to 1.2
  within 6 steps at 5e-5 in a probe.
* Conversion is Google's own (prefill 256, KV cache 1024, int8, `function_gemma` model type, stop on `<end_of_turn>`).

**Measured on the M2, round 1 (v1):** the same command on the 20,000 requests of the v1 generator, alone on the machine, 12.5 s per optimiser step of 32 turns (~180 tokens a
turn), 625 steps in 2 h 5 min, 4–8.6 GB of MPS memory, 13.9 GB peak footprint (close other large apps). Beside a
Gemma 4 llmeval run it was ~22 s a step. Conversion: 0.7–1.3 minutes, 8.8 GB peak, 284 MB. Dev exact match 97.9%,
built-in cases 64% right with 1% wrong actions at 0.2 s median on the Mac: docs/MODEL-PLAN.md, "FunctionGemma 270M
as the command tier".

**Round 2 (v2, 26 November):** the same recipe from the base checkpoint on data v2 (24,000 requests, 750 steps):
9.2 s a step, 1 h 55 min, 6.3 GB of MPS memory, 14.4 GB peak footprint. Conversion 0.7 minutes, 8.6 GB peak. Dev
98.1% exact, 99.9% same outcome; built-in cases 92% right, 0 wrong actions. The first attempt hit a Metal
"GPU Hang" (`kIOGPUCommandBufferCallbackErrorHang`) at step ~640 and every later step was NaN; `train.py` now skips a
step whose loss or gradient is not finite and stops if the weights are no longer finite, so keep `--save-every`.
Started from the base rather than the v1 checkpoint: v2's data covers every kind of v1's, so this is a clean A/B of
the data and one reproducible command, without stacking a second epoch of round 1's phrasings.

**Round 3 (v3, 27 November):** the same recipe on data v3 (`compact3-train.jsonl`), with two memory changes that
leave the loss unchanged. Data v3's answers run to six lines, so 4 × 8 ran out of MPS memory, and the allocator's
cache grew with every new batch shape:

```
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.8 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 ~/.cache/privateassistant-finetune-venv/bin/python \
    finetune/train.py --base google/functiongemma-270m-it --data ~/.cache/privateassistant-finetune/compact3-train.jsonl \
    --out ~/.cache/privateassistant-finetune/runs/fg-v3 --full --freeze-embeddings --lr 3e-5 --schedule cosine \
    --batch 2 --grad-accum 16 --epochs 1 --attn eager --device mps --save-every 100 --bucket 32
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py --model ~/.cache/privateassistant-finetune/runs/fg-v3 \
    --out ~/.cache/privateassistant-finetune/runs/fg-v3-litertlm-mp --prefill 32,64,128,256
```

9.7 s a step, 2 h 2 min, 3.3–4.6 GB of MPS memory, 10.3 GB peak footprint. Use `--bucket 32` for any long MPS run.
Results: docs/MODEL-PLAN.md, "FunctionGemma data v3".

**Round 4 (v4, 27 November):** the round 3 command exactly, on data v4 (acknowledgements answer `reply`, longer and
more varied "everything except" lists; the built-in cases now include kitchen, "except" and acknowledgement cases, all
held out):

```
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact4-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json
finetune/generate_data.sh 1500 ~/.cache/privateassistant-finetune/compact4-dev.jsonl 2 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json
# then train.py as in round 3 with --data .../compact4-train.jsonl --out .../runs/fg-v4, and convert with --prefill 32,64,128,256
```

**Round 5 (v5, 28 November):** the round 3 and 4 command exactly, on data v5. Data v5 adds lights named like the TV,
`food_safety`, routine words that run no routine, long except-lists, schema-only timer and reminder actions, numbers
for devices the home lacks, and remarks as `none`. The TV-names test set is held out too:

```
H="eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json nlu/data/tv-names-test.json"
finetune/generate_data.sh 24000 ~/.cache/privateassistant-finetune/compact5-train.jsonl 1 --format compact $H
finetune/generate_data.sh 1500 ~/.cache/privateassistant-finetune/compact5-dev.jsonl 2 --format compact $H
# under the GPU lock: train.py as in round 3 with --data .../compact5-train.jsonl --out .../runs/fg-v5
# (runs/start-fg-v5.sh), then dev_eval on the v5 and v4 dev splits and
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py --model ~/.cache/privateassistant-finetune/runs/fg-v5 \
    --out ~/.cache/privateassistant-finetune/runs/fg-v5-litertlm-mp --name functiongemma-home --prefill 32,64,128,256
# score fg-v4 and fg-v5 the same way, with this branch's command model (iteration 13) in front
~/.cache/privateassistant-finetune/runs/score-fg-v5-main.sh fg-v5 ~/.cache/privateassistant-finetune/runs/fg-v5-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm
```

Measured: 13.1 s a step, 2 h 44 min, 4.2–4.4 GB of MPS memory, 10.2 GB peak footprint. Conversion took 1.3 minutes,
8.8 GB peak, and gave 300,822,656 bytes. The run is `runs/chain-fg-v5.sh`: dev_eval and conversion under the lock,
then scoring. fg-v5 is better on its dev split but not on blind sets 2 and 3 combined, so it was not shipped. Results:
docs/MODEL-PLAN.md, "FunctionGemma data v5".

When another job trains on the same Mac's MPS (the talker), take the shared lock around every MPS run:
`until mkdir ~/.cache/privateassistant-finetune/gpu.lock 2>/dev/null; do sleep 60; done` and `rm -rf` it afterwards.
Results: docs/MODEL-PLAN.md, "FunctionGemma data v4".

## The talker: Qwen3-0.6B for replies and Wikipedia answers (GGUF, llama.cpp)

The talker (docs/TALKER.md) is fine-tuned on its two jobs in the exact text the app's llama.cpp engine sends
(`ChatFormat.CHATML_NO_THINK`: `ModelReplyWriter.SYSTEM_PROMPT` + `render`, `ModelLookupAnswerer.INSTRUCTIONS` +
`request`), and shipped as a GGUF Q8_0 like Qwen's own file. Results and reasoning: docs/TALKER.md, "The fine-tune".

| File | What it does |
|---|---|
| `llmeval --reply-data N --out F` | Reply-writer inputs from the real tools on `TrainingData`'s random homes: singles, two or three requests together, failures (lights not responding, TV unreachable, vetoes), questions back, status, lists, alarms, reminders, weather and kitchen answers. Requests equal to a `ReplyCases` request are dropped. |
| `llmeval --check-replies F --out F` / `--check-lookups` | The app's `ReplyGuard` / `LookupGuard` on every candidate target, after the app's own `clean`. |
| `talker_wiki.py` | Article leads from Wikimedia's dump (`wikimedia/wikipedia` 20231101.en on Hugging Face, CC BY-SA), with a kitchen / general / other topic; the fixture's articles are never used. A local BM25 search over the leads stands in for the app's Wikipedia search. (The API returned HTTP 429 to anonymous clients even at one request per 1.5 s, and the tablet shares the address.) |
| `talker_teacher.py`, `talker_teacher.sh` | A local teacher, Qwen's own Qwen3-4B GGUF (Apache 2.0; `TEACHER=` another GGUF, e.g. Qwen3-8B, which wrote the first 14 articles' questions) in llama-server on Metal under the GPU lock: 3 reply candidates per case; 3 answered and 3 unanswered questions per article; a judge ("does this text answer this question?"). |
| `talker_pairs.py` | Question + text pairs and their labels: own (answer), nearmiss (same subject, decline only when the judge agrees), other (another category's article, decline), search (the local search's top hit, labelled by the judge); recases the teacher's lower-case answers from the summary. |
| `talker_data.py` | The training rows (`prompt`, `target` ending in `<|im_end|>`) read by `train.py`; the instruction texts are read from the Kotlin sources, until it switches to `llmeval --print-prompts` (below). Acknowledgements ("thanks") get "You're welcome." with no results. |
| `talker_round2.py` | Round 2's lookups: every intro as the app reads it (the first paragraph without brackets), round 1's lookups rewritten to it, subjects with a same-name page (film, adaptation, company, product, game) or a broader page, number articles, the local top-3 search ranked as `LookupRanking` ranks, and the labels from the judge. |
| `talker_train.sh` | `train.py` LoRA under the GPU lock, then `talker_convert.sh`. |
| `talker_convert.sh` | Merged checkpoint → GGUF Q8_0 with llama.cpp b12756's `convert_hf_to_gguf.py`; leaves out the tied `lm_head.weight`, so the file has Qwen's 310 tensors and size. |
| `talker_eval.py`, `talker_score.py`, `talker_evaluate.sh` | The app's prompts and sampler through llama-server's raw `/completion`; the fixture (3 runs), `ReplyCases` (`llmeval --writer --llama-url`), and the dev splits, scored by the app's guards. |

```
T=~/.cache/privateassistant-finetune/talker; D=$T/data
# tools: llama.cpp b12756 for macOS (llama-server, the converter's source) and the converter's own pinned venv
gh release download b12756 --repo ggml-org/llama.cpp -p 'llama-b12756-bin-macos-arm64.tar.gz' -D $T/llama.cpp
mkdir -p $T/llama.cpp/bin && tar xzf $T/llama.cpp/llama-b12756-bin-macos-arm64.tar.gz -C $T/llama.cpp/bin
curl -L https://github.com/ggml-org/llama.cpp/archive/refs/tags/b12756.tar.gz | tar xz -C $T/llama.cpp
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv $T/gguf-venv
$T/gguf-venv/bin/pip install -r $T/llama.cpp/llama.cpp-b12756/requirements/requirements-convert_hf_to_gguf.txt
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv $T/data-venv && $T/data-venv/bin/pip install pyarrow
# the teacher: Qwen/Qwen3-4B-GGUF at bc64014, SHA-256 7485fe6f…34fdf5
curl -L -o $T/teacher/Qwen3-4B-Q4_K_M.gguf https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/bc640142c66e1fdd12af0bd68f40445458f3869b/Qwen3-4B-Q4_K_M.gguf

# 1. reply inputs (train seed 11, dev seed 2024) and acknowledgements
./gradlew :llmeval:installDist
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

# 5. LoRA r 32 / alpha 64, all projections, lr 2e-4 cosine, 2 epochs of 16 rows, eager attention (with sdpa a
#    padded batch gave a NaN gradient), batch 4 (8 ran out of MPS memory); then GGUF Q8_0
finetune/talker_train.sh $D/talker-train.jsonl $T/runs/talker-v1

# 6. evaluation on the Mac (CPU llama-server, context 1536, ubatch 64), the untrained file as the baseline
finetune/talker_evaluate.sh ~/.cache/privateassistant/models/Qwen3-0.6B-Q8_0.gguf base
finetune/talker_evaluate.sh $T/runs/talker-v1.gguf talker-v1
~/.cache/privateassistant-finetune-venv/bin/python finetune/talker_latency.py $T/eval/writer-base/writer-cases.json $T/eval/writer-talker-v1/writer-cases.json
# a step-N adapter: merge on the CPU, then convert
~/.cache/privateassistant-finetune-venv/bin/python finetune/talker_merge.py --base Qwen/Qwen3-0.6B \
    --adapter $T/runs/talker-v1/step-300/adapter --out $T/runs/talker-v1/step-300/merged
finetune/talker_convert.sh $T/runs/talker-v1/step-300/merged $T/runs/talker-v1/step-300.gguf
```

**Measured, round 1 (27–28 November), on the M2:**
- **Teacher:** with the Mac swapping (another agent's training, wake-word training and builds), Qwen3-8B Q4_K_M ran at
  3.3 tokens a second per slot (4 slots). Qwen3-4B ran at 4.8, which comes to:
  - 401 articles' questions: 1 h;
  - 1,688 judge calls: 45 min;
  - 1,600 reply cases: 55 min.
- **Training:** 3,871 rows, 484 steps, 21.3 s a step, 2 h 52 min, 4.0–5.5 GB of MPS memory.
- **Conversion:** under a minute; 639,446,976 bytes.
- **Results:** docs/TALKER.md, "The fine-tune, round 1".

### The prompts: `llmeval --print-prompts`

Since i18n phase 0.6b (docs/I18N-PLAN.md §2.5, "Done (phase 0.6b)") the instructions are not Kotlin literals any more:
the parts a language translates are in `core/src/main/resources/lang/<tag>/prompts.properties`, and the app's code
puts them together. **Don't read them from the Kotlin sources** (`talker_data.py`'s `kotlin_reply_prompt` and
`kotlin_lookup_prompt` do; the second has failed since 0.4 turned `INSTRUCTIONS` into a getter). Ask the app instead:

```
./gradlew -q :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --print-prompts build/prompts [--language en]
# build/prompts/reply.system.txt   ModelReplyWriter.SYSTEM_PROMPT
# build/prompts/lookup.system.txt  ModelLookupAnswerer.INSTRUCTIONS, with replies.properties' lookup.decline in it
# build/prompts/chat.system.txt    CompactEngine.CHAT_PROMPT (llmeval's --chat-model)
```

Each file is the exact text, UTF-8, with no new line added (`PromptFilesTest` checks them against the golden copies
the app's tests hold; the reply prompt is byte for byte what `kotlin_reply_prompt` read). **Done (28 November):** `talker_data.py` reads `TALKER_PROMPTS` (default `build/prompts`, written by the command above);
both prompts are byte for byte what rounds 1 and 2 trained on. The switch was: replace the two `kotlin_*_prompt()` functions and calls with

```python
PROMPTS = os.environ.get("TALKER_PROMPTS", os.path.join(ROOT, "build/prompts"))  # llmeval --print-prompts DIR
REPLY_SYSTEM, LOOKUP_SYSTEM = (open(os.path.join(PROMPTS, f), encoding="utf-8").read() for f in ("reply.system.txt", "lookup.system.txt"))
```

`talker_eval.py` and `llmeval/tools/lookup_top3.py` import both from `talker_data`, so they follow. `DECLINE` in
`talker_data.py` (the lookup target) can stay: it is the same sentence, `lookup.decline` in `replies.properties`.

**What stays as it is.** The requests' labels are the same in every language, not part of the pack: `Question:` and
`Text:` (`ModelLookupAnswerer.QUESTION`, `TEXT`), which `talker_data.py`, `talker_eval.py` and `talker_teacher.py`
write themselves; `Request:`, `Results:`, `done:`, `failed:`, `Reply:` (`ModelReplyWriter.Labels`), which
`--reply-data` writes into each case's `prompt`. FunctionGemma's data (`--generate-training`, `--generate-dev`) never
read the sources: `TrainingData` renders every prompt through the app's code (`Assistant.systemPrompt`,
`CompactFormat.shortPrompt`, `Assistant.timePreamble`, `LlmPrompt.firstTurn`), in the pack `--language` chooses. No
other script under `finetune/` reads a prompt from the sources (`talker_teacher.py`'s prompts are the teacher's own).

**Round 2 (28 November): `talker-v2.gguf`**. The lookups are moved to the text the app now sends (the intro's first
paragraph without brackets) and extended with related but wrong pages and number questions; the replies are round 1's.
Same tools, teacher and dump shards as round 1 (re-downloaded the same way when deleted). Wikipedia's API is not called.
`talker_round2.py`'s seeds are fixed in the code: bases 7, pairs 5, one own answer in 6 judged, new subjects' dev
split by `crc32(title) % 10 == 0`, round 1's dev titles reproduced (seed 1).

```
T=~/.cache/privateassistant-finetune/talker; D=$T/data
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

(`--rerun`: Gradle does not see a changed `LOOKUP_REPLAY` and would otherwise report the previous replay.)

**Measured, round 2 (28 November), on the M2:**
- **Teacher (Qwen3-4B):**
  - 390 articles' questions: 35 min;
  - 200 articles' number questions: 11 min;
  - 4,842 judge calls: 92 min.
- **Training:** 5,085 rows, 636 steps, 16.0 s a step, 2 h 50 min, 3.5–4.9 GB of MPS memory.
- **Conversion:** under a minute; 639,446,976 bytes, SHA-256 `6ebaac3f…920b`.
- **Results:** docs/TALKER.md, "The fine-tune, round 2".

## Commands

```
python3 -m venv venv
venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "peft==0.22.0" accelerate jinja2 sentencepiece
# Linux only, for convert.py:
venv/bin/pip install "litert-torch==0.10.0" "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" tensorflow-cpu

finetune/generate_data.sh 4000 train.jsonl 1 /path/to/blind-eval.json

# FunctionGemma 270M: accept the Gemma licence at https://huggingface.co/google/functiongemma-270m-it, then
huggingface-cli login
venv/bin/python finetune/render.py --data train.jsonl --tokenizer google/functiongemma-270m-it --show 1
venv/bin/python finetune/train.py --base google/functiongemma-270m-it --data train.jsonl --out out/merged \
    --epochs 2 --device mps            # or cuda / cpu
venv/bin/python finetune/convert.py --model out/merged --out out/litertlm --name functiongemma-home.litertlm \
    --model-type function_gemma --lightweight        # Linux

./gradlew :llmeval:installDist
llmeval/build/install/llmeval/bin/llmeval --model out/litertlm/functiongemma-home.litertlm --label fg-home --out runs/fg-home
llmeval/build/install/llmeval/bin/llmeval --model out/litertlm/functiongemma-home.litertlm --label fg-home \
    --cases blind-eval.json --home blind-home.json --out runs/fg-home-blind
```

Qwen3-0.6B (Apache-2.0, no token) works the same way with `--base Qwen/Qwen3-0.6B --litertlm-template Qwen3-0.6B.litertlm`
for training and `--template-from Qwen3-0.6B.litertlm` for conversion.

## Version pins that matter (found the hard way)

* `litert-lm-builder==0.18.1`: 0.19 and 0.20 removed `TfLiteModelType`, which litert-torch 0.10 uses when packaging.
* `jax==0.8.3`: with jax 0.12 the Gemma (GELU) models fail with `failed to legalize operation 'vhlo.fma_v1'`;
  Qwen (SiLU) converts either way.
* `torch` 2.10–2.14: torchao 0.18 (pulled by litert-torch) needs `torch.nn.functional.ScalingType`, missing in 2.9.
* `tensorflow-cpu`: imported unconditionally by litert-torch's exporter registry.
* `--lightweight` (`experimental_lightweight_conversion`) converts a 270M–600M model in ~2 minutes; the default
  path ran out of memory beside other jobs on a 15 GB machine.

## Measured on the development container (4 shared x86 cores, no GPU)

* Pipeline checked end to end with FunctionGemma: 2 LoRA steps (4 turns) → merge → convert (291 MB, 2048 context)
  → loads and answers in LiteRT-LM 0.19.1 through `llmeval`. Qwen3-0.6B's Hugging Face weights also re-converted
  (621 MB) and behaved like the published file.
* No real training run here: one ~1200-token turn took ~6 minutes for 270M (under load average 18) and 3.4 minutes
  for 0.6B in bf16; float32 0.6B runs were killed for memory at 4–7 GB.
