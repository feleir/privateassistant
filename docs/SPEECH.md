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
