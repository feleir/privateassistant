#!/bin/bash
# Generates the fine-tuning conversations with the app's own prompt builder and tools
# (llmeval/src/main/kotlin/dev/privateassistant/llmeval/TrainingData.kt), on random homes.
#
#   finetune/generate_data.sh 4000 /path/to/train.jsonl [seed] [--format compact] [held-out.json ...]
#
# --format compact: the short prompt (the home's names, no tool declarations) and compact command lines
# (or none / ask(...) / chat) as the answer, for a model fine-tuned as the command tier (FunctionGemma).
#
# The built-in evaluation templates are always held out: any generated request that matches one
# of them (with any names filled in) is dropped. Pass further evaluation files (e.g. the blind sets)
# to hold those out too; they are only matched against, never copied.
set -euo pipefail
count=${1:?count}
out=${2:?output .jsonl}
seed=${3:-1}
shift 3 || shift $#
format=native
if [ "${1:-}" = "--format" ]; then
    format=${2:?--format native|compact}
    shift 2
fi
here=$(cd "$(dirname "$0")/.." && pwd)
held=()
[ $# -gt 0 ] && held=(--held-out "$@")
"$here/gradlew" -q -p "$here" :llmeval:installDist
# ${held[@]+...}: bash 3.2 (macOS) treats an empty array as unbound under set -u.
"$here/llmeval/build/install/llmeval/bin/llmeval" --generate-training "$count" --seed "$seed" --format "$format" --out "$out" ${held[@]+"${held[@]}"}
