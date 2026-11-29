# Wake word: the spotter, and teaching it your voice

How the wake phrase is heard today, how "Teach it your voice" adapts it to one speaker, and the measurements behind
both. In short:

- **The spotter** is sherpa-onnx's open-vocabulary keyword spotter with a 3.3M-parameter English model. Any phrase
  can be typed; "hey computer" is the default.
- **It runs at beam 32 (since 28 November; 16 before), with a catch-up pass** for a blind slot in sherpa-onnx 1.13.8's
  spotter. Beam 16 and the pass took the owner (a Spanish accent) from 46% to 81% caught on the Mac; beam 32 takes the
  kitchen-like conditions from 65% to 80% ("Other wake-word engines" below), with no new model.
- **"Teach it your voice"** records takes of the phrase and a few negatives, then adds the speaker's own spellings
  and bars: twelve takes hands-free from where the owner usually stands (the default), or six with a tap before each
  at the tablet. Nothing leaves the tablet, and recordings are kept only if the user asks.
- **No hand-written rules or accent spellings.** Everything the tablet learns comes from the user's recordings and
  the wake model itself, as agreed with the owner.

The Mac scripts behind the measurements are in `voice-lab/`; [voice-lab/README.md](../voice-lab/README.md) lists
each one, its inputs and the section below it belongs to.

---

## How it works now

### The spotter

`WakeDetector` runs sherpa-onnx's `KeywordSpotter` with `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01`
(`ModelCatalog.WAKE`), a streaming zipformer transducer with 500 English BPE pieces, trained on GigaSpeech.

- **The phrase** is split into those pieces by `WakePhraseTokenizer` ("hey computer" is `▁HE Y ▁COMP U TER`) and
  written to `files/keywords.txt`, one line per spelling, each with its own bar:

  ```
  ▁HE Y ▁COMP U TER #0.2500 @wake
  ▁HIGH ▁COMP LE TE #0.1460 @wake
  ```

- **The bar.** The spotter fires when the beam search holds a line's pieces with an average probability above its
  bar. The Sensitivity slider sets the standard bar: 0.05 + 0.40 × s, so 0.25 at the default, and 0.4 of that for
  phrases of three pieces or fewer (`WakeKeywords.defaultThreshold`). Taught bars are scaled by 0.5 (Sensitive) to
  1.5 (Strict) (`WakeKeywords.scale`).
- **Beam 32** (`WakeKeywords.BEAM`), for listening and for teaching alike, so taught bars mean the same as the bars
  listened with. The library's default of 4 lost the phrase's path for half of the owner's trials; 16 fixed most of
  that and 32 more in noise, at no measurable CPU, for about twice the false wakes on Spanish read speech. Changing the
  width means teaching the phrase again: an older profile is not listened with. The barge-in detector, which listens while the tablet talks, keeps beam 4 (`BARGE_IN_BEAM`), the width its
  stricter bar was measured at (SPEECH.md, "Interrupting the tablet").
- **The catch-up pass** (`WakeCatchUp`, `WakeDetector.check`). The always-on stream misses a phrase that starts in a
  0.2 s slot every 1.6 s of quiet ([below](#the-spotters-blind-slot-a-real-bug-in-sherpa-onnx-1138s-keyword-spotter)).
  So the idle loop's Silero voice detection watches too: when a stretch of 0.4–3 s of speech closes without a wake,
  it is run again, from 0.3 s before it, through a fresh stream of the same spotter with the same lines and bars. A
  hit starts listening exactly as a wake does, keeping a command said in the same breath; it comes about 0.7 s after
  the phrase. It never runs while the tablet talks or while teaching. The log says
  `Wake: caught by the catch-up pass (C of L second looks so far)`, counts only.

### Teach it your voice

Settings → Voice → **Teach it your voice** (`ui/TeachWake.kt`, `voice/wake/`; screenshots
`docs/ux/proposed/86-teach-*.png`).

**Two ways to say the takes.** The intro offers both, as two chips:

- **From where you stand** (the default; `86-teach-intro-hands-free`, `86-teach-away-*`). The takes that matter are
  the ones said where the phrase is used: across the kitchen, often with the TV on, where real-world catches are about
  half. They are also the training data for a model of the owner's own ("Other wake-word engines" below). Before this,
  every take needed a tap, so the owner had to stand at the tablet.
- **At the tablet**: a tap before each take, as before.

**What the user does, from where they stand** (`CuedRecorder`, `CuedTeachScript`, `CueTones`):

1. **Start, once.** The session fills the screen, in type read from about 3 m, and keeps the screen on. A countdown of
   **8 s** (a 240 sp number, a soft 880 Hz tick each second) gives time to walk to the usual spot.
2. **Each take.** A distinct cue (two rising notes, 660 then 990 Hz, 0.2 s), then **"Say it now · 3 of 12"** and the
   prompt. The listening window opens **0.15 s after the cue has reached the speaker** and waits **3 s** for speech;
   it ends at the speaker's pause (the voice detection's 0.7 s of silence), or at **3.5 s** if they, or the TV, are
   still talking. Then **1.2 s** showing "Next · 4 of 12" and the next prompt, and the next cue.
3. **Twelve takes of the phrase** (`WakeTraining.TAKES_HANDS_FREE`), then the same three negatives as at the tablet,
   each with its own prompt.
4. **Nothing heard** (the voice detection heard no speech in the window): it says, and shows, "I didn't hear
   anything. Once more, a little louder." and asks once more; heard nothing again, it moves on without that take. The
   same once-more applies to a take over 4 s and to a negative heard as the phrase ("That sounded like “Hey
   computer”…", said aloud too). The result then begins "It heard you in 11 of the 12 takes."
5. **A tap anywhere pauses** (and Back): the take in progress is dropped; **Carry on** counts down again and asks for
   the same take, **Stop** leaves without changing anything. At the end it says "That's all, thank you…".

**At the tablet:**

1. **Intro.** It takes about two minutes. A switch, **Keep the recordings on this tablet**, is off by default (it
   applies to both ways).
2. **Takes.** Six times "Say “Hey computer”", then "Now say just “Computer”", "Now say “The computer is over there.”"
   and "Now say anything, the way you talk in the kitchen" (skippable). Each take starts with a tap on **Tap, then
   say “…”**, with 0.3 s of pre-roll (`TapTake`), and ends when the speaker pauses or at a second tap. "Say the last
   one again" redoes a take; "Stop" leaves without changing anything. A take with nothing in it, one over 4 s, or a
   negative that the wake model hears as exactly the phrase ("That sounded like “Hey computer”. Say just
   “Computer”.") is asked for again.

**Then, both ways:**

3. **Working.** "Working out how you say it…", off the main thread with its own small instance of the wake model
   (`SherpaWakeModel`, about 20 MB, released afterwards).
4. **Result**, in plain words: "Caught 6 of 6. It now also listens for the way you say it." when spellings were
   added, "It is now tuned to your voice." when only bars changed, and "Caught only 2 of 6, so nothing was changed…"
   with **Try again** when half or fewer of the takes were caught (`WakeTraining.worthKeeping`).
5. **Once taught**, the Voice page offers **Teach it again**, **Reset to standard** (deletes the profile and any
   recordings) and **Delete my recordings** (keeps what was learnt).

The takes are recorded by the voice loop itself (`VoiceController.beginTeaching`, `recordTake` or `recordCuedTake`,
`finishTake`, `endTeaching`): the same `AudioRecord` (VOICE_COMMUNICATION, with the echo canceller and noise
suppressor) and the same voice detection as listening, so the takes sound like what the detector hears. While
teaching, the wake phrase is not listened for.

**Keeping the cue tone out of the takes** (`CuedTake`). The open-ended flow that came before tap-then-say scored
badly because the scorer was fed a long stretch before the take ("Tonight's 2 of 12" below). A hands-free take is
therefore cut exactly as a tap's is, and handed to the same `TeachFlow.record` and `WakeTraining.analyse`; scoring
cannot tell the two apart (`TeachFromWhereYouStandTest`).

- The cue is played through its own AudioTrack, and its end is when the last sample reaches the speaker (AudioTrack's
  timestamp; 100 ms after the last write when there is none), not when it was handed over.
- The microphone's samples are timed from when each 100 ms chunk was read. The take's pre-roll is the last 0.3 s heard
  **before the cue began**, as a tap's is the last 0.3 s before the tap; the window starts at the first sample **0.15
  s after the cue ended** (`CuedRecorder.Timing.guardMs`, for the room's echo after the echo canceller and the
  microphone's own delay). Everything in between, the tone and its echo, is dropped, mid-chunk if need be, so the
  voice detection never hears it.
- The utterance is then cut as listening cuts it (`ListeningSession.widen`): 0.3 s before the speech and 0.2 s after.
  Said the moment the tone ends, the lead comes from the room sound before the cue, as a quick start after a tap gets
  it from the pre-roll. `CuedTakeTest` checks that the same speech gives the same samples either way.
- A window capped at 3.5 s plus the pre-roll stays under `TeachFlow`'s 4 s, so a take over the TV is not turned down
  as too long.

`CuedRecorder` (countdown, cue, window, pause, once-more, pause and stop) and `CuedTake` know nothing about the wake
phrase: another screen that records spoken samples can use them with its own `CuedRecorder.Script`.

**How a profile is made** (`WakeTraining.analyse`, `WakeCalibration`):

1. **Spellings.** Each take is decoded with the wake model's own encoder, decoder and joiner as an ordinary
   recogniser (`SherpaWakeModel.heard`, greedy and beam search; `WakeVariants.fromRecognised` turns its spaces back
   into `▁`). A spelling heard in at least two takes (`WakeVariants.MIN_TAKES`) becomes a candidate line. A German voice's "hey
   computer" comes out as `▁HAD ▁A ▁COMP U TER`. Spellings heard once are dropped: they are usually a cough or a
   swallowed word.
2. **Scores.** Every spelling is scored on every clip: the highest bar at which that line still fires, found by
   halving (`SherpaWakeModel.fires`). Takes are scored as the catch-up pass hears them: a fresh stream, 0.3 s before
   the speech and 0.6 s after. Negatives are scored at their worst of three starts, a fresh stream and 0.5 s and 1 s
   of silence (`NEGATIVE_LEADS`), because the always-on stream meets ordinary talk anywhere in its cycle.
3. **Negatives** are the user's own ("Computer", "The computer is over there.", ordinary talk) and the bundled voice
   saying the last word after common short words ("the {w}", "a new {w}", 14 sentences at two speeds; `WakeCarriers`,
   from the pack's `speech.json`). A clip heard as exactly the phrase is left out of the negatives.
4. **Bars.** Each take goes to the spelling that separates it best from that spelling's loudest negative, by at least
   0.08; a take none separates is given up. A spelling's bar sits midway between its loudest negative and the weakest
   take it separates, between 0.05 and 0.6.
   - The **standard spelling** always stays, for the rest of the household. It counts a take against the bar it
     listens with (`WakeTraining.standardBar`), and one person's takes may lower its bar but never raise it.
   - A **personal spelling** is kept only if its bar is at least 0.25 (`WakeCalibration.PERSONAL_MIN`). At beam 16 a
     lower one wakes on the user's own "computer" sentences.
5. **Used** only when more than half the takes are caught.

**What is kept.** The profile, `no_backup/wake/personal.json`, holds spellings and bars, no audio, and the beam it was
taught at. A profile from another beam (one taught before beam 16) is not listened with, and the Voice page says
"Teach it again". Changing the wake phrase deletes the profile and its recordings (`PersonalWakeStore.forPhrase`).
With "Keep the recordings" on, takes (16-bit PCM, 16 kHz) are kept in `noBackupFilesDir/wake/recordings/` with a
`phrase.txt`, also when teaching made no profile, the same way whichever way they were said, and "Teach it again" calibrates on up to 18 takes
(`WakeTeacher.MAX_TAKES`). Nothing is sent anywhere, and the logs carry only counts and times:

```
WakeTeach: Taught: C of T caught, S spellings, N ms
WakeTeach: Taught stages: 12 takes: H heard as the phrase, F fired, B over the standard bar, C caught; spellings T tried, K kept; negatives N (L left out as the phrase), O over the standard bar; P takes and Q other clips from before, R carriers
```

A low C with a high B is a calibration problem; a low F or B is the recording or the voice.

### What was not built, and why

Learning from misses (a tap after the phrase failed) and from false wakes (a cancel) was left out on purpose. A tap
after a miss is a weak label: people also tap without saying the phrase. A cancel is not a clean false wake: people
cancel real wakes, and one wrong negative raises a bar above the user's own takes. And both would record audio the
user did not knowingly give. Improvement is explicit instead: "Teach it again" with recordings kept adds 6 takes (up
to 18). A possible next step, once real takes are seen, is an opt-in "That was me" button on the "Didn't catch that"
notice.

---

## Other wake-word engines (compared 28 November 2026)

The owner reported about 50 % of wakes caught in real use. The Mac harness (`voice-lab/wake_compare.py`) agrees once
only its hard conditions are counted: the owner's takes, far away, with the TV 5 dB below or another voice, are caught
65 % of the time (48 % far plus a voice), against 82 % over all ten conditions. Measured on the owner's 7 takes × 10
conditions (196 trials) and on negatives: the owner's other clips (56), 300 confuser sentences, 1.8 h LibriSpeech
(English) and 0.7 h FLEURS (Spanish).

| Detector (beam 16 + catch-up unless stated) | Owner caught | Hard conditions | Confusers, false | False wakes/h, English / Spanish |
|---|---|---|---|---|
| Shipped model, bar 0.20 (today) | 161 (82 %) | 55/84 (65 %) | 4/300 | 0 / 1.45 |
| Same, bar 0.15 / 0.10 | 161 / 162 | 55 / 56 | 4 | 0 / 1.45 |
| **Shipped model, beam 32** | **173 (88 %)** | **67/84 (80 %)** | 8/300 | 0 / 2.9 |
| Kroko English (sherpa-onnx, CC-BY-SA) | 172 (88 %) | 67/84 (80 %) | 9/300 | 0 / 0 |
| sherpa-onnx zh-en 3M phone model | 185 (94 %) | 76/84 (90 %) | 8/300; **20/56 of the owner's other talk** | 0 / 0 |
| Community openWakeWord "computer_v2" | about 70 % | 37–41/84 | 27–47/300 | 0.55 / 0 |
| openWakeWord head trained with the owner's takes (on non-commercial data) | 182 (93 %) | 71/84 (85 %) | 4/300 | 0.55 / 0 |
| Either fires: shipped model or that openWakeWord head | 189 (96 %) | 77/84 (92 %) | 8/300 | about 0.55 / 1.45 |

- **The sensitivity slider barely matters:** bars 0.10–0.25 move 4 of 196 trials, because the phrase leaves the
  search before the bar is reached.
- **Beam 32** costs no measurable CPU, doubles Spanish false wakes (about 3 an hour of continuous read speech), and
  needs the owner to teach again (profiles are tied to the beam).
- **Licences:**
  - **Ruled out:**
    - DaVoice: closed engine; models "non-commercial proof-of-concept", not redistributable; an expiring licence
      key.
    - Picovoice Porcupine: its free tier ended on 30 June 2026; the AccessKey is checked online at every start;
      the terms forbid third-party use.
    - Sensory, Nyumaya: commercial.
    - Snowboy, Mycroft Precise, Howl: dead.
  - **openWakeWord:** code Apache-2.0; its pretrained models are CC BY-NC-SA, and the feature models' licence is
    unconfirmed.
  - **microWakeWord:** its training notebook says trained models are for non-commercial personal use.
  - **The shipped GigaSpeech model:** tagged Apache-2.0, but GigaSpeech's terms say "non-commercial research".
- **Spanish** (32 clips from macOS Spanish voices): "Oye Topo" is caught 29/32 on a community Spanish 3.3M
  keyword-spotter (`jguerrisi/sherpa-onnx-kws-zipformer-es-3M-2026-08-08`, tagged Apache-2.0, MLS + Piper), with 0
  false wakes on FLEURS. "Topo" alone is caught 12/32, and "Holi" 0/32. "Holi" is dropped.
- **Plan, cheapest first:**
  1. Kitchen-distance takes from the owner (with the TV on).
  2. Beam 32.
  3. A licence-clean openWakeWord "hey computer" head: CC BY / CC0 audio only, never ACAV100M. It runs on LiteRT
     alongside sherpa-onnx, and either detector can wake the tablet; shadow mode first.
  4. "Oye Topo" on the Spanish model when Spanish starts.
  5. Later, a keyword-spotter retrained on CC BY / CC0 data, including Spanish-accented speakers. That also settles
     the GigaSpeech terms question.

## Is a real fine-tune worth it?

Not now. Beam 16 and the catch-up pass bring the owner to about 8 in 10 in hard conditions without new training. Do
a fine-tune only if the on-tablet test stays below that after teaching twice.

| | Zipformer KWS fine-tune (icefall/k2) | openWakeWord or microWakeWord custom model |
|---|---|---|
| What | Continue training the 3.3M model on the user's takes plus negatives, and export the streaming ONNX again | A small classifier on fixed speech embeddings, trained on thousands of synthetic takes plus negatives |
| Data | 50–200 takes by the user, plus hours of GigaSpeech or LibriSpeech negatives against forgetting | Synthetic takes and standard negative sets; user takes optional |
| Cost | No Apple-GPU build of k2: CPU training on the Mac, hours per run; 2–4 days of work | 1–2 days of training work, plus a second runtime in the app and a second always-on model |
| Gain | The only option that changes how the model hears an accent | Good for a fixed phrase, but each phrase is a training run; the open vocabulary is lost |

The fine-tune is the better of the two, because it keeps one model, one runtime and any phrase. It keeps the blind
slot, though, unless sherpa-onnx is fixed.

---

## Measurements

### Accented synthetic voices (27 November 2026)

The first measurement, before any recordings of the owner. Each of 20 synthetic voices stands in for one user
(`voice-lab/make_audio.py`): 16 accented (macOS voices of other languages reading English, eSpeak NG with those
languages' rules, Indian English) and 4 native English. Each has 6 enrolment takes, calibration negatives, and a
held-out test of 15 positives (other speeds, TV speech at 10 dB, a command in the same breath) and 13 ordinary
sentences. False wakes were counted on the other voices' sentences (285 per voice) and 6 minutes of TV-like speech.
This was at beam 4, before the scoring changes above (`voice-lab/evaluate.py`, `summarize.py`):

| Config | Caught, accented (16 voices) | Caught, native (4) | with TV at 10 dB | phrase + command | False wakes, own voice | False wakes, other voices | TV fires (6 min) |
|---|---|---|---|---|---|---|---|
| Standard spelling at 0.25 (as shipped then) | 31/240 (13%) | 57/60 (95%) | 32/120 | 21/60 | 1/260 | 38/5700 (0.7%) | 0 in 20 runs |
| Standard at 0.12 for everyone | 36/240 (15%) | 57/60 | 35/120 | 21/60 | 2/260 | 57/5700 (1.0%) | 0 |
| Standard, bar calibrated | 34/240 (14%) | 57/60 | 33/120 | 21/60 | 2/260 | 42/5700 (0.7%) | 0 |
| **Personal: standard plus decoded spellings** | **124/240 (52%)** | 57/60 | 57/120 | 47/60 | 3/260 | 66/5700 (1.2%) | 0 |

What it showed:

- **For strongly accented speech, the threshold is not the problem.** For 11 of 16 accented voices the standard
  spelling caught nothing, calibrated or not. A larger boost does not help either (`voice-lab/boost_probe.py`): the
  path never survives the beam.
- **Decoded spellings are what work**, at a cost of more false wakes. The danger is a common word before the last
  word: `▁YOU ▁COMP U TER` fired on "I bought a new computer yesterday" in 12 of 20 voices (`voice-lab/neg_probe.py`),
  which is why the negatives put the last word after common short words.
- **They do not help everyone.** Four voices were decoded differently in every take, so nothing was heard twice.
- **Synthetic speech is not a person.** Each voice says the phrase almost identically every time.

### Model comparison on the owner's voice (27 November 2026)

The owner taught "Hey computer" with recordings kept, and the app said it caught 4 of 6. The takes were copied to the
Mac with the owner's consent; they stay in `~/.cache/privateassistant-wake/`, and nothing from them is in git.

**What went wrong in that teaching.** The clip recorded for "Now say just 'Computer'" was a seventh "hey computer": the
owner answered one prompt behind. Calibration took it as a negative, scoring 0.61 on the standard spelling, so two
good takes were given up. (Teaching now asks for such a clip again.) Each clean take reached 0.50–0.70 on its own, and
lowering the bar to 0.15 caught nothing more: at beam 4 the path drops out of the search before the bar matters.

**How it was tested** (`voice-lab/wake_compare.py`, `wake_trials.py`, `wake_eval.py`): the 7 takes, each in 10
conditions (clean; a simulated room 1–4 m away; another voice 10 dB below; TV-like speech 5 dB below; Spanish speech
10 dB below; far with speech; fan noise; 0.9× or 1.1× speed; more talk straight after; after 25 s of other speech), 3
variants each: 196 trials. Learned detectors were tested leave-one-out. Negatives: the owner's other clips in every
condition (56), 541 confuser clips with "computer", "hey" and similar sounds, 1.8 h of LibriSpeech and 0.7 h of
Spanish FLEURS as continuous streams, and 5 minutes of TV-like speech. The intervals resample the 7 takes; they are
optimistic, since all come from one session and one microphone.

| Detector | Owner caught (196) | 95% interval | Owner's other talk, false (56) | Accented synthetic (200) | Confusers, false (541) | English speech, false/h | Spanish speech, false/h |
|---|---|---|---|---|---|---|---|
| A0 standard @0.25, beam 4 (as shipped then) | 46% | 37–56% | 0 | 34% | 0 | 0 | 0 |
| A1 the saved profile (as taught) | 49% | 41–57% | 0 | 34% | 3 | 0 | 0 |
| A2 re-taught with labels checked | 52% | 44–59% | 0 | 35% | 4 | 0 | 0 |
| A4 standard, beam 16 | 69% | 64–75% | 3 | 52% | 8 | 0 | 1.4 |
| A5 standard, beam 32 | 77% | 73–80% | 4 | 55% | 15 | 0 | 2.9 |
| A6 re-taught, beam 16 | 74% | 70–79% | 12 | 52% | 16 | 0 | 1.4 |
| A7 beam 4 + catch-up pass | 58% | 49–67% | 0 | 42% | 1 | 0 | 0 |
| **A8 beam 16 + catch-up pass (shipped)** | **81%** | **74–86%** | 3 | 64% | 10 | 0 | 1.4 |
| A9 beam 32 + catch-up pass | 87% | 84–90% | 4 | 70% | 17 | 0 | 2.9 |
| B1 beam 16 @0.10 + Moonshine Tiny check | 10% | 6–14% | 0 | 2% | 0 | 0 | 0 |
| C openWakeWord, synthetic takes only, @0.999 | 96% | 91–99% | 6 | 87% | 24 | 2.7 | 1.4 |
| **C openWakeWord + owner's takes, @0.999** | **93%** | **88–97%** | 5 | 82% | 10 | 0.55 | 0 |

What it showed:

- **The beam is the cheapest large gain**: every one of the 7 takes improved at beam 16, at no CPU cost (beams 4, 16
  and 32 all ran at 21× real time on one M2 core, the encoder dominating). Beam 32 doubles the false wakes on
  "computer" sentences.
- **The catch-up pass** takes beam 16 from 69% to 81% with almost no extra false wakes.
- **Personal spellings add little at the wide beam, and add false wakes**: A6's `▁TAKE ▁COMP U TER` at 0.16 fired on
  12 of the owner's 56 other clips. Hence `PERSONAL_MIN`.
- **A Moonshine check as a second stage fails**: Moonshine returns nothing for most 2 s windows holding only the
  phrase.
- **openWakeWord catches the most and wakes falsely the most** (about 0.5–0.8 an hour of general audio, and on the TV
  proxy), and needs a second runtime (ONNX Runtime, which clashes with sherpa-onnx's bundled copy) and a training run
  per phrase (about 1.5 h on the Mac). Its negatives here were a tenth of its own recipe's 2000 h, so its false-wake
  rate is an upper bound.
- **Cost**: the zipformer at any beam takes 4.8–5.3% of an M2 core (`wake_cost.py`), about 12–13% of one MT8189 big
  core; the catch-up pass adds about 1% plus 25 ms per short segment; openWakeWord would take about 15%.

### The spotter's blind slot (a real bug, in sherpa-onnx 1.13.8's keyword spotter)

A phrase whose speech starts at certain moments is never caught, whatever the speaker. With 8 native-voice takes
(`voice-lab/kws_dead_zone.py`), speech starting 1.4–1.5 s into a fresh stream after near-silence is caught 0 of 8
times; 0.1 s earlier or later, 7–8 of 8. The slot repeats at 3.0–3.1 s and 4.6–4.7 s: 0.2 s wide, every 1.6 s.

- It does not depend on how the audio is fed (`kws_feed_size.py`), and the same model run as a plain recogniser hears
  the phrase in the slot (`kws_blind_cause.py`).
- **Cause:** `KeywordSpotterTransducerImpl::DecodeStreams` resets a stream by itself after 1.5 s of trailing blanks,
  and the reset re-initialises the encoder states. A phrase that starts just before a reset loses its beginning.
- Feeding silence first, calling `reset_stream()`, or a second stream 0.8 s behind does not help: each only moves the
  slot.
- In the app the stream starts afresh after every answer, notice and wake, so in a quiet kitchen a phrase said after
  a pause lands in the slot about 1 time in 8. The catch-up pass fixes it, because a stream that starts just before
  the speech is never in the slot.
- **The proper fix is upstream** (Apache-2.0): the automatic reset should clear the hypotheses and keep the encoder
  states. To report.

### Other phrases

The owner also tried "topo" (taught 1 of 6) and "jarvis" (0 of 6, twice). Spanish Piper voices saying them:

| Phrase | Beam 4 | Beam 16 |
|---|---|---|
| "jarvis" | 1 of 20 | 3 of 20 |
| "hey jarvis" | 0 of 20 | 1 of 20 |
| "topo" | 0 of 20 | 0 of 20 |

The model hears them as "CUTIES", "DEVAS" and "DOPA". Words rare in English audiobooks and podcasts are beyond this
model, with or without teaching. A fixed-phrase model (openWakeWord) is the realistic route for them: about 15
minutes of synthetic takes, an hour of feature extraction and a few minutes of training on the Mac's CPU. This matters
for the Spanish wake phrase (I18N-PLAN.md, decision 3).

Until 27 November, Amazon's Alexa held the tablet's assistant role and ran its own hotword detector on the
microphone, so hit rates from before that day may be lower for that reason (SPEECH.md, "The tablet's assistant").

### Recommendation

The comparison's recommendation, now shipped: keep the zipformer model and fix how it is run, in three steps, each
measurable on the tablet:

1. **Beam 16**: 46% to 69% for the owner, no new model, no CPU cost.
2. **The catch-up pass** for the blind slot: 81% with beam 16, and it helps every voice.
3. **Fix the teaching**: re-ask a negative heard as the phrase, score clips as the live detector meets them, and keep a
   personal spelling only when its bar stays clear of the owner's own "computer" sentences.

**openWakeWord is the next experiment, not the next change.** Before shipping it: train with more negative audio, and
run it in shadow mode on the tablet for a few days, logging only counts, to measure real false wakes an hour.

### What was changed after the comparison (28 November 2026)

Steps 1–3 shipped together, as described in "How it works now". The first version of step 3 scored every clip after
2 s of silence; that was wrong, and was replaced the same night (next section).

Ignoring a profile taught at beam 4 was measured, not assumed (`wake_compare.py run tablet`): the tablet's old
profile at beam 16 caught 145 of 196 but fired on 11 of the owner's 56 other clips, against 3 for the standard
spelling alone. So the owner teaches once more after installing.

### Tonight's 2 of 12: the failed teaching, and the fix (28 November 2026)

The owner taught it again on the tablet with recordings kept (6 old takes plus 6 new). The log said
`Taught: 2 of 12 caught, 0 spellings`, so no profile was saved, and the 6 new takes were lost (recordings were then
kept only with a profile).

**It was the scoring, not the voice, the recording or speech-to-text.** Teaching never uses the recogniser, and the
recordings read back correctly. `voice-lab/teach_check.py` mirrors `WakeTraining.analyse` and `SherpaWakeModel`
exactly, and reproduced the low counts from the kept files.

**The cause: two things together.**

1. **The 2 s lead put every negative where the spotter fires on it.** At beam 16 a clip's score depends on where it
   starts in the 1.6 s reset cycle (`teach_check.py phases`). 0.4–1.2 s into a cycle the standard spelling hears "the
   computer" as "hey computer" at up to 0.6; on a fresh stream no "computer" sentence fires. 2 s of silence is 0.4 s
   into the second cycle, so every negative was scored at its worst. (At beam 4 none fires at any start, which is why
   the first session did not show it.)

   | Clip, standard spelling | Starts (of 33) at which it fires at 0.25 or over | Score at a 2 s lead |
   |---|---|---|
   | Each of the 6 takes | 27–29; under 0.25 only in the blind slot | 0.43–0.70 |
   | "The computer is over there." (owner) | 8 | **0.53** |
   | 9 of the 28 carrier sentences | 2–16 each (up to 0.63) | up to 0.45 |
   | Any negative on a fresh stream | never | – |

2. **The standard spelling was measured against its loudest negative** (0.53), needing 0.61 per take, which only 2 of
   6 reached. But it listens at its default bar for the whole household, and a take's own score is what matters there.

**The fix** is the scoring described in "How a profile is made": the standard spelling counts a take against the bar
it listens with, takes are scored as the catch-up pass hears them, and negatives at their worst of three starts.

| Owner's takes (`teach_check.py before\|after`) | Before | After |
|---|---|---|
| First session: 6 takes, its 3 other clips, 28 carriers | 2 of 6 | **6 of 6**, standard spelling at the default bar |
| The same twice (12 takes), close to that night's | 4 of 12 | **12 of 12** |
| 7 takes, the misplaced one relabelled | 3 of 7 | **7 of 7** |

After the fix `▁TAKE ▁COMP U TER` is not kept: its loudest negative scores as high as its takes at beam 16, and the
standard spelling alone catches every take. Recordings are now kept also when teaching makes no profile, and the
"Taught stages" log line says where takes were lost.

### How many more takes would settle it

With 7 takes from one session the intervals are about ±6 points, so A8 against openWakeWord (12 points apart) is
suggestive, not settled. Twelve more takes on other days and at other distances would halve the interval, and a day or
two of the tablet's own counts (wakes, misses followed by a tap, cancels) would settle the false-wake side, which the
Mac sets measure only coarsely.

### Licences

- sherpa-onnx and its KWS model: Apache-2.0.
- openWakeWord code and its melspectrogram and embedding models: Apache-2.0. Its precomputed ACAV100M negative
  features are CC BY-NC-SA 4.0: a head trained on them inherits that question beyond private use.
- Piper voices used to make test audio on the Mac: each `MODEL_CARD` gives the data licence. L2-ARCTIC is CC BY-NC 4.0;
  LibriTTS-R and VCTK are CC BY 4.0. They were used only to make training and test audio, never shipped.
- LibriSpeech and FLEURS (CC BY 4.0) and openWakeWord's validation set (DiPCo, Santa Barbara corpus, MUSDB) were used
  only as noise and test audio.

---

## Reproducing

What each script does and takes is in [voice-lab/README.md](../voice-lab/README.md). The accented synthetic voices:

```
uv venv --python 3.12 ~/.cache/privateassistant-wake-venv
VIRTUAL_ENV=~/.cache/privateassistant-wake-venv uv pip install -r voice-lab/requirements-kws.txt   # sherpa-onnx 1.13.8, numpy, soundfile, scipy, sentencepiece
brew install espeak-ng
# The KWS model from ModelCatalog.WAKE's URL (sha256 f170013b…), unpacked into its own folder
python -I voice-lab/make_audio.py ~/.cache/privateassistant/wake-lab/audio app/build/speechModels/models/vits-piper-en_US-lessac-medium
python -I voice-lab/evaluate.py MODEL_DIR ~/.cache/privateassistant/wake-lab/audio LESSAC_DIR result.json
python -I voice-lab/summarize.py result.json ~/.cache/privateassistant/wake-lab/audio
```

The model comparison on the owner's voice (large files go under `~/.cache/privateassistant-wake/`; the owner's takes
stay there):

```
uv venv --python 3.12 ~/.cache/privateassistant-wake/venv-oww
VIRTUAL_ENV=~/.cache/privateassistant-wake/venv-oww uv pip install -r voice-lab/requirements-oww.txt   # the above plus onnxruntime, openwakeword, pyroomacoustics, torch, onnx
bash voice-lab/fetch_wake_data.sh            # then untar LibriSpeech test/dev-clean and FLEURS es_419 dev into .../corpora/
PY="$HOME/.cache/privateassistant-wake/venv-oww/bin/python -I"
export APP_MODELS=<main checkout>/app/build/speechModels/models    # Moonshine Tiny, Cori, Silero
$PY voice-lab/make_synth.py ~/.cache/privateassistant-wake/synth 3 # synthetic takes, voices split train/test
$PY voice-lab/wake_compare.py teach                                # labels, the app's result, leave-one-out profiles
$PY voice-lab/wake_compare.py run baseline 4                       # also: beam, catchup, twostage
$PY voice-lab/oww_train.py features && $PY voice-lab/oww_train.py train synth && $PY voice-lab/oww_train.py train owner
$PY voice-lab/wake_compare.py run oww 4 && $PY voice-lab/wake_compare.py report
$PY voice-lab/teach_check.py before; $PY voice-lab/teach_check.py after; $PY voice-lab/teach_check.py phases   # the app's teaching, mirrored
$PY voice-lab/kws_dead_zone.py; $PY voice-lab/kws_feed_size.py; $PY voice-lab/kws_blind_cause.py; $PY voice-lab/wake_cost.py HEAD.onnx
```

A full comparison run takes about 6 hours on the M2 with four processes; one synthetic-voice evaluation about an hour
with three. The Python package is pinned to the app's sherpa-onnx (1.13.8). `voice-lab/wakelab.py` and
`teach_check.py` implement the app's `WakeCalibration`, `WakeVariants` and `WakeTraining` rules: keep them in step.
