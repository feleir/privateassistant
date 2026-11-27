#!/bin/bash
# Scores a talker GGUF on the Mac with llama.cpp b12756's llama-server (CPU, the app's context and ubatch), the app's
# prompts and the app's guards (docs/TALKER.md, "The fine-tune"):
#   - the 40-question Wikipedia fixture, 3 runs (llmeval/tools/general-questions-wikipedia.json);
#   - the 125 ReplyCases through ModelReplyWriter (llmeval --writer ... --llama-url);
#   - the generated dev splits: lookups (talker_data.py lookups) and replies (llmeval --reply-data, another seed).
#
#   finetune/talker_evaluate.sh MODEL.gguf LABEL [PORT]
set -uo pipefail
model=${1:?model.gguf}
label=${2:?label}
port=${3:-8192}
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/.." && pwd)
T=${TALKER_DIR:-$HOME/.cache/privateassistant-finetune/talker}
E=$T/eval
D=$T/data
mkdir -p "$E"
LLMEVAL=$root/llmeval/build/install/llmeval/bin/llmeval
"$T/llama.cpp/bin/llama-b12756/llama-server" -m "$model" -c 1536 -ub 64 -t 4 -ngl 0 -np 1 --jinja --no-webui \
    --port "$port" --host 127.0.0.1 > "$E/server-$label.log" 2>&1 &
server=$!
trap 'kill $server 2>/dev/null' EXIT
until curl -s -m 2 "http://127.0.0.1:$port/health" | grep -q ok; do sleep 2; done
url=http://127.0.0.1:$port

python3 -I "$here/talker_eval.py" fixture "$url" "$root/llmeval/tools/general-questions-wikipedia.json" "$E/$label-fixture.jsonl" --runs 3 2>/dev/null
"$LLMEVAL" --check-lookups "$E/$label-fixture.jsonl" --out "$E/$label-fixture-checked.jsonl"
python3 -I "$here/talker_score.py" fixture "$E/$label-fixture-checked.jsonl" > "$E/$label-fixture.txt"

"$LLMEVAL" --writer "$model" --llama-url "$url" --prompting system --budget-ms 60000 --label "$label" --out "$E/writer-$label" \
    > "$E/$label-writer.txt" 2>&1

python3 -I "$here/talker_eval.py" lookups "$url" "$D/lookup-dev.jsonl" "$E/$label-lookupdev.jsonl" 2>/dev/null
"$LLMEVAL" --check-lookups "$E/$label-lookupdev.jsonl" --out "$E/$label-lookupdev-checked.jsonl"
python3 -I "$here/talker_score.py" dev "$E/$label-lookupdev-checked.jsonl" > "$E/$label-lookupdev.txt"

python3 -I "$here/talker_eval.py" replies "$url" "$D/reply-dev200.jsonl" "$E/$label-replydev.jsonl" 2>/dev/null
"$LLMEVAL" --check-replies "$E/$label-replydev.jsonl" --out "$E/$label-replydev-checked.jsonl"
python3 -I "$here/talker_score.py" replies "$E/$label-replydev-checked.jsonl" > "$E/$label-replydev.txt"
echo "done $(date)"
