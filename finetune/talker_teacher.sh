#!/bin/bash
# Runs the teacher (finetune/talker_teacher.py) under the shared GPU lock: waits for the lock, starts llama-server
# with Qwen3-4B on Metal (the teacher of both rounds), runs each "MODE IN OUT" job given, stops the server and releases the lock (also on failure).
#
#   finetune/talker_teacher.sh replies cases.jsonl out.jsonl [questions articles.jsonl out.jsonl] [sh "COMMAND" -] ...
# ("sh" runs a shell step between jobs, e.g. building the judge's pairs from the questions.)
#
# TEACHER (the GGUF) and LLAMA_BIN (llama.cpp b12756's macOS build) default to the paths in finetune/README.md.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
T=${TALKER_DIR:-$HOME/.cache/privateassistant-finetune/talker}
TEACHER=${TEACHER:-$T/teacher/Qwen3-4B-Q4_K_M.gguf}
LLAMA_BIN=${LLAMA_BIN:-$T/llama.cpp/bin/llama-b12756}
LOCK=$HOME/.cache/privateassistant-finetune/gpu.lock
PORT=${PORT:-8199}

until mkdir "$LOCK" 2>/dev/null; do sleep 60; done
echo talker > "$LOCK/owner"
server=
caf=
cleanup() { for p in $server $caf; do kill "$p" 2>/dev/null; done; [ -n "$server" ] && wait "$server" 2>/dev/null; rm -rf "$LOCK"; }
trap cleanup EXIT INT TERM
echo "$(date) lock taken"
caffeinate -dims -t 21600 &
caf=$!
"$LLAMA_BIN/llama-server" -m "$TEACHER" -ngl 99 -c "${CTX:-16384}" -np 4 --port "$PORT" --host 127.0.0.1 --jinja --no-webui > "$T/teacher-server.log" 2>&1 &
server=$!
until curl -s -m 2 "http://127.0.0.1:$PORT/health" | grep -q ok; do
    kill -0 "$server" 2>/dev/null || { echo "server died"; exit 1; }
    sleep 2
done
while [ $# -ge 3 ]; do
    echo "$(date) $1 $2 -> $3"
    if [ "$1" = sh ]; then
        bash -c "$2" || echo "step failed: $2"
    else
        python3 -I "$here/talker_teacher.py" "$1" "http://127.0.0.1:$PORT" "$2" "$3" || echo "job $1 failed"
    fi
    shift 3
done
echo "$(date) done"
