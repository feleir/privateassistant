# nlu: the command model

The small BERT model that reads the intent and slots of every sentence, and the Python code that trains it. The
design, the intents, the evaluation sets and every iteration's results are in [docs/NLU.md](../docs/NLU.md).

## What is where

| Path | What it is |
|---|---|
| `src/main/kotlin/.../nlu/` | The model at run time, in plain Kotlin (no native code): `WordPiece.kt` (BERT's uncased tokenizer), `Encoder.kt` (`JointEncoder`, the forward pass over `model.bin`), `JointNlu.kt` (`JointNlu.parse`: intent, slots, confidence) |
| `src/test/` | `ParityTest`: the Kotlin tokenizer and encoder must give the same ids and logits as Python on the fixtures in `src/test/resources/parity/` |
| `assets/nlu/en/` | The English model the app ships: `model.bin` (int8), `vocab.txt`, `intents.json` (each intent's row and the 0.88 threshold). The folder is named by `nlu=nlu/en` in `core/src/main/resources/lang/en/pack.properties` |
| `train.sh` | Rebuilds the model from scratch: virtualenv, data, training, export |
| `train/templates.py` | The sentence templates per intent |
| `train/grammar.py` | The tiny template language the templates are written in |
| `train/names.py` | Random names and values (rooms, lights, scenes, apps, numbers), each split into a training and a held-out part |
| `train/generate.py` | Writes the labelled training and validation sentences, with CLINC150 as "not a home command" |
| `train/train.py` | Fine-tunes the BERT encoder for intent and slots |
| `train/export.py` | Writes `model.bin`, `vocab.txt` and the parity fixtures |
| `data/` | The dev set (`dev.txt`) and the command model's test sets (hand-written, ask-and-nothing, remarks, near names, TV names) |
| `requirements.txt` | The pinned Python packages (training only) |

Code that uses the model lives elsewhere: `assistant/.../Understanding.kt` (`ModelUnderstanding`) loads it, and
`assistant/.../CommandPlanner.kt` decides what to do with its reading.

## Retraining

```sh
nlu/train.sh                                   # about 5 minutes on an M2
./gradlew :nlu:test :assistant:test :assistant:eval
```

`train.sh` writes into `assets/nlu/en/` and `src/test/resources/parity/`. For a smoke run that leaves them alone, and
for every setting (`NLU_PYTHON`, `NLU_VENV`, `NLU_SCALE`, …), see the script's header and docs/NLU.md, "Retraining".

- **Python.** The pins need Python 3.11–3.14, and on Apple silicon an arm64 build (`uv python install 3.12`). An
  Intel Homebrew Python under Rosetta gets no current torch wheels; `train.sh` stops with a message if it finds one.
- **bash 3.2.** macOS's `/bin/bash` is 3.2, and `train.sh` is written to run on it. It once used `declare -A`, which
  bash 3.2 does not have, and failed there. Keep bash 4 features (associative arrays, `mapfile`, `${x,,}`) out of it,
  and check a change on a Mac with `/bin/bash -n nlu/train.sh` and the smoke run under `/bin/bash`.
