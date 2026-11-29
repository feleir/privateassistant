#!/usr/bin/env bash
# Copies the screenshots the README and docs/UX.md show from the screenshot tests' output into docs/media/screenshots.
#
# The Robolectric screenshot tests (ScreenshotTest and the other *ScreenshotTest classes) write every screen to
# app/build/screenshots on each `./gradlew :app:testDebugUnitTest`; that folder is not tracked. Run this after a UI
# change that alters one of the screens below, then commit the changed PNGs. NO_TESTS=1 skips the test run and copies
# what is already in app/build/screenshots.
set -euo pipefail

cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

# The curated set: keep in step with docs/UX.md, "The screens".
shots="
80-home-clockfirst-lights-on
31-home-lights-on
04-room-panel
05-tv-remote
08-assistant-answer
70-voice-wash-done-paper
39-idle-on-line
15-setup-lookups
85-settings-overview
20-settings-privacy
"

if [ -z "${NO_TESTS:-}" ]; then
    ./gradlew --no-daemon -q :app:testDebugUnitTest --tests 'dev.privateassistant.app.*Screenshot*' --rerun
fi

out=docs/media/screenshots
mkdir -p "$out"
for s in $shots; do
    src="app/build/screenshots/$s.png"
    [ -f "$src" ] || { echo "missing: $src (did the screenshot tests run?)" >&2; exit 1; }
    cp "$src" "$out/$s.png"
done
echo "Copied $(echo $shots | wc -w | tr -d ' ') screenshots to $out"
