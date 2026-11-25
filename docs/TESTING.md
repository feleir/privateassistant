# Trying it on the tablet

## Install

Every push builds a debug APK. On GitHub open **Actions → Build → latest run → Artifacts → privateassistant-debug-apk**, download and unzip it, then open `app-debug.apk` on the tablet and allow installation from that source.

With a laptop: `./gradlew :app:assembleDebug` then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Walk-through

The app opens on a setup flow. Each step isolates one part; note what happens at the first step that fails. Any step can be skipped and done later in Settings.

1. **Welcome.** Read it and tap Start. Nothing has used the internet yet.
2. **Lights.** Allow Bluetooth → the network should be found by itself → enter the network password. Needs internet this once. "N lights found" should follow within about 20 seconds.
3. **TV.** The box should be listed within 20 seconds (it must be on); tap it and enter the code shown on the TV. If it is not found, enter its address.
4. **Voice.** Turn on voice → allow the microphone. Nothing needs downloading: the speech models are inside the app and unpack in a few seconds on first start.
5. **Weather.** A town guessed from the time zone should already be shown. Type yours if it is wrong.
6. **Home screen.** Make this the home screen → Android asks whether to use "Home" as the home app; say yes. Builds without that question open the list of home apps instead: pick "Home".
7. **Ready** shows what is set up. Go to the dashboard.

Then on Home:

- Tap a room card: the room switches and the card changes between amber and outlined. Use − / +, drag the bar, open "N lights" and change one light's white tone.
- Tap a scene, then "All lights off", then "Turn lights back on".
- Change a light from the Casambi app or a wall switch: the card should follow.
- TV bar: play/pause, volume, Remote. "Off" asks for a second tap. Put the box in standby and try "Turn on".
- Tap **Type** in the bottom bar: `what time is it`, `set a timer for 10 seconds`, `turn off the kitchen`, `what's the weather tomorrow`.
- Say the wake phrase ("hey computer" by default), wait for the tone, speak. Mumble once to see it ask again. Tapping the microphone always gets a spoken answer, even when it cannot listen.
- Leave it alone for two minutes: it should dim to a clock; touch brings it back.
- Settings → Advanced → Language model → Download (2.6 GB), then ask `make it cosy in the living room`. The first answer is slow while the model loads.
- Settings → Status should show every row as Working.

## Measuring the assistant

Settings → Advanced → **Check the assistant** runs about 180 test requests against a copy of your home (nothing is switched) and reports how many are right and how long they take.

- **Simple commands only** takes a second and checks the command model against your real light, room and scene names.
- **With the language model** takes several minutes. Its three numbers — share handled by the command model, the language model's accuracy, and the model's median time — are what decide whether fine-tuning is worth doing; the report ends with a plain-language reading of them.

Use **Share report** to send the result. The phrases live in `assistant/src/main/resources/eval/templates.json`; add the ways your household actually talks. Without a tablet, `./gradlew :assistant:eval` runs the command model on a sample home (see [NLU.md](NLU.md)); retrain it on phrasings it misses rather than adding rules.

One caveat: requests like "turn on the garage lights" are expected to do nothing, which is only correct if you have no light called that.

### From a laptop, with adb

`app/src/androidTest/.../DeviceBenchmark.kt` takes the measurements listed in [MODEL-PLAN.md](MODEL-PLAN.md) inside the app's own process, against a recorded sample home; no light or TV is touched.

**Never run `connectedAndroidTest`:** it uninstalls the app afterwards, wiping the pairing, the lights and the downloaded model. Install and run by hand instead.

Install for the tablet user who has the app; `adb shell am get-current-user` gives the number, here 10:

```
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r --user 10 app/build/outputs/apk/debug/app-debug.apk
adb install -r --user 10 app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Install only builds signed with the same key as the one on the tablet. Otherwise Android refuses the update, and the only way past is an uninstall.

Run one test at a time:

```
R=dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner
B=dev.privateassistant.app.DeviceBenchmark
adb shell am instrument --user 10 -w -e class $B#commandModel $R
adb shell am instrument --user 10 -w -e class $B#languageModel -e limit 60 $R
adb shell am instrument --user 10 -w -e class $B#languageModel -e limit 60 -e skipReply off $R
adb shell am instrument --user 10 -w -e class $B#heatLoop -e minutes 30 $R
```

| Test | What it measures |
|---|---|
| `commandModel` | Load time, cold first sentence, then median and 90th-percentile latency, and memory. |
| `languageModel` | The built-in cases through Gemma. Reports the first request (model load plus instructions), the engine's reading and writing speed, peak memory, heat before and after, and the full report.<br>`skipReply off` keeps the second model turn after actions, for comparison.<br>The engine's prompt-token count shows whether `clone()` works: about 50 tokens per request if it does, about 1,200 if not. |
| `heatLoop` | One command every 20 s, logging latency, thermal status and headroom. |

Speech recognition has its own benchmark, `SpeechBenchmark` ([SPEECH.md](SPEECH.md)). It compares Android's on-device recogniser with Moonshine on the same recordings and never passes text to the assistant:

```
S=dev.privateassistant.app.SpeechBenchmark
adb shell am instrument --user 10 -w -e class $S#availability $R
adb shell am instrument --user 10 -w -e class $S#recognition -e engines tiny,base,android,android-nohints,android-stream -e voices piper,system $R
adb shell run-as dev.privateassistant.app --user 10 cat files/bench/speech-recognition.txt
```

The first run synthesises the recordings into `files/bench/speech/`, and later runs reuse them. Other options are `-e limit N`, `-e pad MS` (silence around each recording for Android) and `-e language en-US`.

Before a run, keep the screen awake while on USB: `adb shell svc power stayon usb`. Undo it with `adb shell svc power stayon false`.

Gemma holds 2.5–2.9 GB while loaded, which pushes this tablet into swap. While it is loaded the tablet can stall, and adb can drop off USB. The tests unload it when they finish.
- Don't use the app during a language-model run: requests queue behind the test's.
- If adb drops, the test keeps running on the tablet. Its result still lands in `files/bench/`.
- The tablet can say "USB debugging connected" while `adb devices` lists nothing: the laptop's adb server lost the device after a USB reset. Fix it with `adb kill-server && adb start-server`.
- **Wi-Fi fallback:** with Wireless debugging on, `adb mdns services` shows the tablet's `_adb-tls-connect` address. A laptop already trusted over USB can then `adb connect <ip>:<port>` without pairing. With both USB and Wi-Fi connected, plain `adb` commands fail with "more than one device": use `-s <serial>` or disconnect one.

Results print as `INSTRUMENTATION_STATUS: bench=…` lines. They are also logged under the tag `Bench` and kept in the app's `files/bench/`:

```
adb shell run-as dev.privateassistant.app --user 10 cat files/bench/languageModel-skip.txt
```

To test without downloading the language model on the tablet, copy a verified file from the laptop:

```
adb push gemma-4-E2B-it.litertlm /data/local/tmp/llm.litertlm
adb shell run-as dev.privateassistant.app --user 10 sh -c "'cp /data/local/tmp/llm.litertlm files/models/llm.litertlm && echo download:181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c > files/models/.llm.ready'"
adb shell rm /data/local/tmp/llm.litertlm
adb shell am force-stop --user 10 dev.privateassistant.app
```

The marker must hold the file's SHA-256 as pinned in `ModelCatalog.LLM`, so check the file with `shasum -a 256` first. The app reads markers only at start-up, which is why it is stopped afterwards.

## Home key, reboot and power cut

These are the launcher's duties (UX-TIER1-AUDIT §4 #1, #3 and #6). The unit tests in `LauncherDutiesTest` cover the logic, but the tablet still has to be checked by hand, in both OS dark modes. On the test tablet the app lives in **Android user 10**, so every `adb` command takes `--user 10`.

### Home key

1. Open a room panel, then press Home (`adb shell input keyevent KEYCODE_HOME`). The panel closes and the dashboard shows.
2. Open Settings → Privacy and press Home. You get the dashboard. Settings then opens on Status, and asks for the PIN again if one is set.
3. Let the idle clock come up (2 min), then press Home. The dashboard shows at full brightness. At night it shows at the dimmed night level.
4. Open another app from Apps, wait more than 2 minutes, then press Home or Back. You get the dashboard, not the dim clock.
5. Check the status-bar and navigation-bar icons on Paper (dark icons) and on Midnight and at night (light icons). On the idle clock and the ringing screen the bars are hidden, and a swipe from the edge brings them back.
6. Leave the idle clock running from before 22:00 until after it (or from before 07:00 until after it). It dims or brightens on the minute.

### Reboot and power cut

Do this only with the owner present: it restarts the tablet.

Before you start: set an alarm for about 10 minutes ahead and a 15-minute timer. Note `adb shell dumpsys alarm | grep -A3 dev.privateassistant.app`.

1. Cut the power or run `adb reboot`. Do not touch the tablet.
2. `adb shell am get-current-user`. If it says **0**, the tablet booted into the owner profile. The app is installed only in user 10, so it is **not running**, and nothing rings until someone switches to that profile and unlocks it. Record which profile the tablet starts in and whether it asks for a PIN.
3. Once user 10 is unlocked (by itself or by hand), the dashboard should appear with no touch. This needs the app to be the default home app for that user: check Settings → This tablet.
4. `adb shell dumpsys alarm | grep -A3 dev.privateassistant.app` should again list the `TIME_DUE` alarm (alarms, timers and reminders) and, if any routine has a time trigger, `ROUTINE_ALARM`. `BootReceiver` sets them again on `BOOT_COMPLETED`. Android sends that to each user only after the user unlocks.
5. The alarm rings on time, and so does the timer if it is still running. Anything that came due while the app was not running rings on start-up if it is less than 10 minutes late. Anything later shows as a notice ("Your 07:00 alarm went off while the tablet was not running").
6. Voice starts once the dashboard is on screen. Lights and TV reconnect by themselves.

Known limits: the app is not `directBootAware`, so it does not get `LOCKED_BOOT_COMPLETED`. Between a reboot and the first unlock of user 10, **no alarm rings**. If the step 2 result shows that the tablet waits for an unlock, the options are a lock screen without a PIN for user 10, installing for the profile the tablet boots into, or moving the alarm store to device-protected storage (a larger change). Record the results here:

| Date | Build | Boots into user | Dashboard without touch | Alarm re-set | Alarm rang | Notes |
|---|---|---|---|---|---|---|
| | | | | | | |

## Goodnight and Do Not Disturb

Goodnight turns on Android's Do Not Disturb ("alarms only") until 07:00, puts the bedroom at 20 % warm, fades every other light that is on from its own level to off over 5 minutes, and switches the TV off. Unit tests: `GoodnightTest` (core), `RoutineStoreTest` (the upgrade of an untouched old Goodnight).

**Grant once, in user 10.** The permission is per Android user, so it must be given in the profile the app runs in.

1. In the app: Settings → Status (or Settings → Routines) shows "Allow Do Not Disturb access". Press **Allow**.
2. Android opens its "Do Not Disturb access" list. Find **Private Assistant**, switch it on, confirm, and press Back. The row disappears.
3. Without touching the tablet: `adb shell cmd notification allow_dnd dev.privateassistant.app --user 10` does the same.

**Check by hand.** Say "good night". The answer is "Goodnight: Do Not Disturb until 7:00, bedroom at 20 percent, other lights fading off over 5 minutes, TV off." The status bar shows the Do Not Disturb icon, and `adb shell dumpsys alarm | grep -A3 DND_END` lists the end alarm. A household alarm still rings, and when it does, Do Not Disturb goes off. If you change Do Not Disturb by hand during the night, the app leaves your setting alone in the morning. After a reboot the end alarm is set again (or Do Not Disturb ends at once if 07:00 has passed).

## If something fails

The useful things to report:

- Which step, and the exact message on screen.
- For lights: firmware generation (Evolution or Classic), and the network's sharing setting in the Casambi app.
- A log, if a laptop is available: `adb logcat -s Casambi TvController Voice Speaker LiteRtLlm VoiceService AndroidRuntime`.

Alexa's own hands-free listening should be switched off in the tablet's settings, or two assistants will compete for the microphone.
