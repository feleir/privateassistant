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
2. **Takes.** The screen shows "Take 3 of 6" and "Say “Hey computer”" with a live level bar. "Say the last one again" re-records the previous take, and "Stop" leaves without changing anything.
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

**How it fits the voice loop.** Takes are recorded by the voice loop itself (`VoiceController.beginTeaching` / `recordTake` / `endTeaching`). It uses the same `AudioRecord` (VOICE_COMMUNICATION, with the echo canceller and noise suppressor) and the same Silero voice detection that listening uses. So the takes sound exactly like what the detector hears, and the microphone is never opened twice. While teaching, the wake phrase is not listened for, and the detector is reset afterwards.

The analysis runs off the main thread with its own small instances of the wake model (`SherpaWakeModel`, about 20 MB, released afterwards). The voice loop then restarts and writes the keyword file from the standard spelling plus the profile (`WakeKeywords.file`), for example:

```
▁HE Y ▁COMP U TER #0.2500 @wake
▁HIGH ▁COMP LE TE #0.1460 @wake
```

**Sensitivity.** The slider still works. It multiplies every calibrated bar by 0.5 (Sensitive) to 1.5 (Strict), and is 1.0 in the middle. The standard spelling follows the slider exactly as before, unless the user's takes lowered it.

**Changing the wake phrase** makes the profile stale. When the detector next starts, it deletes the profile with its recordings (`PersonalWakeStore.forPhrase`), and the phrase is listened for in the standard way.

**Where audio lives.**

- **Recordings off (the default):** the takes exist only in memory during teaching. Only `personal.json` is saved: the spellings and bars, no audio.
- **Recordings on:** the user's takes (16-bit PCM, about 32 KB a second) are kept in Android's no-backup folder, `noBackupFilesDir/wake/recordings/`, and are not included in any backup (the app has `allowBackup="false"` as well). "Teach it again" then calibrates on up to 18 takes from all sessions. "Delete my recordings", "Reset to standard", turning the switch off, and changing the wake phrase each delete the files.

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

The Python package is pinned to the app's sherpa-onnx (1.13.8). `voice-lab/wakelab.py` and the app's `WakeCalibration` and `WakeVariants` implement the same rules; keep them in step. One evaluation takes about an hour on the M2 with three processes.
