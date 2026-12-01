# Testing

How to test off the tablet, install on it, install the fine-tuned models by hand, measure, and check by hand what
only the tablet can show. Each on-tablet check ends with a results table: fill it in with the date and build.

Every `adb` command below takes `--user $U`, the Android user profile the app lives in. Set it once per shell:
`U=$(adb shell am get-current-user)` (0 on most tablets). A tablet with several profiles (the test tablet keeps the
app in user 10, beside another household profile) needs the app installed and run in the one in use; `adb install`
without `--user` installs it for every profile. **Never run `connectedAndroidTest`**: it uninstalls the app
afterwards, which wipes the pairing, the lights and the models copied in. Install and run by hand instead.

## Tests on the laptop

JDK 21 and the Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`):

```sh
export ANDROID_HOME=~/Library/Android/sdk
./gradlew test                                   # every module, including Robolectric and screenshot tests
./gradlew :app:compileDebugAndroidTestKotlin     # the on-device benchmarks still compile
./gradlew :assistant:eval                        # the command model on a sample home (docs/NLU.md)
./gradlew :speechcheck:test                      # the bundled speech models end to end (Linux x86-64, Apple-silicon Mac)
```

- `./gradlew test` includes `samsungtv` against a fake Samsung TV on localhost, and the language tiers (which model
  answers, and the order models are loaded and released in) in `LanguageTiersTest`, with fake models.
- The screenshot tests render every screen into `app/build/screenshots/`, which is not tracked. The few the README
  and [UX.md](UX.md) show live in `docs/media/screenshots/`; after a change to one of those screens, run
  `scripts/update-screenshots.sh` and commit the changed PNGs.

**Shared fakes.** The app's JVM tests share their fakes in `app/src/test/kotlin/dev/privateassistant/app/testing/`
rather than each keeping a copy. `FakeDriver` stands in for Casambi or the TV: it holds its devices in memory, logs
every command, and with `applies`, `failing` or `ignoring` acts as lights that obey, fail or never report, so no light
command leaves a test. `readyTablet(graph) { … }` puts the test tablet in the state a household has after the
first-run steps (permissions granted, the voice models shown as installed, onboarding done) and applies the test's own
settings on top. The app under test is `TestApp`, whose graph is built with `TestApp.OPTIONS`: the drivers are added
to the home but never started, and it is offline. A test that builds an `AppGraph` of its own passes
`TestApp.OPTIONS` too, so no driver is ever started and nothing on the network is reached.

### The demo video

`docs/media/demo.mp4` and its preview `docs/media/demo-preview.gif` (in the README) are made from the tests, not
filmed on the tablet. To make them again, for example after a screen changes:

```sh
scripts/demo-video.sh            # with speech
NO_AUDIO=1 scripts/demo-video.sh # captions only
```

- **Frames.** `DemoVideoFrames` (app tests) tells one evening with the same fake home as the screenshot tests: Home,
  "make it cosy in the living room" and the room panel after it, a ten-minute timer, "what is umami" looked up on
  Wikipedia, a food-safety question, **What to watch** (top picks, searching "The Bear", seeing its TV apps, and asking
  "where can I watch The Bear?" by voice to pick Disney+ onto the TV), the TV remote, and the night clock. The replies
  are the app's own: the lights, timer, Watchmode search (against offline fixture JSON) and food-safety tools run
  against the fake home, and the lookup answer is worded by `ExtractiveAnswerer` from a fixed copy of the Wikipedia
  summary. The listening, working and answer screens are taken 100 ms apart with the Compose clock paused, so their
  animation plays. The test is skipped unless `-PdemoVideoFrames=<folder>` is given, and it writes only to
  `build/demo-video/frames`, never to the screenshots.
- **Video.** `scripts/demo_video.py` (in its own venv under `build/demo-video`) speaks the lines, holds each answer
  until it has been said, draws the captions, and encodes 1280×800 (the tablet's 16:10) H.264 with `+faststart`, and a
  640×400 looping GIF of the first request. The script prints the length and sizes; keep the MP4 under 8 MB and the
  GIF under 3 MB.
- **Voices.** The tablet's replies use **Cori**, the bundled Piper voice, from the very files the APK packages
  (`app/build/speechModels`), through sherpa-onnx 1.13.8 at the default speed, as the app does. The person's lines use
  Piper **Norman** (en_US, medium), downloaded from `rhasspy/piper-voices` on Hugging Face at a pinned revision and
  checked by SHA-256, then given sherpa-onnx's metadata and token list (weights unchanged) so the same engine speaks
  it. (The `piper-tts` 1.8.0 wheel for macOS could not find its own espeak-ng data, so it is not used.) Both were trained on LibriVox recordings and are **public domain** (each `MODEL_CARD`, checked
  by the script before use; docs/SPEECH.md, "Voice licences"). The listening tone is a 120 ms 400 + 1200 Hz beep, the
  same as Android's `TONE_PROP_BEEP` that the app plays. macOS voices are not used: their terms for passing recordings
  on are unclear.
- **Text in the video.** The umami answer quotes English Wikipedia's summary of "Umami" (revision 1386835649,
  CC BY-SA 4.0); the food-safety answer is the app's own table (USDA).

## Install the app

**From CI.** Run the Build workflow by hand (Actions → Build → Run workflow): the run's Artifacts then hold
`privateassistant-debug-apk` and `privateassistant-release-apk` for 7 days (the release APK is signed with the release
key when the repository's signing secrets exist, with the debug key otherwise). A pushed `v*` tag publishes the
release-signed APK as a GitHub Release ([RELEASING.md](RELEASING.md)).

**From a laptop:**

```sh
./gradlew :app:assembleDebug
adb install -r -d --user $U app/build/outputs/apk/debug/app-debug.apk
```

- **Same signing key.** Android only updates the app with a build signed by the same key. CI's debug APK is signed
  with a key made on the CI machine, not the laptop's, so it cannot replace a laptop build (or the other way round)
  without an uninstall, which wipes everything.
- The first build downloads the bundled speech models (wake word, voice detection, Moonshine Tiny, the Cori voice)
  from sherpa-onnx's releases and checks them by SHA-256 (`fetchSpeechModels` in `app/build.gradle.kts`).
- Sizes, from a fresh clone with an empty Gradle home (29 November 2026): the first build downloads about 2.4 GB
  (Gradle dependencies, the speech models from GitHub releases, the sherpa-onnx AAR from JitPack and the llama.cpp
  tarball), and the debug APK is about 416 MB, most of it the bundled speech models and native libraries.
- The talker's native library builds only when NDK 29.0.14206865 is installed in the SDK (or with
  `-Pllamacpp.native=true`). Without it a debug APK builds with a warning and no talker; a release build stops unless
  `-Pllamacpp.native=false` is passed.

## Installing the models by hand

FunctionGemma and the talker are our own fine-tunes, published on Hugging Face
(`Feleir/privateassistant-functiongemma-home` and `Feleir/privateassistant-talker-qwen3-0.6b-gguf`), and their
**Download** buttons in Settings → Tablet & privacy → Downloads fetch them at the commit the app pins
(`ModelCatalog.COMMAND_TIER`, `ModelCatalog.TALKER`), checked against the pinned SHA-256 and size. If a repository is
private or unavailable, Hugging Face answers 401 and the row says "The model isn't available from Hugging Face yet";
`adb logcat -s ModelManager` shows `Hugging Face answered HTTP 401` (the status only, never the address).

The ways below are the alternative to the download: copy the file in from a laptop (a local training output,
or the file downloaded from the pinned address), or, on a tablet without adb, Settings → Tablet &
privacy → Downloads → the model → **From file** from a copy on the tablet. A file trained but not yet uploaded can
only be installed this way.

The first real download should be watched once on the tablet, including a resumed one (start it, turn Wi-Fi off and
on, press Retry): Hugging Face's `resolve` redirects to its file servers (`us.aws.cdn.hf.co` on 29 November 2026),
and the resume goes through that redirect again.

No marker is needed. At start the app finds a file of the pinned size without one, checks its SHA-256 once in the
background (a few seconds), writes the marker and treats it as installed (`ModelManager.adoptCopied`). A different
file is reported in Settings ("…is not the expected fast language model…, so it is not used") and left in place. An
earlier version (FunctionGemma v3 or v2, talker-v1 or Qwen's untrained file) is reported the same way until the new
file is copied over it.

### Installing the command tier

FunctionGemma v8, int8, with four prefill sizes: `functiongemma-home_q8_ekv1024.litertlm`, 300,822,656 bytes, SHA-256
`87e2ecbe7d3fd7b24806af685671d4c16c8f0dfbba84a9411c14bd288715dee0` (pinned in `ModelCatalog.COMMAND_TIER`). From a training run it is in `~/.cache/privateassistant-finetune/runs/fg-v8-litertlm-mp/`; anywhere else, download it from
`https://huggingface.co/Feleir/privateassistant-functiongemma-home/resolve/0a52d75687efab05420083c8ed726b0fd8322b9f/functiongemma-home_q8_ekv1024.litertlm`. It needs a build with data v8's code (`what_to_watch`, `search_tv`, `tv_status`
and `ModelCatalog.COMMAND_TIER.commandData = 8`).

```sh
F=functiongemma-home_q8_ekv1024.litertlm   # downloaded from the address above, or a training run's output
shasum -a 256 $F
adb push $F /data/local/tmp/command.litertlm
adb shell run-as dev.privateassistant.app --user $U sh -c "'mkdir -p files/models && rm -f files/models/.command.ready && cp /data/local/tmp/command.litertlm files/models/command.litertlm'"
adb shell rm /data/local/tmp/command.litertlm
adb shell am force-stop --user $U dev.privateassistant.app
adb shell am start --user $U -n dev.privateassistant.app/.MainActivity
```

Then check:

- `adb logcat -s CommandTier Assistant`: `Language model loaded on CPU, context 1024` (tag `CommandTier`) a few
  seconds after start, before any request. If the runtime refuses a file whose checksum is right (a bad conversion),
  the log says `Loading the command tier failed`, and the command model answers alone.
- Settings → Tablet & privacy → Downloads: "Fast language model · 301 MB", Installed.
- Type `make it cosy in the living room`. The log line names the tier:
  `Request: language model (FunctionGemma), done, tools …, … ms`. A request the command model handles logs
  `Request: command model, …`.
- General questions. With Wi-Fi off, `who wrote Hamlet` gets "I need the internet to look that up." With Wi-Fi on
  and Settings → Tablet & privacy → Privacy → "Look things up online" off, it gets the decline that says where to
  switch lookups on. Neither sends anything. With it on, `what is umami` is answered "Wikipedia says: …"; cooking
  times and conversions mostly have no answer there ("Sorry, I couldn't find an answer to that.").
- Warm-up on the wake word: leave the tablet idle for half an hour, say the wake word and a command, and compare its
  `Request: language model (FunctionGemma) … ms` with the next command's. Before the warm-up existed, the first took
  about 1.6 s.
- To remove it: Settings → Remove, or delete `files/models/command.litertlm` and `files/models/.command.ready` and
  restart the app.

### Installing the talker

talker-v2: `talker-v2.gguf`, 639,446,976 bytes, SHA-256
`6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b` (pinned in `ModelCatalog.TALKER`). From a training run it is `~/.cache/privateassistant-finetune/talker/runs/talker-v2.gguf`; anywhere else, download it from
`https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf/resolve/a890e339439d7c1c2ae0fec568d778ff0390e913/talker-v2.gguf`.

```sh
F=talker-v2.gguf   # downloaded from the address above, or a training run's output
shasum -a 256 $F
adb push $F /data/local/tmp/talker.gguf
adb shell run-as dev.privateassistant.app --user $U sh -c "'mkdir -p files/models && rm -f files/models/.talker.ready && cp /data/local/tmp/talker.gguf files/models/talker.gguf'"
adb shell rm /data/local/tmp/talker.gguf
adb shell am force-stop --user $U dev.privateassistant.app
adb shell am start --user $U -n dev.privateassistant.app/.MainActivity
```

It loads only while it has a job: "Look things up online" on, or Settings → Tablet & privacy → Advanced → "Word
replies with the talker" on. Then `adb logcat -s Talker` shows `Loaded in … ms; instructions …`: `COMPUTED` the first
time with a new file, `FILE` after a restart (the processed instructions are saved in `files/llama-state`, keyed by
the file's size and date and the context size: the first start of the 1,024-token build computed them once). A general question with lookups on is answered "Wikipedia says: …" in the talker's words,
or "Sorry, I couldn't find an answer to that."

### Installing the other recognisers by hand

Whisper, Parakeet and the zipformer (Settings → Voice → Speech → Other recognisers) download from k2-fsa's releases
with the Download button, as Moonshine Base does. For the benchmark, or a tablet without the bandwidth, copy them in
instead: fetch the archive on the laptop, check it against the SHA-256 in `ModelCatalog`, unpack only the files the
model keeps (`ModelSpec.keep`), copy the folder into `files/models/` and write the marker the app writes after a
verified download. Whisper base.en, for example:

```sh
N=sherpa-onnx-whisper-base.en
curl -LO https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$N.tar.bz2
shasum -a 256 $N.tar.bz2      # 475bc705…f581542 (ModelCatalog.STT_WHISPER_BASE)
tar -xjf $N.tar.bz2 $N/base.en-encoder.int8.onnx $N/base.en-decoder.int8.onnx $N/base.en-tokens.txt
adb push $N /data/local/tmp/
adb shell chmod -R a+rX /data/local/tmp/$N
adb shell run-as dev.privateassistant.app --user $U sh -c "'cp -r /data/local/tmp/$N files/models/ && echo -n download:<sha256 of the archive> > files/models/.stt-whisper-base.ready'"
adb shell rm -r /data/local/tmp/$N
```

The ids, folders and files are in `ModelCatalog` (`stt-whisper-tiny`, `-base`, `-small`, `-distil-small`,
`stt-parakeet`, `stt-zipformer`). The app reads the marker at start, so restart it afterwards. A copied recogniser is
only used once chosen in Settings, or by the benchmark.

## First-run walk-through

The app opens on a setup flow. Each step isolates one part; note what happens at the first step that fails. Any step
can be skipped and done later in Settings.

1. **Welcome.** Read it and tap Start. Nothing has used the internet yet.
2. **Lights.** Allow Bluetooth → the network should be found by itself → enter the network password. Needs internet
   this once. "N lights found" should follow within about 20 seconds.
3. **TV.** The box should be listed within 20 seconds (it must be on); tap it and enter the code shown on the TV. If
   it is not found, enter its address.
4. **Voice.** Turn on voice → allow the microphone. Nothing needs downloading: the speech models are in the app and
   unpack in a few seconds on first start.
5. **Look things up online.** On is chosen; Off makes general questions get a decline and sends nothing.
6. **Weather.** A town guessed from the time zone should already be shown; type yours if it is wrong. Units (Metric
   or US) are here too.
7. **Home screen.** Make this the home screen → Android asks whether to use "Home" as the home app; say yes. Below
   it, **Make this the tablet's assistant** opens Android's "Digital assistant app" page: choose "Home" (see
   [The tablet's assistant](#the-tablets-assistant)).
8. **Ready** shows what is set up. Go to the dashboard.

Then on Home:

- Tap a room card: the room switches and the card changes. Use − / +, drag the bar, open "›" and change one light's
  white tone.
- Tap a scene, then "All lights off", then "Turn lights back on".
- Change a light from the Casambi app or a wall switch: the card should follow.
- TV: play/pause, volume, Remote. "Off" asks for a second tap. Put the box in standby and try "Turn on".
- Tap **Type**: `what time is it`, `set a timer for 10 seconds`, `turn off the kitchen`, `what's the weather tomorrow`.
- Say the wake phrase ("hey computer" by default), wait for the tone, speak. Mumble once to see it ask again.
- Install FunctionGemma ([above](#installing-the-models-by-hand)) and ask `make it cosy in the living room`.
- Settings → Overview should say "Everything is working".

## Measuring the assistant

**In the app.** Settings → Tablet & privacy → Advanced → **Check the assistant** runs about 180 test requests against
a copy of your home (nothing is switched) and reports how many are right and how long they take. **Simple commands
only** takes a second; **With the language model** takes several minutes. **Share report** sends the result. The
phrases are in `assistant/src/main/resources/eval/templates.json`. Requests like "turn on the garage lights" are
expected to do nothing, which is only right if you have no light called that.

**With adb.** The benchmarks in `app/src/androidTest/` run inside the app's own process against a recorded sample
home; no light or TV is touched. Install both APKs, then run one test at a time:

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -d --user $U app/build/outputs/apk/debug/app-debug.apk
adb install -r -d --user $U app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
R=dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument --user $U -w -e class dev.privateassistant.app.DeviceBenchmark#commandModel $R
```

| Test | What it measures | Options |
|---|---|---|
| `DeviceBenchmark#commandModel` | The command model: load, cold first sentence, median and 90th-percentile latency, memory | |
| `DeviceBenchmark#languageModel` | The built-in cases through FunctionGemma by the app's own route: first request (load plus instructions), reading and writing speed, peak memory, heat, the full report. The prompt-token count shows whether `clone()` works (a few dozen tokens a request if it does) | `-e limit 60`; `-e skipUnderstanding false` puts the command model in front (the whole stack); `-e skipReply off` keeps the second model turn after actions; `-e talker on` loads the app's talker beside it (off by default: FunctionGemma alone) |
| `DeviceBenchmark#heatLoop` | One command every 20 s: latency, thermal status, headroom | `-e minutes 30` |
| `SmallModelBenchmark#shortPrompt` | A FunctionGemma file outside the app's engines, on the sample home's `CompactFormat.shortPrompt`; each answer printed parsed, to compare with `llmeval --format short` | `-e model fg.litertlm -e prompt short -e limit 40 -e out 64` |
| `SpeechBenchmark#availability`, `#recognition` | Every recogniser on the same recordings ([SPEECH.md](SPEECH.md)): WER, exact matches, latency, load time, memory, CPU, heat, and what the offline ones make of silence and noise; never passes text to the assistant | `-e engines tiny,base,whisper-tiny,whisper-base,whisper-small,whisper-distil,parakeet,zipformer,zipformer-nohot,android,android-nohints,android-stream`, `-e voices piper,system` or `owner` ([personal recordings](#recording-a-personal-speech-test)), `-e limit N`, `-e pad MS`, `-e language en-US`, `-e threads N`, `-e silence false`, `-e cooldown S` |
| `LlamaEngineBenchmark#load`, `#replies`, `#lookup`, `#restore` | The talker under the app's llama.cpp engine: load, memory, replies through `ModelReplyWriter` over the 125 `ReplyCases`, lookups over the Wikipedia fixture, the saved instructions restored after a restart ([TALKER.md](TALKER.md)) | `-e model ../../talker.gguf -e libs apk`, `threads`, `ctx`, `ubatch`, `mmap`, `drop` (the app's settings by default), `limit`, `fresh true`. The app's own talker is held unloaded meanwhile |
| `ReplyWriterBenchmark#commandTier` | A FunctionGemma file through the app's `LiteRtLlmEngine` with the command tier's settings, on the sample home's short prompt: load, the instructions read once, each command (time, tokens, parsed answer), `touch()` on a warm model, the instructions read again after a rename | `-e model command.litertlm` (default), `limit` (40), `touches` (10) |
| `ReplyWriterBenchmark#replies` | A `.litertlm` reply-writer candidate under LiteRT-LM (the retired Gemma 3 path) | `-e model NAME.litertlm`, `budget`, `limit`, `prompting` |

- Models for `SmallModelBenchmark` and `ReplyWriterBenchmark` go in `files/models/bench/`, and for
  `LlamaEngineBenchmark` in `files/models/bench/llama/` (with `llmeval/tools/general-questions-wikipedia.json` for
  `#lookup`). Copy them as the install above does, into that folder. Stop the app first
  (`am force-stop`), so its own FunctionGemma is not loaded beside the one measured.
- Results print as `INSTRUMENTATION_STATUS: bench=…` lines, are logged under the tags `Bench` and `LlamaBench`, and
  are kept in `files/bench/` (`adb shell run-as dev.privateassistant.app --user $U cat files/bench/<name>.txt`).
- Don't use the app during a language-model run: requests queue behind the test's.

**llama.cpp outside the app.** `llmeval/tools/tablet-llama.sh` installs llama.cpp's official Android build into the
app's sandbox, copies models, runs `llama-bench`, starts `llama-server` on the tablet (forwarded to the laptop's
port 8190) and samples its memory from `/proc/PID/smaps_rollup`. The server answers only what the laptop sends:

```sh
llmeval/tools/tablet-llama.sh install llama-b12774          # once: the unpacked llama-*-bin-android-arm64.tar.gz (v1.1.0)
llmeval/tools/tablet-llama.sh push talker.gguf
llmeval/tools/tablet-llama.sh start talker.gguf 1536
llmeval/tools/tablet-llama.sh sample 900 mem.txt &           # memory every 3 s
./gradlew :llmeval:run --args="--writer talker.gguf --prompting system --llama-url http://127.0.0.1:8190 --out ..."
llmeval/tools/tablet-llama.sh stop; llmeval/tools/tablet-llama.sh uninstall
```

- llama.cpp's release v1.1.0, the app's pin, has no binaries of its own: they are on build b12774, the same commit.
- `WHERE=tmp` runs everything as the shell user in `/data/local/tmp/pa-llama-bench`, leaving the app's files alone;
  `bench talker.gguf -ub 64` then gives the speed with the app's settings. Delete the folder afterwards.
- `PORT=8191` starts a second server. `tablet-llama.sh stop` stops every server; to stop one, kill the
  `llama-server` whose `/proc/PID/cmdline` names its port.
- `llmeval/tools/general_questions.py` scores lookups against a server; `kv_restore.py` and
  `kv_save_instructions.py` measure saving the processed instructions and restoring them after a restart.

**adb tips.**

- Keep the screen awake on USB during a run: `adb shell svc power stayon usb`. Undo it afterwards with
  `adb shell svc power stayon false`, or the screen saver never starts.
- Large models can push the tablet into swap; it can stall, and adb can drop off USB. The test keeps running, and
  its result still lands in `files/bench/`.
- "USB debugging connected" while `adb devices` lists nothing: `adb kill-server && adb start-server`.
- **Wi-Fi fallback:** with Wireless debugging on, `adb mdns services` shows the tablet's `_adb-tls-connect` address,
  and a laptop already trusted over USB can `adb connect <address>:<port>`. With both connected, use `-s <serial>`.

## Home key, reboot and power cut

**Keep the tablet's own launcher installed and enabled** (on the Fire tablet, `com.amazon.firelauncher`), even though
this app is the home app. Android's gestures and recent-apps screen come from that package, not from the home app:
the system UI binds to its gesture service (`QUICKSTEP_SERVICE`; `config_recentsComponentName` names its
`RecentsActivity`). With it disabled, swipe up to go home, swipe up and hold, swiping along the bottom edge to switch
apps and the recents key all do nothing; only the Home key works (tested 29 November 2026). After enabling it again
(`adb shell pm enable --user $U com.amazon.firelauncher`) the system UI reconnects on its next retry, up to about 10
minutes later (`dumpsys activity service com.android.systemui`, "LauncherProxyService state": `isConnected=true`).
Then, with this app still the home app: the recents key opens recents, a swipe up from the bottom edge comes back to
this app's Home, and a swipe along the bottom edge switches to the previous app. Switching the home app in Android's
settings is unaffected either way.

The launcher's duties. `LauncherDutiesTest` and `LauncherPolicyTest` cover the logic; check the tablet by hand, in
both OS dark modes.

### Home key

1. Open a room panel, then press Home (`adb shell input keyevent KEYCODE_HOME`). The panel closes and the dashboard
   shows.
2. Open Settings → Tablet & privacy → Privacy and press Home. You get the dashboard. Settings then opens on Overview,
   and asks for the PIN again if one is set (only on a tablet without a screen lock).
3. Let the screen saver come up, then touch the screen. The dashboard shows at the system brightness by day, at the
   night level (20 %) from 22:00 to 07:00.
4. Open another app from Apps, then press Home or Back. You get the dashboard.
5. In Settings → Display → Screen saver press "Open screen saver settings", then Back. You are on Screen saver again.
6. The status-bar and navigation-bar icons are dark on Paper and light on Midnight and at night. On the ringing
   screen the bars are hidden, and a swipe from the edge brings them back.

### Screen saver

After the screen timeout, while charging, Android starts the app's screen saver, "Private Assistant clock"
(`ClockDream`). Unit tests: `ScreenSaverTest`, `LauncherPolicyTest`.

**Choose it once, in user 10.** The app cannot choose itself. In the app: Settings → Display → Screen saver → "Open
screen saver settings", choose "Private Assistant clock", "When to start: While charging", and switch it on. Or:

```sh
adb shell settings --user $U put secure screensaver_components dev.privateassistant.app/.ClockDream
adb shell settings --user $U put secure screensaver_enabled 1
adb shell settings --user $U put secure screensaver_activate_on_sleep 1   # while charging
```

**"Stay awake while charging" must be off**, or the screen saver never starts:
`adb shell settings get global stay_on_while_plugged_in` must print `0`.

1. Leave it alone for the screen timeout (1 minute on the test tablet). The clock appears, dim.
   `adb shell dumpsys window | grep mShowingDream` prints `true`.
2. Touch it: the dashboard (or whatever app was in front).
3. Set a 1-minute timer and let the screen saver come up. When the timer rings, the screen saver ends and the ringing
   screen shows with Stop.
4. With the screen saver showing, say the wake phrase. It ends, the dashboard shows the assistant listening.
5. Before and after 22:00 the clock changes from white to dim amber, and the screen is dimmer.

### Lock screen

With a screen lock on user 10, the dashboard shows **over** Android's lock screen. Settings, Apps, setup and other
apps ask for Android's unlock first; Apps and Settings carry a padlock meanwhile. Unit tests: `LockPolicyTest`,
`LauncherDutiesTest`.

1. Lock the tablet and wake it. The dashboard shows, not the lock screen.
2. Tap Settings: Android's unlock prompt appears. Press Back: you stay on the dashboard. Unlock instead: Settings opens.
3. Leave Settings open and let the tablet lock. Wake it: the dashboard shows, not Settings.
4. While locked, an alarm rings over the lock screen and Stop works without unlocking.

### Reboot and power cut

Only when someone is at the tablet to unlock it afterwards. Before you start: set an alarm about 10 minutes ahead and a 15-minute timer, and note
`adb shell dumpsys alarm | grep -A3 dev.privateassistant.app`.

1. Cut the power or run `adb reboot`. Do not touch the tablet.
2. `adb shell am get-current-user`. If it says **0**, the tablet booted into the other profile, the app is **not
   running**, and nothing rings until someone switches to user 10 and unlocks it. Record which profile it starts in
   and whether it asks for a PIN.
3. Once user 10 is unlocked, the dashboard appears with no touch (the app must be that user's home app).
4. `dumpsys alarm` lists the `TIME_DUE` alarm again, and `ROUTINE_ALARM` if a routine has a time trigger.
   `BootReceiver` sets them on `BOOT_COMPLETED`, which Android sends to a user only after it unlocks.
5. The alarm rings on time, and the timer if still running. Anything that came due while the app was not running
   rings at start if under 10 minutes late, and otherwise shows a notice ("Your 07:00 alarm went off while the tablet
   was not running").
6. Voice starts by itself ([Voice comes back by itself](#2-voice-comes-back-by-itself)). Lights and TV reconnect.
7. Something **ringing** when the app stopped (a 1-minute timer, then `am force-stop --user $U` while it rings) does
   not ring again at start; a timer cut short shows "Your timer finished at …" if the app is back within about 15
   minutes. Unit test: `TimeAndListsTest`.

Known limit: the app is not `directBootAware`, so between a reboot and the first unlock of user 10 **no alarm rings**.
If step 2 shows the tablet waits for an unlock, the options are a lock screen without a PIN for user 10, installing
for the profile it boots into, or moving the alarm store to device-protected storage.

| Date | Build | Boots into user | Dashboard without touch | Alarm re-set | Alarm rang | Notes |
|---|---|---|---|---|---|---|
| | | | | | | |

## The answering voice

Settings → Voice → Speech → **Spoken answers** lists every voice. Unit tests: `SpokenVoiceTest`,
`SpeakerTabletVoiceTest`, `SpokenAnswersScreenshotTest`.

1. **Cori** comes with the app. Each row shows the voice's licence. **Hear it** plays a short sample within about a
   second.
2. **Download** Norman (67 MB): "Downloading… N of 67 MB" with a bar and Cancel, then "Downloaded · 67 MB · Public
   domain". Choose it and ask "what time is it": the answer is in Norman's voice, without a restart.
3. Alba and Northern English the same way; their rows say they were built on Lessac. **Remove** the chosen one in
   Settings → Tablet & privacy → Downloads: the next answer is in Cori's voice.
4. **Tablet voices**: only English voices that work offline are listed; the ones that need the internet are left
   out, with a line saying how many. Choose one: the answer uses it.
5. **Speaking speed**: seven steps, 0.8× to 1.5×. Choose 1.35× and Hear it, then ask "what is a roux" (a streamed
   answer): every sentence is at the new speed. At 1.5× with Cori, note whether the answer is still easy to follow
   from across the kitchen.
6. Settings → Tablet & privacy → **Share diagnostics**: the Voice line says
   `answering voice=natural:tts-cori (speaks: Cori, speed 1.0)`. `adb logcat -s Speaker` never shows the spoken text.
7. **Preloaded voice**: restart the app with voice on and Cori chosen. About 3 s later `adb logcat -s Speaker`
   shows `Voice vits-piper-en_GB-cori-medium preloaded in N ms`, and the first answer logs no `Voice … loaded in N ms`
   (that line means the answer loaded the voice itself). Choose Norman: `Voice vits-piper-en_US-norman-medium
   preloaded …`. Turn voice off: `Voice vits-piper-en_US-norman-medium released`. With a tablet voice chosen:
   `Tablet voice engine ready in N ms`. Unit test: `VoicePreloadTest`.

## Streaming answers into speech

A spoken Wikipedia answer starts while the talker is still writing it ([TALKER.md](TALKER.md), "Streaming into
speech"). With the talker installed, lookups on and Cori chosen, run `adb logcat -s Voice Speaker` and ask by voice:

1. **`what is a roux`**: "Wikipedia says:" starts about 1.2 s after the lookup, then the answer's sentences follow
   without extra pauses, and the screen grows by one sentence as each starts. The `Voice` line reads
   `Answered by MODEL in … ms, first audio after … ms (streamed), …`; first audio should be 1–2 s less than
   "answered".
2. **`how long do I roast potatoes`** (the best hit gives no time): only "Sorry, I couldn't find an answer to that.",
   never "Wikipedia says:" first.
3. **`what is the capital of Peru`**, several times: it always begins "Wikipedia says:", and never says "The article
   doesn't say." after it.
4. **Stop while it talks**: tap Stop or say the wake phrase during the first sentence. Speech stops at once, and no
   later sentence is said.
5. **Follow-up and TV**: with "Listen for a follow-up" on and the TV playing, the TV stays turned down until the end
   of the follow-up window, which opens only after the last sentence.
6. **Typed**: type `what is a roux`. Nothing is spoken and the whole answer appears at once.

## Teaching the wake phrase a voice

Settings → Voice → Teach it your voice ([WAKE-WORD.md](WAKE-WORD.md)). Builds from 28 November search 16 ways at
once instead of 4 and take a second look at speech the spotter missed (the catch-up pass). A profile taught before
that is ignored, and the Voice row says "Teach it again": **teach it again once**. Unit tests:
`WakeCatchUpTest`, `PersonalWakeTest`, `TeachFlowTest`, `TapTakeTest`, and for teaching from where you stand
`CuedTakeTest`, `CuedRecorderTest`, `TeachFromWhereYouStandTest`. On the Mac: `voice-lab/kws_dead_zone.py` and
`voice-lab/teach_check.py`.

Run `adb logcat -s Voice WakeTeach` throughout. The lines are counts only:

- `Wake: caught by the catch-up pass (C of L second looks so far)` each time the second look found the phrase.
- `WakeTeach: Teaching: a clip for step N sounded like the phrase; asked again` (`Teaching hands-free: …` from where
  you stand).
- `WakeTeach: Teaching hands-free: H of 12 takes heard, G steps given up`: how many takes had speech in them.
- `WakeTeach: Taught: N of M caught, S spellings, T ms`, and `WakeTeach: Taught stages: …`: how many takes were heard
  as the phrase, fired, cleared the standard bar and were caught, and how many negatives fired over the standard
  bar. A low "caught" with a high "over the standard bar" is a calibration fault, not the voice.

With the person whose voice it misses, the TV off, standing where they usually talk to the tablet:

1. **Before teaching**: 10 × "hey computer", a few seconds apart, each after a pause of 2 s or more (tap Stop after
   each wake). Count wakes, and how many were the catch-up pass's.
2. **Right after an answer**: ask "what time is it", and say "hey computer" 1–2 s after the follow-up window closes.
   10 times.
3. **Teach it from where you usually stand, with the TV on** as it usually is, and "Keep the recordings on this
   tablet" on (the takes are copied to the Mac afterwards, as training data). Choose **From where you stand** (the
   default), tap **Start** once and walk to your spot during the 8 s countdown. At each tone, say what the screen
   shows ("Say it now · 3 of 12"), then wait for the next tone: 12 × the phrase, then "Computer", the sentence and a
   little talk. Check:
   - the countdown and "Say it now" are readable from the spot, and the ticks and the tone are audible over the TV;
   - once, on purpose, say "hey computer" where it asks for "Computer": it says "That sounded like “Hey computer”…"
     aloud and asks once more;
   - once, say nothing: it says "I didn't hear anything. Once more, a little louder." and asks once more; stay silent
     again and it moves on without that take;
   - a tap anywhere pauses; **Carry on** counts down again and asks for the same take;
   - at the end it says "That's all…", and the result starts "It heard you in N of the 12 takes."

   Note the result sentence and the `Taught stages` line. **At the tablet** (tap before each take) is still there:
   once, try a long take ended with **Tap when you've finished**, and a tap and silence ("I didn't hear anything. Say
   it again." after about 8 s).
4. **After teaching**: 10 from the same place, 10 with the TV on at normal volume, 10 from across the kitchen.
5. **False wakes**: 30 minutes of TV (news or a talk show) with nobody talking to the tablet, then 10 ordinary
   sentences with "computer" in them ("my computer is slow", "a new computer").
6. Other household members still wake it with the standard phrase. While it talks, the wake phrase still stops it.
7. **Reset to standard**: the page goes back to "Not yet", and `run-as … ls no_backup/wake` shows no recordings.

| Date | Build | Before teaching (of 10) / by catch-up | Right after an answer (of 10) | Asked again for the misplaced phrase | Taught: caught / spellings | After: near / TV / across the room (of 10) | False wakes: TV 30 min / "computer" sentences (of 10) / by catch-up |
|---|---|---|---|---|---|---|---|
| | | | | | | | |

## Recording a personal speech test

The recogniser comparison in [SPEECH.md](SPEECH.md) uses synthetic voices, which are clean and evenly paced. What
counts is the household's own voices across the kitchen. **Settings → Tablet & privacy → Advanced → Record a speech
test** records them on the tablet: about 30 kitchen commands with the home's own rooms, lights, groups, scenes, TV
apps and lists (`SpeechTestPrompts`), shown one at a time.

**Recording procedure (a few minutes):**

1. Stand where you usually talk to the tablet, with the kitchen as it usually is (extractor fan, TV, as they come).
2. Open Settings → Tablet & privacy → Advanced → Record a speech test → **Start**. Voice must be on and the microphone
   allowed; the wake phrase is not listened for meanwhile.
3. For each command: read it, tap **Tap, then say it**, and say it the way you would say it to the tablet. It stops by
   itself when you pause (or tap **Tap when you've finished**). **Say the last one again** if you stumbled; **Skip** what you would
   never say. Stopping halfway keeps what was said.
4. Once is enough; another household member can record afterwards with **Record again** (it replaces the takes of the
   same commands, so copy the first set off first, below, to keep both).

The takes are 16 kHz mono WAV files with their prompt beside them, `no_backup/speech-test/NN.wav` and `NN.txt`, in the
app's own storage: never backed up, never uploaded. **Delete the recordings** removes them all.

**Then, with adb**, every recogniser on those takes (one engine per run gives clean memory figures):

```sh
R=dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner
for e in android tiny base whisper-tiny whisper-base whisper-distil whisper-small parakeet zipformer zipformer-nohot; do
  adb shell am instrument --user $U -w -e class dev.privateassistant.app.SpeechBenchmark#recognition -e voices owner -e engines $e $R
done
```

Run it when nobody is using the tablet: every `am instrument` stops the app and starts it again in the test, and the
recognisers take up to 1.3 GB beside the app's own models. One
engine per run, as above, loads one model at a time and frees it with the process. With `-e voices owner` the
biasing phrases and hotwords are the household's own (as the voice loop builds them). An
engine whose model is not installed is skipped ([above](#installing-the-other-recognisers-by-hand)). To copy the takes
off, for listening or another tool: `adb exec-out run-as dev.privateassistant.app --user $U tar -c no_backup/speech-test > speech-test.tar`.
Keep that file private: it is the household's voices.

| Date | Build | Speaker, place | Takes | Best engine (WER, exact) | Android (WER, exact) | Notes |
|---|---|---|---|---|---|---|
| | | | | | | |

## Interrupting the tablet

Settings → Voice → Speech → **Let me interrupt it** (on by default): while the tablet talks, a voice or a tap stops it
and listens ([SPEECH.md](SPEECH.md), "Interrupting the tablet"). Under the switch: **By speaking** (the default:
anyone starting to talk over it, and the wake phrase too) or **Only by the wake phrase**. Unit tests: `BargeInTest`,
`VoiceFeedbackScreenshotTest`, `A11ySemanticsTest`. Have "Look things up online" on, so long answers can be asked for,
and run `adb logcat -s Voice`.

**At start** the log has `Voice: Echo canceller: available=…, on=… (implementor: name); noise suppressor on=…`.
Write it down: `available=false` means no echo canceller for our recording.

What the log gives, numbers only:

- After each answer, `Voice: While speaking: echo rms x1000 E over N chunks; heard H at the stricter bar, too quiet Q
  (best R of 2.00), too soon S; speech heard V, too quiet VQ (best VR), too soft VS (loudest x1000 L of 10), too short
  VB, too soon VT; interrupted I`.
  - **E** is how loud the tablet's own voice came back through the microphone, after the echo canceller.
  - **H** counts wakes at the stricter bar; with nobody speaking each is a self-wake. **Q** of them were refused as no
    louder than the echo (R the loudest, against the 2.0 needed).
  - **V** counts the times the voice detector heard 0.3 s of speech. Each was then judged: **VS** below the floor of
    10 (L the loudest), **VQ** not twice the echo (VR the best ratio), **VB** loud only for a moment (a bang), **VT**
    in the tablet's first 0.8 s. With nobody speaking and no TV, V should be about 0.
- `Voice: Barge-in: interrupted by speech (ms N, rms x1000 phrase P, echo E)`, `… interrupted by the wake phrase …`,
  `… wake phrase heard while speaking, not taken; …`, and `… tapped while speaking`.

**By speaking:**

1. **Talking over it.** Ask "hey computer, what is the Matterhorn". During its second sentence, say "what time is it"
   at your normal voice, without the wake phrase. Speech stops within about half a second, the screen goes to
   listening with no tone, it answers the time, and "You said" shows all of "what time is it". 10 times, then 5 each
   with "actually, set a timer for five minutes" and "turn off the kitchen". Note N, P and E.
2. **Short words.** "stop" and "wait" alone, five times each: mostly not interrupted (one word is shorter than the
   0.3 s needed). Then "stop talking" five times.
3. **Noise is not a person.** Over 10 long answers with nobody speaking: a cough, two claps, a spoon dropped, a pan put
   down, the tap running, a laugh, the extractor fan. None may cut the answer.
4. **Talk that comes to nothing.** Over an answer, hum "mm-hmm" or say "no, I was talking to someone else". It stops
   and listens, then goes back to waiting without a word or a tone.
5. **The wake phrase as well.** "hey computer, what time is it" over an answer: it stops and answers the time.
6. **Other people and the TV.** With the TV at its usual volume, 5 long answers with "Listen for a follow-up" on and 5
   with it off; then someone else talking nearby during 5 answers. Count the answers cut: that is the known cost of
   this mode ([SPEECH.md](SPEECH.md#interrupting-the-tablet), "The cost of By speaking").

**Only by the wake phrase:**

7. During an answer's second sentence, say "hey computer, what time is it" in one breath: it stops within about a
   second and answers the time. 10 times, then 10 with "hey computer", the tone, then "stop". Then "what time is it"
   without the phrase: nothing happens.

**Both:**

8. **By tap.** Tap the answer, or **Stop and listen**: speech stops and it listens. **Stop** only stops. In the bar
   style, the round button shows a microphone while it talks and does the same.
9. **Self-interruptions.** In "By speaking", 20 long answers in a quiet room, some about computers ("what is a
   computer", "who was Alan Turing"). None may be interrupted; any I > 0 means `BargeInBar.DEFAULT` must go up.
10. **Each voice.** Repeat 1 and 9 (five each) with Cori and with one of Android's voices: compare E and V.
11. **Wake phrase off.** "By speaking" still interrupts; with "Only by the wake phrase" only a tap does.
12. **Switch off.** Talking over it and "hey computer, stop" do nothing; a tap stops without listening.
13. **Follow-up still works.** Ask "what time is it" and say nothing: the follow-up window opens and closes as before.

| Date | Build | Echo canceller line | Voice | E (typical) | By speaking: interrupted / heard right (of 20) | N / P / E when it worked | "Stop" / "wait" alone (of 10) | Noises that cut (of 10 answers) | Nothing came of it: quiet (yes/no) | Cut by TV (follow-up on / off, of 5) / by a person (of 5) | Wake: one breath (of 10) / then "stop" (of 10) | P / E, R when refused | Self-interruptions in 20 (I) / V | Tap stops and listens |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| | | | Cori | | | | | | | | | | | |
| | | | Android | | | | | | | | | | | |

**Tuning.** Your voice refused as too soft (VS counts, L just under 10): lower `minSpeechLevel`. Refused as too quiet
with VR just under 2.0: lower `echoRatio` a little. Noises cut answers: raise `speechMinSeconds` to 0.4 (more words
needed). The tablet woke itself: the ratio must stay above that line's R. H often above 0 with nobody speaking: raise
`thresholdScale` or `minThreshold`. E about as high as speech at arm's length (100 or more): the echo canceller is not
removing our playback, voice barge-in will rarely work, and "Only by the wake phrase" is the better default.

## Speech robustness

The changes for accented speech and the follow-up window ([SPEECH.md](SPEECH.md#robustness)). Unit tests: `HypothesesTest` and `ChooseHypothesisTest` (assistant), `AlternativesTest`,
`VoiceRestartTest` and `HeardLogTest` (app), `PreRollTest` (voicepipeline). With the TV on and the speech engine on "Android
on-device", keep a log running (`adb logcat -s Voice AndroidSpeech VoiceService Assistant AndroidRuntime`). None of
its lines contains what was said.

**Before you start**, switch on Settings → Voice → **Keep a list of what I heard (on this tablet only)**. A row
**What I heard · Nothing yet** appears. The list lives in `no_backup/heard/heard.json`; `files` must not have a
`heard` folder.

### 1. Alternatives ("Blake" for "play")

1. With the TV playing, say the wake phrase, then "play" ten times naturally (pause it by touch between).
   Then "pause" ten times, then "mute", "next", "open Netflix" five times each.
2. After each, the log shows `Voice: Recognised by android in N ms, K alternatives`. If K is always 1, Android gives
   no alternatives on this tablet.
3. Where K > 1: `Voice: Chose alternative k of K in N ms` (expected under 100 ms).
4. What I heard shows what was acted on and what else was heard. Count how often another alternative was chosen
   ("Chosen over: …"), and whether it was right.
5. **False actions.** After the wake phrase: "she turned off the lights", "he paused it earlier", "I told him to turn
   off the TV": nothing beyond the usual answer. In a follow-up window, "Blake, come here": nothing plays.

### 2. Voice comes back by itself

Each case twice: with the screen off and locked, and with the lock screen showing. Before each, check voice runs
(`adb shell dumpsys activity services --user $U dev.privateassistant.app | grep VoiceService`).

1. **App update.** `adb install -r --user $U app/build/outputs/apk/debug/app-debug.apk`; don't touch the tablet.
   Within about 5 s the log shows `VoiceService: Starting voice after an app update`, then the service starting, or
   `Could not start in foreground: …` and `Voice refused in the background; bringing the dashboard forward`. The
   "Assistant is listening" notification is back, and the wake phrase works.
2. **Process restart.** `adb shell pidof dev.privateassistant.app`, then
   `adb shell run-as dev.privateassistant.app --user $U kill -9 <pid>` (not `am force-stop`, which also cancels the
   alarms). Android restarts the service within seconds: `Starting voice after process start`, then as in 1.
3. **Reboot.** As in [Reboot and power cut](#reboot-and-power-cut): `Starting voice after a reboot`.
4. **In use.** With another app open, repeat 1. The other app stays in front; a notification says "The wake phrase
   is not being listened for". Tap it: the dashboard opens and voice starts.
5. **Not the home app.** With another launcher as Android's home app, repeat 1 locked: the same notification.

### 3. No lost first word in a follow-up window

With Settings → Voice → Listen for a follow-up on:

1. Say "hey computer, turn on the kitchen", and as soon as the answer ends say "pause the TV". Ten times, starting
   right at the end, a breath after, and a second after.
2. The log shows `Voice: Follow-up window: N ms of pre-roll; levels after the answer (rms x1000 per 100 ms): a,b,c,…`.
   N is the audio from before the window opened (0–800 ms).
3. What I heard shows each follow-up's text: count how many kept "pause".
4. **The tablet's own voice.** Ask "what time is it" and stay silent, ten times. The window must close by itself
   every time; if one is acted on, its text is the tablet's own last words, and `FollowUp.ECHO_MS` must not be
   shortened.

### 4. What it heard: privacy

1. Settings → Voice → What I heard lists requests newest first: time, "follow-up", the engine ("Android", or
   "Moonshine (Android: no match, error 7)"), what was acted on and what was done.
2. `adb logcat -d | grep -i "<a word you said>"` finds nothing from the app.
3. Share diagnostics says `what-it-heard list on (N kept)` and contains none of the requests. **Share diagnostics
   with this list** adds them in a last section.
4. **Clear the list** asks first, then "Nothing yet". Switching the setting off deletes `no_backup/heard/heard.json`.
5. **Error 7.** For every request Android failed, the log has `AndroidSpeech: Recognition error 7 after M partial
   results`: 0 means Android heard nothing usable; more means it had text and gave up.

| Date | Build | Alternatives given (K) | Chosen other than first (right / wrong) | Choose time (ms) | False actions | Follow-up first word kept (of 10) | Pre-roll (ms) | Echo levels | Silent windows closed (of 10) | Error 7 (of N, partials) | Voice back after update / restart / reboot (screen off / on) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| | | | | | | | | | | | |

## The tablet's assistant

The app as Android's digital assistant (`ROLE_ASSISTANT`): the assist gesture opens it listening, and voice comes back
after an update or a reboot without the screen ([SPEECH.md](SPEECH.md), "The tablet's assistant"). Unit tests:
`AssistantRoleTest`, `VoiceRestartTest`. Log: `adb logcat -s Assistant VoiceService Voice AndroidRuntime`.

**Before you start:**

1. `adb shell pm has-feature android.software.voice_recognizers`. If `false`, Android never binds the assistant
   service on this tablet: the gesture still works through the dashboard, but steps 3 and 4 below fall back to the
   screen coming on.
2. `adb shell settings --user $U get secure assistant` and `… get secure voice_interaction_service` are empty (Alexa
   is disabled in user 10), and `adb shell cmd role get-role-holders --user $U android.app.role.ASSISTANT` prints
   nothing.

1. **Making it the assistant.** Settings → Tablet & privacy → **Assistant** says "None" with **Make this the
   tablet's assistant**. Press it: Android's "Digital assistant app" page opens (the role cannot be requested
   directly). Choose **Home** and confirm. The row says "This app · Press and hold Home to talk", and the log
   `Assistant: Bound as the tablet's assistant`. From the laptop, `get-role-holders` prints
   `dev.privateassistant.app`. Without the app's buttons:
   `adb shell cmd role add-role-holder --user $U android.app.role.ASSISTANT dev.privateassistant.app`.
2. **The assist gesture.** Press and hold Home (or swipe up diagonally from a bottom corner), or **press and hold the
   power button** (`settings get global power_button_long_press` is `5`, the assistant; works locked with the screen
   off, tried 28 November), on the dashboard, from another app, and on the lock screen: the dashboard shows listening, over the lock screen without unlocking. With
   voice off, it shows "Voice is off". The app never receives the other app's screen (no `onHandleAssist` lines).
3. **Voice back after an update, without the screen.** Locked, screen off, install as above. The log shows
   `Bound as the tablet's assistant`, then `VoiceService: Starting voice as the tablet's assistant`, and **no**
   `bringing the dashboard forward`. The screen stays off, and the wake phrase brings it on with the answer.
4. **After a process restart and a reboot**: the same, with the screen off.
5. **Another assistant.** On a test tablet where Alexa is installed, optionally enable Alexa for user 10
   (`adb shell pm enable --user $U com.amazon.tablet.voiceassistant`) and make it the assistant. Within 3 s the
   Assistant row says "Alexa · Competes for the microphone" with red text, and Overview shows it. While Alexa listens
   hands-free, "Another app is listening for its own wake word right now…" may appear. Put it back afterwards.

| Date | Build | voice_recognizers | Role given via | Gesture (unlocked / other app / lock screen) | Update: voice back, screen stayed off | Restart / reboot | Alexa warning | Hotword warning |
|---|---|---|---|---|---|---|---|---|
| | | | | | | | | |

## Smaller checks

**Tablet settings from Apps** (`AppsPageTest`, `AppsScreenshotTest`). Apps → **Tablet settings** opens Android's
Settings; Back returns to Apps. A search for "wifi" puts it first. On a locked tablet, Apps asks for Android's unlock
first; cancelling opens neither.

**Home layout and Voice feedback, chosen by eye** (`DisplayChoicesScreenshotTest`,
`HomeLayoutsScreenshotTest.theChoiceInSettings`, `VoiceFeedbackScreenshotTest.theChoiceInSettings`). Settings →
Display → Home layout shows three pictures in the current theme, the chosen one ringed and ticked; choose another and
Home follows. Voice feedback shows four; choose Spotlight and say the wake phrase: the screen looks as its picture
did. With TalkBack, each card says its name, what it does, and "selected".

**Clock format and news feed** (`ClockFormatTest`, `NewsFeedsTest`, `TimeAndListsTest`, `ClockAndNewsSettingsTest`;
the JVM tests run on a tablet set to 24-hour, `TestApp.kt`). Settings → Your home → Units and clock: choose 12-hour,
and Home, the screen saver, alarms, routines and spoken times say "7:05 PM". Like the tablet follows Android's own
switch within a minute. Advanced → News feed: pick El País and ask for the news (Spanish headlines; Privacy lists
`feeds.elpais.com`); a custom https feed shows as Custom.

**Goodnight and Do Not Disturb** (`GoodnightTest`, `RoutineStoreTest`). Goodnight turns on Do Not Disturb ("alarms
only") until 07:00, puts the bedroom at 20 % warm, fades every other light that is on to off over 5 minutes, and
switches the TV off. Grant access once, in user 10: Settings → Overview → "Allow Do Not Disturb access" → find
**Private Assistant** in Android's list, or `adb shell cmd notification allow_dnd dev.privateassistant.app --user $U`.
Say "good night": the status bar shows Do Not Disturb, and `dumpsys alarm | grep -A3 DND_END` lists the end alarm. A
household alarm still rings and ends Do Not Disturb. A change made by hand in the night is left alone.

**TV sound and ducking.** While the assistant listens, the box's own volume drops to 60 % and comes back exactly;
"TV volume" and mute go to the Samsung once paired. Unit tests: `./gradlew :samsungtv:test`, `TvSoundTest`,
`DriverRulesTest`, `TvAppsScreenshotTest.settingsTvSound`, `AndroidTvRemoteEndToEndTest.setVolumeStopsWhenToldTo`.
The full on-device steps are in [TV.md](TV.md), "On-device test".

## If something fails

**Why nothing was said.** `adb logcat -s Voice Assistant Lookup Speaker` follows one request from `Voice: Recognised by …` to `Assistant: Request: …` to `Voice: Answered by …`; when that chain stops, the next line says why, with reasons, counts and times only (never what was said, the answer or an article's title). `Voice: Follow-up: closed quietly (no speech | empty transcript | not a request: MODEL, DECLINED | cancelled before it was answered)` is meant to be quiet. `Voice: Turn: ended without speaking (no request after the wake phrase; notice shown | empty transcript; notice shown | cancelled before it was answered)`, `Turn: only the wake phrase; listening for the request`, `Turn: cancelled while thinking|speaking` (Stop, a tap or the wake phrase over it) and `Turn: dropped after recognition (cancelled | voice restarted | phase …)` say where a turn ended; `phase …` there, or `Request failed: … (a cancellation nobody asked for)`, is a fault worth reporting. Every lookup logs one `Lookup:` line, e.g. `Lookup: first search 3 hits; second search not run (first fits); chose hit 1 of 3; search 412 ms; talker 980 ms; answered`, or `…; second search 2 hits; chose hit 4 of 5; …; declined, said not found`, `guard-refused (name not in the text), summary read`, `timeout (talker), summary read`, `failed (HTTP 429, lookups paused for 60 s)`, `Lookup: nothing sent; 429 pause`, `not found (no hits)`. A failure or a blank answer to a spoken request now says "Something went wrong. Try again." aloud, and `Speaker: A part failed to play (…); saying it plainly` or `No voice could say …` mark speech that failed on the way out.

Report:

- Which step, and the exact message on screen.
- For lights: the firmware generation (Evolution or Classic) and the network's sharing setting in the Casambi app.
- A log, if a laptop is at hand:
  `adb logcat -s Casambi TvController SamsungSound Voice Speaker LiteRtLlm VoiceService AndroidRuntime`.

Alexa's own hands-free listening should be off in the tablet's settings, or two assistants compete for the microphone.
