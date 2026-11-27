# Speech recognition: Android on-device or Moonshine

The owner reported that "opening Netflix" was heard as "up Netflix". This page records how Android's own on-device recogniser was added as a second engine, how it was measured against Moonshine on the tablet, and why it is now the default.

## What runs where

The wake phrase (sherpa-onnx keyword spotter) and voice detection (Silero) are always ours. They decide when a request starts and ends. Only the step that turns the request into text can be switched in Settings → Voice → Speech:

- **Android on-device (recommended if available).** `AndroidSpeech` uses `SpeechRecognizer.createOnDeviceSpeechRecognizer`. It never uses `createSpeechRecognizer`, which binds to whichever recognition service the tablet names and may send audio to a server. `EXTRA_PREFER_OFFLINE` is only a hint. On the Fire tablet the on-device service is Android System Intelligence (`com.google.android.as`, AiAiSpeechRecognitionService, running Google's SODA models).
- **Moonshine (open source).** This is the bundled Tiny model, or Base if it has been downloaded (`Transcriber`).

Both engines run on the tablet, and no audio leaves it either way. The Android language pack is downloaded once by Android itself, from Google. No audio is involved in that download.

### Microphone hand-over

Android never opens the microphone. After our voice detection has cut out the request, the same audio Moonshine would get is written into a pipe. The pipe is handed to the recogniser with `EXTRA_AUDIO_SOURCE` (16 kHz, mono, 16-bit), and closing it marks the end of the audio. The tablet's log confirms it: `AiAiSpeechRecognition: Create input stream from external audio PFD`. Our wake-word `AudioRecord` stays open and nothing said before the wake phrase is lost. If Android fails on a request (an error, no match, or no answer within 6 s), Moonshine recognises the same audio. The fallback costs a single load of 1.4 s for Tiny or 2.3 s for Base, because Moonshine is not kept in memory while Android is in use.

The second plan was to release our microphone and let Android record. It was never needed.

### Behaviour found on the tablet

- **Final text arrives as a partial result.** Android System Intelligence sends the final text as a last partial result marked `final_result`, then calls `onResults` with an empty bundle. Every request first came back as "no match" for this reason. `AndroidSpeech` now keeps that last partial result.
- **The last word is dropped without trailing silence.** "Make the kitchen brighter" came back as "make the kitchen", and "All lights off" as "all lights". Adding 0.5 s of silence either side fixed this, which is the same padding Moonshine gets. Piper exact matches went from 32 to 38 of 42.
- **The language pack follows the tablet's language.** The tablet is set to English (UK). `checkRecognitionSupport` reports en-GB as installed and en-US as needing a download, so the app asks for the tablet's own English (`SpeechEngine.language`). When the pack is missing, Settings → Voice → Speech shows a Download button (`triggerModelDownload`), and Moonshine is used until the pack is ready.
- **Biasing had no measurable effect.** `EXTRA_BIASING_STRINGS` carries the home's rooms, lights, groups, scenes, routines, TV apps and list names, plus command words and the catalog's TV apps. Android documents no limit for it, and the app sends at most 100 phrases. The service logs "Adding phrases biasing…", but results with and without the phrases were identical on every recording. The latency was the same within noise, so the list is kept: it may help on real voices and costs nothing measurable.

## Measurement

The test is `SpeechBenchmark` in androidTest, run with `am instrument --user 10` (commands in [TESTING.md](TESTING.md)). It uses 42 commands for the sample home: TV apps ("Open Netflix", "Put on Crunchyroll"), lights, rooms, groups, scenes, timers, alarms, lists, and the owner's "Opening Netflix". Each command was spoken by two voices, the app's Piper voice and the tablet's Google text-to-speech, and saved once as 16 kHz WAV files. Every engine then received the same files.

Recognised text goes into the report only. Nothing reaches the assistant.

Results on the Fire tablet (MT8189, Android 16), 2026-11-25. The language is en-GB, with 0.5 s of padding for both engines:

| Engine | WER, Piper | Exact, Piper | WER, Google TTS | Exact, Google TTS | Latency, median (p90) |
|---|---|---|---|---|---|
| Moonshine Tiny (bundled) | 5.5 % | 36/42 | 6.0 % | 36/42 | 144–160 ms (184–204) |
| Moonshine Base (download) | 3.3 % | 38/42 | 3.8 % | 37/42 | 204–221 ms (281–287) |
| **Android on-device, as the app uses it** | **2.2 %** | **38/42** | **3.3 %** | **37/42** | 285–296 ms (331–344) |
| Android, without biasing phrases | 2.2 % | 38/42 | 3.3 % | 37/42 | 286–293 ms (317–329) |
| Android, streamed in real time | 2.2 % | 38/42 | 4.4 % | 37/42 | 33–76 ms after the last audio (54–132) |
| Android, before the 0.5 s padding | 6.6 % | 32/42 | 2.2 % | 38/42 | 230 ms |

Model loading is 1.4 s for Tiny and 2.3 s for Base. The first Android request of a run took 270–470 ms, because the service starts its model then.

- WER is the word error rate over all words, after normalising case, punctuation and numerals ("10" = "ten").
- Exact counts commands recognised word for word.
- Latency runs from the end of the audio to the final text. For Moonshine and for Android as the app uses it, this is the whole call. For "Android, streamed" the audio was written at real-time pace, as it would be if fed live during listening, and latency is measured from the last byte.

**Synthetic speech is optimistic.** It is clean, evenly paced and close-miked. A person across the room with the TV on will do worse with every engine. Only the comparison between engines is meaningful here. The owner's real failure ("opening Netflix" heard as "up Netflix") came from a real voice. On these recordings all three engines got "Opening Netflix" right, so the test does not reproduce it.

### Remaining mistakes

- **Android** drops "percent" after a number: "Dim the bedroom to twenty percent" became "Dim the bedroom to 20" with both voices, and that accounts for two of its misses. It also clipped a first consonant now and then ("Add milk" became "Bad milk", "All lights" became "Ball lights", "Switch" became "Which").
- **Moonshine Tiny** stumbles on names and short words: "crunch roll", "post-it timer", "Pass the T. V.", and an empty result for "Start relax" and "Mute the TV".
- **Moonshine Base** is close to Android: "cruncher roll", "Pitch on the dining pendant", "Newth the tv".

## Decision

Android on-device is the default (`SpeechEngine.DEFAULT`), and it is used whenever its language pack is installed. Reasons:

1. **Fewer misheard words than both Moonshine models.** The gap to Tiny, which every install has, is large. Base is closer, but it is an optional 250 MB download.
2. **Equal or better on exact commands.** Two of Android's misses are only the dropped "percent".
3. **No model in our process.** Moonshine Tiny or Base holds 100–250 MB in this app, on a tablet that already swaps when the language model is loaded. With Android in use, Moonshine is loaded only for a fallback.
4. **The cost is about 80 ms more latency than Moonshine Base per request, and about 140 ms more than Tiny.** That is small next to the rest of a request.

Where Android's recogniser is missing, the language is not offered, or its pack is not installed, Moonshine is used automatically. Settings → Voice → Speech says which applies.

### Next steps

- **Real voices.** Record a few household voices across the room and repeat the comparison. This is the measurement that matters.
- **Streaming.** Feed Android while the person is still speaking, by opening the session at the wake phrase and writing each 100 ms chunk. The measured latency after the end of speech then falls to under 100 ms, against about 300 ms today. It needs the wake-phrase removal and the "only the wake phrase" case reworked for a stream.
- **Moonshine Tiny against Base.** Base mishears about 40 % fewer words than Tiny for about 60 ms more per request. This is worth knowing for tablets without Android's recogniser.

## Voice licences

The answering voice is a Piper voice made on the tablet (`ModelCatalog.naturalVoices`). Licences were checked on 27 November 2026 against the `MODEL_CARD` in each pinned sherpa-onnx archive and against the official cards on Hugging Face (`rhasspy/piper-voices`, at revision `b4e358ffcb` of 30 October 2026, which matches the archives).

| Voice | Ships how | Recordings and licence | Trained from |
|---|---|---|---|
| **Cori** (en_GB, female) | **in the APK, the default** | Cori Samuel's LibriVox readings, **public domain** | scratch (Bryce Beattie) |
| Norman (en_US, male) | optional download | LibriVox readings, **public domain** | scratch (Bryce Beattie) |
| Alba (en_GB, Scottish, female) | optional download | CSTR Edinburgh, **CC BY 4.0** | **Lessac** |
| Northern English (en_GB, male) | optional download | OpenSLR 83, **CC BY-SA 4.0** | **Lessac** |
| ~~Lessac~~ (en_US, female) | removed | Blizzard 2013 Lessac data, **research use only** (no commercial use, no sub-licensing) | scratch |

- **Lessac is no longer shipped or offered.** It was the bundled voice until 27 November 2026. A tablet on it, whether through the old "Natural voice" switch or because Lessac was chosen in the list, now speaks with Cori, and the 78 MB Lessac folder is deleted at start (`ModelCatalog.retiredFiles`). A voice chosen in the list stays chosen.
- **Alba and Northern English** stay as optional downloads. Their recordings are openly licensed, but the models were fine-tuned from Lessac's weights, so they carry the research-only question with them. Settings → Voice → Speech says so on their rows and in a note under the list: fine on this tablet, not to be passed on. Upstream retrained both in November 2026 from clean bases (Alba from Hi-Fi TTS reader 92, Northern English from the CC0 "rdh" voice). Once sherpa-onnx publishes conversions of those, switch to them and drop the note.
- **Why Cori, not Norman.** Both are public domain. Norman is American English, not British. Cori is the default because the household and the tablet use British English (the tablet is set to English (UK), and the replies say "mum" and "cancelled"). It is also female like Lessac, so the change is smaller for the household, and its higher voice carries better over an extractor fan on a small speaker. Measured on the Mac with the app's Moonshine Tiny as the listener (16 typical replies, fan-like noise): Cori's word error rate was 26 % clean and 50 % at 5 dB, against 13 % and 30 % for Norman. A control with the same macOS voices in UK and US accents showed that this American-trained recogniser adds 6–30 points for a British accent, though (Flo 25 % against 19 %, Eddy 33 % against 16 % clean). The machine score therefore cannot separate Cori's quality from its accent. Listen with **Hear it**; Norman is one tap away.
- **The speech check (`speechcheck`) speaks with the bundled voice**, as a stand-in for a person. With Cori, Moonshine Tiny often returns nothing for short phrases ("Pause.", "Movie night."). It does the same with Norman. In three runs on the Mac, commands came through 15, 16 and 18 of 24 times and the same-breath cases 9 of 12 each time, against 24 and 10 with Lessac. The check's bars are now 12 of 24 and 8 of 12: still far above what a broken model or setting scores. This concerns the recogniser hearing a synthetic voice, not how people hear Cori.
- **Loudness.** Cori comes out quieter than Lessac did (peaks of 0.15–0.35 against 0.7, so 6 dB or more). Natural speech is now scaled to one peak level before it is played (`levelled`, at most four times louder).
- **Upstream has moved on.** In November 2026 the Hugging Face card for `en_GB/cori/medium` changed to a retrained model (NVIDIA Hi-Fi TTS recordings, CC BY 4.0, needs Piper 1.5). The app keeps the earlier public-domain model, pinned by SHA-256 in `ModelCatalog` and `app/build.gradle.kts`. Read the archive's own `MODEL_CARD` (now shipped with the voice) before changing either.

## Robustness for a Spanish speaker speaking English (27 November 2026)

On the tablet the owner's "play" came out as "Blake", one "Pause the TV" as "A TV" (the first word lost, in a follow-up window), 3 of about 10 requests got Android's error 7 (no match) and went to Moonshine, and after an `adb install` with the tablet locked the wake word stayed deaf until someone opened the app. Four changes answer these. None of them adds a word list or a "blake → play" table: what a sentence means is still decided by the models. On-tablet checks for all four are in [TESTING.md](TESTING.md#speech-robustness).

### Alternatives: the command model chooses among what Android heard

`AndroidSpeech` asks for `EXTRA_MAX_RESULTS` = 5 (`Hypotheses.MAX`) and reads `SpeechRecognizer.CONFIDENCE_SCORES` from the same bundle, including the final partial result, which is where Android System Intelligence puts its final text. `Alternatives.from` keeps them best first, drops blank ones and repeats that differ only in capitals or punctuation, and treats -1 or a missing score as no score. Moonshine (sherpa-onnx) decodes greedily and offers no alternatives, so it gives one.

`VoiceController` removes the wake phrase from every alternative (`Alternatives.requests`) and asks `Assistant.choose` (assistant module) which one to act on. Each alternative is read by the BERT command model and planned against the home and the conversation exactly as the request would be (`CommandPlanner`), without acting. That gives one of four kinds: **act** (a confident command the assistant would carry out at once, or an owner's routine phrase), **ask** (a question back), **decline** (the model's "nothing": talk not meant for the tablet), or **model** (the command model cannot place it, so it would go to FunctionGemma). The rules are in `Hypotheses`:

1. The top hypothesis stands if it is *act*, *ask* or *decline*. A clear non-command is never swapped for a command: "she turned off the lights" (overheard) stays as it is even with "turn off the lights" among the alternatives, and "turn on the lamp" with two lamps asks which rather than guessing from an alternative.
2. The top stands if the recogniser scored it 0.9 or more.
3. Otherwise an alternative wins only if it is *act* with the command model's confidence at least 0.95 (above the table's 0.88), and, where the recogniser gave scores, at least half the top's score. Among several, the higher recogniser score × model confidence wins, and the earlier one wins a tie. Without scores, only the first three hypotheses count.
4. **In a follow-up window** (no wake phrase, so the words may not be meant for the tablet) an alternative is taken only when the recogniser scored both it and the top, never on rank alone.

The shipped command model reads "Blake" as `other` (0.999, so it would go to FunctionGemma) and "play" as `tv_play` (0.996), so "Blake, play, …" becomes "play". It reads "A TV" as `tv_on` at 0.667 (below the threshold, so *model*) and "Pause the TV" as `tv_pause` at 0.990. `ChooseHypothesisTest` checks these with the real model, and checks that choosing changes nothing in the home. Only the chosen text goes on to `Assistant.handle` and FunctionGemma, and it is what "You said" shows. A light the home does not have ("turn on the garage lights") is not *act*, however sure the reading, because the planner would ask about it.

**Latency.** The top's reading is kept (`RecentReadings`, 8 entries) and reused when the request is handled, so a top that is understood (the usual case) costs nothing extra. When the top is *model*, the other alternatives are read side by side on the compute dispatcher. On the Mac (JVM, with other training jobs running, load average about 45) choosing among five hypotheses none of which is a command took a median of 46 ms (worst 97 ms). A single reading of a short sentence takes 10–30 ms there. The tablet logs `Voice: Chose alternative k of n in N ms` for every request with more than one alternative (positions and time only); TESTING.md says how to read it.

**What could go wrong.** An alternative is chosen only when the top would have gone to the language model anyway. The new failure is therefore a *model* top that was really meant ("Blake" said to a person called Blake) turning into a command after the wake phrase. A playing TV is muted while the tablet listens, refusals and questions back are never overridden, and follow-up windows need the recogniser's own scores. The "what it heard" list (below) shows every choice, so false swaps can be counted in real use.

**Error 7.** `AndroidSpeech` now logs `Recognition error N after M partial results` (counts only) when the service fails without a final text. The on-tablet check can then tell whether "no match" comes after partial text (the service giving up at the end) or with none at all (the audio not reaching it, or too quiet). The "what it heard" list records "Moonshine (Android: no match, error 7)" for those requests.

### No lost first word in a follow-up window

Before this change, once an answer had been said the app waited `FollowUp.ECHO_MS` (300 ms). Then the microphone loop noticed (up to 40 ms later), and then `AudioRecord.startRecording()` started capturing, after its own start-up delay (typically 50–200 ms with the echo canceller). Anything said in all of that time was lost. With "Pause the TV" started 300–400 ms after the answer, "pau" went and "-se the TV" came out as "A TV".

Now the microphone starts recording as soon as the answer has been said (still never while the tablet talks), and `PreRoll` keeps that audio. The follow-up window opens once audio from `ECHO_MS` after the end of the answer has arrived, and it starts with everything captured since that fence, up to 0.8 s. The start-up delay and a late window no longer cut anything. Only the first 300 ms after the tablet stops is ignored, as before.

**Why the tablet's own voice is not fed in.** Recording starts only after `Speaker.speak` has returned. The natural voice returns when the track's play head has reached the end, and the tablet's text-to-speech when it reports the utterance done. So the recording holds nothing from while the tablet talked. The first 300 ms after that are dropped, which covers the output delay and the room's echo, as `ECHO_MS` always did. The echo canceller (VOICE_COMMUNICATION and `AcousticEchoCanceler`) works on what is left.

Which samples are past the fence is worked out from when each read returned. A sample was captured no later than the read that returned it, and the most prompt read gives the tightest bound. A read that came back late (the loop stalled, or audio waited in the buffer) therefore never makes older audio look newer. `PreRollTest` checks this with synthetic microphone audio whose sample values are their capture times. Nothing from before the fence comes out, with prompt or with late reads. The start of speech that began before the window opened does come out. The utterance cut from the window never reaches behind the fence. The wake-phrase case needed nothing new: the wake detector's ring buffer already seeds listening with audio from just before the wake phrase (`WakeSeed`).

To check the margin on the tablet, the app logs the loudness the microphone heard between the end of each answer and its window: `Follow-up window: N ms of pre-roll; levels after the answer (rms x1000 per 100 ms): …`. If those levels are down at the room's quiet level by the second value, `ECHO_MS` could be shortened later. That needs this measurement first.

Not covered: speech that starts while the tablet is still talking. That would need the microphone open over the tablet's voice (barge-in), which this app does not do.

### Voice comes back by itself

What Android allows (Android 14–16):

- **Starting a foreground service from the background** has been restricted since Android 12. A `BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED` or `MY_PACKAGE_REPLACED` broadcast is one of the exemptions, so the service itself may start.
- **The microphone is a while-in-use permission.** A foreground service started while the app is in the background does not get it, unless the service was started by a system component, from a notification or widget the user touched, by a `PendingIntent` from a visible app, by a device owner, by the app that provides the `VoiceInteractionService` (the default digital assistant), or by an app holding the privileged `START_ACTIVITIES_FROM_BACKGROUND`. Since Android 14 a service of type `microphone` started without it is refused (`startForeground` throws). Android 15 lists `microphone` among the types a `BOOT_COMPLETED` receiver may not start, restricted since 14. A sticky restart by the system is not an exemption either. So none of a boot, an update or a restarted process can start the wake word directly.
- **Opening an activity from the background** is blocked too, but the **default home app** (`ROLE_HOME`) is exempt. That is not documented as a while-in-use exemption, so being the home app does not let the service take the microphone from the background. It does let the app put its dashboard in front, and an app in front may start the service.

What the app does (`VoiceRestart`, `VoiceRecovery`):

1. Whatever starts the process (an update, a reboot, an alarm, Android restarting it), `App.onCreate` asks 3 s later, and `BootReceiver` asks at once on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`. If voice is switched on, the microphone is allowed and `VoiceService` is not running, the service is started (one try per 10 s).
2. If Android refuses (the start throws, or `startForeground` does), the app is the tablet's home app, and the tablet is not in use (the screen is off, or the lock screen is showing), it brings the dashboard forward over the lock screen with the screen switched on (`ScreenWake.wake`, as the wake phrase does). The dashboard's `onStart` then starts the service in front. The screen goes off again after the usual timeout. This happens at most once a minute.
3. Otherwise it posts a notification: "The wake phrase is not being listened for. Tap to open the assistant…". That covers a tablet where the app is not the home app, a second refusal within the minute, and a tablet in use (screen on and unlocked: someone may be in another app, which is also when Android is likeliest to have restarted this one for memory, and they are not pulled out of it). The notification goes when the service starts. If the dashboard itself was in front, Android recreates it and it starts voice on its own.

So after an update or a restart the screen comes on by itself for one screen timeout. The way that needs no screen is to make the app the tablet's digital assistant: see the next section. The JVM tests (`VoiceRestartTest`) cover the decisions, and check in Robolectric that the receiver, the process start and a refusal each do the right thing. Android's own refusal can only be seen on the tablet.

### The tablet's assistant (ROLE_ASSISTANT)

Until 27 November 2026 Amazon's Alexa (`com.amazon.tablet.voiceassistant`) held Android's assistant role in user 10 and ran its own hotword detector on the microphone. The owner has disabled it there, so the role has no holder. The app can now take the role. What follows was read from the Android 16 sources (`android16-release`) and the developer documentation. The `android14-release` sources agree on the points that matter: the binding flags, the `CAPTURE_AUDIO_HOTWORD` condition, `requestable="false"` and the binding's start token.

**What qualifies an app.** The role is decided by `AssistantRoleBehavior` in the PermissionController module ([source](https://android.googlesource.com/platform/packages/modules/Permission/+/refs/heads/android16-release/PermissionController/role-controller/java/com/android/role/controller/behavior/AssistantRoleBehavior.java)). A package qualifies with either of:

- a `VoiceInteractionService` protected by `BIND_VOICE_INTERACTION` whose `android.voice_interaction` metadata names a `sessionService` and a `recognitionService` and sets `supportsAssist="true"`; not offered on a low-RAM device; or
- an exported activity answering `ACTION_ASSIST` (with the default category).

When the holder changes, `VoiceInteractionManagerService` writes the secure settings `assistant` and `voice_interaction_service`. With a qualifying service it **binds that service and keeps it bound** for the user in front ([VoiceInteractionManagerServiceImpl](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/voiceinteraction/java/com/android/server/voiceinteraction/VoiceInteractionManagerServiceImpl.java)). With only an activity, nothing is bound and the activity is all there is. The service is enabled only where the device declares `android.software.voice_recognizers` (`shouldEnableService`). The `recognitionService` attribute is ignored from Android 12 on, but it must still be set ([attrs.xml](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/res/res/values/attrs.xml)).

**What each brings:**

| | `ACTION_ASSIST` activity only | `VoiceInteractionService` |
|---|---|---|
| Assist gesture (press and hold Home, or the corner swipe) | SystemUI starts the activity (`AssistManager.startAssistActivity`) | SystemUI asks the service to show a session (`showSessionForActiveService`, `SHOW_SOURCE_ASSIST_GESTURE`) |
| Lock screen | the activity starts like any other; ours shows over the lock screen | the session window shows over the lock screen; with `supportsLaunchVoiceAssistFromKeyguard` the lock screen's assist button calls `onLaunchVoiceAssistFromKeyguard` |
| Microphone service from the background | nothing | allowed while bound (below) |
| Microphone priority | none | none (below) |
| The app kept alive | nothing | bound with `BIND_FOREGROUND_SERVICE`: the process is not killed while the binding lasts |

**Starting the microphone service from the background.** The documentation's list of [while-in-use exemptions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start#wiu-restrictions-exemptions) includes "The service starts by an app which provides the `VoiceInteractionService`". In the code this works through the binding. The system binds the service with `BIND_AUTO_CREATE | BIND_FOREGROUND_SERVICE | BIND_INCLUDE_CAPABILITIES | BIND_ALLOW_BACKGROUND_ACTIVITY_STARTS`. The last flag gives the app's process a background-start token ([ServiceRecord](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/am/ServiceRecord.java): `ALLOW_BAL`, which allows activity starts and foreground-service starts). `ActiveServices.shouldAllowFgsWhileInUsePermissionLocked` then grants while-in-use (`REASON_ACTIVITY_STARTER`, through `areBackgroundFgsStartsAllowed`), so `startForeground(…, MICROPHONE)` is not refused. `BIND_INCLUDE_CAPABILITIES` from system_server also passes its foreground-microphone capability to the process ([OomAdjuster](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/am/OomAdjuster.java)). Being the assistant is therefore the clean path that `VoiceRestart` lacked: no screen, no notice.

The binding happens:

- after a reboot once the user is unlocked (`onUserUnlocking`), the same moment `BOOT_COMPLETED` arrives;
- after an update of the app (the package monitor restarts the connection);
- when the role is given;
- only for the user in front. On this tablet that means user 10 must be the current user, as for everything else after a reboot.

**Microphone priority: none.** Android's capture policy ([AudioPolicyService::updateUidStates_l](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/android16-release/services/audiopolicy/service/AudioPolicyService.cpp), [Sharing audio input](https://developer.android.com/media/platform/sharing-audio-input)) has special rules for "the assistant". The assistant may capture in the background with `VOICE_RECOGNITION` or `HOTWORD`, and while it is on top it silences other apps. But `AudioService.updateAssistantUIdLocked` counts the role holder as the assistant only if it also holds `CAPTURE_AUDIO_HOTWORD`, which is privileged ([AudioService](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/audio/AudioService.java)). The `HOTWORD` source needs the same permission. Android's own hotword machinery for assistants (`createHotwordDetector`, `createAlwaysOnHotwordDetector`, `HotwordDetectionService`) is a system API behind `MANAGE_HOTWORD_DETECTION`. An installed app gets none of these. So the role gives the app no priority on the microphone. What it does is take the role from Alexa, which is privileged: its rules (silencing others while it is on top, and its own hotword capture) stop applying.

Our capture stays as it was: one `AudioRecord` in `VoiceService`, source `VOICE_COMMUNICATION`, which is privacy-sensitive by default (`AUDIO_FLAG_CAPTURE_PRIVATE`). Between two ordinary apps, a privacy-sensitive capture wins over one that is not, and between two privacy-sensitive captures the latest one started wins.

**Asking for the role.** `roles.xml` marks the assistant role `requestable="false"`, so `RoleManager.createRequestRoleIntent(ROLE_ASSISTANT)` comes straight back unanswered (`RequestRoleActivity`: "Role is not requestable"). The role's own settings page is `Settings.ACTION_VOICE_INPUT_SETTINGS` (`AssistantRoleUiBehavior`), Android's "Digital assistant app" page. Holding the role also grants the role's permissions (among them the `SYSTEM_ALERT_WINDOW` app-op), which the app does not use.

**What the app does:**

- **Declarations.** `AssistantService` (`VoiceInteractionService`), `AssistSessionService` and `AssistSession`, a stub `AssistRecognitionService` (not exported, never offered to other apps as a recogniser), and `res/xml/voice_interaction.xml` with `supportsAssist` and `supportsLaunchVoiceAssistFromKeyguard`. The settings activity is the dashboard. The dashboard (`MainActivity`) also answers `ACTION_ASSIST`, so builds that do not bind the service still get the gesture.
- **The gesture.** The session draws nothing. It brings the dashboard forward (over the lock screen if locked, screen on) with `AssistEntry.ACTION_LISTEN`, and hides. In front, the dashboard starts listening as if the microphone had been tapped (`VoiceController.listenNow`); with voice switched off it only shows. The service disables the screen-content and screenshot context (`setDisabledShowContext`), so the app never receives what another app was showing.
- **One microphone owner.** `AssistantService` never records. When Android binds it (`onReady`), it calls `VoiceRestart.assistantReady()`, which starts `VoiceService` (a start is tried even right after a refused one, because the binding is what was missing). A refusal while the app holds the role but the service is not bound yet (a boot or update broadcast came first) waits 20 s for the binding (`VoiceRecovery.Step.WAIT_FOR_ASSISTANT`) instead of lighting the screen. A second refusal during the wait joins it: the sticky restart and the process start often both refuse. If the binding does not come, or a start is refused even while bound, it falls back to the dashboard or the notice as before.
- **Wizard and Settings.** The home-screen step offers "Make this the tablet's assistant", and so does Settings → Tablet & privacy → Assistant. Each asks for the role, then opens Android's "Digital assistant app" page, then Default apps, then Settings. The row says whether the app holds the role. It warns, in Settings → Overview and in the wizard's last step, when another app holds it ("Alexa is the tablet's assistant. It listens for its own wake word and competes with this app for the microphone…") or when another app is capturing with the `HOTWORD` source right now. `AudioManager.getActiveRecordingConfigurations` hides whose recording it is from an ordinary app, but keeps the source, and this app never uses `HOTWORD`. A hotword detector that runs on a DSP (sound trigger) shows only while it hands audio over. The other holder's name comes from the `assistant` secure setting, which apps may read, and its label is visible through the manifest's `<queries>` for `VoiceInteractionService` and `ACTION_ASSIST`. The warning is never on Home: the household may keep another assistant on purpose.

Tests: `AssistantRoleTest` (the status in each case, the request order, the manifest against `AssistantRoleBehavior`'s checks, the dashboard answering `ACTION_ASSIST`, what the gesture opens), `VoiceRestartTest` (waiting for the binding, the binding's start). On-tablet steps: [TESTING.md](TESTING.md#the-tablets-assistant).

### What it heard (opt-in)

Settings → Voice → **Keep a list of what I heard (on this tablet only)**, off by default. While it is on, every spoken request is kept with:

- its time, and whether it was a follow-up;
- the recogniser's alternatives and scores, with the wake phrase removed, and which one was acted on;
- which recogniser answered, and Android's error when Moonshine had to;
- what was done: the command model or the language model, the outcome and the tools, never the answer.

The last 50 are kept in `no_backup/heard/heard.json`. Settings → Voice → What I heard shows them, newest first, with **Clear the list**. Switching the setting off deletes the list.

The list never reaches the log (only positions, counts and times are logged). It is in Android's no-backup folder, and the app's backup rules exclude everything anyway. The ordinary "Share diagnostics" report says only whether the list is on and how many requests it holds. **Share diagnostics with this list**, on the list's own page, adds it to the report unmasked, because the person sharing chose to.
