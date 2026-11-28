# Trying it on the tablet

## Install

Every push to a branch runs the unit tests (`./gradlew test`) and builds a debug and a release APK (`./gradlew :app:assembleDebug :app:assembleRelease`, `.github/workflows/build.yml`). On GitHub open **Actions → Build → latest run → Artifacts**: **privateassistant-debug-apk** holds `app-debug.apk`, and **privateassistant-release-apk** holds `app-release.apk`, signed with the release key when the repository's signing secrets exist and with the debug key otherwise. Download and unzip one, then open the APK on the tablet and allow installation from that source. A pushed `v*` tag instead publishes the release-signed APK and its SHA-256 as a GitHub Release (`release.yml`, [RELEASING.md](RELEASING.md)).

CI's debug APK is signed with a debug key made on the CI machine, not the laptop's, so Android will not install it over a build from the laptop (or the other way round) without an uninstall, which wipes the pairing, the lights and the models copied in.

With a laptop (JDK 21, the Android SDK at `ANDROID_HOME` or `sdk.dir` in `local.properties`):

```
./gradlew :app:assembleDebug
adb install -r -d --user 10 app/build/outputs/apk/debug/app-debug.apk
```

The first build downloads the bundled speech models (wake word, voice detection, Moonshine Tiny, the Cori voice) from sherpa-onnx's releases and checks them by SHA-256 (`fetchSpeechModels` in `app/build.gradle.kts`). The talker's native library builds only when NDK 29.0.14206865 is installed in the SDK (or with `-Pllamacpp.native=true`); without it the APK builds, but the talker cannot load. `--user 10` is the tablet user that has the app (`adb shell am get-current-user`).

## Walk-through

The app opens on a setup flow. Each step isolates one part; note what happens at the first step that fails. Any step can be skipped and done later in Settings.

1. **Welcome.** Read it and tap Start. Nothing has used the internet yet.
2. **Lights.** Allow Bluetooth → the network should be found by itself → enter the network password. Needs internet this once. "N lights found" should follow within about 20 seconds.
3. **TV.** The box should be listed within 20 seconds (it must be on); tap it and enter the code shown on the TV. If it is not found, enter its address.
4. **Voice.** Turn on voice → allow the microphone. Nothing needs downloading: the speech models are inside the app and unpack in a few seconds on first start.
5. **Look things up online.** On is chosen; Off makes general questions get a decline and sends nothing. It can be changed later in Settings → Tablet & privacy → Privacy.
6. **Weather.** A town guessed from the time zone should already be shown. Type yours if it is wrong. The Units choice (Metric or US) is here too.
7. **Home screen.** Make this the home screen → Android asks whether to use "Home" as the home app; say yes. Builds without that question open the list of home apps instead: pick "Home". Below it, **Make this the tablet's assistant** → Android's "Digital assistant app" page opens: choose "Home" (see "The tablet's assistant" below).
8. **Ready** shows what is set up. Go to the dashboard.

Then on Home:

- Tap a room card: the room switches and the card changes between amber and outlined. Use − / +, drag the bar, open "N lights" and change one light's white tone.
- Tap a scene, then "All lights off", then "Turn lights back on".
- Change a light from the Casambi app or a wall switch: the card should follow.
- TV bar: play/pause, volume, Remote. "Off" asks for a second tap. Put the box in standby and try "Turn on".
- Tap **Type** in the bottom bar: `what time is it`, `set a timer for 10 seconds`, `turn off the kitchen`, `what's the weather tomorrow`.
- Say the wake phrase ("hey computer" by default), wait for the tone, speak. Mumble once to see it ask again. Tapping the microphone always gets a spoken answer, even when it cannot listen.
- Leave it alone (while charging) for the screen timeout: Android shows the app's screen saver, a dim clock; touch brings the dashboard back. See "Screen saver" below for choosing it once.
- Install the fast language model (FunctionGemma, "Installing the command tier" below), then ask `make it cosy in the living room`. It loads in the background at start, so the first answer waits only if it is asked within a few seconds.
- Settings → Overview should say “Everything is working”.

## Tests on the laptop

The JVM suites need no tablet (JDK 21; the Android SDK is at `~/Library/Android/sdk` on the owner's Mac):

```
export ANDROID_HOME=~/Library/Android/sdk
./gradlew test
```

That runs every module's unit tests (including `samsungtv`, against a fake Samsung TV on localhost), and the app's Robolectric and screenshot tests. The screenshot tests re-render every PNG in `docs/ux/` (`proposed/` and `current/`), so after a run restore the ones a change did not mean to alter (`git checkout -- docs/ux` and keep only the intended ones). `./gradlew :app:compileDebugAndroidTestKotlin` checks that the on-device benchmarks still compile, without a tablet. The language tiers (which model answers, and the order models are loaded and released in) are covered by `LanguageTiersTest`, with fake models.

## Measuring the assistant

Settings → Tablet & privacy → Advanced → **Check the assistant** runs about 180 test requests against a copy of your home (nothing is switched) and reports how many are right and how long they take.

- **Simple commands only** takes a second and checks the command model against your real light, room and scene names.
- **With the language model** takes several minutes. Its three numbers — share handled by the command model, the language model's accuracy, and the model's median time — are what decide whether fine-tuning is worth doing; the report ends with a plain-language reading of them.

Use **Share report** to send the result. The phrases live in `assistant/src/main/resources/eval/templates.json`; add the ways your household actually talks. Without a tablet, `./gradlew :assistant:eval` runs the command model on a sample home (see [NLU.md](NLU.md)); retrain it on phrasings it misses rather than adding rules.

One caveat: requests like "turn on the garage lights" are expected to do nothing, which is only correct if you have no light called that.

### From a laptop, with adb

`app/src/androidTest/.../DeviceBenchmark.kt` takes the measurements listed in [MODEL-PLAN.md](MODEL-PLAN.md) inside the app's own process, against a recorded sample home; no light or TV is touched.

**Never run `connectedAndroidTest`:** it uninstalls the app afterwards, wiping the pairing, the lights and the downloaded model. Install and run by hand instead.

Install for the tablet user who has the app (`-d` because version codes differ between builds); `adb shell am get-current-user` gives the number, here 10:

```
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -d --user 10 app/build/outputs/apk/debug/app-debug.apk
adb install -r -d --user 10 app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Install only builds signed with the same key as the one on the tablet. Otherwise Android refuses the update, and the only way past is an uninstall.

Run one test at a time:

```
R=dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner
B=dev.privateassistant.app.DeviceBenchmark
adb shell am instrument --user 10 -w -e class $B#commandModel $R
adb shell am instrument --user 10 -w -e class $B#languageModel -e limit 60 $R
adb shell am instrument --user 10 -w -e class $B#languageModel -e limit 60 -e skipReply off $R
adb shell am instrument --user 10 -w -e class $B#languageModel -e limit 60 -e format native $R
adb shell am instrument --user 10 -w -e class $B#languageModel -e skipUnderstanding false $R
adb shell am instrument --user 10 -w -e class $B#heatLoop -e minutes 30 $R
```

| Test | What it measures |
|---|---|
| `commandModel` | Load time, cold first sentence, then median and 90th-percentile latency, and memory. |
| `languageModel` | The built-in cases through FunctionGemma, the app's own route (needs the fast language model installed). Reports the first request (model load plus instructions), the engine's reading and writing speed, peak memory, heat before and after, and the full report.<br>`skipReply off` keeps the second model turn after actions, for comparison.<br>`skipUnderstanding false` puts the command model in front, as in the app (the whole stack).<br>It also reports how long the model's own load took ("Getting ready…" on screen).<br>The engine's prompt-token count shows whether `clone()` works: a few dozen tokens per request if it does, the instructions again if not. FunctionGemma stays loaded afterwards, as in the app. |
| `heatLoop` | One command every 20 s, logging latency, thermal status and headroom. |

A small command model (the FunctionGemma fine-tune, [MODEL-PLAN.md](MODEL-PLAN.md)) is measured with `SmallModelBenchmark`, outside the app's own engines. `-e prompt short` gives it the sample home's `CompactFormat.shortPrompt`, the prompt it was trained on, and sends `limit` single-turn built-in cases; each answer is also printed parsed, to compare with `llmeval --format short` on the Mac. Stop the app first, so its own FunctionGemma is not loaded beside it:

```
adb push functiongemma-home_q8_ekv1024.litertlm /data/local/tmp/fg.litertlm
adb shell run-as dev.privateassistant.app --user 10 sh -c "'mkdir -p files/models/bench && cp /data/local/tmp/fg.litertlm files/models/bench/fg.litertlm'"
adb shell rm /data/local/tmp/fg.litertlm
adb shell am force-stop --user 10 dev.privateassistant.app
adb shell am instrument --user 10 -w -e class dev.privateassistant.app.SmallModelBenchmark -e model fg.litertlm -e prompt short -e limit 40 -e out 64 $R
```

Speech recognition has its own benchmark, `SpeechBenchmark` ([SPEECH.md](SPEECH.md)). It compares Android's on-device recogniser with Moonshine on the same recordings and never passes text to the assistant:

```
S=dev.privateassistant.app.SpeechBenchmark
adb shell am instrument --user 10 -w -e class $S#availability $R
adb shell am instrument --user 10 -w -e class $S#recognition -e engines tiny,base,android,android-nohints,android-stream -e voices piper,system $R
adb shell run-as dev.privateassistant.app --user 10 cat files/bench/speech-recognition.txt
```

The first run synthesises the recordings into `files/bench/speech/`, and later runs reuse them. Other options are `-e limit N`, `-e pad MS` (silence around each recording for Android) and `-e language en-US`.

The reply writer (MODEL-PLAN.md, "Reply writer") has its own, `ReplyWriterBenchmark`: the app's engine and writer over the ~120 reply cases, with load, first reply, median, guard pass rate and peak memory. Copy the model into `files/models/bench/` as for `SmallModelBenchmark`, then:

```
adb shell am instrument --user 10 -w -e class dev.privateassistant.app.ReplyWriterBenchmark -e model gemma3-270m-it-q8.litertlm $R
adb shell run-as dev.privateassistant.app --user 10 cat files/bench/reply-gemma3-270m-it-q8.txt
```

`-e budget MS` (default 30000, the app uses 2000), `-e limit N`, `-e prompting inline`.

Models in llama.cpp's GGUF format (MODEL-PLAN.md, "Replacing Gemma 4: resident models") run outside the app's
engines, with llama.cpp's official Android build copied into the app's sandbox. `llmeval/tools/tablet-llama.sh`
installs it, copies models, runs `llama-bench`, starts `llama-server` on the tablet (forwarded to the laptop's
port 8190) and reads each server's PSS, anonymous and file-backed memory and swap from `/proc/PID/smaps_rollup`.
The server only answers what the laptop sends, never the home. Score on the tablet's CPU with the laptop's harness:

```
llmeval/tools/tablet-llama.sh install llama-b12774          # once: the unpacked llama-*-bin-android-arm64.tar.gz (v1.1.0)
llmeval/tools/tablet-llama.sh push fg-v2-q8_0.gguf
llmeval/tools/tablet-llama.sh start fg-v2-q8_0.gguf 1024
llmeval/tools/tablet-llama.sh sample 900 mem.txt &           # memory every 3 s
./gradlew :llmeval:run --args="--model fg-v2-q8_0.gguf --format short --llama-url http://127.0.0.1:8190 --out ..."
llmeval/tools/tablet-llama.sh stop; llmeval/tools/tablet-llama.sh uninstall
```

llama.cpp's release v1.1.0, the app's pin, has no binaries of its own: they are on build b12774, the same commit.
For a speed check that leaves the app's files alone (e.g. before moving the pin), `WHERE=tmp` runs everything as the
shell user in `/data/local/tmp/pa-llama-bench`. Copy the app's talker there with
`adb shell "run-as dev.privateassistant.app --user 10 cat files/models/talker.gguf > /data/local/tmp/pa-llama-bench/talker.gguf"`,
then `WHERE=tmp llmeval/tools/tablet-llama.sh bench talker.gguf -ub 64` (CPU, 2 threads, the app's ubatch), and
`adb shell rm -r /data/local/tmp/pa-llama-bench` afterwards. The v1.1.0 against b12756 numbers are in TALKER.md,
"How it runs in the app".

`llmeval/tools/kv_restore.py` measures saving the processed instructions to a file and restoring them after a
restart (start the server with `--slot-save-path DIR`). `kv_save_instructions.py` saves the state exactly at the end
of the instructions instead, which also works for hybrid models (LFM2, Granite H, Qwen3.5) whose recurrent state cannot
be cut back to a prefix.

A talker candidate (MODEL-PLAN.md, "A resident talker beside FunctionGemma") is scored on a second server, e.g. port 8191:

```
PORT=8191 llmeval/tools/tablet-llama.sh start LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf 1536 -lm none
./gradlew :llmeval:run --args="--writer LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf --prompting system --llama-url http://127.0.0.1:8191 --out ..."
python3 -I llmeval/tools/general_questions.py http://127.0.0.1:8191 llmeval/tools/general-questions.json out.json
```

`tablet-llama.sh stop` stops every server; to stop only one, kill the `llama-server` whose `/proc/PID/cmdline` names
its port (a `pkill -f "port 8191"` inside `adb shell sh -c` matches, and kills, the shell itself).

Before a run, keep the screen awake while on USB: `adb shell svc power stayon usb`. Undo it with `adb shell svc power stayon false`.

Large models (the GGUF candidates above) can push this tablet into swap; while they are loaded the tablet can stall, and adb can drop off USB.
- Don't use the app during a language-model run: requests queue behind the test's.
- If adb drops, the test keeps running on the tablet. Its result still lands in `files/bench/`.
- The tablet can say "USB debugging connected" while `adb devices` lists nothing: the laptop's adb server lost the device after a USB reset. Fix it with `adb kill-server && adb start-server`.
- **Wi-Fi fallback:** with Wireless debugging on, `adb mdns services` shows the tablet's `_adb-tls-connect` address. A laptop already trusted over USB can then `adb connect <ip>:<port>` without pairing. With both USB and Wi-Fi connected, plain `adb` commands fail with "more than one device": use `-s <serial>` or disconnect one.

Results print as `INSTRUMENTATION_STATUS: bench=…` lines. They are also logged under the tag `Bench` and kept in the app's `files/bench/`:

```
adb shell run-as dev.privateassistant.app --user 10 cat files/bench/languageModel-skip.txt
```

Gemma 4 E2B is no longer used by the app. A tablet that still holds its file (`files/models/llm.litertlm`, 2.6 GB) has it deleted at the next start.

### Installing the command tier (FunctionGemma v4, four prefill sizes)

The command tier ([MODEL-PLAN.md](MODEL-PLAN.md), "In the app") is our own fine-tune and is not hosted anywhere, so its Download button in Settings fails with "This file is not available for download yet". Install it from the laptop. It is the round-4 weights (training data v4: acknowledgements such as "thanks" answer `reply`, longer "everything except" lists, on top of v3's kitchen tools and unmute; [MODEL-PLAN.md](MODEL-PLAN.md), "FunctionGemma data v4") converted with four prefill sizes (32/64/128/256), `functiongemma-home_q8_ekv1024.litertlm` (300,822,656 bytes, SHA-256 `bc604ded3f4f042ee679612ef9445749ef758607843d600d756379bb7c010826`, pinned in `ModelCatalog.COMMAND`); on the owner's Mac it is in `~/.cache/privateassistant-finetune/runs/fg-v4-litertlm-mp/`. It needs an app built with data v4's code (the `reply` answer and the veto for "every room but"). It is the same size as the v3 file (`069e2b9b…405c`, in `runs/fg-v3-litertlm-mp/`) and the v2 file (`b38ce0bf…e3f8`), which a tablet still holding one reports as a different checksum until the new file is copied over it.

```
F=~/.cache/privateassistant-finetune/runs/fg-v4-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm
shasum -a 256 $F
adb push $F /data/local/tmp/command.litertlm
adb shell run-as dev.privateassistant.app --user 10 sh -c "'mkdir -p files/models && rm -f files/models/.command.ready && cp /data/local/tmp/command.litertlm files/models/command.litertlm'"
adb shell rm /data/local/tmp/command.litertlm
adb shell am force-stop --user 10 dev.privateassistant.app
adb shell am start --user 10 -n dev.privateassistant.app/.MainActivity
```

No marker is needed: at start the app finds a file of the pinned size without one, checks its SHA-256 once in the background (a few seconds), writes the marker and treats it as installed. A different file is reported in Settings ("…is not the expected fast language model…, so it is not used") and left in place; that is what a tablet still holding an earlier file (v3, v2, or the first v2 file of 284,117,632 bytes) shows after this update, until the new file is copied over it. Writing the marker by hand (`echo download:bc604ded3f4f042ee679612ef9445749ef758607843d600d756379bb7c010826 > files/models/.command.ready`) skips the check. On a tablet without adb, Settings → Tablet & privacy → Downloads → Fast language model → **From file** does the same from a copy on the tablet.

If the runtime refuses a file whose checksum is right (a bad conversion), the log says `Loading the command tier failed` and the assistant carries on with the command model alone: what it cannot place gets "Sorry, I didn't understand that." Reinstalling the file tries it again.

Then check:

- `adb logcat -s CommandTier Assistant`: `Language model loaded on CPU, context 1024` (tag `CommandTier`) a few seconds after start, before any request.
- Settings → Tablet & privacy → Downloads: "Fast language model · 301 MB", Installed.
- Type `make it cosy in the living room`. The log line names the tier: `Request: language model (FunctionGemma), done, tools …, … ms`. A request the command model handles still logs `Request: command model, …`.
- General questions ([MODEL-PLAN.md](MODEL-PLAN.md), "In the app"). With Wi-Fi off, `who wrote Hamlet` gets "I need the internet to look that up." With Wi-Fi on and Settings → Tablet & privacy → Privacy → "Look things up online" off (chosen Off in the wizard, or not yet chosen), it gets the decline that says where to switch lookups on. Neither sends anything. With it on, it answers "Wikipedia says: …" from the first sentence or two of the article's summary, or gives up politely after about 3 s; `what is umami` and `what is the capital of Peru` have answers there, cooking times and conversions mostly do not ("Sorry, I couldn't find an answer to that." or an unrelated article).
- Warm-up on the wake word: leave the tablet idle for half an hour, say the wake word and a command, and compare its `Request: language model (FunctionGemma) … ms` with the next command's. Before the warm-up the first one took about 1.6 s.

To remove it, Settings → Remove, or delete `files/models/command.litertlm` and `files/models/.command.ready` and restart the app: the command model then answers alone, and what it cannot place gets "Sorry, I didn't understand that."

`DeviceBenchmark#languageModel` runs the app's own route, so with this file installed it measures FunctionGemma as the command tier (its first report line says whether the tier is installed); use `-e skipUnderstanding false` for the whole stack.

### Installing the talker (talker-v2, our Qwen3-0.6B fine-tune)

The talker ([TALKER.md](TALKER.md), "The fine-tune, round 2") is our own fine-tune of Qwen3-0.6B and is not hosted anywhere (never upload it), so its Download button in Settings fails with "This file is not available for download yet". Install it from the laptop, the way the command tier is installed above. It is `talker-v2.gguf` (639,446,976 bytes, SHA-256 `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b`, pinned in `ModelCatalog.TALKER`); on the owner's Mac it is `~/.cache/privateassistant-finetune/talker/runs/talker-v2.gguf`. It replaced round 1's `talker-v1.gguf` (the same size, `deec01cc…a2cd`), which replaced Qwen's untrained `Qwen3-0.6B-Q8_0.gguf` (639,446,688 bytes, `9465e63a…bb031`).

```
F=~/.cache/privateassistant-finetune/talker/runs/talker-v2.gguf
shasum -a 256 $F
adb push $F /data/local/tmp/talker.gguf
adb shell run-as dev.privateassistant.app --user 10 sh -c "'mkdir -p files/models && rm -f files/models/.talker.ready && cp /data/local/tmp/talker.gguf files/models/talker.gguf'"
adb shell rm /data/local/tmp/talker.gguf
adb shell am force-stop --user 10 dev.privateassistant.app
adb shell am start --user 10 -n dev.privateassistant.app/.MainActivity
```

As for the command tier, no marker is needed: at start the app checks a file of the pinned size once (a few seconds), writes the marker and treats it as installed. A tablet that still holds talker-v1 or Qwen's file, installed by an earlier build, shows "The talker model in models/talker.gguf is an earlier version, so it is not used." under Settings → Tablet & privacy → Downloads → Talker model, and the talker does nothing (lookups read the start of the summary) until the new file is copied over it. Any other file shows "…is not the expected talker model…" and is left in place. On a tablet without adb, Downloads → Talker model → **From file** does the same from a copy on the tablet. The saved instruction states in `files/llama-state` were made with the earlier file (keyed by its size and date) and are not reused: the first start with the new file shows `COMPUTED` in the `Talker` log line below, `FILE` after that.

It loads only while it has a job: "Look things up online" on (Settings → Tablet & privacy → Privacy), or Settings → Tablet & privacy → Advanced → "Word replies with the talker" on. Then `adb logcat -s Talker` shows `Loaded in … ms; instructions …` (`COMPUTED` the first time, `FILE` after a restart). A general question with lookups on is then answered "Wikipedia says: …" in the talker's words, or "Sorry, I couldn't find an answer to that." when the article doesn't answer it.

The reply model it replaces (Gemma 3 270M, `files/models/reply.litertlm`) is deleted at the next start.

#### Streaming answers into speech

A spoken Wikipedia answer starts while the talker is still writing it ([TALKER.md](TALKER.md), "Streaming into speech"). With the talker installed, lookups on and a natural voice (Cori, the bundled one) chosen, run `adb logcat -s Voice Speaker` and ask by voice:

1. **`what is a roux`** (answered by the summary). "Wikipedia says:" starts about 1.2 s after the lookup, with the answer's first sentence after a short pause, and the second sentence follows the first with no extra pause. The screen shows "Wikipedia says:" first and grows by one sentence as each one starts. The `Voice` line reads `Answered by MODEL in … ms, first audio after … ms (streamed), …`, both counted from the end of the question. First audio should be about 1–2 s less than "answered": the talker is still writing when "Wikipedia says:" starts. Before streaming, first audio came after "answered" plus the whole answer's synthesis, 1.5–2.5 s more. The model of this in [TALKER.md](TALKER.md) expects "Wikipedia says:" about 1.2 s after the lookup. `Speaker` shows one `Made … s of speech in … ms (part)` per sentence.
2. **`how long do I roast potatoes`** (the best of Wikipedia's hits is the potato's page, which gives no time). It must say only "Sorry, I couldn't find an answer to that.", never "Wikipedia says:" first. The `Voice` line has no `first audio … (streamed)`.
3. **`what is the capital of Peru`**, several times (the talker varies at temperature 0.3). Whatever it says begins "Wikipedia says:" and is either its own sentence or the summary's first line. It must never say "The article doesn't say." after "Wikipedia says:".
4. **Stop while it talks:** ask `what is umami`, and tap Stop (or say the wake phrase) during "Wikipedia says:" or the first sentence. Speech stops at once, mid-sentence, and no later sentence is said.
5. **Follow-up and TV:** with "Listen for a follow-up" on and the TV playing, ask `what is umami`. The TV stays turned down from the wake phrase to the end of the follow-up window, as for any other answer, and the follow-up window opens only after the last sentence has been said.
6. **Tablet voice:** choose one of Android's voices in Settings → Voice → Speech and repeat 1. The sentences follow each other without a pause (each is handed to Android's engine as soon as it is known).
7. **Typed:** type `what is a roux`. Nothing is spoken and the whole answer appears at once, as before.

## The answering voice

Settings → Voice → Speech → **Spoken answers** lists every voice the assistant can answer in; nothing needs Android's settings. Unit tests: `SpokenVoiceTest` (choice, migration, fallbacks, the tablet voices offered), `SpeakerTabletVoiceTest` (the voice set on Android's engine, never a network one), `SpokenAnswersScreenshotTest` (the list, `docs/ux/proposed/88-settings-spoken-answers-*.png`).

1. **Natural voices** (made on the tablet). Cori (British English, female, public domain) comes with the app and is chosen on a tablet that had "Natural voice" on or had Lessac chosen (Lessac, the bundled voice before 27 November 2026, is gone: docs/SPEECH.md, "Voice licences"); one that had "Natural voice" off starts on Android's default voice, and one that had another voice chosen keeps it. Each row shows the voice's licence. Tap **Hear it** on Cori: a short sample ("Hello. This is how I will sound when I answer you.") within about a second, about as loud as Lessac was at the same volume.
2. **Download** Norman (American English, male, 67 MB): the row shows "Downloading… N of 67 MB" with a bar and Cancel, then "Downloaded · 67 MB · Public domain" and Hear it. Tap the row to choose it, then ask "what time is it": the answer is in Norman's voice, without restarting anything. The Speech row on Voice now says "… · Norman".
3. Try Alba (Scottish, female) and Northern English (British, male) the same way; their rows say they were built on Lessac, and a note under the list explains. Settings → Tablet & privacy → Downloads lists them too; **Remove** the chosen one there: the next answer is spoken by Cori, and the list shows Cori chosen.
4. After updating from a build with Lessac: `adb shell run-as dev.privateassistant.app --user 10 ls files/models` no longer lists `vits-piper-en_US-lessac-medium` or `.tts.ready`.
5. **Tablet voices** (Android's own). Only English voices that work offline are listed, best quality first, as "British English · GBA" with their quality. Voices that need the internet are left out, with a line saying how many and why; check that none of the listed ones is a "network" voice in Android's own list. Choose one, Hear it, then ask something: the answer uses it. "Android's default voice" follows whatever Android picks, as long as it works offline.
6. **Open Android's voice settings** → install another English voice for offline use (Google: Settings → Speech services → Install voice data) → back: the new voice is listed.
7. **Speaking speed**: seven steps, 0.8× to 1.5×, with Normal in the middle and a line in words under them. Choose 1.35× and tap **Hear it** next to the steps: the sample is said in the chosen voice at that speed. Ask "what is a roux" (a streamed answer): every sentence is at the new speed, with Cori and with an Android voice. At 1.5× with Cori, listen from across the kitchen and write down whether the answer is still easy to follow. A tablet that had the old Slower or Faster keeps speaking at 0.85 or 1.15 (the 0.9× or 1.1× step shows chosen) until another step is tapped.
8. Settings → Tablet & privacy → **Share diagnostics**: the Voice line says `answering voice=natural:tts-cori (speaks: Cori, speed 1.0)`.

`adb logcat -s Speaker` shows `Voice vits-piper-en_GB-cori-medium loaded in … ms` when the voice changes, and never the spoken text. Alarms and timers ring as before, whatever the voice.

## Teaching the wake phrase a voice

Settings → Voice → Teach it your voice ([WAKE-WORD.md](WAKE-WORD.md)). With the person whose voice it misses, the TV off, standing where they usually talk to the tablet:

1. Before teaching, count: say "hey computer" 10 times at normal pace, a few seconds apart, and note how many wake it (tap Stop or wait for "I didn't hear anything" after each).
2. Settings → Voice → Teach it your voice → Start. For each prompt tap **Tap, then say …**, wait for "Listening…", and say it; it stops when you pause (or tap again). Say the phrase 6 times as prompted, then "Computer", then "The computer is over there.", then a sentence. Note the result sentence and how long "Working out how you say it…" took (the log line `WakeTeach: Taught: N of 6 caught, M spellings, T ms`).
3. Go Home and count again, 10 times. Then 10 times with the TV on at normal volume.
4. False wakes: leave the TV on for 30 minutes (news or a talk show) with nobody talking to the tablet, and count wakes. Then say ordinary sentences with "computer" in them ("my computer is slow", "a new computer").
5. If it caught fewer than 8 of 10, turn on "Keep the recordings on this tablet", teach it again (it then uses 12 takes) and count again.
6. Check the other household members still wake it with the standard phrase.
7. Reset to standard: the page goes back to "Not yet" and `run-as dev.privateassistant.app --user 10 ls no_backup/wake` shows no recordings.

### The wider search and the catch-up pass (from 28 November)

These builds search 16 ways at once instead of 4, and take a second look at a short stretch of speech the spotter missed ([WAKE-WORD.md](WAKE-WORD.md), "What was changed after the comparison"). Unit tests: `WakeCatchUpTest` (the blind slot with a fake spotter that has it), `PersonalWakeTest` and `TeachFlowTest`. To measure the real model on the Mac, run `voice-lab/kws_dead_zone.py`.

A profile taught by an earlier build was measured at the old search width. It is not listened with, and the Voice row says "Teach it again". **The owner teaches it again once after installing.** With "Keep the recordings" on, the old recordings are used too. A kept clip that is really the phrase (the first session's "Computer" slot) is now left out of the negatives.

Run `adb logcat -s Voice WakeTeach` throughout. The lines are counts only:

- `Wake: caught by the catch-up pass (C of L second looks so far)` each time the second look found the phrase. The wake then comes about 0.7 s after the phrase, with the tone.
- `WakeTeach: Teaching: a clip for step N sounded like the phrase; asked again` when a "Computer", sentence or talk clip was the phrase.
- `WakeTeach: Taught: N of M caught, S spellings, T ms` as before.
- `WakeTeach: Taught stages: …` (from the 2-of-12 fix): how many takes were heard as the phrase, fired at all, cleared the standard bar and were caught, and how many negatives fired over the standard bar. A low "caught" with a high "over the standard bar" is a calibration fault, not the voice.

### Tap, then talk, and the 2-of-12 fix (28 November, later)

[WAKE-WORD.md](WAKE-WORD.md), "Tonight's 2 of 12". Unit tests: `TapTakeTest`, `PersonalWakeTest` (`theOwnersTakesAtTheWideBeamAreCaughtThoughTheirOwnSentenceScoresHigh`), `TeachFlowTest`. On the Mac: `voice-lab/teach_check.py before|after`.

1. Teach it again with "Keep the recordings" on. Each prompt waits for the tap: nothing happens until **Tap, then say “Hey computer”**, then "Listening…" and the level bar show. Say it and pause: it moves on by itself.
2. On one take, tap, keep talking for a while, and tap **Tap when you've finished**: it ends there ("That was longer than …" if it ran past 4 s).
3. Tap and say nothing: after about 8 s, "I didn't hear anything. Say it again."
4. Start a take very quickly after the tap: the take is not clipped (0.3 s of pre-roll).
5. Note the result (expected: 11 or 12 of 12, standard spelling only) and the `Taught stages` line.
6. If a teaching says "Caught only …", check `run-as dev.privateassistant.app --user 10 ls no_backup/wake/recordings` still lists the takes and a `phrase.txt`.

1. **Before teaching again** (the old profile is ignored, so this is the standard spelling at the wider search), from where the owner usually stands, with the TV off: 10 × "hey computer" a few seconds apart, each after a pause of 2 s or more (tap Stop after each wake). Count wakes, and how many were the catch-up pass's (the C in the log line rises).
2. **Right after an answer.** Ask something short ("what time is it"), and say "hey computer" again 1–2 s after the answer ends and the follow-up window closes. Do it 10 times. Before this build, this was the most likely moment to land in the blind slot.
3. **Teach it again**: Settings → Voice → Teach it your voice → Teach it again. On purpose, say "hey computer" once where it asks for "Computer". It must say "That sounded like “Hey computer”. Say just “Computer”." and ask again. Note the result sentence.
4. **After teaching:** count 10 again from the same place, then 10 with the TV on at normal volume, then 10 from across the kitchen.
5. **False wakes:** 30 minutes of TV (news or a talk show) with nobody talking to the tablet. Then say 10 ordinary sentences with "computer" in them ("the computer is over there", "my computer is slow", "a new computer"). Count wakes, and how many were the catch-up pass's.
6. **Interrupting is unchanged:** while it talks, the wake phrase still stops it at the stricter bar (the barge-in detector keeps the old search width, and the catch-up pass never runs while the tablet talks).

| Date | Build | Before teaching (of 10) / by catch-up | Right after an answer (of 10) | Asked again for the misplaced phrase (yes/no) | Taught: caught / spellings | After: near / TV / across the room (of 10) | False wakes: TV 30 min / "computer" sentences (of 10) / by catch-up |
|---|---|---|---|---|---|---|---|

## Home key, reboot and power cut

These are the launcher's duties (UX-TIER1-AUDIT §4 #1, #3 and #6). The unit tests in `LauncherDutiesTest` cover the logic, but the tablet still has to be checked by hand, in both OS dark modes. On the test tablet the app lives in **Android user 10**, so every `adb` command takes `--user 10`.

### Home key

1. Open a room panel, then press Home (`adb shell input keyevent KEYCODE_HOME`). The panel closes and the dashboard shows.
2. Open Settings → Tablet & privacy → Privacy and press Home. You get the dashboard. Settings then opens on Overview, and asks for the PIN again if one is set (only on a tablet without a screen lock).
3. Let the screen saver come up, then touch the screen. The dashboard shows at the system brightness by day, at the night level (20 %) from 22:00 to 07:00.
4. Open another app from Apps, then press Home or Back. You get the dashboard.
5. In Settings → Display → Screen saver press "Open screen saver settings", then Back. You are on Screen saver again, not the dashboard.
6. Check the status-bar and navigation-bar icons on Paper (dark icons) and on Midnight and at night (light icons). On the ringing screen the bars are hidden, and a swipe from the edge brings them back.

### Screen saver

Idling is Android's: after the screen timeout, while charging, Android starts the app's screen saver, "Private Assistant clock" (`ClockDream`): the time, date, temperature, what is on, the next alarm and running timers, dim, and dimmer and warmer from 22:00 to 07:00. A touch ends it. The wake phrase and a ringing alarm end it too and bring the dashboard forward. Unit tests: `ScreenSaverTest`, `LauncherPolicyTest`.

**Choose it once, in user 10.** The app cannot choose itself (that needs a system permission). Either in the app, Settings → Display → Screen saver → "Open screen saver settings": choose "Private Assistant clock", "When to start: While charging", and switch it on. Or from the laptop:

```sh
adb shell settings --user 10 put secure screensaver_components dev.privateassistant.app/.ClockDream
adb shell settings --user 10 put secure screensaver_enabled 1
adb shell settings --user 10 put secure screensaver_activate_on_sleep 1   # while charging
```

Settings → Display then shows Screen saver "On".

**"Stay awake while charging" must be off**, or the screen never times out and the screen saver never starts: `adb shell settings get global stay_on_while_plugged_in` must print `0` (`adb shell svc power stayon false`). The benchmark instructions above turn it on for USB runs; turn it off again afterwards.

**Check by hand**, with the tablet charging:

1. Leave it alone for the screen timeout (Settings → Display; 1 minute on the test tablet). The clock appears, dim. `adb shell dumpsys window | grep mShowingDream` prints `true`, and `adb shell dumpsys dreams | grep mCurrentDream` names `ClockDream`.
2. Touch it: the dashboard (or whatever app was in front).
3. Set a 1-minute timer and let the screen saver come up. When the timer rings, the screen saver ends by itself and the ringing screen shows with Stop.
4. With the screen saver showing, say the wake phrase. It ends, the dashboard shows the assistant listening, and the screen stays on until the answer has cleared.
5. Before and after 22:00 the clock changes from white to dim amber, and the screen is dimmer.

### Lock screen

With a screen lock (PIN, pattern or password) on user 10, the dashboard shows **over** Android's lock screen: lights, scenes, the TV, timers, alarms and voice work without unlocking. Settings, Apps, setup and opening another app ask for Android's unlock first; Apps and Settings carry a small padlock in the rail meanwhile. The app's own Settings PIN is then not used; it only guards Settings and Apps on a tablet without a screen lock. Unit tests: `LockPolicyTest` (the rule), `LauncherDutiesTest` (the real activity).

1. Lock the tablet (power button) and wake it. The dashboard shows, not the lock screen; Apps and Settings have padlocks.
2. Tap Settings: Android's unlock prompt appears over the dashboard. Press Back: you stay on the dashboard, and Settings did not open. Unlock instead: Settings opens.
3. Leave Settings open and let the tablet lock (screen saver or screen off, then Android's lock delay). Wake it: the dashboard shows, not Settings.
4. While locked, an alarm rings over the lock screen and Stop works without unlocking.

### Reboot and power cut

Do this only with the owner present: it restarts the tablet.

Before you start: set an alarm for about 10 minutes ahead and a 15-minute timer. Note `adb shell dumpsys alarm | grep -A3 dev.privateassistant.app`.

1. Cut the power or run `adb reboot`. Do not touch the tablet.
2. `adb shell am get-current-user`. If it says **0**, the tablet booted into the owner profile. The app is installed only in user 10, so it is **not running**, and nothing rings until someone switches to that profile and unlocks it. Record which profile the tablet starts in and whether it asks for a PIN.
3. Once user 10 is unlocked (by itself or by hand), the dashboard should appear with no touch. This needs the app to be the default home app for that user: check Settings → Tablet & privacy → Home screen.
4. `adb shell dumpsys alarm | grep -A3 dev.privateassistant.app` should again list the `TIME_DUE` alarm (alarms, timers and reminders) and, if any routine has a time trigger, `ROUTINE_ALARM`. `BootReceiver` sets them again on `BOOT_COMPLETED`. Android sends that to each user only after the user unlocks.
5. The alarm rings on time, and so does the timer if it is still running. Anything that came due while the app was not running rings on start-up if it is less than 10 minutes late. Anything later shows as a notice ("Your 07:00 alarm went off while the tablet was not running").
6. Voice starts by itself: the dashboard comes forward with the screen on, and the "Assistant is listening" notification appears without a touch (see "Voice comes back by itself" below). Lights and TV reconnect by themselves.
7. Something that was **ringing** when the app stopped (a 1-minute timer, then `adb shell am force-stop --user 10 dev.privateassistant.app` while it rings) does not ring again at start. A timer cut short shows the notice "Your timer finished at …" if the app is back within about 15 minutes. `files/time/agenda.json` no longer has a `"ringing"` entry. Unit tests: `TimeAndListsTest` (`aRingingRecordLeftFromDaysAgoIsClearedAtStartWithoutRinging` is the record found on the tablet on 27 November 2026).

Known limits: the app is not `directBootAware`, so it does not get `LOCKED_BOOT_COMPLETED`. Between a reboot and the first unlock of user 10, **no alarm rings**. If the step 2 result shows that the tablet waits for an unlock, the options are a lock screen without a PIN for user 10, installing for the profile the tablet boots into, or moving the alarm store to device-protected storage (a larger change). Record the results here:

| Date | Build | Boots into user | Dashboard without touch | Alarm re-set | Alarm rang | Notes |
|---|---|---|---|---|---|---|
| | | | | | | |

## Interrupting the tablet

Settings → Voice → Speech → **Let me interrupt it** (on by default): while the tablet talks, a voice or a tap on the answer stops it and starts listening at once ([SPEECH.md](SPEECH.md), "Interrupting the tablet"). Under the switch, **By speaking** (the default: anyone starting to talk over it, and the wake phrase too) or **Only by the wake phrase**. Unit tests: `BargeInTest` (the stricter bar, the echo check, speech over a silent echo, short bursts and noise, speech at the echo's level or below the floor, where the request starts, the state machine for speech, a wake, a tap and the switch off, the saved choice, and the tablet's voice kept from the recogniser), `VoiceFeedbackScreenshotTest` (`theInterruptSwitchInSettings`, `stopAndListenWhileItTalks`), `A11ySemanticsTest`. Have "Look things up online" on, so long Wikipedia answers can be asked for, and run `adb logcat -s Voice`.

**At start**, the log has `Voice: Echo canceller: available=…, on=… (implementor: name); noise suppressor on=…`. Write it down: `available=false` means the tablet has no echo canceller for our recording, and the echo levels below will show the tablet's voice at full strength.

What the log gives, numbers only:

- `Voice: While speaking: echo rms x1000 E over N chunks; heard H at the stricter bar, too quiet Q (best R of 2.00), too soon S; speech heard V, too quiet VQ (best VR), too soft VS (loudest x1000 L of 10), too short VB, too soon VT; interrupted I` once each answer has been said (or when it was interrupted). **E** is how loud the tablet's own voice came back through the microphone (after the echo canceller); compare it with the levels after the answer in the `Follow-up window` line (the room's quiet). **H** counts wakes at the stricter bar: in a run with nobody speaking every one is a self-wake the detector made of the tablet's voice; **Q** of them were refused because they were no louder than the echo (R is the loudest of those, against the 2.0 needed). **V** counts the times the voice detector heard 0.3 s of speech without a break; each was then judged: **VS** below the floor of 10 (L the loudest of those), **VQ** not twice the echo (VR the best ratio), **VB** loud for only a moment of it (a bang), **VT** in the tablet's first 0.8 s. With nobody speaking and no TV, V should be 0 or close to it.
- `Voice: Barge-in: interrupted by speech (ms N, rms x1000 phrase P, echo E)` when talking over it worked (N: how long you had been talking when it stopped, from the start the request was given; P: your level); `Voice: Barge-in: interrupted by the wake phrase (rms x1000 phrase P, echo E)`; `Voice: Barge-in: wake phrase heard while speaking, not taken; …` when a wake was refused; `Voice: Barge-in: tapped while speaking` for a tap.

**By speaking** (the default; Settings → Voice → Speech → under Let me interrupt it, **By speaking** ticked):

1. **Talking over it.** Ask "hey computer, what is the Matterhorn" (or any long answer). During its second sentence, say from where you usually stand, at your normal voice, with no wake phrase, "what time is it". Speech stops within about half a second of your starting to talk. The screen goes to listening with the answer still on it, as in a follow-up window, and there is no tone. It answers the time, not the rest of the Matterhorn, and "You said" shows all of "what time is it" (the first word not cut). Do it 10 times, then 5 times each with "actually, set a timer for five minutes" and "turn off the kitchen". Count how many interrupted, how many were heard right, and write down N, P and E from each `interrupted by speech` line.
2. **Short words.** Five times each, say "stop" alone and "wait" alone over an answer. Expected: mostly not interrupted (SPEECH.md, "By speaking: measured on the Mac": one word is shorter than the 0.3 s the detector needs). Count them anyway; then say "stop talking" five times and count.
3. **Noise is not a person.** Over 10 long answers, with nobody speaking: cough loudly once, clap twice, drop a spoon on the worktop, put a pan down, run the tap for a few seconds, laugh, switch on the extractor fan. None may cut the answer. Write down V, VB, VS from each `While speaking` line; any `interrupted by speech` line here is a false interruption: send it with what made it.
4. **Talk that comes to nothing.** Over an answer, hum "mm-hmm" for a second, or say "no, I was talking to someone else". It stops and listens; then it goes back to waiting without a word: no "I didn't hear anything", no tone, and the answer clears as it would have. (What the models do with words not meant for it is theirs: FollowUp.isRequest.)
5. **The wake phrase as well.** Say "hey computer, what time is it" over an answer: it stops (the line may say `by speech`: your voice started before the phrase was over) and answers the time, the request addressed to it.
6. **Other people and the TV.** With the TV playing at its usual volume and nobody speaking, ask for 5 long answers with "Listen for a follow-up" on (the TV is turned down through the conversation) and 5 with it off (the TV is not). Then have someone else talk at a normal voice nearby during 5 answers. Count the answers cut in each case. Cuts by the TV or by other people are the known cost of this mode (SPEECH.md, "The cost of By speaking"); the counts say whether it is worth "Only by the wake phrase" in this kitchen.

**Only by the wake phrase** (choose it under the switch):

7. **By the wake phrase.** During an answer's second sentence, say "hey computer, what time is it" in one breath. Speech stops within about a second of the phrase, the screen goes to listening without a tone (you were still talking), and it answers the time. Do it 10 times, then 10 more saying "hey computer", waiting for the tone, then "stop". Count how many interrupted, and write down P and E from each `interrupted` line and R from each `not taken` line. Then say "what time is it" over an answer without the phrase: nothing happens (V stays 0: speech is not listened for).

Both:

8. **By tap.** Ask for a long answer and tap anywhere on the answer (Wash, Edge or Spotlight), or **Stop and listen**: speech stops at once and it listens (the listening screen, the tone). Say "what time is it": it answers. **Stop** next to it only stops, as before. In the bar style (Settings → Display → Voice feedback → Bar) the round button shows a microphone while it talks and does the same; the Stop button beside it only stops.
9. **Self-interruptions, nobody speaking.** In "By speaking", ask for 20 long answers, in a quiet room, saying nothing while they are read. None may be interrupted. Pick some about computers ("what is a computer", "what is the Commodore 64", "who was Alan Turing", "what is HAL 9000"): the tablet says "computer" in them many times. For each, write down H, Q, R, V and I from the `While speaking` line. Any I > 0 is the tablet interrupting itself: send the line, and the bar must go up (`BargeInBar.DEFAULT`) or the default change.
10. **Each voice.** Repeat 1 and 9 (five each) with Cori (the bundled voice) and with one of Android's voices (Settings → Voice → Speech). The echo canceller may treat the two differently: compare E and V.
11. **Wake phrase off.** Settings → Voice → wake phrase off, "By speaking" on: talking over an answer still interrupts (the microphone dot shows while it talks). With "Only by the wake phrase", the microphone stays off while it talks and only a tap interrupts.
12. **Switch off.** Settings → Voice → Speech → Let me interrupt it off (the choice under it goes). Ask for a long answer and talk over it, then say "hey computer, stop" during it: nothing happens (no `While speaking` line, and the status bar's microphone dot stays off while it talks). A tap on the answer stops it without listening; there is no Stop and listen button.
13. **Follow-up still works.** With both switches on, ask "what time is it" and say nothing: the follow-up window opens and closes as before (`Follow-up window: …`), and the answer was not interrupted.

| Date | Build | Echo canceller line | Voice | E (typical) | By speaking: interrupted / heard right (of 20) | N / P / E when it worked | "Stop" / "wait" alone (of 10) | Noises that cut (of 10 answers) | Nothing came of it: quiet (yes/no) | Cut by TV (follow-up on / off, of 5) / by a person (of 5) | Wake: one breath (of 10) / then "stop" (of 10) | P / E, R when refused | Self-interruptions in 20 (I) / V | Tap stops and listens |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| | | | Cori | | | | | | | | | | | |
| | | | Android | | | | | | | | | | | |

**Tuning.** By speaking: if your voice is refused as too soft (VS counts, with L a little under 10, while you were talking), lower `minSpeechLevel`; if it is refused as too quiet with VR just under 2.0 (a TV or the tablet's voice in the room), lower `echoRatio` a little. If noises cut answers (step 3), raise `speechMinSeconds` to 0.4 (SPEECH.md has what that costs: more words needed). If talking over it works but the first word is cut in "You said", look at N: it should be the length of what you had said by then. The wake phrase: if a person speaking normally is refused with R just under 2.0, lower `echoRatio` a little; if the tablet woke itself, look at that line's R: the ratio must stay above it. If H is often above 0 with nobody speaking, raise `thresholdScale`/`minThreshold`. If E is about as high as speech at arm's length (100 or more), the echo canceller is not removing our playback on this tablet: voice barge-in will rarely work, the tap still does, and "Only by the wake phrase" or the switch off is the better default.

## Speech robustness

Four changes for the owner's accent and the follow-up window ([SPEECH.md](SPEECH.md#robustness-for-a-spanish-speaker-speaking-english-27-november-2026)). Unit tests: `HypothesesTest` and `ChooseHypothesisTest` (assistant), `AlternativesTest`, `PreRollTest`, `VoiceRestartTest` and `HeardLogTest` (app). On the tablet, with the app in user 10, the TV on and the speech engine on "Android on-device". Keep a log running throughout:

```sh
adb logcat -c
adb logcat -s Voice AndroidSpeech VoiceService Assistant AndroidRuntime
```

None of these lines contains what was said: only engines, counts, positions, levels and times.

### Before you start: the list of what it heard

1. Settings → Voice. The last group has **Keep a list of what I heard (on this tablet only)**, off. Switch it on. A row **What I heard · Nothing yet** appears under it.
2. Open it: "Nothing yet. Say the wake phrase and a request."
3. `adb shell run-as dev.privateassistant.app --user 10 ls no_backup/heard` shows nothing yet, or `heard.json` once a request has been made. `adb shell run-as dev.privateassistant.app --user 10 ls files` must not list a `heard` folder.

### 1. Alternatives ("Blake" for "play")

1. With something playing on the TV, say "hey computer", wait for the tone, then "play" ten times, a few seconds apart, as the owner says it (pause it by touch in between). Then "pause" ten times, then "mute", "next", "open Netflix" five times each.
2. After each request the log shows `Voice: Recognised by android in N ms, K alternatives`. Write down K: if it is always 1, Android System Intelligence gives no alternatives on this tablet, and nothing else here can change.
3. Where K > 1, the next line is `Voice: Chose alternative k of K in N ms`. Write down N (the extra time; expected under 100 ms when k is not 1, about 0 when the top was understood).
4. Settings → Voice → What I heard: each request shows what was acted on, what else was heard (with Android's scores, if it gives them) and what was done. Count how many times something other than the first was chosen ("Chosen over: …"), and whether each of those was right.
5. **False actions.** Say these after the wake phrase and check that nothing happens beyond the usual answer, and that What I heard shows the first alternative acted on: "she turned off the lights", "he paused it earlier", "I told him to turn off the TV". Then, without the wake phrase, during a follow-up window (after any spoken answer), say "Blake, come here". Nothing must play.
6. Record the numbers in the table at the end of this section.

### 2. Voice comes back by itself

Repeat each case twice: once with the screen off and the tablet locked, once with the lock screen showing. Before each, check voice is running (`adb shell dumpsys activity services --user 10 dev.privateassistant.app | grep VoiceService` lists it).

1. **App update.** `adb install -r --user 10 app/build/outputs/apk/debug/app-debug.apk`. Do not touch the tablet.
   - Within about 5 s the log shows `VoiceService: Starting voice after an app update`, then either the service starting, or `Could not start in foreground: …` and `Voice refused in the background; bringing the dashboard forward`.
   - The screen comes on with the dashboard over the lock screen, and the "Assistant is listening" notification is back. Say the wake phrase: it answers. The screen goes off again after the usual timeout.
2. **Process restart** (as when Android kills the app for memory). With the screen off (or another app open over the dashboard), kill the process the way the system would: `adb shell pidof dev.privateassistant.app`, then `adb shell run-as dev.privateassistant.app --user 10 kill -9 <pid>`. Do not use `am force-stop`: it also cancels the app's alarms and stops Android from restarting it. Android restarts the voice service by itself within a few seconds (it is sticky): the log shows a new process, then `Could not start in foreground` or the service starting, and `Starting voice after process start` about 3 s after the process started. Then the same as in 1.
3. **Reboot.** As in "Reboot and power cut" above. After user 10 is unlocked, `Starting voice after a reboot`, then the same as in 1.
4. **In use.** Unlock the tablet and open another app (for example Settings), then repeat 1. The other app stays in front; a notification says "The wake phrase is not being listened for". Tap it: the dashboard opens, voice starts and the notice goes.
5. **Not the home app.** In Android's Settings → Apps → Default apps → Home app, choose another launcher, then repeat 1 with the tablet locked. Instead of the dashboard, the same notification appears. Choose "Home" again afterwards.
6. If in any case the service never starts and nothing is shown, send the log lines from `VoiceService`.

### 3. No lost first word in a follow-up window

Settings → Voice → Listen for a follow-up must be on.

1. Say "hey computer, turn on the kitchen". As soon as the answer ends, without waiting, say "pause the TV". Do it ten times, varying how soon you start: right at the end of the answer, a breath after, and a second after.
2. Each time the log shows `Voice: Follow-up window: N ms of pre-roll; levels after the answer (rms x1000 per 100 ms): a,b,c,…`. Write down N and the levels. N is the audio from before the window opened that it was given (0–800 ms).
3. What I heard shows each follow-up's text ("follow-up" in its first line). Count how many kept "pause": before this change "A TV" was typical when starting right away.
4. **The tablet's own voice.** Ask "what time is it" and stay silent after the answer, ten times. The window must close by itself every time (no second answer, nothing new in What I heard). If one is acted on, write down its text: it is the tablet's own last words, and `FollowUp.ECHO_MS` must not be shortened.
5. The levels: with a silent room, the first value or two may be higher (the end of the tablet's voice and the room's echo, after the echo canceller), then they settle at the room's level (typically under 5). If they settle by the second value every time, the 300 ms margin has room to spare.

### 4. What it heard: privacy

1. After a few requests, Settings → Voice → What I heard lists them, newest first, each with the time, "follow-up" where it was one, the engine ("Android", or "Moonshine (Android: no match, error 7)" when Android failed), what was acted on and what was done.
2. The log contains none of the words said: `adb logcat -d | grep -i "<a word you said>"` finds nothing from the app.
3. Settings → Tablet & privacy → Share diagnostics: the report's Voice line says `what-it-heard list on (N kept)` and the report contains none of the requests. On the What I heard page, **Share diagnostics with this list** gives the same report with a last section, "What it heard", listing them.
4. **Clear the list** asks first, then the page says "Nothing yet" and `run-as … ls no_backup/heard` is empty.
5. Make one more request, then switch the setting off on the Voice page: the row disappears, and `no_backup/heard/heard.json` is gone.

### Error 7

Over all of the above, for every request that Android failed (What I heard shows "Moonshine (Android: …, error 7)"), the log has `AndroidSpeech: Recognition error 7 after M partial results`. Write down M: 0 means Android heard nothing usable at all (look at the request's audio level on screen); more than 0 means it had text and gave up at the end.

| Date | Build | Alternatives given (K) | Chosen other than first (right / wrong) | Choose time (ms) | False actions | Follow-up first word kept (of 10) | Pre-roll (ms) | Echo levels | Silent windows closed (of 10) | Error 7 (of N, partials) | Voice back after update / restart / reboot (screen off / on) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| | | | | | | | | | | | |

## The tablet's assistant

The app as Android's digital assistant (ROLE_ASSISTANT): the assist gesture opens it listening, and voice comes back after an update or a reboot without the screen ([SPEECH.md](SPEECH.md#the-tablets-assistant-role_assistant)). Unit tests: `AssistantRoleTest`, `VoiceRestartTest`. Everything in user 10. Keep a log running:

```sh
adb logcat -c
adb logcat -s Assistant VoiceService Voice AndroidRuntime
```

### Before you start

1. `adb shell pm has-feature android.software.voice_recognizers`. If it prints `false`, Android never binds the assistant service on this tablet: the gesture still works through the dashboard's `ACTION_ASSIST`, but steps 3–5 below fall back to the screen coming on. Record it.
2. `adb shell settings --user 10 get secure assistant` and `… get secure voice_interaction_service`. Today both should be empty (Alexa is disabled in user 10). `adb shell pm list packages --user 10 -d | grep voiceassistant` lists Alexa as disabled.
3. `adb shell cmd role get-role-holders --user 10 android.app.role.ASSISTANT` prints nothing.

### 1. Making it the assistant

1. Settings → Tablet & privacy → **Assistant** says "None" with **Make this the tablet's assistant**. Settings → Overview shows an Assistant tile "None".
2. Press it. Android shows nothing for the role itself: it is not requestable on Android. Its "Digital assistant app" page opens instead (or Default apps, if that page is missing). Choose **Home** and confirm Android's warning, then press Back.
3. The row now says "This app · Press and hold Home to talk". The log shows `Assistant: Bound as the tablet's assistant`.
4. Check from the laptop: `adb shell cmd role get-role-holders --user 10 android.app.role.ASSISTANT` prints `dev.privateassistant.app`. `adb shell settings --user 10 get secure voice_interaction_service` prints `dev.privateassistant.app/.assist.AssistantService`. `adb shell dumpsys voiceinteraction | grep -i -A3 'mComponent\|mBound'` names the service as bound.
5. If Android's page does not list "Home", note what it lists and send `adb shell dumpsys package dev.privateassistant.app | grep -A3 VoiceInteractionService`.
6. Without the app's buttons, from the laptop: `adb shell cmd role add-role-holder --user 10 android.app.role.ASSISTANT dev.privateassistant.app`.

### 2. The assist gesture

1. On the dashboard, press and hold Home (with gesture navigation, swipe up diagonally from a bottom corner). The dashboard shows the assistant listening, as if the microphone had been tapped. Say "what time is it": it answers.
2. From another app (open one from Apps), do the same: the dashboard comes forward listening. Back or Home afterwards behaves as usual.
3. Lock the tablet and wake it: on the lock screen, do the same. The dashboard shows listening **over** the lock screen, without unlocking. Apps and Settings still ask for the unlock. If the lock screen has an assist (microphone) shortcut, it does the same.
4. Switch voice off (Settings → Voice), then use the gesture: the dashboard shows "Voice is off", and nothing listens. Switch voice back on.
5. The app never receives the other app's screen: the log has no `onHandleAssist` or screenshot lines, and nothing appears on the dashboard about the app that was in front.

### 3. Voice back after an update, without the screen

With the tablet locked and the screen off:

1. `adb install -r --user 10 app/build/outputs/apk/debug/app-debug.apk`. Do not touch the tablet.
2. Within a few seconds the log shows `Assistant: Bound as the tablet's assistant`, then `VoiceService: Starting voice as the tablet's assistant`, and **no** `bringing the dashboard forward`. If the update broadcast came first, `waiting for Android to bind the assistant service` appears before it.
3. **The screen stays off.** `adb shell dumpsys activity services --user 10 dev.privateassistant.app | grep VoiceService` lists the service, and `adb shell dumpsys audio | grep -A2 'dev.privateassistant\|session'` shows a recording. Say the wake phrase: the screen comes on with the answer.
4. If instead the log shows `Could not start in foreground` after `Bound as the tablet's assistant`, the exemption does not hold on this build: send those lines. The screen then comes on as before (`Voice comes back by itself` above).

### 4. Voice back after a process restart and a reboot

1. Kill the process as in "Voice comes back by itself" step 2 (`kill -9`, not `force-stop`), with the screen off. Android binds the assistant again within seconds: `Bound as the tablet's assistant`, then the voice service, with the screen off.
2. Reboot as in "Reboot and power cut". Once user 10 is unlocked: `Bound as the tablet's assistant`, then voice, without the dashboard being brought forward by voice. (The dashboard may still appear because it is the home app.)

### 5. Another assistant, another wake word

1. Enable Alexa for user 10 again only if the owner agrees (`adb shell pm enable --user 10 com.amazon.tablet.voiceassistant`), and make it the assistant in Android's Digital assistant app page.
2. Within 3 s Settings → Tablet & privacy → Assistant shows "Alexa · Competes for the microphone" with **Make this the tablet's assistant**, and red text: "Alexa is the tablet's assistant. It listens for its own wake word and competes with this app for the microphone…". Settings → Overview shows the Assistant tile with that sentence. Home shows nothing about it.
3. While Alexa's hands-free listening runs, the second warning may appear: "Another app is listening for its own wake word right now…". `adb shell dumpsys audio | grep -i hotword` shows its capture. If Alexa listens on the DSP only, the warning appears only while it hands audio over: record which.
4. Make this app the assistant again, and disable Alexa again if it was disabled before.

| Date | Build | voice_recognizers | Role given via | Gesture (unlocked / other app / lock screen) | Update: voice back, screen stayed off | Restart / reboot | Alexa warning | Hotword warning |
|---|---|---|---|---|---|---|---|---|
| | | | | | | | | |

## Tablet settings from Apps

Android's own Settings is not in the launcher's list on the Fire tablet, so the Apps page has a **Tablet settings** button beside Edit, and a search for "settings", "wifi", "bluetooth" or "android" offers it first. Unit tests: `AppsPageTest`, `AppsScreenshotTest`.

1. With the tablet unlocked: Apps → **Tablet settings**. Android's Settings opens. Back returns to Apps.
2. Search "wifi": the first result is "Tablet settings · Android's own settings: Wi-Fi, Bluetooth…". Tap it: Android's Settings opens.
3. With a screen lock, lock the tablet and wake it. On the dashboard, tap Apps: Android's unlock prompt comes first, as before. Cancel it: neither Apps nor Android's Settings opens. Unlock: Apps, and Tablet settings opens Android's Settings straight away. Lock the tablet with Apps open and wake it: the dashboard shows, never Apps or Android's Settings. (The button also asks for the unlock itself if the tablet locked while Apps was showing; `AppsScreenshotTest` covers that case.)
4. Android's Settings keeps its own PIN prompts (for example under Security), whatever this app does.

## Home layout and Voice feedback, chosen by eye

Settings → Display → Home layout and Voice feedback show each choice as a card with a small picture of the screen, like Theme. Unit tests: `DisplayChoicesScreenshotTest` (one radio card per choice, each at least 48 dp, naming itself and what it does, only the chosen one selected; a tap changes the setting; the cards wrap on a narrow page; `docs/ux/proposed/87-settings-*.png`), `HomeLayoutsScreenshotTest.theChoiceInSettings`, `VoiceFeedbackScreenshotTest.theChoiceInSettings`.

1. Settings → Display → Home layout: three pictures (Rooms first, Clock first, Bands) in the current theme, the chosen one ringed and ticked. Tap another, go Home: Home is arranged as its picture showed.
2. Settings → Display → Voice feedback: four pictures over the household's own layout. Tap Spotlight and say the wake phrase: the screen looks as its picture showed. Choose Full screen again.
3. Switch Theme to Paper and back to Midnight: the pictures follow the theme.
4. With TalkBack on, each card says its name, what it does, and "selected" on the chosen one.

## Clock format and news feed

Settings → Your home → Units and clock and Settings → Tablet & privacy → Advanced → News feed. Unit tests: `ClockFormatTest` and `NewsFeedsTest` (core), the 12-hour alarm and reminder sentences in `TimeAndListsTest`, `ClockAndNewsSettingsTest` (app: "Like the tablet" follows Android's switch, the page changes every clock and core's sentences, a picked feed's host is allowed, a stored address not in the list shows as Custom; `docs/ux/proposed/90-*.png`). The JVM tests run on a tablet set to 24-hour (`app/src/test/.../TestApp.kt`), so screenshots keep their clocks.

1. Settings → Your home → Units and clock: "Like the tablet (…)" is chosen and names the tablet's own setting. Choose 12-hour: Home's clock reads "7:05 PM" with the marker smaller; the screen saver, an alarm in Alarms and lists, Routines' times and "Next:" follow.
2. Ask "what time is it?" and set an alarm by voice: the answers say "PM"/"AM". Choose 24-hour: they say "19:05".
3. Choose Like the tablet, change the tablet's own 24-hour switch in Android's settings, come back: the clock follows within a minute.
4. Advanced → News feed: BBC News is chosen. Pick El País and ask for the news: Spanish headlines. Privacy lists `feeds.elpais.com`. Choose "Custom address…", type an https feed, Save: it shows as Custom when you come back.

## Goodnight and Do Not Disturb

Goodnight turns on Android's Do Not Disturb ("alarms only") until 07:00, puts the bedroom at 20 % warm, fades every other light that is on from its own level to off over 5 minutes, and switches the TV off. Unit tests: `GoodnightTest` (core), `RoutineStoreTest` (the upgrade of an untouched old Goodnight).

**Grant once, in user 10.** The permission is per Android user, so it must be given in the profile the app runs in.

1. In the app: Settings → Overview (or Settings → Your home → Routines) shows "Allow Do Not Disturb access". Press **Allow**.
2. Android opens its "Do Not Disturb access" list. Find **Private Assistant**, switch it on, confirm, and press Back. The row disappears.
3. Without touching the tablet: `adb shell cmd notification allow_dnd dev.privateassistant.app --user 10` does the same.

**Check by hand.** Say "good night". The answer is "Goodnight: Do Not Disturb until 7:00, bedroom at 20 percent, other lights fading off over 5 minutes, TV off." The status bar shows the Do Not Disturb icon, and `adb shell dumpsys alarm | grep -A3 DND_END` lists the end alarm. A household alarm still rings, and when it does, Do Not Disturb goes off. If you change Do Not Disturb by hand during the night, the app leaves your setting alone in the morning. After a reboot the end alarm is set again (or Do Not Disturb ends at once if 07:00 has passed).

## TV sound and ducking

While the assistant listens, the box's own volume drops to 60 % of its level and comes back to exactly what it was; "TV volume" and mute go to the Samsung TV once it is paired (Settings → TV → TV sound), and to the box otherwise. Design and the full check with the owner: [TV.md](TV.md), "Ducking", "The Samsung" and "On-device test".

Unit tests, no TV needed: `./gradlew :samsungtv:test` (the WebSocket client, pairing and keys, UPnP and `/api/v2/` against `FakeSamsungTv`, over plain sockets and TLS with a self-signed certificate; what is learnt about whether UPnP follows the keys; finding the TV: `SsdpTest` with SSDP answers in Samsung's shape and fake uuids, one UDP search against a responder on localhost, and `DiscoveryTest` with a fake network for an IP change, another device on the old IP, a token rejected at the new address, a TV off for the night and the search schedule), `TvSoundTest` in the app (ducking against a fake box: 60 %, exact restore, someone changed it, a crash mid-duck, only the latest call counts, the mute fallback; where volume goes), `DriverRulesTest` (the rules, including keys only to the TV confirmed by its id, and typed addresses on the home network only), `TvAppsScreenshotTest.settingsTvSound` (the list of TVs found, the address as the fallback), `AndroidTvRemoteEndToEndTest.setVolumeStopsWhenToldTo`. No test multicasts: the UDP test talks to localhost, and under Robolectric the tablet has no Wi-Fi address, so the app's search sends nothing.

**Check by hand,** short version (the steps in TV.md have more, including "On-device test: finding the Samsung"):

1. With the box at volume 15 and something playing, say the wake phrase: the sound drops (the box's bar shows 9) and comes back to 15 after the answer.
2. Settings → TV → TV sound lists "Samsung Q60AA 85 · QE85Q60AAUXXN" within about 3 s. Choose it, Allow on the TV. It says "Connected — volume and mute go to the TV". (Nothing listed: Enter its address.)
3. "Turn the TV volume up" moves the soundbar, not the box's bar. "Mute the TV", "unmute the TV" work, and "mute" twice says it is already muted, if the TV's mute state follows its keys.
4. "Set the TV volume to 20" is refused on this TV ("The TV can only turn the sound up or down, not to a number."): its UPnP volume is the TV speakers', not the soundbar's (27 November 2026).
5. Give the TV a new address in the router (TV.md, "finding the Samsung", step 3): within a minute it is "Connected" at the new one without asking.
6. `adb shell run-as dev.privateassistant.app --user 10 cat files/settings.json | grep -i "samsung\|tvDuck"` shows what was learnt (`samsungId` is the TV's uuid), and `tvDuck` is null when nothing is ducked.

## If something fails

The useful things to report:

- Which step, and the exact message on screen.
- For lights: firmware generation (Evolution or Classic), and the network's sharing setting in the Casambi app.
- A log, if a laptop is available: `adb logcat -s Casambi TvController SamsungSound Voice Speaker LiteRtLlm VoiceService AndroidRuntime`.

**Why nothing was said.** `adb logcat -s Voice Assistant Lookup Speaker` follows one request from `Voice: Recognised by …` to `Assistant: Request: …` to `Voice: Answered by …`; when that chain stops, the next line says why, with reasons, counts and times only (never what was said, the answer or an article's title). `Voice: Follow-up: closed quietly (no speech | empty transcript | not a request: MODEL, DECLINED | cancelled before it was answered)` is meant to be quiet. `Voice: Turn: ended without speaking (no request after the wake phrase; notice shown | empty transcript; notice shown | cancelled before it was answered)`, `Turn: only the wake phrase; listening for the request`, `Turn: cancelled while thinking|speaking` (Stop, a tap or the wake phrase over it) and `Turn: dropped after recognition (cancelled | voice restarted | phase …)` say where a turn ended; `phase …` there, or `Request failed: … (a cancellation nobody asked for)`, is a fault worth reporting. Every lookup logs one `Lookup:` line, e.g. `Lookup: first search 3 hits; second search not run (first fits); chose hit 1 of 3; search 412 ms; talker 980 ms; answered`, or `…; second search 2 hits; chose hit 4 of 5; …; declined, said not found`, `guard-refused (name not in the text), summary read`, `timeout (talker), summary read`, `failed (HTTP 429, lookups paused for 60 s)`, `Lookup: nothing sent; 429 pause`, `not found (no hits)`. A failure or a blank answer to a spoken request now says "Something went wrong. Try again." aloud, and `Speaker: A part failed to play (…); saying it plainly` or `No voice could say …` mark speech that failed on the way out.

Alexa's own hands-free listening should be switched off in the tablet's settings, or two assistants will compete for the microphone.
