#!/bin/bash
# Downloads what the wake-word comparison (voice-lab/wake_compare.py, oww_train.py) needs, from official sources only,
# into ~/.cache/privateassistant-wake/dl/ (each download in its own folder; nothing here is committed).
#
#   openWakeWord v0.5.1 feature models (Apache-2.0)     github.com/dscripka/openWakeWord/releases
#   openWakeWord negative features (CC BY-NC-SA 4.0)    huggingface.co/datasets/davidscripka/openwakeword_features
#     ACAV100M: only the first 1 000 000 rows (~360 h) are fetched with an HTTP range request; the 11 h
#     false-positive validation set (DiPCo, Santa Barbara corpus, MUSDB) whole.
#   Piper voices (each voice's MODEL_CARD gives its licence)   huggingface.co/rhasspy/piper-voices
#   LibriSpeech test-clean (evaluation) and dev-clean (training noise only) (CC BY 4.0)   openslr.org/12
#   FLEURS es_419 dev (CC BY 4.0)                       huggingface.co/datasets/google/fleurs
#
# bash 3.2 compatible.  Run:  bash voice-lab/fetch_wake_data.sh
set -e
D=~/.cache/privateassistant-wake/dl
mkdir -p "$D"
get() {  # get DIR URL [RANGE]
  mkdir -p "$D/$1"
  local f="$D/$1/$(basename "$2")"
  if [ -s "$f" ]; then return; fi
  if [ -n "$3" ]; then curl -sfL -r "$3" -o "$f.part" "$2"; else curl -sfL -o "$f.part" "$2"; fi
  mv "$f.part" "$f"
  echo "got $f"
}

OWW=https://github.com/dscripka/openWakeWord/releases/download/v0.5.1
get oww-models $OWW/melspectrogram.onnx
get oww-models $OWW/embedding_model.onnx
get oww-models $OWW/melspectrogram.tflite
get oww-models $OWW/embedding_model.tflite

F=https://huggingface.co/datasets/davidscripka/openwakeword_features/resolve/main
get oww-features $F/validation_set_features.npy
# 128-byte .npy header + 1 000 000 rows of 16 x 96 float16.
get oww-features $F/openwakeword_features_ACAV100M_2000_hrs_16bit.npy 0-3072000127

P=https://huggingface.co/rhasspy/piper-voices/resolve/main
for v in en/en_US/l2arctic/medium/en_US-l2arctic-medium en/en_US/libritts_r/medium/en_US-libritts_r-medium \
         en/en_GB/vctk/medium/en_GB-vctk-medium en/en_US/arctic/medium/en_US-arctic-medium \
         en/en_US/lessac/medium/en_US-lessac-medium \
         es/es_ES/sharvard/medium/es_ES-sharvard-medium es/es_ES/davefx/medium/es_ES-davefx-medium \
         es/es_MX/ald/medium/es_MX-ald-medium es/es_MX/claude/high/es_MX-claude-high es/es_AR/daniela/high/es_AR-daniela-high \
         es/es_ES/carlfm/x_low/es_ES-carlfm-x_low es/es_ES/mls_9972/low/es_ES-mls_9972-low es/es_ES/mls_10246/low/es_ES-mls_10246-low \
         de/de_DE/thorsten/medium/de_DE-thorsten-medium fr/fr_FR/siwis/medium/fr_FR-siwis-medium \
         it/it_IT/paola/medium/it_IT-paola-medium pt/pt_BR/faber/medium/pt_BR-faber-medium; do
  n=$(basename $v)
  get piper/$n $P/$v.onnx
  get piper/$n $P/$v.onnx.json
  get piper/$n "$P/$(dirname $v)/MODEL_CARD"
done

get librispeech https://www.openslr.org/resources/12/test-clean.tar.gz
get librispeech https://www.openslr.org/resources/12/dev-clean.tar.gz
get fleurs https://huggingface.co/datasets/google/fleurs/resolve/main/data/es_419/audio/dev.tar.gz
get fleurs https://huggingface.co/datasets/google/fleurs/resolve/main/data/es_419/dev.tsv
echo done
