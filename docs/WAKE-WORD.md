# Wake word: teaching it your voice

The owner said: "I say 'hey computer' but it doesn't really recognize my accent, so there must be an option to train it in the app, and improve it." This page records how the wake word works, what was measured on the Mac with accented synthetic voices (27 November 2026), what was built (Settings → Voice → Teach it your voice), and what a real model fine-tune would cost. As agreed with the owner, there are no hand-written rules or accent spellings: everything the tablet learns comes from the user's own recordings and the wake model itself.

## How the wake word works

`WakeDetector` runs sherpa-onnx's `KeywordSpotter` with the open-vocabulary model `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01`, a 3.3 M-parameter streaming zipformer transducer with 500 BPE pieces. The phrase is split into those pieces (`WakePhraseTokenizer`: "hey computer" is `▁HE Y ▁COMP U TER`) and written to `files/keywords.txt`. The spotter fires when the beam search holds that piece sequence with an average piece probability above the bar (`#threshold`). The bar comes from the Sensitivity slider: 0.05 + 0.40 × s, so 0.25 by default, and 0.4 of that for phrases of three pieces or fewer.

A keyword file may hold several lines with the same name, each with its own bar. A spotter stream can also be given its own keyword lines (`createStream(keywords)`), which makes scoring cheap, because no file has to be rewritten.

## What was tried

### 1. Hearing the phrase the way the model hears this speaker

The spotter's encoder, decoder and joiner load as an ordinary streaming recogniser (`OnlineRecognizer`, Python and the Android 1.13.8 API alike). Decoding with it gives readable text even though the model is tiny. The model's own test recording came out as "AFTER EARLY NIGHTFALL THE YELLOW LAMPS WOULD LIGHT UP HERE AND THERE THE SQUALID QUARTER OF THE BRAFFLES", one word wrong. So the user's takes can be decoded into the model's own pieces. For the German voice Anna, "hey computer" came out as `▁HAD ▁A ▁COMP U TER` or `▁HAVE ▁YOU ▁COMP U TER`. For the French voice Thomas it came out as `▁ Y ET ▁COMP U TER` or `▁YOU ▁COMP U TER`.

The recogniser returns the word-start mark `▁` as a space, so it has to be turned back (`WakeVariants.fromRecognised`). Greedy and beam search (4 paths) are both used; they often agree.

- **Decoded spellings work, with a guard.** A spelling the model heard in at least two of the six takes becomes an extra keyword line for the same `@wake`. Spellings heard only once are dropped. They are usually a cough or a swallowed word, and they only add false wakes.
- **A larger boost does not help.** For Thomas the standard spelling scored 0 on every take at boost 1, 2, 3 and 4 (`voice-lab/boost_probe.py`): the path never survives the beam. For most strongly accented voices, a lower threshold alone cannot help.
- **The danger is a common word before the last word.** `▁YOU ▁COMP U TER` caught Thomas's takes, but it also fired on "I bought a new computer yesterday" in 12 of 20 voices, at scores up to 0.85 (`voice-lab/neg_probe.py`). Negatives that contain the phrase's last word are what rule such spellings out.

### 2. Calibrating the bars from data

Every spelling (the standard one and the decoded ones) is scored on every recording. The score is the highest bar at which that one line still fires, found by halving in 7 steps. This is exact, because the search does not depend on the bar; the bar only decides whether a match counts. Recordings:

- **positives:** the user's 6 takes of the phrase;
- **negatives in the user's voice:** the phrase's last word said alone ("Computer"), in a sentence ("The computer is over there."), and a few words of ordinary talk;
- **negatives in the tablet's own voice:** the bundled Piper voice says the last word after common short words: "the computer", "a new computer", "do you have a computer", 14 sentences at two speeds (`WakeCarriers`). These are built from the phrase, so any phrase works.

`WakeCalibration` then decides:

- Each take goes to the spelling that separates it best from that spelling's loudest negative.
- A take that no spelling separates by at least 0.08 is given up.
- A spelling that catches no take best is dropped. The standard spelling always stays, for the rest of the household.
- A kept spelling's bar sits midway between its loudest negative and the weakest take it separates safely. The bar stays between 0.05 and 0.6.
- One person's takes may lower the standard spelling's bar, but never raise it.

The result is used when more than half of the takes are caught.

### Results

Proxy set (`voice-lab/make_audio.py`): there are no recordings of the owner, so each of 20 synthetic voices stands in for one user. Sixteen are accented: macOS voices of other languages reading English (German, French, Italian, Spanish, Portuguese), eSpeak NG with those languages' rules, and Indian English. Four are native English, including the app's own Piper voice. Each voice has:

- 6 enrolment takes at speeds 150–250 words a minute;
- 3 calibration sentences, and the two own-voice confusers;
- a held-out test of 15 positives: 6 at other speeds with ±8 % speed perturbation, the same 6 with TV speech mixed in at 10 dB SNR, and 3 with a command in the same breath;
- 13 held-out ordinary sentences, many with "hey" or "computer" in them.

False wakes are also counted on the other 19 voices' sentences (285 per voice) and on 6 minutes of TV-like speech by 9 other voices. Calibration and test never share a recording.

Held-out results, 20 voices, 15 test takes each (27 November 2026; `voice-lab/evaluate.py`, as the app does it):

| Config | Caught, accented (16 voices) | Caught, native English (4) | with TV at 10 dB | phrase + command | False wakes, own voice | False wakes, other voices | TV fires (6 min) |
|---|---|---|---|---|---|---|
| today | 31/240 (13 %) | 57/60 (95 %) | 32/120 | 21/60 | 1/260 | 38/5700 (0.7 %) | 0 in 20 runs |
| low-fixed | 36/240 (15 %) | 57/60 (95 %) | 35/120 | 21/60 | 2/260 | 57/5700 (1.0 %) | 0 in 20 runs |
| calibrated | 34/240 (14 %) | 57/60 (95 %) | 33/120 | 21/60 | 2/260 | 42/5700 (0.7 %) | 0 in 20 runs |
| personal | 124/240 (52 %) | 57/60 (95 %) | 57/120 | 47/60 | 3/260 | 66/5700 (1.2 %) | 0 in 20 runs |

The configurations are:

- **today:** the standard spelling at 0.25, as shipped.
- **low-fixed:** the standard spelling at 0.12 for everyone.
- **calibrated:** the standard spelling only, with its bar chosen from the user's takes.
- **personal:** what was built, the standard spelling plus the decoded spellings, each with its own bar.

Own voice means the 13 held-out sentences in the user's voice; other voices means 285 sentences by the other 19 voices. The standard spelling alone already wakes on three of the latter ("put the computer on the table", "they computed the total twice", "hey, come here please"), so 2–3 of each row's count are a floor.

Per voice:

| Voice | Accent | today | calibrated | personal | personal: own / others' false wakes, TV | Spellings added |
|---|---|---|---|---|---|---|
| say-anna-de | de | 12/15 | 14/15 | 13/15 | 0 / 3, 0 | `▁HAD ▁A ▁COMP U TER` |
| say-eddy-de | de | 0/15 | 0/15 | 12/15 | 0 / 2, 0 | `▁HIGH ▁COMP LE TE`, `▁HIGH ▁COMP AN Y ▁WITH ▁A` |
| say-thomas-fr | fr | 0/15 | 0/15 | 3/15 | 0 / 3, 0 | `▁ Y ET ▁COMP U TER` |
| say-jacques-fr | fr | 0/15 | 0/15 | 12/15 | 0 / 4, 0 | `▁E G G LE ▁THROUGH ▁THE`, `▁E QU AL ▁TO ▁IT`, `▁E QU AL ▁TO` |
| say-alice-it | it | 2/15 | 2/15 | 9/15 | 1 / 6, 0 | `▁AND ▁YOU ▁COMP U TE` |
| say-eddy-it | it | 0/15 | 0/15 | 0/15 | 0 / 2, 0 | – |
| say-monica-es | es | 5/15 | 6/15 | 12/15 | 1 / 2, 0 | `▁HE ▁CAN ▁BUILD ▁IT`, `▁HERE ▁YOU ▁CAN ▁BUILD ▁IT` |
| say-eddy-es | es | 0/15 | 0/15 | 7/15 | 0 / 3, 0 | `▁E IGHT ▁HUNDRED` |
| say-joana-pt | pt | 0/15 | 0/15 | 0/15 | 0 / 2, 0 | – |
| say-luciana-ptbr | pt | 0/15 | 0/15 | 0/15 | 0 / 2, 0 | – |
| espeak-de | de | 1/15 | 1/15 | 12/15 | 1 / 2, 0 | `▁HIGH ▁COMP U TER` |
| espeak-fr | fr | 0/15 | 0/15 | 9/15 | 0 / 14, 0 | `▁AND ▁COMP U TER` |
| espeak-it | it | 0/15 | 0/15 | 8/15 | 0 / 3, 0 | `▁AND ▁YOU ▁COME ▁THROUGH ▁THERE` |
| espeak-es | es | 0/15 | 0/15 | 0/15 | 0 / 2, 0 | – |
| espeak-pt | pt | 0/15 | 0/15 | 14/15 | 0 / 4, 0 | `▁A C CO M P LE ▁THERE` |
| say-rishi-in | en-IN | 11/15 | 11/15 | 13/15 | 0 / 2, 0 | `▁HE ▁COMP U TER` |
| say-daniel-gb | en-GB | 15/15 | 15/15 | 15/15 | 0 / 3, 0 | `▁HOW ▁YOU ▁COMP U TER` |
| say-samantha-us | en-US | 14/15 | 14/15 | 14/15 | 0 / 2, 0 | – |
| say-moira-ie | en-IE | 14/15 | 14/15 | 14/15 | 0 / 3, 0 | `▁FA KE ▁COMP U TER` |
| piper-lessac-us | en-US | 14/15 | 14/15 | 14/15 | 0 / 2, 0 | – |

An earlier run differed in two ways. It used the first, smaller carrier set (8 sentences, without "a new computer" and the other adjectives), and it gave each spelling a bar from only the takes it caught best. That run caught 119 of 240 accented takes, with 5 of 260 own-voice false wakes, 63 of 5700 other-voice false wakes, and 2 TV fires. Thomas's `▁YOU ▁COMP U TER` alone caused 2 own-voice false wakes, 14 other-voice false wakes and both TV fires.

The current carrier set includes "a new {w}", and one test sentence is "I bought a new computer yesterday". That sentence's counts are therefore somewhat flattered; the other 12 test sentences share no carrier.

What this says:

- **For a native speaker nothing changes.** The standard spelling already catches 57 of 60, and teaching keeps that.
- **For strongly accented speech, the threshold is not the problem.** For 11 of 16 accented voices the standard spelling caught none of the test takes, even with its bar calibrated. "Calibrated threshold only" barely helps: 34 against 31 of 240.
- **The decoded spellings are what work.** Accented takes caught rose from 31 to 124 of 240 (13 % to 52 %). With the TV on they rose from 32 to 57 of 120, and said in one breath with a command from 21 to 47 of 60. The cost was 3 own-voice false wakes in 260 (was 1), 66 in 5700 other-voice sentences (was 38, i.e. 1.2 % against 0.7 %), and none in 20 × 6 minutes of TV. One spelling accounts for most of the extra: eSpeak French's `▁AND ▁COMP U TER` wakes on "he can compute it in his head" in 11 voices. Ordinary talk with the last word in it remains the risk, so the on-tablet test counts false wakes.
- **They do not help everyone.** Four voices (the Italian and both Portuguese macOS voices, and Spanish eSpeak) were decoded differently in every take, so no spelling was heard twice and nothing was added. Teaching again with recordings kept (12 takes) gives those a second chance.
- **Synthetic speech is not a person.** Each voice says the phrase almost identically every time, which flatters spellings learned from six takes. Real takes vary more, so expect fewer catches per spelling and more value from teaching twice. The false-wake checks are short: 6 minutes of TV, not hours of household noise.

## What was built

**Settings → Voice → Teach it your voice** (`ui/TeachWake.kt`, `voice/wake/`; screenshots `docs/ux/proposed/86-teach-*.png`).

1. **Intro.** "If it doesn't wake when you say “Hey computer”, teach it how you say it. You say the phrase 6 times, then a few words. It takes about two minutes." It has a Start button and a switch, **Keep the recordings on this tablet**, off by default: "Teaching it again then adds to them. They never leave the tablet."
2. **Takes.** The screen shows "Take 3 of 6" and "Say “Hey computer”" with a big button, **Tap, then say “Hey computer”**. Nothing is recorded until the tap. Then it shows "Listening…" with a live level bar, and the take ends when the speaker pauses or at a second tap ("Tap when you've finished"). "Say the last one again" re-records the previous take, and "Stop" leaves without changing anything.
   - Nothing heard gives "I didn't hear anything. Say it again."
   - A take over 4 s gives "That was longer than “Hey computer”. Say just the phrase."
   - Then come "Now say just “Computer”", "Now say “The computer is over there.”" and "Now say anything, the way you talk in the kitchen" (this last one can be skipped).
3. **Working.** "Working out how you say it…" with a progress bar. The user may leave the page meanwhile.
4. **Result**, in plain words:
   - "Caught 6 of 6. It now also listens for the way you say it." (spellings were added)
   - "Caught 5 of 6. It is now tuned to your voice." (bars only)
   - "Caught 4 of 6. It is tuned to your voice; teaching it again somewhere quieter may catch more."
   - "Caught only 2 of 6, so nothing was changed. Try again closer to the tablet, with the TV off." (with a Try again button)
5. **Once taught.** The Voice page row says "Taught", and the page says, for example, "Taught: it caught 6 of 6, and it also listens for 2 more ways you say it." It offers **Teach it again**, **Reset to standard** (asks first, then deletes the personal spellings and any recordings) and **Delete my recordings** (keeps what was learnt).

**How it fits the voice loop.** Takes are recorded by the voice loop itself (`VoiceController.beginTeaching` / `recordTake` / `finishTake` / `endTeaching`, with `TapTake`). Between takes the microphone audio only fills a 0.3 s ring, so a take starts at the tap with 0.3 s of pre-roll, and a phrase begun just before the tap registers is not clipped. It uses the same `AudioRecord` (VOICE_COMMUNICATION, with the echo canceller and noise suppressor) and the same Silero voice detection that listening uses. So the takes sound exactly like what the detector hears, and the microphone is never opened twice. While teaching, the wake phrase is not listened for, and the detector is reset afterwards.

The analysis runs off the main thread with its own small instances of the wake model (`SherpaWakeModel`, about 20 MB, released afterwards). The voice loop then restarts and writes the keyword file from the standard spelling plus the profile (`WakeKeywords.file`), for example:

```
▁HE Y ▁COMP U TER #0.2500 @wake
▁HIGH ▁COMP LE TE #0.1460 @wake
```

**Sensitivity.** The slider still works. It multiplies every calibrated bar by 0.5 (Sensitive) to 1.5 (Strict), and is 1.0 in the middle. The standard spelling follows the slider exactly as before, unless the user's takes lowered it.

**Changing the wake phrase** makes the profile stale. When the detector next starts, it deletes the profile with its recordings (`PersonalWakeStore.forPhrase`), and the phrase is listened for in the standard way.

**Where audio lives.**

- **Recordings off (the default):** the takes exist only in memory during teaching. Only `personal.json` is saved: the spellings and bars, no audio.
- **Recordings on:** the user's takes (16-bit PCM, about 32 KB a second) are kept in Android's no-backup folder, `noBackupFilesDir/wake/recordings/`, and are not included in any backup (the app has `allowBackup="false"` as well). "Teach it again" then calibrates on up to 18 takes from all sessions. They are kept also when teaching made no profile ("Caught only …"), with a `phrase.txt` saying which phrase they are of, so the next teaching adds to them and a poor result can be looked into. "Delete my recordings", "Reset to standard", turning the switch off, and changing the wake phrase each delete the files.

Nothing is sent anywhere, and the logs carry only counts and times.

## Keeping it improving in use: what was not built, and why

The brief suggested learning from misses (the user taps the microphone after the phrase failed) and from false wakes (the user cancels). Both were left out deliberately:

- **A tap after a miss is a weak label.** People also tap without having said the phrase. Turning such audio into a positive would need a check: for example, keep a 4 s ring and score it against the spellings, and accept it only above half the bar. Measuring that check needs real household audio.
- **A cancel is not a clean false wake.** People cancel genuine wakes when they change their mind. One wrong negative raises a bar above the user's own takes and silently undoes the teaching.
- **Privacy.** Both would mean recording audio the user did not knowingly give, at moments they did not choose.

What does exist is explicit improvement. With "Keep the recordings" on, every "Teach it again" adds 6 takes (up to 18) and recalibrates on all of them. The natural next step, after the on-tablet test shows how real takes behave, is an opt-in "That was me" button on the "Didn't catch that" notice. It would record the user's next wake phrase as a take.

## Is a real fine-tune worth it?

Not now. The two candidates:

| | Zipformer KWS fine-tune (icefall/k2) | openWakeWord or microWakeWord custom model |
|---|---|---|
| What | Continue training the 3.3 M model on the user's takes plus negatives, export the streaming ONNX again (icefall's gigaspeech KWS recipe has a fine-tune stage) | A small classifier on fixed speech embeddings, trained on thousands of synthetic takes (Piper voices) plus negatives, with the user's takes mixed in |
| Data | 50–200 takes by the user, plus hours of general negatives (GigaSpeech or LibriSpeech subsets) to avoid forgetting | Thousands of synthetic takes (generated) and the standard negative sets; user takes optional |
| Cost | k2 has no Apple-GPU build: CPU training on the Mac, hours per run; 2–4 days of work, including export and checking the ONNX against the app's sherpa-onnx | About 1–2 days of training work, plus a new runtime in the app (ONNX Runtime or TFLite, with feature extraction) and a second always-on model |
| Privacy | Takes must be copied to the Mac (with consent, local network only) | Can be trained without the owner's audio; better with it |
| Expected gain | The only option that changes how the model hears the accent; likely the largest gain for voices whose spellings are unstable | Good for a fixed phrase; it loses the open vocabulary (each phrase is a training run) |

Do this only if the on-tablet test shows the owner still below about 8 caught in 10 after teaching twice. The fine-tune is the better of the two, because it keeps one model, one runtime and any phrase.

## Model comparison on the owner's voice (27 November 2026)

The owner (Spanish accent) taught "Hey computer" with "Keep the recordings" on, and reported that it "doesn't work quite well". The app said it caught 4 of 6. The takes were copied to the Mac with the owner's consent. They stay in `~/.cache/privateassistant-wake/`, and nothing from them is in git. The scripts are in `voice-lab/` (see Reproducing below).

### What went wrong in the teaching itself

- **A negative slot held the wake phrase.** The clip recorded for "Now say just 'Computer'" is a seventh "hey computer". Both the wake model, used as a recogniser, and Moonshine hear it as exactly the phrase. The next clip holds "Computer. The computer is over there.", and the last one "The computer is over there.". So the owner answered one prompt behind. Calibration treated that seventh take as a negative. It scores 0.61 on the standard spelling, above most real takes, so 2 takes were given up. The `▁TAKE ▁COMP U TER` spelling ("take" for the owner's "hey") was kept at 0.42. `wake_compare.py teach` reproduces this result exactly: 4 of 6, the same spelling, bar 0.421 against the app's 0.425. With the labels checked, all 7 takes are caught and the spelling's bar is 0.16.
- **The clean takes were not the problem.** Each take, scored on its own, reaches 0.50–0.70 on the standard spelling. That is well above the 0.25 bar.
- **Lowering the bar does nothing.** In real conditions the standard spelling at 0.15 caught exactly what it caught at 0.25. The path drops out of the 4-wide beam search, so it never reaches the bar.

### How it was tested

- **Owner positives.** The 6 prompted takes plus the seventh, unprompted one. Each was tested in 10 conditions:
  - clean;
  - far: a simulated 1–4 m kitchen room, made with pyroomacoustics, with test rooms kept separate from training rooms;
  - another voice 10 dB below (LibriSpeech test-clean);
  - TV-like speech 5 dB below;
  - Spanish speech 10 dB below (FLEURS es_419);
  - far, with speech 10 dB below;
  - fan noise 5 dB below;
  - 0.9× or 1.1× speed;
  - followed at once by more of the owner's speech;
  - after 25 s of other speech that carries on under the take.
  
  Each non-clean condition had 3 variants, so there are 196 trials. Each trial starts with 1.7–3 s of room sound; see the blind slot below for why. Learned detectors are tested only on takes they were not trained on: the bars of the taught profiles and the openWakeWord heads come from the other 6 takes (leave one out).
- **Secondary positives.** Synthetic takes by held-out Piper voices: 200 accented takes (L2-ARCTIC speakers whose first language is Spanish, Arabic, Hindi, Korean, Mandarin or Vietnamese; Spanish es_MX/es_AR voices; Portuguese), plus native voices. Also the earlier proxy set (macOS and eSpeak voices, a different TTS family): 180 takes.
- **Negatives.**
  - The owner's two non-phrase clips in every condition: 56 clips.
  - 541 confuser clips with "computer", "hey" and similar sounds, said by held-out voices.
  - 1.8 h of LibriSpeech test-clean and 0.7 h of FLEURS Spanish, each fed as a continuous stream.
  - 5 minutes of the TV proxy.
  - For openWakeWord only, its own 10.7 h false-positive set (dinner-party, conversational and music audio).
- **Uncertainty.** The intervals resample the 7 takes, not the trials. They are still optimistic, because all the takes come from one session, one day and one microphone. The noise is added after the tablet's noise suppressor, which makes noisy conditions harder than in real use.

### Results

| Detector | Owner caught (196 trials) | 95 % interval | Owner's other talk, false (56) | Accented synthetic (200) | Proxy set (180) | Confusers, false (541) | English speech, false/h | Spanish speech, false/h | Latency after the phrase |
|---|---|---|---|---|---|---|---|---|---|
| A0 today: standard @0.25, beam 4 | 46 % | 37–56 % | 0 | 34 % | 23 % | 0 | 0 | 0 | ~0 |
| A1 the saved profile (as taught) | 49 % | 41–57 % | 0 | 34 % | 23 % | 3 | 0 | 0 | ~0 |
| A2 re-taught with labels checked (LOO) | 52 % | 44–59 % | 0 | 35 % | 23 % | 4 | 0 | 0 | ~0 |
| A4 standard @0.25, beam 16 | 69 % | 64–75 % | 3 | 52 % | 44 % | 8 | 0 | 1.4 | ~0 |
| A5 standard @0.25, beam 32 | 77 % | 73–80 % | 4 | 55 % | 49 % | 15 | 0 | 2.9 | ~0 |
| A6 re-taught (LOO), beam 16 | 74 % | 70–79 % | 12 | 52 % | 44 % | 16 | 0 | 1.4 | ~0 |
| A7 today + catch-up pass | 58 % | 49–67 % | 0 | 42 % | 33 % | 1 | 0 | 0 | ~0; +0.7 s when recovered |
| **A8 beam 16 + catch-up pass** | **81 %** | **74–86 %** | 3 | 64 % | 63 % | 10 | 0 | 1.4 | ~0; +0.7 s when recovered |
| A9 beam 32 + catch-up pass | 87 % | 84–90 % | 4 | 70 % | 69 % | 17 | 0 | 2.9 | ~0; +0.7 s when recovered |
| B1 beam 16 @0.10 + Moonshine Tiny check | 10 % | 6–14 % | 0 | 2 % | 2 % | 0 | 0 | 0 | +270 ms CPU per check |
| C openWakeWord, synthetic takes only, @0.5 | 99 % | 97–100 % | 22 | 91 % | 92 % | 84 | 17 | 13 | before the phrase ends |
| C openWakeWord, synthetic only, @0.999 | 96 % | 91–99 % | 6 | 87 % | 81 % | 24 | 2.7 | 1.4 | before the phrase ends |
| C openWakeWord + owner's takes (LOO), @0.99 | 95 % | 92–98 % | 7 | 86 % | 78 % | 20 | 1.1 | 1.4 | before the phrase ends |
| **C openWakeWord + owner's takes (LOO), @0.999** | **93 %** | **88–97 %** | 5 | 82 % | 68 % | 10 | 0.55 | 0 | before the phrase ends |
| C synthetic only, second round on mined hard negatives, @0.999 | 98 % | 96–100 % | 21 | 90 % | 91 % | 65 | 9.3 | 7.3 | before the phrase ends |

The other columns:

- **TV proxy (5 minutes, with "computer" in 4 sentences).** No zipformer configuration fired. openWakeWord fired 1–3 times.
- **openWakeWord's own 10.7 h false-positive set** (dinner party, conversation, music). It applies only to openWakeWord: 0.84 false wakes an hour with the owner's takes at 0.999, 2.5 an hour synthetic-only at 0.999, and 12.7 an hour at 0.5.
- **Latency.** A zipformer wake comes within about 0.1 s of the phrase's end. openWakeWord fires 0.3–0.5 s before the take ends, during "-puter".

Per condition (owner takes; 7 trials clean, 21 in each other condition):

| Detector | clean | far | speech 10 dB | TV 5 dB | Spanish 10 dB | far + speech | fan 5 dB | tempo | then more talk | after 25 s of talk |
|---|---|---|---|---|---|---|---|---|---|---|
| A0 today | 6 | 8 | 10 | 3 | 7 | 4 | 13 | 13 | 19 | 8 |
| A4 beam 16 | 7 | 11 | 14 | 12 | 14 | 9 | 15 | 15 | 20 | 19 |
| A8 beam 16 + catch-up | 7 | 18 | 14 | 12 | 17 | 10 | 20 | 21 | 20 | 19 |
| A9 beam 32 + catch-up | 7 | 20 | 17 | 17 | 17 | 12 | 20 | 21 | 20 | 19 |
| C openWakeWord + owner's takes @0.999 | 7 | 21 | 20 | 13 | 21 | 17 | 21 | 21 | 21 | 20 |

Per take (28 trials each): A8 caught 24, 19, 20, 24, 24, 22 and 25. openWakeWord with the owner's takes at 0.999 caught 27, 27, 24, 23, 26, 27 and 28. It catches more on 6 of the 7 takes.

Cost and fit:

| | Zipformer KWS (today, any beam) | + catch-up pass | openWakeWord |
|---|---|---|---|
| Always-on CPU, M2 core (`wake_cost.py`) | 4.8–5.3 % (beam 4 / 16 / 32) | + Silero VAD while idle (already in the app; about 1 % of a core) and 25 ms per short segment | 5.9 % (melspectrogram + embedding + head) |
| Tablet estimate (MT8189, its big cores about 2.5× slower per core than the M2) | about 12–13 % of one big core | about 14 % | about 15 % |
| Model files | 20 MB (fp32, shipped) | none | 1.1 MB melspectrogram + 1.3 MB embedding (Apache-2.0) + 0.2 MB head per phrase |
| Runtime | sherpa-onnx (shipped) | sherpa-onnx | ONNX Runtime Java (`onnxruntime-android`, already in the version catalog). sherpa-onnx's AAR bundles its own `libonnxruntime.so` (1.28.2), so the build needs `pickFirst` and the newer library. Alternatively the TFLite versions with the LiteRT interpreter; the app's LiteRT-LM is for the language model and does not expose a generic interpreter |
| Any phrase | yes (open vocabulary) | yes | no: one trained head per phrase (about 1.5 h on the Mac CPU, mostly feature extraction) |

The table reads as follows:

- **The beam is the cheapest large gain.** It needs no new model and no teaching. With beam 16, more trials were caught for every one of the 7 takes: 19, 18, 16, 20, 21, 19 and 23 of 28, against 10, 9, 8, 16, 15, 14 and 19 at beam 4. The cost is a few false wakes on sentences that have "computer" in them. There were no false wakes on 1.8 h of English read speech, and one in 0.7 h of Spanish speech. It costs no CPU: the encoder dominates, and beams 4, 16 and 32 all ran at 21× real time on one M2 core.
- **The catch-up pass fixes the blind slot** described in the next section. With it, beam 16 goes from 69 % to 81 %, with almost no extra false wakes, because the second look uses the same model and bar.
- **The personal spellings add little once the beam is wide**, and they add false wakes. A6's `▁TAKE ▁COMP U TER` at 0.16 fires on 12 of the owner's 56 "The computer is over there." clips.
- **A Moonshine Tiny check does not work as a second stage.** Moonshine returns nothing for most 2 s windows that hold only the wake phrase (2 of the 6 clean takes even with padding). So it rejects real wakes.
- **openWakeWord catches the most, and wakes falsely the most.** A small head trained on synthetic takes catches 96 % of the owner's trials without ever hearing the owner; with the owner's takes (held out) at 0.999 it catches 93 %. Its false wakes on general audio are about 0.5–0.8 an hour at 0.999, against 0 for the zipformer configurations in the same 1.8 h of speech. It also fires on the owner's own "The computer is over there." (5 of 56) and on the TV proxy. A second training round on mined hard negatives (with 360 h of ACAV instead of 180 h) made it worse, not better. The likely cause is that our 180–360 h of negatives is a tenth of what openWakeWord's own recipe uses (2000 h). So openWakeWord's false-wake rate here is an upper bound that more negative data could bring down; that is not yet shown.

### The spotter's blind slot (a real bug, in sherpa-onnx 1.13.8's keyword spotter)

A wake phrase whose speech starts at certain moments is never caught, whatever the speaker. To reproduce it, run `voice-lab/kws_dead_zone.py`. It uses 8 native-voice takes, each caught normally. When the speech starts 1.4–1.5 s into a fresh stream after near-silence, 0 of 8 are caught; 0.1 s earlier or later, 7–8 of 8. The same happens at 3.0–3.1 s and 4.6–4.7 s: a slot 0.2 s wide, every 1.6 s.

- **It does not depend on how the audio is fed.** Pieces of 160 to 5120 samples give the same table (`kws_feed_size.py`).
- **The encoder still hears the phrase.** The same model, run as a plain recogniser, hears the phrase in the slot; the spotter misses it (`kws_blind_cause.py`).
- **Cause.** `KeywordSpotterTransducerImpl::DecodeStreams` resets a stream by itself after 1.5 s of trailing blanks ("it resets automatically after detecting 1.5 seconds of silence"). The reset re-initialises the encoder states. A phrase that starts just before such a reset loses its beginning.
- **Feeding silence first or calling `reset_stream()` does not help.** Both only move the slot.
- **In the app.** The stream starts afresh whenever the tablet returns to listening: after every answer, after "I didn't hear anything", after teaching, and after each wake. In a quiet kitchen the reset then repeats every 1.6 s until someone speaks. So a phrase said after a pause can land in the slot. For these takes that is about 1 in 8; it should be about the same for any voice. A phrase repeated about 1.5 s after a failed wake is the worst case.
- **The fix measured here: a catch-up pass.** When voice detection closes a short speech segment (3 s or less) and the spotter did not wake during it, the segment is run through a second, fresh spotter stream, starting 0.3 s before the speech. A stream that starts just before the speech is never in the slot. The cost is about 25 ms of CPU per short segment, plus the voice detection, which the app already runs while listening. A wake found this way comes about 0.7 s after the phrase, when voice detection closes the segment.
- **A second always-on stream 0.8 s behind does not fix it.** Both streams' silence counters line up again after any speech.
- **The proper fix is in sherpa-onnx (Apache-2.0).** The automatic reset should clear the hypotheses and keep the encoder states. That needs our own build of the library, or an upstream fix.

### Other phrases

The owner also tried "topo" (taught 1 of 6) and "jarvis" (0 of 6, twice). Spanish Piper voices saying them were caught as follows:

| Phrase | Beam 4 | Beam 16 |
|---|---|---|
| "jarvis" | 1 of 20 | 3 of 20 |
| "hey jarvis" | 0 of 20 | 1 of 20 |
| "topo" | 0 of 20 | 0 of 20 |

The model hears them as "CUTIES", "DEVAS" and "DOPA". A Spanish "Jarvis" is closer to /ˈxarβis/. Words that are rare in English audiobooks and podcasts (the model was trained on GigaSpeech) are beyond this 3.3 M model, with or without teaching. A fixed-phrase model is the realistic route for such phrases. With the scripts here, a new phrase costs about 15 minutes of synthetic takes, about an hour of feature extraction and a few minutes of training on the Mac's CPU. The owner's takes for that phrase are optional.

Mic contention may also have played a part. Until 27 November, Amazon's Alexa held the assistant role on the tablet and ran its own hotword detector on the microphone, and Android silenced one of our recordings during teaching. Hit rates from before that day may be lower for that reason.

### Recommendation

Keep the zipformer model, and fix how it is run. Do this in three steps, each measurable on the tablet.

1. **Beam 16** (`maxActivePaths = 16` in `WakeDetector`, and in `SherpaWakeModel`'s spotter so that teaching scores the same way). It is a one-line change with no new model and no CPU cost. For the owner it raised 46 % to 69 % (64–75 %), and every take improved. Beam 32 catches more (77 %) but doubles the false wakes on "computer" sentences (15 of 541 against 8) and on Spanish speech. Start with 16.
2. **The catch-up pass for the blind slot** (`VoiceController` / `WakeDetector`):
   - keep the Silero voice detection running while waiting for the wake phrase;
   - when it closes a segment of 3 s or less in which the spotter did not wake, feed the segment, from 0.3 s before it, to a fresh stream of the same spotter (one extra `createStream`, no extra model);
   - on a hit, start listening, without the chime when the user is still talking.
   
   With beam 16 this gives 81 % (74–86 %), with 3 own-voice and 10 confuser false wakes out of 597 clips and none in 1.8 h of English speech. It also helps every user, because the slot is independent of the voice. Report the reset to sherpa-onnx upstream.
3. **Fix the teaching**:
   - re-ask a "Computer" or sentence clip that the model hears as exactly the phrase. Here it turned a 7-of-7 teaching into "4 of 6" and a bar of 0.42;
   - score each clip with 2 s of room audio before it, which is more like real use and stays out of the blind slot;
   - keep a personal spelling only when its bar stays clear of the owner's own "computer" sentences at the wide beam. A6 shows that the low `▁TAKE` line at beam 16 costs 12 own-voice false wakes for 5 more points.

**openWakeWord is the next experiment, not the next change.** It caught the most (93 % with the owner's takes held out, 96 % without them), and it is the only route to phrases this model cannot hear ("jarvis", "topo"). But it woke falsely about once every 1–2 hours of talk and on the TV proxy, and it needs a second runtime and one training per phrase. Before shipping it:

- train with more negative audio: the full 2000 h of openWakeWord features, or kitchen recordings the owner chooses to give;
- run it in shadow mode on the tablet for a few days, logging only counts, next to the zipformer, to measure real false wakes an hour.

**A zipformer fine-tune (icefall) is not needed now.** Steps 1–2 bring the owner to about 8 in 10 in hard conditions without new training. If the on-tablet test stays below that: k2 has no Apple GPU build, so it means CPU training on the Mac, 50–200 owner takes, GigaSpeech or LibriSpeech negatives against forgetting, and checking the exported ONNX in sherpa-onnx. That is 2–4 days of work for an uncertain gain, and it keeps the blind slot unless sherpa-onnx is fixed.

### What was changed after the comparison (28 November 2026)

Steps 1–3 shipped together.

- **Beam 16.** `WakeKeywords.BEAM` is used by `WakeDetector` for listening and by `SherpaWakeModel` for teaching, so taught bars mean the same as the bars listened with. The barge-in detector, which runs while the tablet talks, keeps beam 4 (`BARGE_IN_BEAM`), the width its stricter bar was measured at.
- **The catch-up pass.** `WakeCatchUp` (pipeline, plain Kotlin) is fed what the idle loop feeds the spotter, through the idle loop's own Silero. Listening resets that Silero at every turn, so the catch-up pass starts afresh too. When a stretch of 0.4–3 s of speech closes without a wake, `WakeDetector.check` runs it, from 0.3 s before it, through a fresh stream of the same spotter: the same model, keyword lines and bars. A hit starts listening exactly as a wake does, with the seed and the phrase's end, so a command said in the same breath is kept. It never runs while the tablet talks or while teaching. The log says `Wake: caught by the catch-up pass (C of L second looks so far)`, counts only. `WakeCatchUpTest` checks it against a fake spotter that has the real one's blind slot.
- **Teaching:**
  - A "Computer", sentence or talk clip that the wake model hears as exactly the phrase is asked for again ("That sounded like “Hey computer”. Say just “Computer”."). One from earlier kept recordings is left out of the negatives.
  - Every clip is scored after 2 s of silence, as a phrase said in a quiet kitchen is heard. That is also clear of the blind slot. (This was wrong, and was replaced the same night: see "Tonight's 2 of 12" below.)
  - A personal spelling is kept only if its bar is at least the standard spelling's default of 0.25 (`WakeCalibration.PERSONAL_MIN`). A lower one is dropped, and its takes go to the other spellings or are given up.
  - Profiles record the beam they were taught at. One from before (the tablet's, with `▁TAKE ▁COMP U TER` at 0.37 and the standard spelling at 0.20, saved without the field) is not listened with, and the Voice page says "Teach it again".

**Does the owner need to teach again after installing? Yes, once.** Until then the tablet listens for the standard spelling at beam 16 with the catch-up pass, which is A8 above: 81 % in the Mac conditions. With "Keep the recordings" on, teaching again uses the old takes too. The misplaced seventh "hey computer" in them is now left out of the negatives, and the old personal spelling is measured again at the new beam.

Ignoring the old profile is measured, not assumed (`wake_compare.py run tablet`). The tablet's profile at beam 16 catches 145 of 196, but fires on 11 of the owner's 56 non-phrase clips, against 3 for the standard spelling alone (A4). Those are mostly "The computer is over there." in the noisy conditions. The profile's own bar of 0.37 was set at beam 4, where that spelling scored lower on those clips. With the standard spelling at 0.25 instead of 0.20 it is the same (142 caught, 11 false). Its 145 is also flattered, because it was taught on these very takes. Teaching again at beam 16 measures the spelling on the owner's "computer" clips at the same beam, and drops it if it cannot be kept above them.

### Tonight's 2 of 12, and the fix (28 November 2026)

The owner taught it again on the tablet with "Keep the recordings" on: the 6 takes kept from the first session plus 6 new ones. The log said `WakeTeach: Taught: 2 of 12 caught, 0 spellings, 78362 ms`, so no profile was saved, and the 6 new takes were lost: recordings were kept only with a profile.

**It was the scoring, not the owner's voice, the recording, or speech-to-text.**

- **Teaching never uses the recogniser.** The wake model's own encoder, decoder and joiner, decoded greedily and by beam search, hear the takes as spellings (`SherpaWakeModel.heard`). Its keyword spotter scores them (`fires`). Moonshine and Android's recogniser are not involved.
- **The recordings are read back correctly.** They are 16-bit little-endian at 16 kHz, written ×32767 and read ÷32768. The mirror below reads the same files and reproduces the low count from them.
- **The mirror.** `voice-lab/teach_check.py` mirrors `WakeTraining.analyse` and `SherpaWakeModel` exactly: beam 16, 2 s of silence before each clip, 100 ms pieces, the bars searched by halving, the spellings heard twice, `PERSONAL_MIN`, and the carrier sentences in Cori's voice. On the first session's clips it gives **2 of 6**. On those clips twice, the nearest set to tonight's, it gives **4 of 12**; the tablet's new takes are lost, so 2 of 12 cannot be checked exactly. With the misplaced seventh take relabelled as a take (7 takes), it gives **3 of 7**. The "all 7 takes caught" of the comparison above was measured at beam 4 with no silence before the clips.

**The cause.** Two things combined.

1. **The 2 s lead lands every negative where the spotter fires on it.** At beam 16, a clip's score depends on where it starts in the spotter's 1.6 s reset cycle (`teach_check.py phases`, 0–3.2 s of silence in 0.1 s steps):

   | Clip, standard spelling | Starts at which it fires at or over 0.25 (of 33) | Score at a 2 s lead |
   |---|---|---|
   | Each of the 6 takes | 27–29; under 0.25 only at 1.1–1.5 s and 2.7–3.1 s, the blind slot | 0.43–0.70 |
   | "The computer is over there." (owner) | 8, at 0.4–0.8 s and 2.0–2.4 s | **0.53** |
   | "Computer. The computer is over there." (owner) | 14, at 0.5–1.2 s and 2.1–2.8 s | 0 |
   | 9 of the 28 carrier sentences | 2–16 each (up to 0.63), at 0.4–1.2 s and 2.0–2.8 s | up to 0.45 |
   | Any negative on a fresh stream (0–0.3 s) | never | – |

   On a fresh stream no "computer" sentence fires. 0.4–1.2 s into a cycle, the standard spelling hears "the computer" as "hey computer" at up to 0.6. 2 s of silence is 0.4 s into the second cycle, so every negative was scored at its worst. At beam 4 none of them fires at any start, which is why the first session's 4 of 6 did not show it.

2. **The standard spelling was measured against its loudest negative.** Calibration counted a take only if it beat the loudest negative by 0.08. That meant 0.61 for the standard spelling, whose loudest negative was 0.53, and 0.63 for `▁TAKE ▁COMP U TER` (0.55). Only 2 of the 6 takes reached those. But the standard spelling listens at its default bar (0.25 at the slider's middle) for the whole household, and one person's takes can only lower it (`WakeKeywords.file`). A negative over 0.25 wakes it whether or not anyone taught it. So the live detector catches all six takes, and the calibration said 2 of 6.

The blind slot itself (suspect 1) did not cost a take here: at a 2 s lead every take starts 2.3 s in, clear of it. The unit and format suspect (3) is ruled out above.

**The fix** (`WakeCalibration`, `WakeTraining.analyse`, `SherpaWakeModel.fires`):

- **The standard spelling counts a take against the bar it listens with.** Its takes are measured against the lower of its loudest negative and a margin below its default bar (`WakeTraining.standardBar`). A bar midway at or above the default stays the default. Personal spellings are still measured against their loudest negative, and need at least 0.25 as before.
- **Takes are scored as the catch-up pass hears them.** That is a fresh stream with the take as cut (0.3 s before the speech) and 0.6 s after it, as `WakeDetector.check`. It is never in the blind slot, and it is a look the live detector gives every short phrase the always-on stream missed. So a take counted as caught is one the tablet catches.
- **Negatives are scored at their worst of three starts**: a fresh stream, and 0.5 s and 1 s of silence (`WakeTraining.NEGATIVE_LEADS`). The always-on stream meets ordinary talk anywhere in its cycle, so a personal spelling's bar must clear the negative wherever it lands.

**Cost.** A take is now run without the 2 s of silence, about half the audio per run. A negative is run up to three times, but most carrier sentences never fire, so they cost only the floor check at each start. The time on the tablet (78 s tonight) has not been measured since. The `Taught:` log line gives it.

**Numbers on the owner's takes** (`teach_check.py before|after`):

| Set | Before (a4e8aa3) | After |
|---|---|---|
| First session: 6 takes, its 3 other clips, 28 carriers | 2 of 6 | **6 of 6**, standard spelling at the default bar |
| The same twice (12 takes), close to tonight's | 4 of 12 | **12 of 12**, standard spelling at the default bar |
| 7 takes (the misplaced one relabelled) | 3 of 7 | **7 of 7**, standard spelling at the default bar |

After the fix, `▁TAKE ▁COMP U TER` is not kept. Its loudest negative scores 0.57–0.69 at its worst start, as high as its takes. That is right at beam 16: the standard spelling alone already catches every take (0.47–0.70 on a fresh stream). The comparison above (A4, A8) measured that the wide beam with the standard spelling is most of the gain anyway.

**Now kept, so it can be diagnosed next time:**

- With "Keep the recordings" on, the recordings are kept also when teaching made no profile. The next teaching adds to them.
- The log has a second line, counts only: `WakeTeach: Taught stages: 12 takes: H heard as the phrase, F fired, B over the standard bar, C caught; spellings T tried, K kept; negatives N (L left out as the phrase), O over the standard bar; P takes and Q other clips from before, R carriers`. A low C with a high B is a calibration problem. A low F or B is the recording or the voice.

**Tap, then talk.** Each take now starts with a tap on **Tap, then say “…”**, for the phrase and for the "Computer", sentence and talk steps alike. The tap starts the recording with 0.3 s of pre-roll (`TapTake`). It ends when the speaker pauses, as before, or at a second tap. "Listening…" and the level bar show while it records. Redo, Skip and Stop work as before. The owner no longer has to start speaking within an 8 s window, and nothing is recorded while the prompt is read.

**What the owner does after installing:** teach it once more (6 takes) with "Keep the recordings" on. The first session's 6 takes are still kept on the tablet, because tonight's teaching saved nothing, so it calibrates on 12. Expect "Caught 11 of 12" or "12 of 12", with the standard spelling only. If it says fewer, the stages line in the log shows where they were lost.

### How many more takes would settle it

With 7 takes, the intervals above are about ±6 points for the best configurations, and they cover only one session's variation. A8 and openWakeWord differ by 12 points and by 6 of 7 takes. That is suggestive, not settled.

- **12 more takes** (teaching twice more with "Keep the recordings" on, up to 18 in all), recorded on other days and at other distances, would halve the interval and test the result against sessions not yet seen.
- **One or two days of the tablet's own counts** (wakes, misses followed by a tap, cancels) after steps 1–2 would settle the false-wake side, which the Mac sets measure only coarsely: 2.5 h of read speech and 5 minutes of TV.

### What each step takes in the app

| | Beam 16 | Catch-up pass | openWakeWord (later) |
|---|---|---|---|
| Code | 2 lines (`WakeDetector`, `SherpaWakeModel`) and a test | about 60 lines in the voice loop: voice detection while idle, a second stream, a hit path; plus unit tests with a fake spotter | a new `WakeEngine` (melspectrogram, embedding and head in ONNX Runtime, 80 ms steps), a setting to choose it, and a model per phrase |
| Model files | none | none | 2.4 MB shared + 0.2 MB per phrase, downloaded like the other models |
| Teaching | unchanged, scored at the same beam | unchanged | the takes would be features for training on the Mac (with consent), or a small on-tablet fine-tune of the head only; not built |
| Settings | none | none | "Wake engine: standard or trained for your voice" |
| Privacy | unchanged | unchanged; the segment stays in memory | takes leave the tablet only if the owner chooses to train with them |
| Effort | an hour, plus the on-tablet check | half a day | 2–3 days, plus per-phrase training |

### Licences

- sherpa-onnx and its KWS model: Apache-2.0.
- openWakeWord code and its melspectrogram and embedding models: Apache-2.0; the embedding model is from Google's speech_embedding.
- openWakeWord's precomputed ACAV100M negative features: CC BY-NC-SA 4.0. That is non-commercial, which this private tablet is; a head trained on them inherits that question for anything beyond private use.
- Piper voices (rhasspy/piper-voices): MIT code, and each voice's MODEL_CARD gives its data licence. L2-ARCTIC is CC BY-NC 4.0, LibriTTS-R and VCTK are CC BY 4.0, and CMU Arctic has the CMU licence for its original speakers. Among the other voices, es_AR daniela is CC BY-SA 4.0, es_ES sharvard is CC BY 3.0, the MLS voices and fr_FR siwis are CC BY 4.0, es_MX claude is Apache-2.0, es_MX ald is Unlicense, es_ES carlfm is public domain, and de_DE thorsten, es_ES davefx, it_IT paola and pt_BR faber are CC0. They were used only to make training and test audio on the Mac.
- LibriSpeech (CC BY 4.0) and FLEURS (CC BY 4.0) were used only as noise and test audio.
- openWakeWord's 10.7 h validation set (DiPCo, Santa Barbara corpus, MUSDB) was used only for testing.

## Reproducing

```
uv venv --python 3.12 ~/.cache/privateassistant-wake-venv
VIRTUAL_ENV=~/.cache/privateassistant-wake-venv uv pip install sherpa-onnx==1.13.8 numpy soundfile scipy sentencepiece
brew install espeak-ng
# The KWS model from ModelCatalog.WAKE's URL (sha256 f170013b…), unpacked into its own folder
python -I voice-lab/make_audio.py ~/.cache/privateassistant/wake-lab/audio app/build/speechModels/models/vits-piper-en_US-lessac-medium
python -I voice-lab/evaluate.py MODEL_DIR ~/.cache/privateassistant/wake-lab/audio LESSAC_DIR result.json
python -I voice-lab/summarize.py result.json ~/.cache/privateassistant/wake-lab/audio
```

The model comparison on the owner's voice (all large files go under `~/.cache/privateassistant-wake/`; the owner's takes stay there):

```
uv venv --python 3.12 ~/.cache/privateassistant-wake/venv-oww
VIRTUAL_ENV=~/.cache/privateassistant-wake/venv-oww uv pip install sherpa-onnx==1.13.8 numpy soundfile scipy sentencepiece onnxruntime openwakeword pyroomacoustics torch onnx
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

A full run takes about 6 hours on the M2 with four processes, most of it the zipformer runs over long negative streams.

The Python package is pinned to the app's sherpa-onnx (1.13.8). `voice-lab/wakelab.py` and the app's `WakeCalibration` and `WakeVariants` implement the same rules; keep them in step. One evaluation takes about an hour on the M2 with three processes.
