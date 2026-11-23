# Trying it on the tablet

## Install

Every push builds a debug APK. On GitHub open **Actions → Build → latest run → Artifacts → privateassistant-debug-apk**, download and unzip it, then open `app-debug.apk` on the tablet and allow installation from that source.

With a laptop: `./gradlew :app:assembleDebug` then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Walk-through

Do these in order; each step isolates one part. Note what happens at the first step that fails.

1. **Open the app.** The dashboard shows a clock. Type `what time is it` in the assistant box → it answers. This proves the app and fast path run.
2. **Timer.** Type `set a timer for 10 seconds` → a countdown appears, then an alarm and a spoken sentence (built-in voice).
3. **Weather.** Settings → Home → enter your town → the dashboard shows the temperature. Type `what's the weather tomorrow`.
4. **Lights.** Settings → Casambi lights → allow Bluetooth → Search → pick the network → enter the network password. Needs internet this once. Lights should appear on the dashboard within about 20 seconds.
   - Tap a tile, drag a slider, tap a scene.
   - Type `turn off the kitchen`, `dim the kitchen to 30 percent`, `make the floor lamp warm white`.
   - Change a light from the Casambi app or a wall switch → the tile should follow.
5. **TV.** Settings → TV box → it should list the box; tap it (or enter its IP) → enter the code shown on the TV. Then use the remote on the dashboard, `pause`, `volume up`, `open netflix`.
   - Put the box in standby and try `turn on the tv`.
6. **Voice.** Settings → Voice → turn on, allow the microphone. Three models download (about 260 MB). Then say the wake phrase ("hey home"), wait for the beep, and speak. Also try the microphone button.
7. **Language model.** Settings → Models → Language model → Download (2.6 GB). Then ask something the simple commands don't cover: `make it cosy in the living room`, `what's the capital of Peru`. The first answer is slow while the model loads.
8. **Home screen.** Settings → Home → Make this the tablet's home screen.

## Measuring the assistant

Settings → **Check the assistant** runs about 180 test requests against a copy of your home (nothing is switched) and reports how many are right and how long they take.

- **Simple commands only** takes a second and checks the rule-based path against your real light, room and scene names.
- **With the language model** takes several minutes. Its three numbers — share handled by rules, the model's accuracy, and the model's median time — are what decide whether fine-tuning is worth doing; the report ends with a plain-language reading of them.

Use **Share report** to send the result. The phrases live in `assistant/src/main/resources/eval/templates.json`; add the ways your household actually talks. Without a tablet, `./gradlew :assistant:eval` runs the rule-based part on a sample home.

One caveat: requests like "turn on the garage lights" are expected to do nothing, which is only correct if you have no light called that.

## If something fails

The useful things to report:

- Which step, and the exact message on screen.
- For lights: firmware generation (Evolution or Classic), and the network's sharing setting in the Casambi app.
- A log, if a laptop is available: `adb logcat -s Casambi TvController Voice Speaker LiteRtLlm VoiceService AndroidRuntime`.

Alexa's own hands-free listening should be switched off in the tablet's settings, or two assistants will compete for the microphone.
