#!/usr/bin/env bash
# Rebuilds the command model from scratch: data, training, export. See docs/NLU.md.
#
#   nlu/train.sh                 # writes nlu/assets/nlu/en/model.bin, vocab.txt and the parity fixtures
#   NLU_VENV=/tmp/venv nlu/train.sh
#   NLU_PYTHON=/path/to/python3.12 nlu/train.sh      # interpreter for the virtualenv (3.11-3.14)
#
# Quick smoke run that leaves the shipped files alone:
#   NLU_WORK=/tmp/nlu NLU_SCALE=0.05 NLU_EPOCHS=1 NLU_ASSETS=/tmp/nlu/assets NLU_FIXTURES=/tmp/nlu/parity nlu/train.sh
#
# Reproducible: pinned packages (requirements.txt), a pinned dataset revision checked by SHA-256,
# fixed seeds and deterministic PyTorch kernels. Then run ./gradlew :nlu:test :assistant:test :assistant:eval.
# Runs with bash 3.2 (macOS) and on Linux.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
VENV="${NLU_VENV:-$HOME/.cache/privateassistant-nlu-venv}"
WORK="${NLU_WORK:-$HERE/build}"
BASE="${NLU_BASE:-google/bert_uncased_L-4_H-256_A-4}"
EPOCHS="${NLU_EPOCHS:-3}"
LR="${NLU_LR:-1.5e-4}"
SEED="${NLU_SEED:-13}"
SCALE="${NLU_SCALE:-1}"
# The English pack's folder: nlu=nlu/en in core/src/main/resources/lang/en/pack.properties (docs/I18N-PLAN.md, 0.7).
ASSETS="${NLU_ASSETS:-$HERE/assets/nlu/en}"
FIXTURES="${NLU_FIXTURES:-$HERE/src/test/resources/parity}"
export HF_HUB_DISABLE_XET=1

# The pins need Python 3.11-3.14 (numpy 2.3 needs 3.11; torch 2.9.1 has no 3.15 wheels). On Apple
# silicon the interpreter must be arm64: an x86_64 one (e.g. Intel Homebrew under Rosetta) gets no
# current torch wheels.
find_python() {
  if [ -n "${NLU_PYTHON:-}" ]; then
    echo "$NLU_PYTHON"
    return
  fi
  local uv
  uv="$(command -v uv || true)"
  [ -z "$uv" ] && [ -x "$HOME/.local/bin/uv" ] && uv="$HOME/.local/bin/uv"
  if [ -n "$uv" ] && "$uv" python find --managed-python 3.12 >/dev/null 2>&1; then
    "$uv" python find --managed-python 3.12
    return
  fi
  local p
  for p in python3.12 python3.13 python3.11 python3; do
    if command -v "$p" >/dev/null 2>&1; then
      command -v "$p"
      return
    fi
  done
  echo python3
}

check_python() {
  "$1" - <<'EOF' || exit 1
import platform, subprocess, sys
v = sys.version_info[:2]
if not (3, 11) <= v <= (3, 14):
    sys.exit(f"nlu/train.sh: {sys.executable} is Python {v[0]}.{v[1]}; the pinned packages need 3.11-3.14. "
             "Set NLU_PYTHON (e.g. `uv python install 3.12; NLU_PYTHON=$(uv python find 3.12)`), "
             "or delete NLU_VENV if it was made with another Python.")
if sys.platform == "darwin" and platform.machine() != "arm64":
    try:
        arm = subprocess.run(["sysctl", "-n", "hw.optional.arm64"], capture_output=True, text=True).stdout.strip() == "1"
    except OSError:
        arm = False
    if arm:
        sys.exit(f"nlu/train.sh: {sys.executable} is an {platform.machine()} build running under Rosetta on an "
                 "Apple silicon Mac; use an arm64 Python (e.g. `uv python install 3.12`) via NLU_PYTHON, "
                 "or delete NLU_VENV if it was made with another Python.")
EOF
}

if [ ! -x "$VENV/bin/python" ]; then
  SYS_PY="$(find_python)"
  check_python "$SYS_PY"
  "$SYS_PY" -m venv "$VENV"
fi
PY="$VENV/bin/python"
check_python "$PY"
"$PY" -m pip install -q -r "$HERE/requirements.txt"

# SHA-256 of a file, with GNU coreutils (Linux) or shasum (macOS).
sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

# CLINC150 (CC BY 3.0): real assistant requests, used only as examples of "not a home command".
CLINC_REV=155b9c710419136e17307b80d0a13e68cd46b4ec
clinc_sha() {
  case "$1" in
    train) echo 30188119cf9f86fc9db27e1c22442d091cb5cb0913c9496f945fe11e7a02a28f ;;
    validation) echo fbd545b46c611c4a7ba4b48cae6c7f09bb5b59f33ff56206ad1cd366c85cdfaa ;;
    test) echo 3e60e45b25bf86543aa5df8ba4fcc674114164e6184f0197690648c2908d0102 ;;
  esac
}
mkdir -p "$WORK/clinc"
for split in train validation test; do
  f="$WORK/clinc/$split.parquet"
  want="$(clinc_sha "$split")"
  if [ ! -f "$f" ] || [ "$(sha256 "$f")" != "$want" ]; then
    curl -sSfL -o "$f" "https://huggingface.co/datasets/clinc/clinc_oos/resolve/$CLINC_REV/plus/$split-00000-of-00001.parquet"
    if [ "$(sha256 "$f")" != "$want" ]; then
      echo "nlu/train.sh: SHA-256 mismatch for $f" >&2
      exit 1
    fi
  fi
done

cd "$HERE/train"
# Every blind set is held out (as requests and earlier turns) from the sentences added since iteration 14.
HELD=""
for f in "$HERE"/../evaluation/blind*/cases.json; do [ -f "$f" ] && HELD="$HELD $f"; done
"$PY" generate.py --out "$WORK/data" --seed "$SEED" --scale "$SCALE" --clinc "$WORK/clinc" --held-out $HELD
"$PY" -u train.py --data "$WORK/data" --dev "$HERE/data/dev.txt" --base "$BASE" --epochs "$EPOCHS" --lr "$LR" --seed "$SEED" --out "$WORK/run"
"$PY" export.py --run "$WORK/run" --data "$WORK/data" --dev "$HERE/data/dev.txt" \
  --assets "$ASSETS" --fixtures "$FIXTURES"
echo "Done. Now: ./gradlew :nlu:test :assistant:test :assistant:eval"
