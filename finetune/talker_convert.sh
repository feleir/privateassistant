#!/bin/bash
# The talker's merged checkpoint (finetune/train.py) -> GGUF Q8_0 for the app's llama.cpp (b12756), as Qwen's own file:
# Qwen3-0.6B ties its output head to the token embedding, and llama.cpp b12756's converter writes the checkpoint's
# lm_head.weight as a separate output.weight (311 tensors, 805 MB, against Qwen's 310 tensors and 639 MB). So the copy
# that is converted leaves lm_head.weight out when it equals the embedding (tie_word_embeddings: true).
#
#   finetune/talker_convert.sh MERGED_DIR OUT.gguf
#
# Needs llama.cpp b12756's source (convert_hf_to_gguf.py, gguf-py) and a venv with its
# requirements/requirements-convert_hf_to_gguf.txt (torch 2.11, transformers 4.57.6, numpy 2.2): finetune/README.md.
set -euo pipefail
merged=${1:?merged checkpoint}
out=${2:?out.gguf}
T=${TALKER_DIR:-$HOME/.cache/privateassistant-finetune/talker}
SRC=${LLAMA_SRC:-$T/llama.cpp/llama.cpp-b12756}
PY=${CONVERT_PY:-$T/gguf-venv/bin/python}
# Config and tokenizer are the base model's, which LoRA leaves unchanged: transformers 5 (training) re-saves
# tokenizer_config.json in a form the converter's transformers 4.57 cannot read ("'list' object has no attribute 'keys'").
BASE_FILES=${BASE_FILES:-$(ls -d "$HOME"/.cache/huggingface/hub/models--Qwen--Qwen3-0.6B/snapshots/* | head -1)}
tmp=$(mktemp -d "$T/convert-XXXX")
trap 'rm -rf "$tmp"' EXIT
"$PY" - "$merged" "$tmp" "$BASE_FILES" <<'EOF'
import json, os, shutil, sys
import torch
from safetensors.torch import load_file, save_file
src, dst, base = sys.argv[1], sys.argv[2], sys.argv[3]
for f in os.listdir(base):
    if not f.endswith((".safetensors", ".index.json")) and not f.startswith("."):
        shutil.copy(os.path.join(base, f), dst)
cfg = json.load(open(os.path.join(dst, "config.json")))
tensors = {}
for f in sorted(os.listdir(src)):
    if f.endswith(".safetensors"):
        tensors.update(load_file(os.path.join(src, f)))
head, emb = tensors.get("lm_head.weight"), tensors.get("model.embed_tokens.weight")
if head is not None and cfg.get("tie_word_embeddings") and torch.equal(head, emb):
    del tensors["lm_head.weight"]
    print("lm_head.weight equals the tied embedding: left out")
save_file(tensors, os.path.join(dst, "model.safetensors"), metadata={"format": "pt"})
print(f"{len(tensors)} tensors, {sum(t.numel() for t in tensors.values()) / 1e6:.0f}M parameters")
EOF
"$PY" "$SRC/convert_hf_to_gguf.py" "$tmp" --outtype q8_0 --outfile "$out" 2>&1 | grep -v "Writing:" | tail -3
ls -l "$out"
shasum -a 256 "$out"
