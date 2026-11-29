# Speech: hearing requests and speaking answers

How the tablet turns a spoken request into text, what keeps the voice loop working on a real tablet, how a person
can interrupt it, and the voices it speaks with. The wake word has its own page, [WAKE-WORD.md](WAKE-WORD.md). In
short:

- **Recognition:** Android's on-device recogniser by default, fed our own audio; Moonshine (bundled Tiny, optional
  Base) when Android's is missing or fails. Whisper, Parakeet and a zipformer with the home's names as hotwords can be
  chosen instead of Moonshine ([More recognisers, measured](#more-recognisers-measured)). No audio leaves the tablet
  either way.
- **Robustness:** the command model chooses among Android's alternatives, the first word of a follow-up is kept, the
  voice restarts by itself, and the app can be the tablet's digital assistant.
- **Interrupting:** while it talks, a voice, the wake phrase or a tap stops it and starts listening (on by default).
- **Voices:** Piper voices made on the tablet, with Cori (public domain) bundled; Lessac is gone for licence reasons.
  While voice is on, the chosen natural voice is loaded in the background, at low priority, 3 s after start or after
  a new choice (`Speaker.preload`), so the first answer does not wait the 2.8 s Cori takes to load. It holds the one
  voice model (about 60–80 MB) until voice is turned off or a tablet voice is chosen; a tablet voice only starts
  Android's engine early.

---

## Recognition: Android on-device, or Moonshine

The wake phrase (sherpa-onnx keyword spotter) and voice detection (Silero) are always ours: they decide when a
request starts and ends. Only the step that turns the request into text can be switched, in Settings → Voice →
Speech:

- **Android on-device (the default where available).** `AndroidSpeech` uses
  `SpeechRecognizer.createOnDeviceSpeechRecognizer`. It never uses `createSpeechRecognizer`, which binds to whichever
  service the tablet names and may send audio to a server; `EXTRA_PREFER_OFFLINE` is only a hint. On the Fire tablet
  the on-device service is Android System Intelligence (`com.google.android.as`, running Google's SODA models). Its
  language pack is downloaded once by Android, from Google, with no audio involved.
- **Moonshine (open source).** The bundled Tiny model, or Base once downloaded (`Transcriber`).

**Microphone hand-over.** Android never opens the microphone. After our voice detection has cut out the request, the
same audio Moonshine would get is written into a pipe and handed over with `EXTRA_AUDIO_SOURCE` (16 kHz, mono,
16-bit); closing the pipe ends the audio (the tablet logs
`AiAiSpeechRecognition: Create input stream from external audio PFD`). Our wake-word `AudioRecord` stays open, so
nothing said before the wake phrase is lost. If Android fails (an error, no match, or no answer within 6 s,
`AndroidSpeech.RESULT_TIMEOUT_MS`), Moonshine recognises the same audio, after one load of 1.4 s (Tiny) or 2.3 s
(Base): Moonshine is not kept in memory while Android is in use.

**Behaviour found on the tablet**, and handled in `AndroidSpeech`:

- **The final text arrives as a partial result** marked `final_result`, then `onResults` comes with an empty bundle.
  The app keeps that last partial result.
- **The last word is dropped without trailing silence** ("make the kitchen brighter" came back as "make the
  kitchen"). 0.5 s of silence either side fixed it, the same padding Moonshine gets: exact matches went from 32 to
  38 of 42.
- **The language pack follows the tablet's language.** The tablet is set to English (UK): `checkRecognitionSupport`
  reports en-GB installed and en-US needing a download, so the app asks for the tablet's own English
  (`SpeechEngine.language`; the language pack's tag, I18N-PLAN.md). When the pack is missing, Settings → Voice →
  Speech shows a Download button (`triggerModelDownload`), and Moonshine is used until it is ready.
- **Biasing had no measurable effect.** `EXTRA_BIASING_STRINGS` carries the home's names, command words and the
  catalog's TV apps, at most 100 phrases (`SpeechHints.MAX_HINTS`). Results with and without them were identical on
  every recording, at the same latency, so the list is kept: it may help real voices and costs nothing measurable.

### Measurement

`SpeechBenchmark` (androidTest, run with `am instrument --user 10`; commands in [TESTING.md](TESTING.md)) speaks 42
commands for the sample home (TV apps, lights, rooms, groups, scenes, timers, alarms, lists, and the owner's "Opening
Netflix") in two voices, the app's Piper voice and the tablet's Google text-to-speech, saved once as 16 kHz WAV files
that every engine then receives. Recognised text goes into the report only.

Fire tablet (MT8189, Android 16), 25 November 2026, en-GB, 0.5 s of padding for both engines:

| Engine | WER, Piper | Exact, Piper | WER, Google TTS | Exact, Google TTS | Latency, median (p90) |
|---|---|---|---|---|---|
| Moonshine Tiny (bundled) | 5.5 % | 36/42 | 6.0 % | 36/42 | 144–160 ms (184–204) |
| Moonshine Base (download) | 3.3 % | 38/42 | 3.8 % | 37/42 | 204–221 ms (281–287) |
| **Android on-device, as the app uses it** | **2.2 %** | **38/42** | **3.3 %** | **37/42** | 285–296 ms (331–344) |
| Android, without biasing phrases | 2.2 % | 38/42 | 3.3 % | 37/42 | 286–293 ms (317–329) |
| Android, streamed in real time | 2.2 % | 38/42 | 4.4 % | 37/42 | 33–76 ms after the last audio (54–132) |
| Android, before the 0.5 s padding | 6.6 % | 32/42 | 2.2 % | 38/42 | 230 ms |

- WER is the word error rate after normalising case, punctuation and numerals ("10" = "ten"); exact counts commands
  recognised word for word.
- Latency runs from the end of the audio to the final text. "Streamed" wrote the audio at real-time pace and measures
  from the last byte. The first Android request of a run took 270–470 ms, while the service started its model.
- **Synthetic speech is optimistic**: clean, evenly paced, close-miked. Only the comparison between engines means
  anything. The owner's real failure ("opening Netflix" heard as "up Netflix") came from a real voice; all three
  engines got it right here.

Remaining mistakes: Android drops "percent" after a number ("Dim the bedroom to 20", two of its misses) and now and
then clips a first consonant ("Add milk" as "Bad milk"); Moonshine Tiny stumbles on names and short words
("crunch roll", empty for "Mute the TV"); Moonshine Base is close to Android.

### Decision

Android on-device is the default (`SpeechEngine.DEFAULT`), used whenever its language pack is installed:

1. **Fewer misheard words than both Moonshine models**, by far against Tiny, which every install has. Base is closer
   but an optional 250 MB download.
2. **Equal or better on exact commands.** Two of Android's misses are only the dropped "percent".
3. **No model in our process.** Moonshine holds 100–250 MB, on a tablet that already swaps when the language model
   is loaded.
4. **The cost is about 80 ms more per request than Moonshine Base, and about 140 ms more than Tiny**: small next to
   the rest of a request.

Where Android's recogniser is missing, does not offer the language, or has no pack installed, Moonshine is used
automatically, and Settings → Voice → Speech says which applies.

**Next steps:** record a few household voices across the room and repeat the comparison (the measurement that
matters); stream audio to Android while the person is still speaking, which would cut the wait after speech from
about 300 ms to under 100 ms but needs the wake-phrase removal reworked for a stream.

### More recognisers, measured

The owner asked to try Whisper and the other models (28 November 2026). Six more offline recognisers can now be
chosen in **Settings → Voice → Speech → Other recognisers (advanced)**, each an optional download from k2-fsa's
`asr-models` release, pinned by SHA-256 in `ModelCatalog`, with only its int8 graphs unpacked (`ModelSpec.keep`). The
one chosen recognises when "open source" is chosen above it, and whenever Android's recogniser fails; **Automatic**
(Moonshine Base once downloaded, else Tiny) stays the default, and Android on-device stays the default engine.

| Recogniser | Download / unpacked | Licence |
|---|---|---|
| Whisper tiny.en, base.en, small.en | 118 / 104, 209 / 161, 636 / 375 MB | MIT (OpenAI) |
| Whisper distil-small.en | 454 / 299 MB | MIT (Hugging Face distil-whisper) |
| Parakeet TDT 0.6B v2 | 482 / 661 MB | CC BY 4.0, attribution to NVIDIA |
| Zipformer, GigaSpeech (icefall 2023-12-12), with hotwords | 310 / 74 MB | Apache-2.0 |

Parakeet TDT 0.6B **v3** (25 languages, Spanish among them; `sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2`,
487,211,443 bytes, SHA-256 `1495e91b…14b0f9` per GitHub) is the same size and layout, for a Spanish pack later; it was
not downloaded.

**How each runs** (`Transcriber`, `RecogniserFamily`):

- **Whisper.** sherpa-onnx drops Whisper's 30 s window and gives the encoder the request plus `tail_paddings`
  frames of silence (Kotlin default 1,000, i.e. 10 s; sherpa-onnx recommends 50 for English). On short commands that
  matters more than anything else: tiny.en and base.en repeated the command ("Open Netflix Open Netflix Open …")
  unless given the full window. Each model now has its own (`OfflineRecogniser.whisperTail`): tiny.en and base.en
  3,000 (the full 30 s), small.en 50, distil-small.en 1,000. Whisper's tags for what is not speech ("[ Silence ]",
  "(static)", "* * *", a lone "[") are removed (`WhisperText`), so they become "nothing heard".
- **Zipformer.** Modified beam search (4 paths) with the home's names as hotwords (`Hotwords`: rooms, groups,
  scenes, routines, TV apps, lists and lights from `SpeechHints`, without its command words; upper case; at most 100;
  score 1.5), passed per request so a renamed room counts at once. The archive has no `bpe.vocab`, which hotwords
  need; the app writes it from `bpe.model` on first use (the same tokens as the wake model). It gets 150 ms of silence
  either side instead of 500: with 500 it filled the silence with podcast words ("I will turn off the hallway",
  "Good night said").
- **Parakeet** (NeMo transducer) and Moonshine as they come.

**Measured** on the Fire tablet (MT8189, 8 cores, 7.4 GB), 28 November 2026, with `SpeechBenchmark` as above: the same
42 commands in the same two voices, the talker unloaded in the test process, one engine per run in a fresh process,
4 threads. Latency: median (p90) over both voices. Memory: the app's RSS after loading, over the settled process
before it, and the peak while decoding. CPU: the real-time factor (decoding time ÷ speech) and the process's CPU
time ÷ wall time (onnxruntime's threads spin while they wait, so this counts more than 4 cores). Non-speech: seven
clips with no speech (digital silence, room noise at −60 to −35 dBFS, a clatter, a 100 Hz hum), counted as made up
when any word came back.

| Engine | WER, Piper | Exact | WER, Google TTS | Exact | Latency, median (p90) | Load | Memory: after load / peak | RTF, cores | Non-speech made up |
|---|---|---|---|---|---|---|---|---|---|
| **Android on-device (default)** | **2.2 %** | **38/42** | **3.3 %** | **37/42** | 304–313 ms (338–351) | — | in Android's process | — | — |
| Moonshine Tiny (bundled) | 5.5 % | 36/42 | 6.0 % | 36/42 | 137–139 ms (162–181) | 1.7 s | +127 / +143 MB | 0.09, 6.8 | 0 of 7 |
| Moonshine Base | 3.3 % | 38/42 | 3.8 % | 37/42 | 184–185 ms (239–252) | 2.1 s | +257 / +274 MB | 0.13, 6.0 | 0 of 7 |
| **Parakeet TDT 0.6B v2** | **1.1 %** | **40/42** | **2.7 %** | **39/42** | 362–386 ms (466–484) | **6.1 s** | **+682 / +723 MB** | 0.26, 5.1 | 0 of 7 |
| Zipformer + hotwords (150 ms) | 3.3 % | 37/42 | **0.5 %** | **41/42** | **119–136 ms** (174–189) | 2.3 s | +123 / +158 MB | 0.09, 6.7 | **7 of 7** ("Um", "Oh", "You know") |
| Zipformer, no hotwords (150 ms) | 3.8 % | 36/42 | 2.7 % | 39/42 | 138–153 ms (175–227) | 2.4 s (once 7.3) | +121 / +167 MB | 0.11, 6.2 | 7 of 7 |
| Whisper tiny.en (30 s window) | 1.1 % | 40/42 | 3.3 % | 37/42 | 760–766 ms (846–852) | 1.2 s | +127 / +438 MB | 0.53, 4.3 | 0 of 7 |
| Whisper base.en (30 s window) | 1.1 % | 40/42 | 4.9 % | 36/42 | 1,512–1,516 ms (1,613) | 1.8 s | +171 / +642 MB | 1.05, 4.2 | 0 of 7 |
| Whisper small.en (tail 50) | 3.3 % | 38/42 | 2.2 % | 39/42 | 761–769 ms (1,010–1,048) | 4.1 s | +390 / +641 MB | 0.56, 4.3 | 0 of 7 |
| Whisper distil-small.en (tail 1,000) | 3.8 % | 38/42 | 3.3 % | 38/42 | 1,366–1,394 ms (1,533–1,570) | 2.4 s | +298 / +517 MB | 0.96, 4.2 | 2 of 7 ("you") |

The settings that lost, for the record:

| Engine, setting | WER, Piper / Google TTS | Exact | Latency, median | Why not |
|---|---|---|---|---|
| Whisper tiny.en, tail 50 / 1,000 | 110.9 / 148.6 %; 20.2 / 34.4 % | 11 + 10; 32 + 30 | 316–344 ms | repeats the command |
| Whisper base.en, tail 50 / 1,000 | 10.4 / 5.5 %; 7.7 / 3.8 % | 36 + 37; 38 + 37 | 305–315; 597–607 ms | repeats now and then ("Set Set Set …") |
| Whisper small.en, tail 1,000 | 3.3 / 2.2 % | 38 + 39 | 1,907–1,927 ms (p90 up to 2,973, max 4,297) | as accurate as tail 50, 2.5 times slower, peak +1.26 GB |
| Whisper distil-small.en, tail 50 | 54.6 / 56.3 % | 17 + 21 | 517–530 ms | repeats the command |
| Zipformer + hotwords, 500 ms / 0 ms | 17.5 / 8.7 %; 6.0 / 1.6 % | 22 + 29; 35 + 40 | 119–163 ms | made-up words in the silence / clipped words |
| Zipformer, no hotwords, 500 ms / 0 ms | 19.1 / 10.4 %; 4.4 / 2.2 % | 21 + 27; 36 + 40 | 150–287 ms | the same |

What the numbers say:

- **Parakeet is the most accurate engine measured**, better than Android on both voices (1.1 % and 2.7 % against
  2.2 % and 3.3 %; 79 of 84 exact against 75), and it makes nothing up from silence or noise. Its misses are
  "crunchy roll", "mom" and "Foot on Disney Plus". The price is memory and loading: about 700 MB in the app's process
  and 6 s to load, at about the same per-request time as Android (60–80 ms more). It is not too heavy for the tablet
  on its own: thermal status stayed 0 (headroom 0.18–0.19) and the run was not killed. The tablet already had about
  0.8 GB in compressed swap from the rest of the system, so beside the talker it would not fit.
- **The zipformer is the fastest and the smallest of the accurate ones** (about 120–140 ms, 74 MB on disk, +120 MB
  loaded, 2.3 s to load) and matches Android on the synthetic voices. But it makes words out of non-speech: "Um",
  "Oh", "You know" for every one of the seven clips. Voice detection stops most silence reaching it; noise that gets
  through would come back as a filler, which the command model would mostly decline, but that is a guess until real
  kitchens are recorded. The hotwords helped a little (−0.5 and −2.2 points of WER) and fixed "Open HBO Max"; they did
  not fix "Crunchyroll".
- **Whisper is accurate only in its own 30 s window, and then slow.** tiny.en at 760 ms matches Parakeet on Piper
  but not on Google's voice; base.en takes 1.5 s; small.en is the best Whisper on both voices at about 770 ms (p90
  about 1 s), with a 4 s load and +640 MB at its peak. distil-small.en needs 1.4 s and wrote "you" for silence. None
  is better than Parakeet on any count, and Whisper's repetition on short audio is a failure that only one setting
  per model hides: the owner's real voice, with pauses and accent, is where it would show again.
- **Nothing was too heavy.** The slowest configuration kept (base.en, 1.5 s) is under 3 s a request; Whisper small.en
  at tail 1,000 reached 4.3 s once and 1.26 GB at its peak, which is why it runs at tail 50.

### Recommendation (pending the owner's voice)

1. **The Moonshine fallback: replace it with the zipformer, if the owner's recordings agree.** As a fallback it is
   loaded only when Android fails (and released again after 5 minutes unused, [MEMORY.md](MEMORY.md) S5), so load
   time and memory matter most: the zipformer loads as fast as Moonshine
   Base (2.3 s against 2.1 s), takes less than half its memory and disk, is faster per request, and on synthetic
   voices is as good as Android. Its made-up fillers on non-speech are the thing to check on real recordings first;
   Moonshine stays Automatic until then.
2. **The default engine: keep Android on-device, and try Parakeet against it on the owner's voice.** Parakeet is the
   only engine that beat Android here, but it is a 482 MB download and about 700 MB resident. If it is chosen it
   should stay loaded (6 s to load is too long to wait for at the wake word), which is affordable only without the
   talker beside it. If the owner's recordings show Android mishearing a Spanish speaker's English more than Parakeet
   (the "Blake" for "play" case), Parakeet as the default with Android as fallback is worth it; otherwise not.
3. **Whisper: not recommended** for this tablet. small.en is the only one worth choosing, and Parakeet is better and
   faster.

**Pending: the owner's own voice.** Synthetic speech flatters every engine. Settings → Tablet & privacy → Advanced →
**Record a speech test** (TESTING.md, "Recording the owner's speech test") records about 30 kitchen commands with the
home's names, and `SpeechBenchmark -e voices owner` runs every engine on them. Until those numbers exist the
recommendation above is provisional, and no default changes.

**Not measured yet** (the tablet was needed back): Whisper distil-small.en and small.en at the full 30 s window
(both would be about 3 s or more a request: base.en already takes 1.5 s there), and the owner's recordings.

---

## Robustness

Changes made after the owner's first days of real use, a Spanish speaker speaking English (27 November 2026): "play"
came out as "Blake", one "Pause the TV" as "A TV" (its first word lost in a follow-up window), 3 of about 10
requests got Android's error 7 (no match), and after an `adb install` with the tablet locked the wake word stayed deaf
until someone opened the app. None of the answers below adds a word list or a "blake → play" table: what a sentence
means is still decided by the models. On-tablet checks: [TESTING.md](TESTING.md#speech-robustness).

### Alternatives: the command model chooses among what Android heard

`AndroidSpeech` asks for `EXTRA_MAX_RESULTS` = 5 (`Hypotheses.MAX`) and reads `CONFIDENCE_SCORES`, including from the
final partial result. `Alternatives.from` keeps them best first, drops blanks and repeats that differ only in
capitals or punctuation, and treats -1 or a missing score as no score. Moonshine decodes greedily and gives one.

`VoiceController` removes the wake phrase from every alternative (`Alternatives.requests`) and asks
`Assistant.choose` which one to act on. Each is read by the command model and planned against the home and the
conversation exactly as a request would be (`CommandPlanner`), without acting, giving one of four kinds: **act** (a
confident command, or an owner's routine phrase), **ask** (a question back), **decline** (the model's "nothing") or
**model** (it would go to FunctionGemma). The rules (`Hypotheses`):

1. The top hypothesis stands if it is *act*, *ask* or *decline*. A clear non-command is never swapped for a command:
   an overheard "she turned off the lights" stays as it is.
2. The top stands if the recogniser scored it 0.9 or more (`RECOGNISER_SURE`).
3. Otherwise an alternative wins only if it is *act* with the command model's confidence at least 0.95
   (`ALTERNATIVE_MIN`, above the table's 0.88) and, where scores exist, at least half the top's score. Among several,
   the higher recogniser score × model confidence wins, the earlier one on a tie. Without scores only the first three
   count.
4. **In a follow-up window** (no wake phrase) an alternative is taken only when the recogniser scored both it and the
   top, never on rank alone.

The shipped command model reads "Blake" as `other` (0.999, *model*) and "play" as `tv_play` (0.996), so "Blake,
play, …" becomes "play"; "A TV" is `tv_on` at 0.667 (*model*) and "Pause the TV" `tv_pause` at 0.990.
`ChooseHypothesisTest` checks these with the real model, and that choosing changes nothing in the home. Only the
chosen text goes on, and it is what "You said" shows.

**Latency.** The top's reading is kept (`RecentReadings`, 8 entries) and reused, so an understood top costs nothing
extra. When the top is *model*, the others are read side by side: on the Mac, choosing among five non-commands took a
median of 46 ms (worst 97 ms). The tablet logs `Voice: Chose alternative k of n in N ms` (positions and time only).

**What could go wrong.** A *model* top that was really meant ("Blake" said to a person called Blake) can turn into a
command after the wake phrase. Refusals and questions back are never overridden, follow-up windows need the
recogniser's own scores, and the "what it heard" list shows every choice, so false swaps can be counted.

**Error 7.** `AndroidSpeech` logs `Recognition error N after M partial results` (counts only), to tell the service
giving up at the end from audio that never reached it. The "what it heard" list records
"Moonshine (Android: no match, error 7)" for those requests.

### No lost first word in a follow-up window

Before, the microphone only started recording `FollowUp.ECHO_MS` (300 ms) after an answer, plus the loop's notice
and `AudioRecord`'s own start-up (50–200 ms with the echo canceller), and anything said meanwhile was lost: "pau-" went
and "-se the TV" came out as "A TV".

Now the microphone starts recording as soon as the answer has been said, and `PreRoll` keeps that audio. The window
opens once audio from `ECHO_MS` after the answer has arrived, and starts with everything captured since that fence,
up to 0.8 s. Only the first 300 ms after the tablet stops is ignored, as before; it covers the output delay and the
room's echo, and recording starts only after `Speaker.speak` has returned, so nothing from while the tablet talked is
in it. Which samples are past the fence is worked out from the most prompt read, so a late read never makes older
audio look newer (`PreRollTest`, with synthetic audio whose samples are their capture times). After a wake phrase,
the wake detector's ring buffer already seeds listening (`WakeSeed`).

The app logs `Follow-up window: N ms of pre-roll; levels after the answer (rms x1000 per 100 ms): …`; if the levels
are at the room's quiet level by the second value, `ECHO_MS` could later be shortened. Speech that starts while the
tablet is still talking is handled by "Interrupting the tablet", below.

### Voice comes back by itself

What Android allows (Android 14–16):

- **A foreground service may start from the background** on `BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED` or
  `MY_PACKAGE_REPLACED`.
- **But the microphone is a while-in-use permission.** A foreground service started from the background does not get
  it, unless started by a system component, from a notification or widget the user touched, by a `PendingIntent`
  from a visible app, or by the app that provides the `VoiceInteractionService` (the digital assistant), among a few
  privileged cases. Since Android 14 a `microphone` service started without it is refused, and Android 15 bars
  `BOOT_COMPLETED` receivers from starting one. A sticky restart is no exemption either.
- **The default home app** (`ROLE_HOME`) may open an activity from the background, and an app in front may start the
  service.

What the app does (`VoiceRestart`, `VoiceRecovery`):

1. Whatever starts the process, `App.onCreate` asks 3 s later, and `BootReceiver` asks at once on `BOOT_COMPLETED`
   and `MY_PACKAGE_REPLACED`: if voice is on, the microphone allowed and `VoiceService` not running, the service is
   started (one try per 10 s).
2. If Android refuses, the app is the home app, and the tablet is not in use (screen off or lock screen showing), it
   brings the dashboard forward over the lock screen with the screen on (`ScreenWake.wake`); the dashboard then starts
   the service in front. At most once a minute.
3. Otherwise it posts a notification: "The wake phrase is not being listened for. Tap to open the assistant…". It
   goes when the service starts.

So after an update or a restart the screen may come on for one timeout. Being the tablet's digital assistant avoids
that (next section). `VoiceRestartTest` covers the decisions; Android's own refusal can only be seen on the tablet.

### The tablet's assistant (ROLE_ASSISTANT)

The app can hold Android's assistant role. Until 27 November 2026 Amazon's Alexa (`com.amazon.tablet.voiceassistant`)
held it in user 10 and ran its own hotword detector on the microphone; the owner has disabled it there. What follows
was read from the Android 16 sources (`android16-release`; `android14-release` agrees on the points that matter) and
the developer documentation.

**What qualifies an app** (`AssistantRoleBehavior`,
[source](https://android.googlesource.com/platform/packages/modules/Permission/+/refs/heads/android16-release/PermissionController/role-controller/java/com/android/role/controller/behavior/AssistantRoleBehavior.java)):
a `VoiceInteractionService` protected by `BIND_VOICE_INTERACTION` whose `android.voice_interaction` metadata names a
`sessionService` and a `recognitionService` and sets `supportsAssist="true"` (not on a low-RAM device), or an exported
activity answering `ACTION_ASSIST`. With a qualifying service, `VoiceInteractionManagerService` **binds it and keeps it
bound** for the user in front
([VoiceInteractionManagerServiceImpl](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/voiceinteraction/java/com/android/server/voiceinteraction/VoiceInteractionManagerServiceImpl.java)),
where the device declares `android.software.voice_recognizers`. The `recognitionService` attribute is ignored from
Android 12 on but must still be set.

| | `ACTION_ASSIST` activity only | `VoiceInteractionService` |
|---|---|---|
| Assist gesture (press and hold Home, or the corner swipe) | SystemUI starts the activity | SystemUI asks the service to show a session |
| Lock screen | the activity starts; ours shows over the lock screen | the session shows over the lock screen; with `supportsLaunchVoiceAssistFromKeyguard` the lock screen's assist button works |
| Microphone service from the background | no | **yes, while bound** |
| Microphone priority | none | none |
| The app kept alive | no | bound with `BIND_FOREGROUND_SERVICE` |

**Why the binding allows the microphone.** The documentation's
[while-in-use exemptions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start#wiu-restrictions-exemptions)
include "The service starts by an app which provides the `VoiceInteractionService`". The system binds with
`BIND_AUTO_CREATE | BIND_FOREGROUND_SERVICE | BIND_INCLUDE_CAPABILITIES | BIND_ALLOW_BACKGROUND_ACTIVITY_STARTS`; the
last flag gives the process a background-start token
([ServiceRecord](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/am/ServiceRecord.java)),
so `ActiveServices.shouldAllowFgsWhileInUsePermissionLocked` grants while-in-use and `startForeground(…, MICROPHONE)`
is not refused. The binding happens once the user is unlocked after a reboot, after an update of the app, when the
role is given, and only for the user in front (user 10 on this tablet).

**No microphone priority.** Android's capture policy
([AudioPolicyService](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/android16-release/services/audiopolicy/service/AudioPolicyService.cpp),
[Sharing audio input](https://developer.android.com/media/platform/sharing-audio-input)) favours "the assistant", but
`AudioService` counts the role holder as the assistant only if it also holds the privileged `CAPTURE_AUDIO_HOTWORD`,
and Android's own hotword APIs need `MANAGE_HOTWORD_DETECTION`. An installed app gets neither. What the role does is
take the role from Alexa, whose privileged rules then stop applying. Our capture stays one `AudioRecord` in
`VoiceService`, source `VOICE_COMMUNICATION`, privacy-sensitive by default.

**Asking for it.** The role is `requestable="false"`, so `RoleManager.createRequestRoleIntent(ROLE_ASSISTANT)` comes
straight back. Its settings page is `Settings.ACTION_VOICE_INPUT_SETTINGS`, Android's "Digital assistant app".

**What the app does:**

- **Declarations.** `AssistantService` (`VoiceInteractionService`), `AssistSessionService` and `AssistSession`, a stub
  `AssistRecognitionService` (not exported), and `res/xml/voice_interaction.xml` with `supportsAssist` and
  `supportsLaunchVoiceAssistFromKeyguard`. The dashboard (`MainActivity`) also answers `ACTION_ASSIST`.
- **The gesture.** The session draws nothing: it brings the dashboard forward (over the lock screen if locked) with
  `AssistEntry.ACTION_LISTEN` and hides, and the dashboard starts listening as if the microphone had been tapped
  (`VoiceController.listenNow`). The service disables the screen-content context (`setDisabledShowContext`), so the
  app never receives what another app was showing.
- **One microphone owner.** `AssistantService` never records. When Android binds it (`onReady`), it calls
  `VoiceRestart.assistantReady()`, which starts `VoiceService`. A refusal while the app holds the role but is not
  bound yet waits 20 s for the binding (`VoiceRecovery.Step.WAIT_FOR_ASSISTANT`) instead of lighting the screen; if
  the binding does not come, it falls back as above.
- **Wizard and Settings.** "Make this the tablet's assistant", in the home-screen step and in Settings → Tablet &
  privacy → Assistant, asks for the role, then opens Android's "Digital assistant app" page, then Default apps, then
  Settings. Settings → Overview and the wizard's last step warn when another app holds the role, or when another app
  is capturing with the `HOTWORD` source right now (`AudioManager.getActiveRecordingConfigurations` keeps the source;
  this app never uses `HOTWORD`). The warning is never on Home: a household may keep another assistant on purpose.

Tests: `AssistantRoleTest`, `VoiceRestartTest`. On-tablet steps: [TESTING.md](TESTING.md#the-tablets-assistant).

### What it heard (opt-in)

Settings → Voice → **Keep a list of what I heard (on this tablet only)**, off by default. While on, each spoken
request is kept with its time and whether it was a follow-up; the recogniser's alternatives and scores (wake phrase
removed) and which was acted on; which recogniser answered, and Android's error when Moonshine had to; and what was
done (command model or language model, outcome, tools), never the answer.

The last 50 are kept in `no_backup/heard/heard.json` (`HeardLog`), shown newest first under Settings → Voice → What I
heard, with **Clear the list**. Switching the setting off deletes it. The list never reaches the log, and backups
exclude it. "Share diagnostics" says only whether the list is on and how long it is; **Share diagnostics with this
list**, on its own page, adds it unmasked, because the person sharing chose to.

---

## Interrupting the tablet

Settings → Voice → Speech → **Let me interrupt it** (`AppSettings.interruptEnabled`, on by default): while the tablet
talks, a voice or a tap on the answer stops it at once and starts listening for a new request. What counts as a voice
(`AppSettings.interruptBy`, an `InterruptBy` key):

- **By speaking** (the default): anyone starting to talk over it, with no wake phrase and no tap. What they say, from
  its start, is the next request, as in a follow-up window. The wake phrase works too.
- **Only by the wake phrase.**

The owner asked for it: "the ability to interrupt it when talking — right now we wait till the end — then start
listening", and later that the microphone should keep listening and catch a follow-up "that it stops immediately".
The code is in `BargeIn.kt` in the `voicepipeline` module (plain Kotlin, `BargeInTest`) and `VoiceController`.

**The cost of "By speaking": the TV or other people can cut an answer.** Someone else talking, or a voice on the TV,
clearly louder than what the microphone heard in the 1.5 s before, stops the answer just as the owner's voice does.
Their words then go to the models as a follow-up, which drop what is not a request, but the answer has been cut. A TV
playing steadily sets the echo level itself, and with "Listen for a follow-up" on the TV is turned down for the whole
conversation. Where this happens often, choose "Only by the wake phrase".

**Why it is on, by speaking, by default.** The owner asked for it, and the tablet's echo canceller removes its own
voice almost completely (below). Without any echo cancelling, the tablet's voice did not wake the stricter detector
once in 100 long answers, and the echo check would refuse such a wake anyway. The tap always works.

### How it works

- **The microphone while it talks.** With the switch on, the voice loop's one `AudioRecord` (VOICE_COMMUNICATION, with
  the echo canceller and noise suppressor) keeps recording while the tablet speaks. What it hears goes only to the
  barge-in listeners: a second wake detector with the same phrase and spellings at a stricter bar, and, by speaking,
  a second voice detector. With the switch off, the microphone stays shut while the tablet talks.
- **By speaking: a person, not a noise.** A second Silero (`SileroSegmenter` with `BargeInBar.speechMinSeconds`,
  0.3 s, against 0.15 s for listening) says speech once every 32 ms window for 0.3 s has scored above 0.5. Then the last
  400 ms are judged by level (`BargeIn.judgeSpeech`): at least 0.01 RMS (`minSpeechLevel`, because the echo measured 0
  on the tablet), at least 2 times the echo level (the median of the 1.5 s before), and at least 3 of its 4 pieces of
  100 ms that loud (one bang is not a person). Refused, the detector starts again, so speech that goes on is judged
  afresh 0.35 s later. Speech in the tablet's first 0.8 s of talking is not taken (no echo level yet). Nothing here
  knows any words.
- **Then, as in a follow-up window.** Speech stops at once. The request starts where the speech did (back from the
  moment the detector was sure, at most 1.5 s), with what is no louder than the echo bar silenced. No tone, the answer
  stays on screen, and if nothing comes of it, back to waiting without a word. With the wake phrase in it, it is a
  request addressed to the tablet and starts a new conversation.
- **The stricter bar** (`BargeInBar`, `BargeInKeywords`). Every keyword line gets `max(1.4 × its bar, 0.35)`, at most
  0.6, so the standard phrase at the default goes from 0.25 to 0.35. This detector runs at beam 4 and is made the
  first time the tablet talks (about 10 MB).
- **Louder than the echo.** A wake while it talks is taken only if the phrase is at least 2 times louder (RMS) than
  the median of the 1.5 s before it, and only after 0.3 s of talking.
- **Stopping** (`Speaker.stop`): the track is paused and flushed, Android's engine stopped, a streamed answer's queue
  cancelled, and the request being answered abandoned. Listening starts with the phrase as its start, so "hey
  computer, what time is it" in one breath works.
- **A tap.** In the full-screen styles, a tap anywhere on the answer does the same; the buttons are **Stop and
  listen** and **Stop**. In the bar, the round button shows a microphone while it talks. [UX.md](UX.md), "Voice feedback",
  has the screens.
- **Logged, numbers only.** At start, `Echo canceller: available=…, on=… (implementor: name)`. After each answer,
  `While speaking: echo rms x1000 E …; heard H at the stricter bar, too quiet Q …; speech heard V …; interrupted I`.
  One line per interruption (`Barge-in: interrupted by speech (ms N, rms x1000 phrase P, echo E)`, or `… by the wake
  phrase (…)`) and per refused wake. TESTING.md, "Interrupting the tablet", is the on-tablet test and says how to
  tune the bar from these lines.

### By speaking: measured on the Mac

The bundled Silero model through sherpa-onnx 1.13.8, set up as the app sets it up except for `min_speech_duration`,
fed 100 ms at a time after 1.5 s of near-silence. Speech: nine requests of one to seven words, each by four Piper
voices. Noises, synthetic: coughs (150–500 ms), clatter, white noise, running water, a thud. When the detector first
said speech, in ms after the sound began:

| Sound | 0.15 s | 0.25 s | **0.3 s** | 0.4 s |
|---|---|---|---|---|
| Requests of two words or more (24) | 200–600 | 300–600, 1 never | **400–600 (one 900), 1 never** | 500–700, 2 never |
| "No" (4) | 200 | 300 | 400, 1 never | 500, 2 never |
| "Stop", "Wait" on their own (8) | 200–400 | 300–500, 4 never | **400–500, 6 never** | all never |
| Coughs, 150–500 ms (4) | 200, all | 300, all | **never** | never |
| Clatter, water, white noise, thud (11) | never | never | never | never |

0.3 s is the shortest setting that took none of the coughs for speech, and it still caught 23 of 24 longer requests
within 0.4–0.6 s. The price: a lone "stop" or "wait" mostly does not interrupt; a few words more, or the wake phrase,
do. Real coughs, laughter and music are for the tablet test.

### The wake phrase over an answer: measured on the Mac

The bundled wake model, Cori and Moonshine Tiny through sherpa-onnx 1.13.8, with no echo canceller: the worst case.

- **Self-wakes.** Cori read 25 answers of 11–17 s (nine about computers, three with "Hey" in them) at speeds 1.0 and
  1.35, as produced and through a crude small loudspeaker: 100 runs, about 20 minutes. The standard spelling and the
  owner's taught one **never fired, even at a bar of 0.02**. Only answers quoting "hey computer" itself fired
  (0.52–0.88); at those wakes the phrase was 0.85–1.48 times the level before it, all refused by the echo check at
  2.0.
- **Getting through the echo.** "Hey computer" from 120 synthetic voices and the owner's six takes, said over Cori:

  | Cori's voice, against the phrase | none | −20 dB | −10 dB | −6 dB | 0 dB | +6 dB |
  |---|---|---|---|---|---|---|
  | Synthetic voices (of 120), bar 0.25 | 62 | 39 | 11 | 4 | 1 | 0 |
  | Synthetic voices (of 120), bar 0.35 | 58 | 34 | 11 | 4 | 1 | 0 |
  | The owner's takes (of 6), bar 0.25 / 0.35 | 6 / 6 | 1 / 1 | 0 | 0 | 0 | 0 |
  | Phrase ÷ echo level, lowest of those caught | | 8.5 | 3.3 | 2.7 | 2.5 | |

  The stricter bar costs little (58 of 62 kept, all six of the owner's), and the echo check costs nothing where a wake
  gets through at all. Competing speech is what stops a wake: barge-in by the wake phrase works only as well as the
  echo canceller removes the tablet's voice, about 20 dB or more.

### The echo canceller on this tablet

The app records with `VOICE_COMMUNICATION` and enables `AcousticEchoCanceler` and `NoiseSuppressor`; it never
changes the audio mode (`MODE_NORMAL`), and answers play with `USAGE_ASSISTANT` / `CONTENT_TYPE_SPEECH`. Android
requires an echo canceller on that capture path
([pre-processing](https://source.android.com/docs/core/audio/implement-pre-processing)), but where it takes its
reference from is up to the vendor's HAL. Switching answers to `MODE_IN_COMMUNICATION` and
`USAGE_VOICE_COMMUNICATION` might give it a better reference, but it puts the tablet "in a call" for every answer
(the volume keys move the call volume, other audio is ducked, and a crash can leave the mode set). That is worth
trying only if the tablet's echo level turns out close to speech.

**Measured on the tablet (27 November 2026).** While the tablet spoke (a Piper voice at speed 1.15), the
`While speaking` line read `echo rms x1000 0` on every answer, a 14 s one included; the room after answers was at
0–2, once 16. So the echo canceller removes the tablet's own voice almost completely, and saying the wake phrase over
an answer worked for the owner. That is what makes "By speaking" workable, and why speech also needs the absolute
floor of 10.

---

## Voice licences

The answering voice is a Piper voice made on the tablet (`ModelCatalog.naturalVoices`). Licences were checked on 27
November 2026 against the `MODEL_CARD` in each pinned sherpa-onnx archive and against the official cards on Hugging
Face (`rhasspy/piper-voices`, revision `b4e358ffcb` of 30 October 2026, which matches the archives).

| Voice | Ships how | Recordings and licence | Trained from |
|---|---|---|---|
| **Cori** (en_GB, female) | **in the APK, the default** | LibriVox readings, **public domain** | scratch |
| Norman (en_US, male) | optional download | LibriVox readings, **public domain** | scratch |
| Alba (en_GB, Scottish, female) | optional download | CSTR Edinburgh, **CC BY 4.0** | **Lessac** |
| Northern English (en_GB, male) | optional download | OpenSLR 83, **CC BY-SA 4.0** | **Lessac** |
| ~~Lessac~~ (en_US, female) | removed | Blizzard 2013 Lessac data, **research use only** | scratch |

- **Lessac is no longer shipped or offered.** It was the bundled voice until 27 November 2026. A tablet on it now
  speaks with Cori, and the 78 MB Lessac folder is deleted at start (`ModelCatalog.retiredFiles`). A voice chosen in
  the list stays chosen.
- **Alba and Northern English** stay optional. Their recordings are openly licensed, but the models were fine-tuned
  from Lessac's weights and carry its research-only question. Settings → Voice → Speech says so: fine on this tablet,
  not to be passed on. Upstream retrained both in November 2026 from clean bases; once sherpa-onnx publishes those
  conversions, switch to them and drop the note.
- **Why Cori, not Norman.** Both are public domain. Cori is British English, like the household and the tablet's
  setting, female like Lessac, and her higher voice carries better over an extractor fan. Moonshine Tiny (an
  American-trained recogniser) scored Cori worse than Norman (26% against 13% word errors clean), but a control with
  macOS voices showed it adds 6–30 points for a British accent, so the machine score cannot separate quality from
  accent. Listen with **Hear it**; Norman is one tap away.
- **The speech check (`speechcheck`) speaks with the bundled voice.** With Cori, Moonshine Tiny often returns nothing
  for short phrases ("Pause.", "Movie night."): 15–18 of 24 commands and 9 of 12 same-breath cases in three Mac runs,
  against 24 and 10 with Lessac. The bars are 12 of 24 and 8 of 12, still far above what a broken model scores.
  Since 29 November 2026 the check renders the voice without Piper's random noise (noise scales 0) and at fixed
  speeds instead, so every run hears the same audio: 22 of 24 and 10 of 12, the same on every run. With the noise,
  the scores changed from run to run and failed CI about one run in six.
- **Loudness.** Cori is quieter than Lessac (peaks 0.15–0.35 against 0.7), so natural speech is scaled to one peak
  level before playing (`levelled`, at most four times louder). An answer spoken in parts while it is written (a
  lookup) shares one gain across its parts (`AnswerLevel`), set by the loudest part so far, rather than scaling each
  part to the peak on its own: a quiet sentence stays as much quieter than its neighbours as it is in the same answer
  spoken whole, and no part goes over the peak.
- **Upstream has moved on.** The Hugging Face card for `en_GB/cori/medium` now describes a retrained model (Hi-Fi TTS,
  CC BY 4.0, Piper 1.5). The app keeps the earlier public-domain model, pinned by SHA-256 in `ModelCatalog` and
  `app/build.gradle.kts`. Read the archive's own `MODEL_CARD` before changing either.

---

## Speaking speed

Settings → Voice → Speech → Speaking speed has seven steps: 0.8, 0.9, Normal (1.0), 1.1, 1.2, 1.35 and 1.5, with
**Hear it** to try one (`SpeakingSpeed`, `ui/SpokenAnswers.kt`). The number goes to sherpa-onnx's `speed` for a Piper
voice and to `TextToSpeech.setSpeechRate` for an Android voice, read again for every answer and every part of a
streamed one (`Speaker.natural`, `startSystem`). A saved old Slower (0.85) or Faster (1.15) keeps speaking at exactly
that until another step is chosen; a value outside 0.8–1.5 is spoken at the nearest end.

**Intelligibility with Cori**: 12 kitchen-style sentences at each speed, recognised by Moonshine Tiny (a machine
listener, so only the trend means anything):

| Speed | 0.8 | 0.9 | 1.0 | 1.1 | 1.2 | 1.35 | 1.5 | 1.7 (not offered) |
|---|---|---|---|---|---|---|---|---|
| Word errors | 6.9 % | 6.3 % | 12.6 % | 13.8 % | 12.6 % | 14.5 % | 14.5 % | 29.6 % |
| Words a minute | 179 | 193 | 207 | 214 | 228 | 248 | 269 | 292 |

Up to 1.5 Cori is recognised about as well as at normal speed; at 1.7 the errors double, so the range stops at 1.5.
1.5 gives about 30% more words a minute, not 50%, because Cori's speed changes the words more than the pauses.
