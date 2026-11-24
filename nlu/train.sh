#!/usr/bin/env bash
# Rebuilds the command model from scratch: data, training, export. See docs/NLU.md.
#
#   nlu/train.sh                 # writes nlu/assets/nlu/model.bin, vocab.txt and the parity fixtures
#   NLU_VENV=/tmp/venv nlu/train.sh
#
# Reproducible: pinned packages (requirements.txt), a pinned dataset revision checked by SHA-256,
# fixed seeds and deterministic PyTorch kernels. Then run ./gradlew :nlu:test :assistant:test :assistant:eval.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
VENV="${NLU_VENV:-$HOME/.cache/privateassistant-nlu-venv}"
WORK="${NLU_WORK:-$HERE/build}"
BASE="${NLU_BASE:-google/bert_uncased_L-4_H-256_A-4}"
EPOCHS="${NLU_EPOCHS:-3}"
LR="${NLU_LR:-1.5e-4}"
SEED="${NLU_SEED:-13}"
export HF_HUB_DISABLE_XET=1

if [ ! -x "$VENV/bin/python" ]; then
  python3 -m venv "$VENV"
fi
"$VENV/bin/pip" install -q -r "$HERE/requirements.txt"
PY="$VENV/bin/python"

# CLINC150 (CC BY 3.0): real assistant requests, used only as examples of "not a home command".
CLINC_REV=155b9c710419136e17307b80d0a13e68cd46b4ec
mkdir -p "$WORK/clinc"
declare -A SHA=(
  [train]=30188119cf9f86fc9db27e1c22442d091cb5cb0913c9496f945fe11e7a02a28f
  [validation]=fbd545b46c611c4a7ba4b48cae6c7f09bb5b59f33ff56206ad1cd366c85cdfaa
  [test]=3e60e45b25bf86543aa5df8ba4fcc674114164e6184f0197690648c2908d0102
)
for split in train validation test; do
  f="$WORK/clinc/$split.parquet"
  if [ ! -f "$f" ] || ! echo "${SHA[$split]}  $f" | sha256sum -c --quiet; then
    curl -sSfL -o "$f" "https://huggingface.co/datasets/clinc/clinc_oos/resolve/$CLINC_REV/plus/$split-00000-of-00001.parquet"
    echo "${SHA[$split]}  $f" | sha256sum -c --quiet
  fi
done

cd "$HERE/train"
"$PY" generate.py --out "$WORK/data" --seed "$SEED" --clinc "$WORK/clinc"
"$PY" -u train.py --data "$WORK/data" --dev "$HERE/data/dev.txt" --base "$BASE" --epochs "$EPOCHS" --lr "$LR" --seed "$SEED" --out "$WORK/run"
"$PY" export.py --run "$WORK/run" --data "$WORK/data" --dev "$HERE/data/dev.txt" \
  --assets "$HERE/assets/nlu" --fixtures "$HERE/src/test/resources/parity"
echo "Done. Now: ./gradlew :nlu:test :assistant:test :assistant:eval"
