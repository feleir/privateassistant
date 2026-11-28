#!/bin/bash
# Scores a talker GGUF on the Mac with llama.cpp b12756's llama-server (CPU, the app's context and ubatch), the app's
# prompts and the app's guards (docs/TALKER.md, "The fine-tune"):
#   - the 40-question Wikipedia fixture, 3 runs (llmeval/tools/general-questions-wikipedia.json);
#   - the 125 ReplyCases through ModelReplyWriter (llmeval --writer ... --llama-url);
#   - the generated dev splits: lookups (talker_data.py lookups) and replies (llmeval --reply-data, another seed);
#   - the talker's answers to every candidate of the saved Wikipedia top-3 responses (llmeval/tools/lookup_top3.py),
#     for LookupReplayTest (LOOKUP_REPLAY=$E/LABEL-top3-answers.jsonl).
#
#   [LOOKUP_DEV=dev.jsonl] [PARTS="fixture writer lookupdev replydev replay"] finetune/talker_evaluate.sh MODEL.gguf LABEL [PORT]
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
LOOKUP_DEV=${LOOKUP_DEV:-$D/lookup-dev.jsonl}
PARTS=" ${PARTS:-fixture writer lookupdev replydev replay} "
part() { case "$PARTS" in *" $1 "*) return 0 ;; *) return 1 ;; esac; }
"$T/llama.cpp/bin/llama-b12756/llama-server" -m "$model" -c 1536 -ub 64 -t 4 -ngl 0 -np 1 --jinja --no-webui \
    --port "$port" --host 127.0.0.1 > "$E/server-$label.log" 2>&1 &
server=$!
trap 'kill $server 2>/dev/null' EXIT
until curl -s -m 2 "http://127.0.0.1:$port/health" | grep -q ok; do sleep 2; done
url=http://127.0.0.1:$port

if part fixture; then
python3 -I "$here/talker_eval.py" fixture "$url" "$root/llmeval/tools/general-questions-wikipedia.json" "$E/$label-fixture.jsonl" --runs 3 2>/dev/null
"$LLMEVAL" --check-lookups "$E/$label-fixture.jsonl" --out "$E/$label-fixture-checked.jsonl"
python3 -I "$here/talker_score.py" fixture "$E/$label-fixture-checked.jsonl" > "$E/$label-fixture.txt"
fi

part writer && "$LLMEVAL" --writer "$model" --llama-url "$url" --prompting system --budget-ms 60000 --label "$label" --out "$E/writer-$label" \
    > "$E/$label-writer.txt" 2>&1

if part lookupdev; then
python3 -I "$here/talker_eval.py" lookups "$url" "$LOOKUP_DEV" "$E/$label-lookupdev.jsonl" 2>/dev/null
"$LLMEVAL" --check-lookups "$E/$label-lookupdev.jsonl" --out "$E/$label-lookupdev-checked.jsonl"
python3 -I "$here/talker_score.py" dev "$E/$label-lookupdev-checked.jsonl" > "$E/$label-lookupdev.txt"
fi

if part replydev; then
python3 -I "$here/talker_eval.py" replies "$url" "$D/reply-dev200.jsonl" "$E/$label-replydev.jsonl" 2>/dev/null
"$LLMEVAL" --check-replies "$E/$label-replydev.jsonl" --out "$E/$label-replydev-checked.jsonl"
python3 -I "$here/talker_score.py" replies "$E/$label-replydev-checked.jsonl" > "$E/$label-replydev.txt"
fi
part replay && python3 -I "$root/llmeval/tools/lookup_top3.py" answers "$url" "$root/llmeval/tools/general-questions-wikipedia-top3.json" \
    "$root/llmeval/tools/general-questions-wikipedia.json" "$E/$label-top3-answers.jsonl" --runs 3 > /dev/null
echo "done $(date)"
