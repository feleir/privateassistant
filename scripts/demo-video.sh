#!/usr/bin/env bash
# Makes the demo video from the app's own tests (docs/TESTING.md, "The demo video"):
#   1. DemoVideoFrames renders each step with a fake home into build/demo-video/frames
#   2. scripts/demo_video.py speaks the lines (Piper Cori for the tablet, Piper Norman for the person),
#      lays out the frames, draws the captions, and writes docs/media/demo.mp4 and docs/media/demo-preview.gif
#
# Needs JDK 21, the Android SDK, ffmpeg, and uv or python3 (3.10 or later). NO_AUDIO=1 makes it captions only.
set -euo pipefail

cd "$(dirname "$0")/.."
root=$(pwd)
work="$root/build/demo-video"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

command -v ffmpeg >/dev/null || { echo "ffmpeg is needed (brew install ffmpeg)" >&2; exit 1; }

echo "== Frames (DemoVideoFrames)"
./gradlew --no-daemon -q :app:fetchSpeechModels
./gradlew --no-daemon -q :app:testDebugUnitTest --tests dev.privateassistant.app.DemoVideoFrames --rerun \
    -PdemoVideoFrames="$work/frames"
test -s "$work/frames/frames.tsv" || { echo "No frames: the test did not run" >&2; exit 1; }

echo "== Python environment ($work/venv)"
packages="sherpa-onnx==1.13.8 onnx==1.23.2 numpy==2.5.5 pillow==13.0.0"
if [ ! -x "$work/venv/bin/python" ]; then
    if command -v uv >/dev/null; then
        uv venv -q --python 3.12 "$work/venv"
    else
        python3 -m venv "$work/venv"
    fi
fi
if command -v uv >/dev/null; then
    # shellcheck disable=SC2086
    uv pip install -q --python "$work/venv/bin/python" $packages
else
    # shellcheck disable=SC2086
    "$work/venv/bin/python" -m pip install -q $packages
fi

echo "== Video"
audio=""
if [ "${NO_AUDIO:-0}" = "1" ]; then audio="--no-audio"; fi
"$work/venv/bin/python" -I scripts/demo_video.py \
    --frames "$work/frames" \
    --cori "$root/app/build/speechModels/models/vits-piper-en_GB-cori-medium" \
    --norman "$work/voices/norman" \
    --work "$work" \
    --out "$root/docs/media" $audio
