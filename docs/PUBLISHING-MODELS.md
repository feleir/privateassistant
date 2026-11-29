# Publishing our models on Hugging Face

The project's own trained models on Hugging Face: what may be published, under which licence, what each repository
holds, the model cards, the data, and how the app downloads them. **Uploaded on 29 November 2026** as private
repositories, which become public together with the source repository ("After the upload" below has the
repositories and commits). The app downloads FunctionGemma and the talker from there, pinned to those commits
(section 7); the command model stays inside the APK.

- Model cards: [`finetune/model-cards/`](../finetune/model-cards/) (Hugging Face README format, YAML front matter).
- Staging, checks and upload: [`finetune/publish_hf.py`](../finetune/publish_hf.py). The default is a dry run: no
  network, no upload.
- Prepared 29 November 2026. Licence texts were read from the official pages that day.

## Summary

| Model | Ours to publish? | Licence of the published files | Repository (proposed) | Files, total |
|---|---|---|---|---|
| Command model, iteration 13 (BERT L4-H256, int8) | **Yes** | **Apache-2.0** (base Apache-2.0) | `<hf-user>/privateassistant-command-bert-l4-h256` | 3 files, 11.5 MB |
| FunctionGemma v6, int8 `.litertlm` | **Yes, with conditions** | **Gemma Terms of Use** (`license: gemma`); cannot be relicensed | `<hf-user>/privateassistant-functiongemma-home` | 1 model file, 300.8 MB |
| Talker v2 GGUF Q8_0, plus Q4_K_M and Q5_K_M | **Yes** | **Apache-2.0** (base Apache-2.0) | `<hf-user>/privateassistant-talker-qwen3-0.6b-gguf` | 3 model files, 1.48 GB |
| FunctionGemma training data v6 (optional) | Yes | Apache-2.0 | `<hf-user>/privateassistant-functiongemma-home-data` (dataset) | 3 files, 19.7 MB |
| Wake word, voice detection, speech recognisers, voices | **No: not ours** | (third party, already hosted by k2-fsa) | none | |
| The owner's voice recordings, personal wake profile, anything trained on them | **Never** | | none | |

`<hf-user>` is the Hugging Face user or organisation the owner picks. The names say what each is
(`privateassistant-` + what it does + the base), so a search for the base model finds them.

## 1. The command model (BERT, iteration 13)

- **What it is:** `google/bert_uncased_L-4_H-256_A-4` (BERT-Small, 11.1M parameters) fine-tuned as a joint intent
  classifier and slot tagger ([NLU.md](NLU.md)), exported by `nlu/train/export.py` to the project's own int8 format
  (`model.bin`, magic `PANLU`), read by the plain-Kotlin encoder in `nlu/`. Not a transformers checkpoint.
- **Base licence:** Apache-2.0 (the base's Hugging Face card, `license: apache-2.0`; the repository has no LICENSE or
  NOTICE file of its own). Apache-2.0 lets anyone redistribute modified versions provided they (4a) give recipients a
  copy of the licence, (4b) make modified files carry prominent notices that they were changed, (4c) keep copyright
  and attribution notices, and (4d) pass on a NOTICE file if the original has one (it has none).
- **Training data:** synthetic sentences from `nlu/train/templates.py` and `generate.py` with random names
  (`names.py`), plus 12,000 CLINC150 requests (CC BY 3.0, used as "not a home command"). CC BY 3.0 asks for
  attribution, which the card gives.
- **Licence of the fine-tune:** Apache-2.0, as the base and the project's code.
- **It is already distributed**: the three files are in git (`nlu/assets/nlu/en/`) and inside every APK. Publishing on
  Hugging Face only makes it findable.
- **Repository contents:** `model.bin` (11,218,952 bytes, `a063b835…df9eca2`), `vocab.txt` (231,508,
  `07eced37…92038a3`), `intents.json` (12,431, `9de09c23…ec3bc6`), `LICENSE`, `README.md`
  ([card](../finetune/model-cards/command-model.md)), `SHA256SUMS`.
- **Not published:** a float `model.pt` exists in the main checkout's `nlu/build/run/`, but it is from 27 November
  (iteration 11 or 12), not iteration 13. A float iteration-13 checkpoint would need a retrain with `nlu/train.sh`
  (deterministic, about 5 minutes) and a check that its export gives the same `model.bin` hash.

## 2. FunctionGemma v6 (int8 `.litertlm`)

- **What it is:** `google/functiongemma-270m-it` fully fine-tuned on data v6 (embedding frozen), converted int8 with
  a 1,024-token KV cache and four prefill signatures: `runs/fg-v6-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm`,
  300,822,656 bytes, SHA-256 `ca91e6171e59b91891ca61cae94a1eb647ba3f3d85f95066a36e83cd7c1ac513`, equal to
  `ModelCatalog.COMMAND_TIER` (checked by the script and by hand on 29 November).
- **Base licence:** the **Gemma Terms of Use** (the base's card: `license: gemma`, gated; FunctionGemma is listed in
  the terms' Appendix). The fine-tune is a **Model Derivative** ("(i) modifications to Gemma, (ii) works based on
  Gemma"), so it stays under these terms. It **cannot be published under Apache-2.0** or any licence that drops
  them.
- **What the terms require of a redistribution** (section 3.1, from https://gemma.ai/resources/terms/, "Last
  modified: April 1, 2026"; https://ai.google.dev/gemma/terms redirects there):

  > You may reproduce or Distribute copies of Gemma or Model Derivatives if you meet all of the following
  > conditions:
  > - You must include the use restrictions referenced in Section 3.2 as an enforceable provision in any agreement
  >   (e.g., license agreement, terms of use, etc.) governing the use and/or distribution of Gemma or Model
  >   Derivatives and you must provide notice to subsequent users you Distribute to that Gemma or Model Derivatives
  >   are subject to the use restrictions in Section 3.2.
  > - You must provide all third party recipients of Gemma or Model Derivatives a copy of this Agreement.
  > - You must cause any modified files to carry prominent notices stating that you modified the files.
  > - All Distributions (other than through a Hosted Service) must be accompanied by a "Notice" text file that
  >   contains the following notice: "Gemma is provided under and subject to the Gemma Terms of Use found at
  >   gemma.ai/resources/terms".

  Section 3.2: "You must not use any of the Gemma Services: for the restricted uses set forth in the Gemma Prohibited
  Use Policy at gemma.ai/resources/prohibited_use_policy … or in violation of applicable laws and regulations."
  Section 3.3: "Google claims no rights in Outputs you generate using Gemma." Section 4.5: Google may terminate the
  agreement on a breach, and then every copy must be deleted.
- **How the repository meets each condition:**

  | Condition | How |
  |---|---|
  | Use restrictions as an enforceable provision, and notice of them | The repository is distributed under the Gemma Terms of Use unchanged (`license: gemma`), so its section 3.2 governs; the card's first box says the model is subject to section 3.2 and the Prohibited Use Policy and that anyone passing it on must pass them on |
  | A copy of the agreement | `GEMMA_TERMS.txt`: the terms page as plain text, retrieved 29 November 2026 (in git at `finetune/model-cards/GEMMA_TERMS.txt`) |
  | Modified files carry a prominent notice | The card's first sentence ("This is a modified version of Google's FunctionGemma 270M"), and `NOTICE` says so for the file by name |
  | A `Notice` text file with the exact sentence | `NOTICE`, written by the script, starts with the sentence word for word |

- **Gating:** the terms do not require a gate, and the app downloads without a token, so the repository should be
  **public and not gated** (a gated repository returns 401 to the app). Hugging Face shows `license: gemma` with a
  link to the terms.
- **Licence of the fine-tune:** Gemma Terms of Use. The project may add its own terms for its modifications only if
  they don't conflict; none are needed.
- **Repository contents:** the `.litertlm` file, `GEMMA_TERMS.txt`, `NOTICE`, `README.md`
  ([card](../finetune/model-cards/functiongemma-home.md)), `SHA256SUMS`.
- **Not published by default:**
  - the transformers checkpoint `runs/fg-v6/` (`model.safetensors`, 1,072,419,256 bytes, float32,
    `6b5f7bac…01ca1`). It is publishable under the same terms and useful to anyone who wants to convert or train it
    further. If the owner wants it, publish it as its own repository (`<hf-user>/privateassistant-functiongemma-home-transformers`)
    without `train_args.json`, which holds local paths;
  - the int4 file (`fg-v6-litertlm-int4`, 160,820,032 bytes), which did not clear the bar and has a KV cache too
    small for large homes.

## 3. The talker v2 (GGUF)

- **What it is:** `Qwen/Qwen3-0.6B` at `c1899de`, LoRA r 32 merged, converted to GGUF Q8_0 with llama.cpp b12756
  ([TALKER.md](TALKER.md)). `talker/runs/talker-v2.gguf`: 639,446,976 bytes, SHA-256
  `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b`, equal to `ModelCatalog.TALKER`.
- **Base licence:** Apache-2.0 (the base's card, `license: apache-2.0`, no further conditions; its repository has a
  LICENSE file and no NOTICE). Same Apache-2.0 conditions as section 1.
- **Training data licences:** Wikipedia article leads from `wikimedia/wikipedia` (its card: CC BY-SA 3.0 and GFDL;
  © Wikipedia contributors) and outputs of the teacher Qwen3-4B (Apache-2.0). Training a model on CC BY-SA text is not
  generally taken to make the weights an adaptation of that text (Qwen's own models are trained on Wikipedia and are
  Apache-2.0), so the weights stay Apache-2.0; the card credits Wikipedia. The data itself would carry CC BY-SA
  (section 5).
- **Licence of the fine-tune:** Apache-2.0.
- **Repository contents:** `talker-v2.gguf` (Q8_0, pinned by the app), `talker-v2-q4km.gguf` (396,704,704 bytes,
  `59071372…a457`) and `talker-v2-q5km.gguf` (444,414,912 bytes, `c7afff52…2369`), both requantised from the Q8_0 file
  and measured on the tablet (they miss the 1.2 s lookup bar there, [MEMORY.md](MEMORY.md) section 6), `LICENSE`,
  `README.md` ([card](../finetune/model-cards/talker.md)), `SHA256SUMS`.
- **A wart:** the GGUF's `general.name` metadata is `Convert 1qkP` (the converter's temporary folder). Fixing it
  changes the file's hash, so it is left; the card says so.
- **Not published:** the merged transformers checkpoint is no longer on the Mac (only the GGUF files are).

## 4. Not ours to publish: wake word, voice detection, speech, voices

Every speech model the app uses is someone else's and is already hosted by its makers (k2-fsa's sherpa-onnx GitHub
releases): the wake-word spotter (`sherpa-onnx-kws-zipformer-gigaspeech-3.3M`), Silero VAD, Moonshine, Whisper,
Parakeet, the zipformer recogniser and the Piper voices (`ModelCatalog`, with each licence beside it). We did not
train any of them, and nothing about them goes on Hugging Face.

**The owner's voice is never published**, in any form:
- recordings of the owner: `~/.cache/privateassistant-wake/owner-takes/` on the Mac, and on the tablet
  `noBackupFilesDir/wake/recordings/` when "Keep the recordings" is on ([WAKE-WORD.md](WAKE-WORD.md));
- the personal wake profile (`no_backup/wake/personal.json`: spellings and bars learnt from the owner's takes);
- any model trained on them, such as the openWakeWord heads of `voice-lab/oww_train.py` (`owner` variants). The
  `synth` heads have no owner audio, but were trained on openWakeWord's ACAV100M features (CC BY-NC-SA), so they are
  not ours to publish either. (None of these heads is on the Mac now.)

`finetune/publish_hf.py` knows only the three models and one dataset above; it has no way to stage anything else.

## 5. Privacy: what the training data is made of

Checked on 29 November 2026 in the code and in the data files themselves:

- **FunctionGemma data v6** (`compact6-*.jsonl`): every row from `llmeval/.../TrainingData.kt` and its phrase lists on
  random homes. The generator reads no file except the held-out evaluation sets, which it only matches against. No
  row contains the owner's home's names (`beedrom`, `Bed light 1`: 0 hits) or the owner's account name.
- **Command model data:** `nlu/train/generate.py` reads only its templates, `names.py` and the CLINC150 parquet files
  (`--clinc`). No owner name appears in `nlu/train/`.
- **Talker data** (`talker-train-r2.jsonl` and the dev splits): reply inputs from `llmeval --reply-data` on random
  homes, acknowledgements from word lists in `talker_data.py`, Wikipedia leads, and the local teacher's questions and
  judgements. 0 hits for the owner's home's names or account name.
- **What the owner's home did contribute** is a *pattern*, not data: the owner's group, room and scene named "TV"
  next to the TV led to the `tv_named_lights` / `tv_alone` kinds (random names such as "TV" or "Telly") and the
  `DEVICE_NAMES` list. Two evaluation files keep that layout's quirks and nothing identifying,
  `nlu/data/tv-names-quirks.json` and `nlu/data/near-names-quirks.json`, and are held out of every training set.
- **Model files:** no local path or account name in the `.litertlm`, the GGUFs, `model.bin`, `intents.json` or the
  FunctionGemma checkpoint's config files. The script refuses any staged text file containing `/Users/` or `/home/`;
  that is why the data's `.counts.txt` files (they print the output path) and the checkpoint's `train_args.json` are
  left out.

## 6. Training data and evaluation sets

| What | Publish? | Licence | Why |
|---|---|---|---|
| FunctionGemma data v6 (train 24,000, dev 1,500, targets 900) | **Optional, recommended** | Apache-2.0 | Fully synthetic, made by our Apache-2.0 code; lets others check or reuse the format. Prepared: `--model functiongemma-data`, [card](../finetune/model-cards/functiongemma-home-data.md). Reproducible from the code anyway |
| Talker data round 2 (5,085 rows, 604 dev lookups) | Not now; possible later | **CC BY-SA 4.0** if published (Wikipedia text; CC BY-SA 3.0 allows a later version), with attribution to Wikipedia contributors and a link to the dump revision | Holds Wikipedia text and teacher outputs; its value to others is small; [TALKER.md](TALKER.md) says the data is not published, so publishing it changes that statement |
| Command model's generated data | No | (would be CC BY 3.0 for the CLINC150 part) | `nlu/train.sh` rebuilds it exactly, CLINC150 downloaded at a pinned revision |
| Blind sets 1–5 (`evaluation/blind*/`) | **No, not on Hugging Face** | (in git under the repository's Apache-2.0) | A Hugging Face dataset is crawled into future base models' pre-training, which would end their blindness for any future base. They are already readable in the git repository if it is public; that is enough for anyone checking our numbers |
| Built-in and readable sets (`assistant/.../eval/templates.json`, `nlu/data/*-test.json`, `ReplyCases`) | No separate upload | Apache-2.0, in git | Not blind; they come with the code |
| `nlu/data/tv-names-quirks.json`, `near-names-quirks.json` | No separate upload | Apache-2.0, in git | Anonymised on the owner's answer to open question 4 (29 November 2026): a home with a real report's quirks (generic light names, a room "Bedroom" and a scene spelled "beedrom", "TV" as a light group, a scene and the TV, four common TV apps), no dates, brands or descriptions of the owner's home. Not blind; they come with the code |

## 7. The app downloads from Hugging Face

**Done (29 November 2026, the owner's decision)** for the command tier and the talker, so anyone building the
open-source app can get them; copying them by hand (adb or "From file") stays the alternative. The command model
stays bundled in the APK as it is. Until the repositories are public, Hugging Face answers 401 and the Downloads row
says "The model isn't available from Hugging Face yet" (the log has the HTTP status only).

What was changed, item by item:

1. **`ModelCatalog.COMMAND_TIER` and `ModelCatalog.TALKER`** (`app/.../models/ModelCatalog.kt`): replace
   `notHosted("functiongemma-home-v6-mp")` and `notHosted("talker-v2.gguf")` with addresses **pinned to the upload's
   commit**, which the script prints:
   `https://huggingface.co/<hf-user>/privateassistant-functiongemma-home/resolve/<commit>/functiongemma-home_q8_ekv1024.litertlm`
   and `https://huggingface.co/<hf-user>/privateassistant-talker-qwen3-0.6b-gguf/resolve/<commit>/talker-v2.gguf`.
   A commit, not `main`, so a later push can never change what an installed app fetches; the SHA-256 and size pins
   stay as they are and are still checked after every download. `hosted` becomes true by itself. *Done, with
   `Feleir` and the commits below.*
2. **`isDownloadHost` needs no change.** It already allows `huggingface.co` and `hf.co` and every subdomain, and
   checks every redirect hop (`fetch` follows redirects by hand). Hugging Face's `resolve` answers with a redirect to
   its file servers, which are under `hf.co` or `huggingface.co` (`cas-bridge.xethub.hf.co` for Xet storage, the
   `cdn-lfs` hosts for LFS). *Checked on 29 November 2026 with requests for public files (Qwen3-0.6B and BERT at
   pinned commits): `resolve` answered 302 to `us.aws.cdn.hf.co/xet-bridge-us/…` (a signed address, different every
   time), which answered a `Range` request with 206, a strong ETag and `Content-Range`; a small file answered 307 to
   a relative `/api/resolve-cache/…` on huggingface.co. All under `hf.co` or `huggingface.co`, so no change was needed.
   `ModelManagerTest` covers a redirect to a file server, a resume through it, a wrong file refused by its hash and a
   redirect to a host that is not allowed.*
   The first real download should be watched once on the tablet, including a resumed one (`Range` / `If-Range`).
3. **Public, ungated repositories only.** The app sends no token; a private or gated repository answers 401
   (`google/functiongemma-270m-it`, which is gated, answered 401 to the same request). A 401, 403 or 404 from a
   Hugging Face host says "The model isn't available from Hugging Face yet. Try again later, or install the file with
   From file." and logs `Hugging Face answered HTTP <status>`, without the address.
4. **The Gemma notice in the app.** When the app fetches the FunctionGemma file for a user, show the notice beside
   it, as the voices and recognisers show their licences: the Downloads page row or Settings → Voice → Speech's
   licence line gets "Gemma Terms of Use" with the notice sentence and a link to the terms and the Prohibited Use
   Policy (a new string resource; the licence names are not translated). The talker's line says Apache-2.0. *Done on
   the Downloads row (`ModelCatalog.GEMMA_NOTICE`): "Gemma is provided under and subject to the Gemma Terms of Use
   found at gemma.ai/resources/terms." with links to https://gemma.ai/resources/terms/ and
   https://gemma.ai/resources/prohibited-use/ (the address the terms give, gemma.ai/resources/prohibited_use_policy,
   answered 404 on 29 November 2026; ai.google.dev/gemma/prohibited_use_policy redirects to the one used). The
   Downloads rows show no licence for other models, so the talker's row has none either; its card and THIRD_PARTY
   notices say Apache-2.0.*
5. **Tests:** `ModelCatalogTest.theCommandTierIsTheFourPrefillV6FileAndIsNotHosted` and
   `theTalkerIsTheRoundTwoFineTuneAndIsNotHosted` assert `hosted` is false and that the two fine-tunes are the only
   files not hosted; they become "hosted at a pinned commit on huggingface.co". `ModelManagerTest`'s not-hosted test
   keeps its own fake spec. *Done: `theCommandTierIsTheFourPrefillV6FileFromHuggingFaceAtAPinnedCommit`,
   `theTalkerIsTheRoundTwoFineTuneFromHuggingFaceAtAPinnedCommit`, `everyModelHasADownload`; `DownloadsNoticeTest` for
   the notice on the row.*
6. **Words to update:** "not hosted" and "must not be uploaded" in `ModelCatalog.kt` (COMMAND_TIER, TALKER, `notHosted`),
   [TALKER.md](TALKER.md), [TESTING.md](TESTING.md) ("Installing the command tier", "Installing the talker": keep the
   by-hand steps as the fallback), [MODEL-PLAN.md](MODEL-PLAN.md), [MEMORY.md](MEMORY.md) section 6,
   [I18N-PLAN.md](I18N-PLAN.md), [finetune/README.md](../finetune/README.md) and the top-level README's model table
   and "Installing the models that are not hosted". *Done; the README's section is now "The fine-tuned models" and
   "Installing the fine-tuned models by hand".*
7. **Each later round** (fg-v7, talker-v3) is a new commit in the same repository (or a new file name beside the old
   one), and a new pinned address and hash in the same change that pins it.

## 8. What the owner does

1. **Say go** (or not). *Said; uploaded on 29 November 2026.*
2. **Decide the open questions** below, at least 1–3.
3. **Create a Hugging Face account**, or an organisation for the project (Settings → Organizations → New), and choose
   `<hf-user>`.
4. **The Gemma licence on Hugging Face:** uploading a derivative needs no access to Google's repository, but whoever
   retrains needs it. The base is in the Mac's Hugging Face cache, so the account logged in when it was downloaded
   accepted it on `google/functiongemma-270m-it`; a new account or organisation accepts it once there (log in, open
   the page, acknowledge the licence).
5. **Create a write token:** Settings → Access Tokens → New token, type "Write" (or fine-grained with write access to
   the repositories under `<hf-user>` only). Keep it out of the repository, the shell history and any chat.
6. **Log in on the Mac yourself:** `~/.cache/privateassistant-finetune-venv/bin/hf auth login` and paste the token
   at its prompt (or `export HF_TOKEN=…` in the terminal that runs the upload). Agents never type or see it. **A
   login is already saved on the Mac** (`~/.cache/huggingface/token`, from downloading the gated base), probably a
   read token: `hf auth whoami` shows which account it is; log in again with the write token, and the script uses
   whichever `HF_TOKEN` or the saved login gives it.
7. **Run it:**
   ```
   python3 -I finetune/publish_hf.py                     # dry run: checks everything, stages under ~/.cache/privateassistant-finetune/hf-staging
   ~/.cache/privateassistant-finetune-venv/bin/python -I finetune/publish_hf.py --upload --private \
       --hf-user <hf-user> --repo-url <the GitHub repository's URL>
   ```
   Add `--model functiongemma-data` (and the models) to include the dataset. It asks you to type `upload`.
8. **Look at the private repositories** on the website (the cards render, the licence shows, the files and sizes are
   right), then flip each to public (Settings → Change visibility).
9. **Say whether the app should download from there** (section 7); then the app change is a normal commit.
   *Said on 29 November 2026; done.*

### Open questions for the owner

1. **Which models?** All three, or only the two not yet distributed (FunctionGemma and the talker)? The command model
   is already in every APK.
2. **Account or organisation**, and its name (`<hf-user>`).
3. **The talker's Q4_K_M and Q5_K_M files:** publish them beside Q8_0 (prepared that way; they are useful on other
   devices) or Q8_0 only?
4. ~~**`tv-names-home.json` and `near-names-home.json`** describe your home; keep them in the public git repository,
   or replace them with an invented home of the same shape?~~ Answered (29 November 2026): anonymise. They are now
   `tv-names-quirks.json` and `near-names-quirks.json`, with the quirks the tests need and nothing identifying.
5. **FunctionGemma's transformers checkpoint** (1.07 GB float32): publish it too, as its own repository?
6. **The FunctionGemma training data** as a dataset (Apache-2.0)? The talker's data (CC BY-SA 4.0) later?
7. **The repository's own URL** in the cards (the `<repo-url>` placeholder): the GitHub repository, if it is public.

### After the upload

**First upload, 29 November 2026** (private repositories; every file's SHA-256 checked against the hub, the small
files by downloading them again). They become public together with the source repository, after the refactoring.

| Repository | Commit |
|---|---|
| `Feleir/privateassistant-command-bert-l4-h256` | `25cf7e708910c4be9192fd88c25f4b454c8bbaf0` |
| `Feleir/privateassistant-functiongemma-home` | `6dc6f07524169d736e34453b76a2d3ee0c7c284f` |
| `Feleir/privateassistant-talker-qwen3-0.6b-gguf` | `a890e339439d7c1c2ae0fec568d778ff0390e913` |
| `datasets/Feleir/privateassistant-functiongemma-home-data` | `2779f40cf489905595aa126120486d3615fcb674` |

The app downloads FunctionGemma and the talker from these commits (section 7), as `ModelCatalog.COMMAND_TIER` and
`ModelCatalog.TALKER`:

- `https://huggingface.co/Feleir/privateassistant-functiongemma-home/resolve/6dc6f07524169d736e34453b76a2d3ee0c7c284f/functiongemma-home_q8_ekv1024.litertlm`
- `https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf/resolve/a890e339439d7c1c2ae0fec568d778ff0390e913/talker-v2.gguf`

The command model (`Feleir/privateassistant-command-bert-l4-h256`) stays inside the APK; its repository is for
anyone who wants the model without the app. Until the repositories are public, the downloads answer 401.

- The commits and pinned addresses are recorded in [MODEL-PLAN.md](MODEL-PLAN.md) ("Current") and
  [TALKER.md](TALKER.md) ("Current").
- Before every later upload, check https://gemma.ai/resources/terms/ for a newer version and refresh
  `finetune/model-cards/GEMMA_TERMS.txt` if it changed.
- Update the cards' evaluation sections when a new round ships (the script refuses a card that does not list the
  file's SHA-256).
