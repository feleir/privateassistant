---
license: apache-2.0
base_model: Qwen/Qwen3-0.6B
base_model_relation: finetune
language:
  - en
pipeline_tag: text-generation
datasets:
  - wikimedia/wikipedia
tags:
  - qwen3
  - gguf
  - llama.cpp
  - on-device
  - voice-assistant
  - grounded-generation
  - android
---

# PrivateAssistant talker (Qwen3-0.6B fine-tune, round 2, GGUF)

**This is a modified version of [Qwen/Qwen3-0.6B](https://huggingface.co/Qwen/Qwen3-0.6B)**, LoRA fine-tuned and
merged by the PrivateAssistant project, then converted to GGUF. It is the second language model of an Android
kitchen-tablet voice assistant that runs on the device. It has two jobs, and **it only words text it is given**:

1. **Lookup answers:** from a question and a looked-up Wikipedia intro, answer in at most two short spoken sentences
   using only that text, or say exactly `The article doesn't say.`
2. **Spoken replies:** turn the assistant's tool results ("done: Kitchen off.", "failed: The TV isn't reachable.")
   into one or two natural sentences, or a short reply to an acknowledgement ("thanks").

In the app every answer is checked against the text it was given (`LookupGuard`, `ReplyGuard`: numbers, names,
on/off states) before it is spoken, and the fixed sentences are spoken otherwise.

- **Source code, training scripts and evaluation:** <repo-url> (Apache-2.0); `finetune/README.md`, "The talker",
  has every command and seed; `docs/TALKER.md` has the results.
- **Round:** 2 (`talker-v2`), 28 November 2026.

## Files

| File | Bytes | SHA-256 | Notes |
|---|---|---|---|
| `talker-v2.gguf` | 639,446,976 | `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b` | **Q8_0**, the file the app pins (`ModelCatalog.TALKER`) |
| `talker-v2-q4km.gguf` | 396,704,704 | `59071372038b21c0a0bbf59e9b6348c6a5f92d382b78b2fc6dbf9f3fb176a457` | Q4_K_M, requantised from the Q8_0 file; not used by the app (see below) |
| `talker-v2-q5km.gguf` | 444,414,912 | `c7afff52df4af5dd5f843fd8d5efa05f419cba2667209d08457249e5a7392369` | Q5_K_M, requantised from the Q8_0 file; not used by the app |
| `LICENSE` | | | Apache License 2.0 |
| `SHA256SUMS` | | | the hashes above |

The GGUF files were written by llama.cpp b12756's `convert_hf_to_gguf.py` (the tied `lm_head.weight` left out, so
the Q8_0 file has Qwen's own 310 tensors and size) and run with llama.cpp v1.1.0. Their `general.name` metadata reads
`Convert 1qkP`, a leftover of the conversion's temporary folder; it is left as it is because the app pins the bytes.

## How to use

The prompt is ChatML with an empty think block (thinking off), exactly as the app's engine builds it. Lookup:

```
<|im_start|>system
You are the voice assistant on a kitchen tablet. Answer the question in at most two short spoken sentences, using only the text given. If the text does not answer the question, say "The article doesn't say." No lists, no markdown.<|im_end|>
<|im_start|>user
Question: <the question>
Text: <the first paragraph of a Wikipedia intro, without brackets><|im_end|>
<|im_start|>assistant
<think>

</think>

```

Replies use the app's reply instructions (`reply.system` in `core/src/main/resources/lang/en/prompts.properties`,
with its two examples) and a user turn of the form `Request: …`, `Results:`, one `done: …` or `failed: …` line per
result, then `Reply:`. `llmeval --print-prompts DIR` in the source repository writes both instructions byte for byte.
The app samples at temperature 0.3, top-k 40, top-p 0.95, context 1,024.

```
llama-cli -m talker-v2.gguf -c 1024 --temp 0.3 --top-k 40 --top-p 0.95 -f prompt.txt -n 96
```

## Intended use

Wording short answers and replies **from supplied text**, on a device, behind a check that compares the answer with
that text. **Out of scope:** answering from its own knowledge (the project never lets it), long-form writing, chat,
any language other than English, and any use where an unchecked answer could cause harm. It was not trained or
evaluated as a general assistant.

## Training data

5,085 rows, all generated on the developer's machine; none come from real use of the assistant.

| Rows | What | Source |
|---|---|---|
| 1,238 | replies | inputs from the project's real tools run on **randomly generated homes** (`llmeval --reply-data`, seeds fixed); candidate wordings by a local teacher model, Qwen3-4B Q4_K_M (`Qwen/Qwen3-4B-GGUF` at `bc64014`, Apache-2.0; the teacher of both rounds, as the teacher server's log of round 2 shows), kept only if the app's `ReplyGuard` passes them |
| 240 | acknowledgements | "thanks"-style requests and short replies from fixed word lists in `finetune/talker_data.py`, checked by `ReplyGuard` |
| 3,607 | lookups: 1,800 answers, 1,807 declines | questions about Wikipedia article leads (the `wikimedia/wikipedia` dump 20231101.en, shards 0, 1, 3 and 17; CC BY-SA), written and judged by the same teacher; texts as the app sends them; related-but-wrong pages (same name, broader page, local BM25 search) labelled as declines unless they answer; number questions; every target passes the app's `LookupGuard` and every decline is exactly `The article doesn't say.` |

- **Held out:** the 40-question evaluation fixture's articles, the 125 `ReplyCases` requests and a 604-lookup dev
  split were never trained on.
- **No personal data:** no voice recordings, no transcripts, no real home's names or devices, no household data. The
  homes in the reply data are random; the only real-world text is public Wikipedia article leads.
- Wikipedia text is © Wikipedia contributors, CC BY-SA. The model was trained on it; the data itself is not
  included here.

## Training procedure

LoRA r 32, alpha 64, dropout 0.05 on all seven projections (20.2M trainable weights) of `Qwen/Qwen3-0.6B` at revision
`c1899de`; lr 2e-4, cosine after a 5% warm-up; 2 epochs, batch 4 × gradient accumulation 4 (636 steps, 2 h 50 min on
an Apple M2, float32 on MPS); loss on the answer and `<|im_end|>` only; seed 0. The adapter was merged into the base
weights and converted to Q8_0.

## Evaluation

The project's harness, the app's prompts, sampler and guards (`finetune/talker_evaluate.sh`); the fixture is 40
kitchen-tablet questions with saved Wikipedia texts, 9 of which the text answers; 3 runs at temperature 0.3.

| | Untrained Qwen3-0.6B Q8_0 | Round 1 | **This model (round 2, Q8_0)** |
|---|---|---|---|
| Replies passing `ReplyGuard`, of 125 (bar: at least 110) | 68 | 119 | **119** |
| Fixture: answerable questions right, of 9 (bar: at least 8) | 4.0 | 8.7 | **8.7** |
| Fixture: answers spoken where the text doesn't answer, of 31 (bar: at most 1) | 1.0 | 3.0 | **0.3** |
| 604 dev lookups: answered of 234 / declined correctly of 370 / wrong answers spoken | – | 215 / 342 / 27 | 207 / 356 / **14** |
| Tablet (MT8189, 2 threads, shipped config: context 1,024, mmap): reply 90th percentile / lookup first word | 1.64 s / 1.16 s | – | **1.77 s / 1.15–1.16 s** |

**The smaller files**, same harness: Q4_K_M 122 replies, 9.0 right, 1.0 spoken on the 31, 217 / 14 on dev; Q5_K_M 121,
9.0, 0.7, 212 / 14. Both are as good as Q8_0 on the Mac, but on the tablet they read the request more slowly (lookup
first word 1.29–1.38 s and 1.69 s against 1.15 s), missing the project's 1.2 s bar, so the app keeps Q8_0. Q4_K_M
needs about 0.26 GB less memory and may suit other devices.

## Limitations

- It may still word a sentence of a related but wrong page as an answer ("Baz Luhrmann wrote Romeo and Juliet.", from
  the 1996 film's page, once in 3 replay runs). **Check its answers against the text**, as the app does.
- It declines some answerable questions (207 of 234 answered on dev).
- Replies: up to 30 words, 2 sentences; it was trained on the app's tool sentences and may not generalise to others.
- English only; the base model's limitations and biases apply.

## Licence

Apache License 2.0, as the base model. The base is © the Qwen team (Alibaba Cloud), Apache-2.0; this repository's
files are modified versions of it (fine-tuned, merged, converted and quantised by the PrivateAssistant project). The
training data included Wikipedia text (CC BY-SA, © Wikipedia contributors) and outputs of Qwen3-4B (Apache-2.0).

This model and the PrivateAssistant project are not affiliated with or endorsed by Alibaba Cloud, the Qwen team or
the Wikimedia Foundation. "Qwen" and "Wikipedia" are named only to say what the model was made from.

## Citation

```
@misc{qwen3technicalreport,
  title={Qwen3 Technical Report},
  author={Qwen Team},
  year={2025},
  eprint={2505.09388},
  archivePrefix={arXiv},
  primaryClass={cs.CL},
  url={https://arxiv.org/abs/2505.09388},
}
```
