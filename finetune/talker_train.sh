#!/bin/bash
# Trains the talker (finetune/train.py, LoRA on Qwen3-0.6B) under the shared GPU lock, released at the end, also on
# failure; then converts the merged checkpoint to GGUF Q8_0 (finetune/talker_convert.sh, CPU).
#
#   finetune/talker_train.sh TRAIN.jsonl RUN_DIR [extra train.py arguments]
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
data=${1:?train.jsonl}
run=${2:?run dir}
shift 2
PY=${TRAIN_PY:-$HOME/.cache/privateassistant-finetune-venv/bin/python}
LOCK=$HOME/.cache/privateassistant-finetune/gpu.lock
until mkdir "$LOCK" 2>/dev/null; do sleep 60; done
echo talker > "$LOCK/owner"
trap 'rm -rf "$LOCK"; echo "lock released $(date)"' EXIT INT TERM
echo "lock taken $(date)"
caffeinate -dims -t 14400 &
caf=$!
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.8 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 "$PY" -u "$here/train.py" --base Qwen/Qwen3-0.6B \
    --data "$data" --out "$run" --device mps --lora-r 32 --lora-alpha 64 --lr 2e-4 --schedule cosine \
    --batch 4 --grad-accum 4 --epochs 2 --bucket 32 --attn eager --save-every 100 "$@"
status=$?
kill $caf 2>/dev/null
rm -rf "$LOCK"
echo "lock released $(date)"
trap - EXIT
[ $status -eq 0 ] || exit $status
"$here/talker_convert.sh" "$run" "$run.gguf"
