# voice-lab: wake-word experiments on the Mac

Python scripts that measure the wake word off the tablet. Nothing here ships in the app. The results, and why each
experiment was run, are in [docs/WAKE-WORD.md](../docs/WAKE-WORD.md); its "Reproducing" section has the full set-up
and the commands in order.

- **Two virtualenvs.** The accented synthetic set uses `~/.cache/privateassistant-wake-venv`; the model comparison
  and the later checks use `~/.cache/privateassistant-wake/venv-oww`. Both pin `sherpa-onnx==1.13.8`, the app's
  version. Each script's docstring has its exact `Run:` line.
- **Run with `python -I`**, as the docstrings do.
- **Data stays out of git.** Audio, downloads and results go under `~/.cache/privateassistant-wake/` (and
  `~/.cache/privateassistant/wake-lab/` for the synthetic set). Real wake takes copied off a test tablet
  stay in `~/.cache/privateassistant-wake/owner-takes/`.
- **The app's speech models.** Scripts that need Moonshine or the Cori voice read `APP_MODELS`, by default
  `app/build/speechModels/models` of this checkout. A worktree has none, so point it at a checkout that has built
  the app.
- **Keep in step with the app.** `wakelab.py` and `teach_check.py` copy the app's `WakeCalibration`, `WakeVariants`
  and `WakeTraining` rules (`app/.../voice/wake/`). Change them together.

## The scripts

| Script | What it does | Inputs | WAKE-WORD.md section |
|---|---|---|---|
| `make_audio.py` | Builds the proxy set: "hey computer" and ordinary sentences in accented and native synthetic voices, plus a TV-like stream | `OUT_DIR [LESSAC_MODEL_DIR]`; macOS `say`, Homebrew `espeak-ng`, `afconvert` | "Accented synthetic voices" |
| `evaluate.py` | Simulates "Teach it your voice" for each voice and measures catches and false wakes (configs `today`, `low-fixed`, `calibrated`, `personal`) | `MODEL_DIR AUDIO_DIR LESSAC_DIR OUT.json [SPEAKER ...]`; env `JOBS`, `ENROL_TAKES`, `MIN_SEEN`, `CARRIERS` | "Accented synthetic voices" |
| `summarize.py` | Turns `evaluate.py`'s JSON into the doc's tables | `RESULT.json AUDIO_DIR` | "Accented synthetic voices" |
| `boost_probe.py` | Whether a larger per-line boost lets the standard spelling reach a speaker | `MODEL_DIR AUDIO_DIR SPEAKER [TOKENS]` | "Accented synthetic voices" |
| `neg_probe.py` | Which ordinary sentences a spelling fires on, and how strongly | `MODEL_DIR AUDIO_DIR SPEAKER TOKENS ...` | "Accented synthetic voices" |
| `peek.py` | Quick look at one speaker: each take's score and how the model hears it | `MODEL_DIR AUDIO_DIR SPEAKER_ID` | — |
| `decode.py` | Decodes recordings with the wake model as a plain recogniser (also a library for the others) | `MODEL_DIR a.wav [b.wav ...]` | — |
| `fetch_wake_data.sh` | Downloads the comparison's data from official sources: openWakeWord features, Piper voices, LibriSpeech, FLEURS. bash 3.2 compatible | none; writes `~/.cache/privateassistant-wake/dl/` | "Reproducing" |
| `make_synth.py` | Synthetic takes and confusers for training and testing a fixed-phrase model, voices split train/test | `OUT_DIR [JOBS]` | "Model comparison on a real accented voice" |
| `wake_compare.py` | Compares wake detectors on real takes (leave-one-out), synthetic takes and long negatives | `teach`, `run SPEC [JOBS]`, `report`; env `APP_MODELS`, `OWW_DIR` | "Other wake-word engines", "Model comparison on a real accented voice" |
| `oww_train.py` | Trains openWakeWord heads for "hey computer" on CPU | `features`, `train synth\|owner\|synth-mined\|owner-mined` | "Other wake-word engines", "Model comparison on a real accented voice" |
| `wake_cost.py` | CPU cost of each always-on detector, fed in the app's 100 ms pieces | `[OWW_HEAD.onnx]` | "Model comparison on a real accented voice" |
| `kws_dead_zone.py` | Reproduces the spotter's blind slot: speech starting about 1.5 s into a fresh stream is missed | `[TAKES_DIR]` | "The spotter's blind slot" |
| `kws_feed_size.py` | Whether the blind slot depends on the size of the audio pieces | none | "The spotter's blind slot" |
| `kws_blind_cause.py` | Whether the blind slot comes from the encoder or the keyword search | none | "The spotter's blind slot" |
| `teach_check.py` | The app's teaching mirrored on real kept takes, as it was and as it is | `before\|after\|phases [SESSION]`; env `APP_MODELS` | "What was changed after the comparison" |

Libraries, not run on their own:

| Module | What it holds |
|---|---|
| `wakelab.py` | Spot, score, decode and calibrate: the app's calibration rules |
| `wake_eval.py` | The comparison's shared pieces: real takes, rooms, noise, and the detectors behind one interface |
| `wake_trials.py` | The comparison's test material: the ten conditions for positive trials, the negative streams and clips |
| `piper_synth.py` | Piper voices run with ONNX Runtime and phonemised by espeak-ng, so voice and accent can be chosen apart |
