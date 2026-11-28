#!/bin/bash
# llama.cpp on the tablet, inside the app's sandbox (run-as, user 10), for the measurements in
# docs/MODEL-PLAN.md, "Replacing Gemma 4: resident models". Nothing here touches a light or the TV: the
# server only answers the requests you send it (llmeval --llama-url, kv_restore.py, curl).
# WHERE=tmp runs everything as the shell user in /data/local/tmp/pa-llama-bench instead, leaving the app's files
# alone (for a quick llama-bench; `adb shell rm -r /data/local/tmp/pa-llama-bench` afterwards).
#
# Set up once (official build from https://github.com/ggml-org/llama.cpp/releases, CPU only):
#   gh release download b12774 --repo ggml-org/llama.cpp -p 'llama-b12774-bin-android-arm64.tar.gz'
#   tar xzf llama-b12774-bin-android-arm64.tar.gz
#   llmeval/tools/tablet-llama.sh install llama-b12774
# (Release v1.1.0, the app's pin, carries no binaries: they are on build b12774, the same commit.)
#
#   tablet-llama.sh install DIR            copy llama-server, llama-bench and their .so files into files/models/bench/llama
#   tablet-llama.sh push LOCAL.gguf        copy a model there (through /data/local/tmp, removed afterwards)
#   tablet-llama.sh rm NAME.gguf           delete a model there
#   tablet-llama.sh bench NAME.gguf [args] llama-bench, 2 threads: reading 35 and 128 tokens, writing 16 (args: --repack 0 ...)
#   tablet-llama.sh start NAME.gguf CTX [llama-server args]   serve on 127.0.0.1:$PORT (default 8190), forwarded to the laptop
#   tablet-llama.sh stop                   stop every llama-server
#   tablet-llama.sh mem                    one line per server: time, then Rss Pss Pss_Anon Pss_File Swap of each server
#                                          (kB, /proc/PID/smaps_rollup), then the tablet's MemAvailable and SwapFree
#   tablet-llama.sh sample SECONDS FILE    `mem` every 3 s
#   tablet-llama.sh uninstall              delete files/models/bench/llama
#
# Then score on the tablet's CPU from the laptop, e.g. the fine-tuned FunctionGemma on the built-in cases:
#   ./gradlew :llmeval:run --args="--model fg-v2-q8_0.gguf --format short --llama-url http://127.0.0.1:8190 --out ..."
#
# ANDROID_SERIAL must name the tablet (Wi-Fi adb: `adb mdns services`).
set -e
ADB=${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}
if [ "$WHERE" = tmp ]; then RA=""; D=/data/local/tmp/pa-llama-bench
else RA="run-as dev.privateassistant.app --user 10"; D=files/models/bench/llama; fi
PORT=${PORT:-8190}
THREADS=${THREADS:-2}
case "$1" in
install)
  if [ -z "$RA" ]; then
    $ADB shell mkdir -p $D
    $ADB push "$2"/llama-server "$2"/llama-bench "$2"/*.so $D/ | tail -1
    $ADB shell chmod 755 $D/llama-server $D/llama-bench
    exit
  fi
  $ADB shell mkdir -p /data/local/tmp/pa-llama
  $ADB push "$2"/llama-server "$2"/llama-bench "$2"/*.so /data/local/tmp/pa-llama/ | tail -1
  $ADB shell "$RA sh -c 'mkdir -p $D && cp /data/local/tmp/pa-llama/* $D/ && chmod 755 $D/llama-server $D/llama-bench'"
  $ADB shell rm -r /data/local/tmp/pa-llama
  ;;
push)
  n=$(basename "$2")
  if [ -z "$RA" ]; then $ADB push "$2" $D/"$n" | tail -1; exit; fi
  $ADB shell mkdir -p /data/local/tmp/pa-llama
  $ADB push "$2" /data/local/tmp/pa-llama/"$n" | tail -1
  $ADB shell "$RA cp /data/local/tmp/pa-llama/$n $D/$n"
  $ADB shell rm -r /data/local/tmp/pa-llama
  ;;
rm)
  $ADB shell "$RA rm -f $D/$2"
  ;;
uninstall)
  $ADB shell "$RA rm -r $D"
  ;;
bench)
  m=$2; shift 2
  $ADB shell "$RA sh -c 'cd $D && LD_LIBRARY_PATH=. ./llama-bench -m $m -p 35,128 -n 16 -t $THREADS -r 3 $* 2>&1 | grep -E \"^\\|\"'"
  ;;
start)
  m=$2; c=$3; shift 3
  # Detached, so this adb shell returns; the laptop then waits for /health through the forwarded port.
  $ADB shell "$RA sh -c 'cd $D && LD_LIBRARY_PATH=. setsid nohup ./llama-server -m $m --host 127.0.0.1 --port $PORT -c $c -t $THREADS -np 1 --jinja --no-webui --cache-ram 0 $* < /dev/null > server-$PORT.log 2>&1 &'" < /dev/null > /dev/null 2>&1 &
  $ADB forward tcp:$PORT tcp:$PORT > /dev/null
  t0=$(date +%s)
  for _ in $(seq 1 900); do curl -s -m 2 "http://127.0.0.1:$PORT/health" 2>/dev/null | grep -q '"ok"' && break; sleep 0.2; done
  echo "ready after about $(( $(date +%s) - t0 )) s (adb round trips included)"
  $ADB shell "$RA grep -E 'buffer size|model loaded' $D/server-$PORT.log" | sed -E 's/^[0-9.]+ [A-Z] //' | cut -c1-140
  ;;
stop)
  $ADB shell "$RA sh -c 'pkill llama-server || true; sleep 0.5; pidof llama-server || echo stopped'"
  ;;
mem)
  $ADB shell "$RA sh -c 'echo -n \$(date +%s); for p in \$(pidof llama-server); do awk \"/^(Rss|Pss|Pss_Anon|Pss_File|Swap):/{printf \\\" %s\\\", \\\$2}\" /proc/\$p/smaps_rollup; done; awk \"/^(MemAvailable|SwapFree):/{printf \\\" %s\\\", \\\$2}\" /proc/meminfo; echo'"
  ;;
sample)
  end=$(( $(date +%s) + $2 )); : > "$3"
  while [ "$(date +%s)" -lt "$end" ]; do "$0" mem >> "$3"; sleep 3; done
  ;;
*)
  sed -n '2,28p' "$0"; exit 2
  ;;
esac
