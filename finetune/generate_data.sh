#!/bin/bash
# Generates the fine-tuning conversations with the app's own prompt builder and tools
# (llmeval/src/main/kotlin/dev/privateassistant/llmeval/TrainingData.kt), on random homes.
#
#   finetune/generate_data.sh 4000 /path/to/train.jsonl [seed] [held-out.json ...]
#
# The built-in evaluation templates are always held out: any generated request that matches one
# of them (with any names filled in) is dropped. Pass further evaluation files (e.g. a blind set)
# to hold those out too; they are only matched against, never copied.
set -euo pipefail
count=${1:?count}
out=${2:?output .jsonl}
seed=${3:-1}
shift 3 || shift $#
here=$(cd "$(dirname "$0")/.." && pwd)
held=()
[ $# -gt 0 ] && held=(--held-out "$@")
"$here/gradlew" -q -p "$here" :llmeval:installDist
# ${held[@]+...}: bash 3.2 (macOS) treats an empty array as unbound under set -u.
"$here/llmeval/build/install/llmeval/bin/llmeval" --generate-training "$count" --seed "$seed" --out "$out" ${held[@]+"${held[@]}"}
