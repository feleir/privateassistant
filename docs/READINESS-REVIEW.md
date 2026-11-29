# Readiness review: making the repository and the models public

Reviewed on 29 November 2026 at `e89fef6` (`tablet-bringup`, which is also `origin/main`). The review was read-only:
a fresh clone in a scratch folder, `git log -p --all` over all 471 commits on every branch, the GitHub Actions
history, and the staged Hugging Face folders. Nothing was run on the tablet. Owner details (name, e-mail, handle,
LAN addresses) are deliberately left out of this file.

## Verdict

**Ready after 6 must-fixes.** Making it public today would not leak anything serious: no tokens, keys, keystores,
voice recordings or home address are in the files or in the history, and **no history rewrite is needed**. The
build works from a fresh clone. What is not ready is how the project looks to a stranger and to a LinkedIn reader:

- CI is red: the last green run was on 24 November.
- The README and five docs still say the fine-tunes are "not hosted, never upload them".
- The model cards say no text was written by a model. LICENSING.md says the phrase lists were written with Claude
  Code. Nothing in the README credits Claude Code.
- The install commands only work on the owner's tablet (`--user 10`, the paths on the owner's laptop).
- The "all on an 8 GB tablet" claim rests on measurements from different days with FunctionGemma **v4**. The shipped
  **v6** has not been measured on the tablet.

Must-fixes 1–5 are needed before the repository goes public. Must-fix 6 is needed before the LinkedIn post.

## Must-fix

### 1. CI is red and the Actions tab shows it

- Of the last 60 `Build` runs, 37 failed, 20 passed and 3 were still running. The last success was on 24 November.
  Two main causes:
  - **Artifact quota, 19 of the failures.** `build.yml` uploads a debug APK and a release APK (about 0.4 GB each) on
    every push to every branch, with no `retention-days`. 28 artifacts are stored, and GitHub refuses new uploads
    ("Artifact storage quota has been hit"). The Actions caches hold 11.8 GB too.
  - **Flaky `:speechcheck:test`, 7 of the failures.** `SpeechPipelineTest` fails in different tests on different
    runs: `wakePhraseIsHeardAndOtherSpeechIsNot`, `commandSaidInTheSameBreathAsTheWakePhraseIsKept`. These tests
    only run on Linux x86-64 and are skipped on the Mac, so nobody sees them fail locally. Other failures appeared
    once or twice each: `:samsungtv:test` three times on 27–28 November, then `:app:testDebugUnitTest`,
    `:llmeval:test` (`TrainingDataTest`) and `:assistant:test`.
- A stranger on Linux who runs `./gradlew test`, as the README says, may hit the speechcheck flake.
- **Fix:**
  - In `build.yml`, upload APKs only on `workflow_dispatch` or for `main`, with `retention-days: 7`. Then delete the
    stored artifacts with `gh api -X DELETE …/actions/artifacts/<id>`.
  - This also settles a licensing point. Once the repository is public, an Actions APK is a GPL distribution without
    the source directions that Releases carry (docs/LICENSING.md, top).
  - Make `SpeechPipelineTest` deterministic, or move it to its own non-blocking job.
  - Add a `pull_request:` trigger, so pull requests from forks are checked.
  - Get one green run on `main` before you make the repository public.

### 2. "Not hosted, never upload them" contradicts Hugging Face

The four Hugging Face repositories were uploaded on 29 November, and are recorded in PUBLISHING-MODELS.md "After the
upload". The docs still say the opposite:

| Where | Says |
|---|---|
| README.md:76 (known gap 9), :341–342 (model table), :436–446 | "Not hosted", "not uploaded anywhere (never upload them)", copy from `~/.cache/privateassistant-finetune/…` |
| docs/TESTING.md:94 | "not hosted anywhere (never upload them)" |
| docs/TALKER.md:10, finetune/README.md:302 | "must not be uploaded", "never uploaded" |
| docs/MODEL-PLAN.md:41, :153 | "Neither model file is hosted" |
| docs/PUBLISHING-MODELS.md:5 | "**Nothing has been uploaded.**" (its own last section says they were) |
| docs/I18N-PLAN.md:52, docs/MEMORY.md:256 | not hosted / not uploaded |
| `ModelCatalog.kt` comments (:324, :342, :367) and `strings_c.xml` `models_not_hosted` | "not to be uploaded"; the app says "not available for download yet" |

**Fix:**

- Make the Hugging Face repositories public at the same moment as GitHub. Each card links to the GitHub repository,
  so neither side may stay private.
- Rewrite "Installing the models that are not hosted" as "Getting the two fine-tuned models": the two Hugging Face
  links, `huggingface-cli download …` or the browser, `shasum -a 256`, then Settings → Downloads → **From file**, or
  `adb push`.
- Better: do PUBLISHING-MODELS §7 and point `ModelCatalog.COMMAND_TIER` and `TALKER` at
  `https://huggingface.co/<hf-user>/<repo>/resolve/<commit>/<file>`. The pinned commits are already recorded, and
  `isDownloadHost` already allows huggingface.co. Download then works for everyone.
  - This needs LICENSING.md item 14: the Gemma Terms of Use notice and links on FunctionGemma's Downloads row.
- *Done (29 November 2026, the owner's decision): the app downloads both fine-tunes from Hugging Face at the pinned
  commits, the Gemma notice and links are on FunctionGemma's row (LICENSING.md item 14 ticked), and every place in the
  table above now says so, with installing by hand kept as the alternative. What is left is making the Hugging Face
  repositories public with GitHub; until then Download says the model isn't available from Hugging Face yet.*

### 3. Honesty about Claude Code: cards, README, blind sets

- `finetune/model-cards/functiongemma-home.md` says "No text in the data was written by Gemma or any other model". The
  dataset card says "No text was written by a language model".
  - The rows are generated by code, but the phrase templates and word lists they come from (`PhrasesEn.kt`,
    `TrainingData.kt`, `nlu/train/templates.py`) were written with Claude Code. docs/LICENSING.md §8.5 says so.
  - Readers of a post that says "with the help of Claude" will check this.
  - **Fix:** "No row was sampled from a language model. The generator, its phrase templates and word lists were
    written by the developer with Claude Code (an AI coding assistant)." Add the same line to the command-model card
    for `templates.py`. Re-upload only the READMEs; the weights are unchanged.
- **The README has no credits section at all.**
  - Add **Acknowledgements**: built by the owner with Claude Code (Anthropic). 446 of the 471 commits carry a Claude
    co-author line, and 50 more are authored by Claude. Say what the owner did: direction, every decision, all
    hardware testing on the tablet, the Mac training runs.
  - Credit the upstreams the app stands on: sherpa-onnx/k2-fsa, llama.cpp, LiteRT-LM, casambi-bt,
    androidtvremote2, Piper, Moonshine, Silero, Qwen, Google (BERT, FunctionGemma).
- **The blind sets.** `evaluation/README.md:4` says they were "written by someone who never saw the prompts". Their
  commits (`0edf3c5`, `ffa4a7a`, `ed7a2a5`) are co-authored by Claude, so the "someone" was a separate Claude Code
  session with no access to those files. Say exactly that. It is still a valid blind protocol, and the README's
  "written by someone who did not read…" (README.md:390) needs the same wording.
- docs/LICENSING.md:496 says "404 of 429 commits". It is 446 of 471 now; refresh the count or drop the number.

### 4. Install steps only work on the owner's tablet

- README.md:421–455 and docs/TESTING.md hard-code `--user 10` in every `adb` command. They also explain it with
  "another household profile exists". Most people are user 0, so these commands fail for them.
  - **Fix:** `U=$(adb shell am get-current-user)` once, then `--user $U`. Move the multi-profile note to TESTING.md.
- The model copy step uses `~/.cache/privateassistant-finetune/runs/fg-v6-litertlm-mp/…`, which exists only on the
  owner's Mac. Must-fix 2 replaces it.
- The README does not say:
  - that the debug APK is **about 416 MB**, because of the bundled speech models and native libraries;
  - that the first build downloads about 2.4 GB of Gradle dependencies plus the speech models (GitHub releases), the
    sherpa-onnx AAR (JitPack) and the llama.cpp tarball;
  - which Android versions and devices are expected to work (min SDK 33, arm64 only, tried on one Fire tablet).
  - **Fix:** add a "Requirements" box.

### 5. The README is written for the authors, not for a stranger

- 583 lines and 7,000 words. The first screen is a "Status" table dated "As of 29 November 2026", with "the
  household's tablet", "tried 28 November", "the owner's takes" and "accented speaker". It reads as a work log.
- A stranger needs four things on the first screen: what this is, why it is interesting, a video, and how to try
  it.
- **Fix:** restructure as in [the outline below](#suggested-readme-outline).
  - Move "Status", "Known gaps" and "Not built" to `docs/STATUS.md`. Link it in one line.
  - Keep the architecture diagrams; they are the best part.
  - Replace dates with versions.
  - Say "the test tablet", not "the household's".
- The demo is linked as `docs/media/demo.mp4`. GitHub does not play a relative `.mp4` inline: a click opens a file
  page.
  - Upload the video through GitHub's editor (a `user-attachments` URL plays inline), or keep the GIF and link the
    uploaded video.
  - The README says honestly that it is "made from the app's own screens by a test with a pretend home, not filmed
    on the tablet". Keep that line. **For LinkedIn, film the real tablet.** A rendered demo under the caption "runs
    on an 8 GB tablet" would mislead.

### 6. Back the claim with one consistent, current measurement (before the post)

See [the claim](#the-claim-several-trained-models-on-an-8-gb-tablet) and
[the measurements](#measurements-to-take-on-the-tablet-before-posting). Today the numbers for v6 + talker-v2 + the
voice stack were never taken together, and v6 itself has no tablet number.

## Should-fix

1. **Real Bluetooth addresses in a test.**
   - `app/src/test/kotlin/dev/privateassistant/app/DriverRulesTest.kt:55–74` holds a Casambi network address, a node
     of it, and a neighbouring network's node. The comment says "Tablet, 25 Nov 2026: a neighbouring network's
     node"; the values were added in `6295d64`.
   - Bluetooth LE addresses are not secret, and only someone within radio range could use them. Still, replace them
     with obviously fake ones (`AA:BB:CC:00:00:0x`) in a normal commit. No rewrite is needed.
2. **The test TV's country.**
   - `samsungtv/src/test/resources/samsung/api-v2.json` is a real capture. IDs, MAC and IP were zeroed or replaced
     from the start (`479e914`).
   - It still says `"countryCode":"NL"` with a Benelux model suffix. Together with the CET commit times, that places
     the household in a country. If that matters, change both to neutral values.
   - `[TV] Samsung Q60AA 85` and the Xiaomi box appear in about 30 places in docs and tests. That is harmless, but it
     tells readers what TV the owner has.
3. **Inconsistent headline numbers.** The talker's replies p90 is 1.77 s in README.md:48 and TALKER.md:14, but 1.82 s
   in MODEL-PLAN.md:30 and :214 and in the talker card. Its lookup first word is 1.15 s against 1.14 s. These are
   runs from before and after the 28 November changes. Pick the shipped configuration's run and use it everywhere,
   cards included.
4. **Branches.**
   - Delete the merged remote branch `claude/private-device-assistant-lwfxdw` before going public: it is fully
     contained in `main`.
   - The local `main` (`4b87658`) is stale. The work is pushed from `tablet-bringup` to `origin/main`, and that
     works, but say in the README which branch to use (`main`).
   - Pruning the dozens of local `worktree-agent-*` branches is local only and invisible publicly.
5. **No releases, and release signing is not set up.**
   - `gh secret list` is empty: none of `PA_KEYSTORE_*` exist. `release.yml` therefore refuses to publish, which is
     correct, and `build.yml`'s "release" APK is debug-signed.
   - Licence notices are now in place (LICENSING.md §7 items 1–5 ticked), so a `v0.1.0` is possible. Create the
     release key (docs/RELEASING.md), add the 4 secrets, and tag after CI is green.
   - A release gives the LinkedIn post an "install it" link.
6. **Repository metadata.**
   - The GitHub description and topics are empty, and Issues are on with no template.
   - Add a one-line description, topics (`on-device-ai`, `android`, `voice-assistant`, `llama-cpp`, `litert`,
     `functiongemma`, `qwen3`, `home-automation`), a Hugging Face collection as the website, and a CI badge once CI is
     green.
   - Decide whether to accept issues. If yes, add a short `CONTRIBUTING.md` and `SECURITY.md`. The app pairs with
     TVs and holds light keys, so a security contact is worth it.
7. **Model cards.**
   - Cross-link them. The FunctionGemma card does not link its dataset, and the talker and command cards do not link
     each other. A Hugging Face collection "PrivateAssistant" fixes it.
   - The command-model card's table stops at blind set 4. Add a line saying that set 5 was used only for
     FunctionGemma.
   - The FunctionGemma card says "This file's own tablet run is pending". Update it after measurement 1 below.
8. **Docs that are proposals or research logs, not documentation.**
   - TV-SEARCH.md ("a proposal", opens with a quote from the owner), I18N-PLAN.md, PUBLISHING-MODELS.md,
     MEMORY.md and LICENSING.md §8 are decision logs addressed to "the owner".
   - They are fine to publish, and good evidence of method. Label them in the README's doc table as "design notes
     and research logs", or move them to `docs/notes/`.
9. **172 Kotlin compiler warnings on a fresh build, 38 of them in main sources.** Most are missing
   `@OptIn(ExperimentalCoroutinesApi::class)` in tests, plus `!!` on non-null values and a deprecated `URL(String)`
   in `casambi/Http.kt:44`. They are cosmetic, but they are the first thing a contributor sees on a build.

## Nice-to-have

1. **Clone size.**
   - The pack is 256 MB for a repository whose tree is about 75 MB.
   - About 248 MB of the history's 413 MB of blobs are re-rendered screenshots in `docs/ux/proposed/` (347 PNGs,
     56 MB in the tree). Another 101 MB is nine 11 MB copies of `nlu/.../model.bin`.
   - **Do not rewrite for this.** A rewrite changes the commit count, which is the `versionCode`, so installed builds
     would refuse updates without `-d`. It also breaks the dataset card's "regenerate byte for byte at the same
     commit" and the docs' commit references.
   - Going forward, commit only the screenshots a change meant to alter, and consider LFS for `model.bin`.
2. Rename `docs/ux/proposed/` to `docs/ux/screens/`. UX.md admits "despite its name, that folder holds the current
   screens".
3. The `Merge branch 'worktree-agent-…'` commit subjects are noise in `git log`. One sentence in the credits explains
   them: parallel Claude Code sessions in worktrees.
4. Add `CITATION.cff` if you want the models cited.
5. TODO/FIXME density is **zero**: there are no code-comment TODOs or FIXMEs. Keep it that way.

## What was checked and found clean

- **Fresh clone builds.**
  - Clone of `tablet-bringup`, with `export ANDROID_HOME=~/Library/Android/sdk` as the README says, an **empty
    `GRADLE_USER_HOME`** and no `local.properties`.
  - `./gradlew test :app:assembleDebug` gave **BUILD SUCCESSFUL in 5 min 46 s**: about 1,657 tests, 3 skipped (the
    Linux-only speechcheck), 0 failures. The APK includes `libpa_llama.so`.
  - The tree stayed clean afterwards: the screenshot tests re-rendered identical PNGs.
- **What it silently relied on:** NDK 29.0.14206865 was already installed in this SDK. The README does say that
  without it the APK builds without the talker. No test or build step reads `~/.cache`, `/Users/…` or an untracked
  file. The `~/.cache/privateassistant-finetune` paths appear only in the training and model-install docs
  (must-fixes 2 and 4).
- **Secrets.**
  - Nothing in any of the 471 commits matches `hf_`, `ghp_`/`gho_`/`github_pat_`, `sk-`, AWS keys, real private keys,
    keystores, `.env` or `local.properties`.
  - The only key material is test fixtures:
    - a self-signed PKCS#12, `samsungtv/src/test/resources/samsung/fake-tv.p12`, password "fakepass";
    - a generated test certificate, `TestCerts`;
    - all-`f` Casambi test keys.
  - `publish_hf.py` reads the token from the environment and never stores it.
- **Personal data.**
  - The only e-mail in authored text is `me@example.com` in a test. The rest are ONNX Runtime's third-party notices.
    Author lines carry the owner's handle and a Gmail address on 421 commits, and the handle is in the repository
    URL. That is expected.
  - There are no audio files (`.wav`/`.pcm`/`.mp3`/…) anywhere in the history. The only video is the 1.9 MB demo
    rendered from tests.
  - The anonymised home files (`d8b67f4`) and the old `OwnerHomeTest` only ever held generic room names (Bedroom, TV,
    Other lights).
  - Coordinates in tests are city centres (Madrid, Valencia, Helsinki, London, Ponte de Lima), not the household.
  - The `docs/ux/current/` screenshots deleted in `86c95e4` were rendered from the pretend home.
  - No address, Wi-Fi name, Casambi network id or password, session token or device serial was found.
- **LAN addresses in history.** Two real private (RFC 1918) addresses of the household's network are in history only:
  - the tablet's, with its wireless-adb port, in docs/MODEL-PLAN.md from `a20c3fa` until `8e34e67` removed it;
  - the TV's, in docs/TV.md from `7959b44` until `417d2ad`, and in tests from `2e35897`/`46db301` until `86c95e4`.

  They cannot be reached from the internet. **No rewrite needed.** The current tree uses only 192.168.1.x and
  10.0.0.x examples and RFC 5737 addresses.
- **Language.** No rude strings or unprofessional comments. The swear words found are in BERT's `vocab.txt`, and
  "landlord" is a phone-call template.
- **Links.** All 350 relative links and anchors in the Markdown files resolve.
- **Licensing.** LICENSE, NOTICE, LICENSES/, REUSE.toml, THIRD_PARTY_NOTICES.md and the in-app licences page are in
  place. Item 14, the Gemma notice on Downloads, is open and needed once Download uses Hugging Face.
- **Hugging Face cards.**
  - Each file's SHA-256 matches the bytes in git and the pins in `ModelCatalog`.
  - The staged READMEs under `~/.cache/privateassistant-finetune/hf-staging/` have no `<repo-url>` or `<hf-user>`
    placeholders left.
  - The licences are right: Apache-2.0 for the BERT and Qwen derivatives, the Gemma terms with notice for
    FunctionGemma.
  - They are honest about limitations: the talker's `Convert 1qkP` name, the Baz Luhrmann example, and blind set 5's
    goodnight cases.
  - A scan of the dataset found no e-mails, LAN addresses or home-specific names.

## The claim: several trained models on an 8 GB tablet

**What was trained.** Three models were fine-tuned by the project:

- the command model, a full fine-tune of BERT L4-H256;
- FunctionGemma 270M, a full fine-tune with the embedding frozen;
- the talker, a LoRA fine-tune of Qwen3-0.6B.

They run beside bundled third-party models: the wake-word spotter, Silero VAD, Moonshine Tiny and the Piper voice.
Wake word "teaching" calibrates per user; nothing is retrained there. Say "three fine-tuned models plus four bundled
speech models", not "trained many models".

**The tablet** is an Amazon Fire tablet: MT8189 (2× A78 + 6× A55), **7.4 GB usable RAM**, 2–3 GB free at idle,
Android 16 (MODEL-PLAN.md "Measure on the tablet"). "8 GB" is the nominal figure; say "an 8 GB (7.4 GB usable)
tablet".

**What is measured on the tablet**, all CPU:

| What | Number | Source, date | Caveat |
|---|---|---|---|
| App at rest, everything loaded | **TOTAL PSS 2,109 MB**, RSS 2,208, anonymous 1,864 MB, 10 min after start | MEMORY.md §6, 28 Nov | **FunctionGemma v4**, the owner's settings, with Parakeet configured |
| App after 60 commands with the talker loaded | RSS 2,154 → 2,372 MB, anonymous 1,769 → 1,820 | MEMORY.md §6 | v4 |
| Cold start rebuilding FunctionGemma's cache | peak 2.63 GB | MEMORY.md §6 | old build |
| Talker share | +757 MB anonymous, load 1.3 s | MEMORY.md §6 | Q8_0, ctx 1,024, mmap with pages dropped |
| FunctionGemma share | about +0.2 GB RSS over its run, mostly the file-backed XNNPACK cache | MEMORY.md §6 | v4 |
| Command model | 38 ms median in the whole stack; 31.5 ms alone | MODEL-PLAN.md | iteration 13 |
| FunctionGemma | 0.5 s median, 60/60 right, 418 tokens/s read | MODEL-PLAN.md, 28 Nov | **v4**; v6 has the same size and layout, **not measured** |
| Talker | replies median 1.09 s, p90 1.77 s, 118/125 pass ReplyGuard; lookup first word 1.15 s | TALKER.md, MEMORY.md §6 | 1.82 s and 1.14 s in other docs |
| Speech recognition | 2.2–3.3 % word errors (Android on-device), about 290 ms a request | SPEECH.md | |
| Piper voice | 0.3–0.85 s a reply (0.27× real time) | MODEL-PLAN.md | |

**Accuracy**, measured on the Mac with the same LiteRT-LM and llama.cpp code paths:

- **Command model alone:** 516/604 built-in cases with **0 wrong actions**; 57–77 % handled on blind sets 1–3, with
  up to 10 wrong actions on set 1.
- **Whole stack with FunctionGemma v6:**

  | Set | Right / wrong / rest |
  |---|---|
  | Built-in | **595 / 0 / 9** |
  | Blind set 5, first use | 177 / 18 / 20 (some of the 18 are a goodnight case the owner later decided is right) |
  | Blind set 2 | 138 / 6 / 10 |
  | Blind set 3 | 160 / 6 / 31 |
  | Blind set 4 | 179 / 9 / 20 |

  Dev exact match 96.7 %.
- **Talker:** 119/125 replies pass the guard; 8.7/9 answerable questions right; 0.3/31 invented answers; 14 wrong
  answers spoken of 604 dev lookups.

**Is the claim backed?** It is backed that the stack fits: about 2.1 GB PSS of 7.4 GB, with the system still
responsive and no kills reported. "Without issues" is **not yet backed**:

1. The shipped FunctionGemma v6 has no tablet benchmark.
2. No measurement was taken with exactly the shipped combination (v6 + talker-v2 + default voice settings) in one
   session.
3. There is no day-long memory or stability run. MODEL-PLAN.md "Not measured yet" lists resident memory over a day.
4. There is no end-to-end wake-to-answer latency on the tablet. The streaming numbers in TALKER.md come from a JVM
   simulation.
5. The false-wake rate over hours of household noise is unknown. The wake catch rate after the 28 November changes
   was measured only on the Mac (81 % on the owner's takes).
6. TESTING.md lists checks never run on the tablet: reboot and power cut, barge-in, the first word of a follow-up,
   the app as Android's assistant, the wake word after 28 November, and Samsung SSDP.
7. Accuracy on real voices in a real kitchen is unmeasured. The command-model card says so.

Say "runs" and give the measured numbers. Avoid "without issues" until items 1–4 are done.

## Measurements to take on the tablet before posting

Run with the shipped files and default settings, in one session, with nothing else changed. Record everything in
MEMORY.md §6 and MODEL-PLAN.md "Measure on the tablet". The commands are in MEMORY.md §5 and TESTING.md "Measuring
the assistant"; use the current user, not a hard-coded 10.

1. **FunctionGemma v6 speed and memory:** `DeviceBenchmark#languageModel -e limit 60`, both `-e talker off` and
   `-e talker on`. Record right/60, median and p90, load time, and RSS/anon before → after.
2. **Everything loaded, at rest:** 10 minutes after a cold start with lookups on (talker loaded), using
   `dumpsys meminfo -d <pid>` (TOTAL PSS, Native heap) and `/proc/<pid>/status` (VmRSS, RssAnon, RssFile, VmSwap).
   Also record `/proc/meminfo` MemAvailable for the whole system. This is the headline number.
3. **Peak in use:** the same figures straight after 20 lookups, 20 FunctionGemma commands and a 30-second spoken
   answer (the Piper arena peak).
4. **24-hour soak:** sample the item-2 figures every 15 minutes for a day of normal kitchen use. Record:
   - PSS and anonymous + swap (trend, maximum);
   - process restarts (`pidof` changes, `ActivityManager` "Killing" or `lowmemorykiller` lines in logcat);
   - thermal status;
   - battery or charging.

   This is what "without issues" needs.
5. **End-to-end latency, from the wake word to the first audio.** Use the `Voice` and `Assistant` log lines, at
   least 20 requests of each kind:
   - a command the command model handles ("turn off the kitchen");
   - one that goes to FunctionGemma ("make it cosy in the living room");
   - a timer;
   - a Wikipedia lookup.

   Record median and p90.
6. **Wake word on the tablet:** catch rate over at least 50 tries by at least 2 speakers at kitchen distance, and
   false wakes per hour over an 8-hour stretch of household noise with the TV on.
7. **Talker, once more in the shipped configuration** (`LlamaEngineBenchmark#replies` and `#lookup`), so README,
   TALKER.md, MODEL-PLAN.md and the card all quote the same run.
8. **Footprint on flash:** APK size, plus `files/models` (FunctionGemma 301 MB, talker 639 MB), plus the LiteRT cache
   (about 273 MB) in `no_backup/litert`.
9. *(Optional, good for the post)* CPU at idle with the wake word listening: `top -n 1` for the app over 10 minutes.
   This shows always-on listening is cheap.
10. *(Optional)* The TESTING.md checks still open, at least reboot and power cut, and voice after a reboot.

Then the post can say, with sources: "3 fine-tuned models + 4 speech models, X GB of 7.4 GB in use with everything
loaded, Y s from the wake word to an answer, no restarts in 24 h".

## Suggested README outline

1. **Title + one sentence**: "A private, offline-first voice assistant and launcher for a kitchen tablet: three
   fine-tuned models and four speech models, all running on an 8 GB Android tablet's CPU."
2. **Demo**: a video filmed on the real tablet (`user-attachments` upload), with the GIF fallback and the CC BY-SA
   credit line.
3. **Why it is interesting** (5 bullets):
   - a model cascade: BERT, then FunctionGemma, then a guarded talker;
   - "models decide, code validates";
   - nothing leaves the device without consent;
   - the memory and latency numbers, in a 4-row table from the measurements above;
   - blind evaluation sets.
4. **What it does**: the current list, shortened.
5. **Hardware and requirements**: the tested device; min SDK 33, arm64; RAM needed; APK size; what is optional
   (Casambi, Android TV box, Samsung TV).
6. **Quick start**: build (JDK 21, SDK, NDK), install (`--user $U`), get the two models from Hugging Face (links), and
   the first-run wizard.
7. **The models**: a table with Hugging Face links for our three, upstream links for the rest, and licences.
8. **How it works**: keep the three diagrams and the "when each model is used" table; move the long number tables to
   docs.
9. **Training the models**: 5 lines plus links to finetune/README.md, NLU.md, TALKER.md, evaluation/README.md.
10. **Privacy**: keep as is.
11. **Status and limitations**: 5 bullets plus a link to `docs/STATUS.md`, which gets the current "Status", "Known
    gaps" and "Not built".
12. **Acknowledgements**: built with Claude Code, with the honest numbers; the upstream projects.
13. **Licence**: keep as is.
14. **Docs index**: split into "Documentation" and "Design notes and research logs".
