# Releasing

Every push and pull request runs the unit tests and the speech check and builds a debug APK and a release APK, but keeps neither. To download them, run the workflow by hand (Actions → Build → Run workflow); the APKs are then under that run's Artifacts for 7 days. Pushing a tag `v*` builds a **release-signed** APK and publishes it, with its SHA-256, as a GitHub Release.

Give other people releases, not Actions artifacts. The APK includes eSpeak NG (GPL-3.0-or-later), so once the repository is public a downloadable artifact is a GPL distribution, and an artifact carries no directions to the Corresponding Source; a release attaches the sources and says where the rest is ([LICENSING.md](LICENSING.md) section 1.3).

## Do this before the real setup

Android only installs an update signed with the same key as the installed app. The builds installed so far are signed with a debug key, so the **first** switch to a release-signed build means uninstalling the app, which **wipes the lights, the TV pairing and every setting**. Make the switch once, before setting the tablet up for real, and only install release builds after that.

## 1. Create the signing key (once)

On your own computer, not in the repository:

```sh
keytool -genkeypair -v -keystore privateassistant-release.jks -storetype PKCS12 \
  -alias privateassistant -keyalg RSA -keysize 4096 -validity 10000
```

It asks for a password and a name; for PKCS12 the key password is the same as the store password. Keep the file and the password somewhere safe, such as a password manager: **a lost key means the next install is an uninstall**. Never commit it (`*.keystore` is ignored; `.jks` files should not be added either).

## 2. Add the four repository secrets

Encode the file as one line of base64:

```sh
base64 -w0 privateassistant-release.jks > keystore.b64        # Linux
base64 -i privateassistant-release.jks | tr -d '\n' > keystore.b64   # macOS
```

On GitHub open **Settings → Secrets and variables → Actions → New repository secret** and add:

| Secret | Value |
|---|---|
| `PA_KEYSTORE_BASE64` | the contents of `keystore.b64` |
| `PA_KEYSTORE_PASSWORD` | the store password |
| `PA_KEY_ALIAS` | `privateassistant` (the `-alias` above) |
| `PA_KEY_PASSWORD` | the key password (the same as the store password for PKCS12) |

Delete `keystore.b64` afterwards. With the secrets in place, the release APK from every push is also release-signed.

With `gh`: `gh secret set PA_KEYSTORE_BASE64 < keystore.b64`, then `gh secret set PA_KEYSTORE_PASSWORD` and so on (it prompts for the value).

## 3. Cut a release

```sh
git tag v0.2.0
git push origin v0.2.0
```

The **Release** workflow runs the tests, builds `privateassistant-v0.2.0.apk`, and publishes it with a `.sha256` file. It refuses to publish if any secret is missing, rather than publishing a debug-signed APK.

On the tablet, download the APK from the release page and open it. Check the checksum first if you like: `sha256sum privateassistant-v0.2.0.apk`. Settings → Tablet & privacy → Advanced → **Check for updates** compares the installed version with the latest release of the repository in `AppSettings.updateRepository` (only when pressed; a private repository cannot be checked this way).

## Version numbers

- `versionCode` is the number of commits on the built branch, so every later build is higher. CI checks out the full history for this (`fetch-depth: 0`). Override with `PA_VERSION_CODE`.
- `versionName` is the tag without its `v` when building a tag (`v0.2.0` → `0.2.0`), otherwise `0.1.<commit count>`. Override with `PA_VERSION_NAME`.

## Building a signed release on your own computer

The same names work as environment variables or Gradle properties (`-P…` or `~/.gradle/gradle.properties`). Give a file instead of base64 with `PA_KEYSTORE_FILE`:

```sh
PA_KEYSTORE_FILE=~/keys/privateassistant-release.jks PA_KEYSTORE_PASSWORD=… PA_KEY_ALIAS=privateassistant PA_KEY_PASSWORD=… \
  ./gradlew :app:assembleRelease
adb install -r --user 10 app/build/outputs/apk/release/app-release.apk
```

Without them the build still succeeds, signs the release APK with the debug key and prints a warning. Release builds are never debuggable, so the light and TV keys cannot be copied off the tablet over USB.

## Backups

The app opts out of cloud backup and device-to-device transfer entirely (`res/xml/data_extraction_rules.xml`, `res/xml/backup_rules.xml`): the network keys, the TV certificate and the PIN hash never leave the tablet. Moving to a new tablet means setting it up again.

## Forgotten Settings PIN

The PIN is stored only as a salted hash and cannot be recovered. On the tablet open the system **Settings → Apps → Home → Storage → Clear data** (or `adb shell pm clear --user 10 dev.privateassistant.app`). That removes the PIN **and** the lights, TV pairing and setup, which then have to be done again.

## Before going public

What was still open on 29 November 2026 from the readiness review of the repository and the models (the review
itself is in git history, `docs/READINESS-REVIEW.md`). Its checks found no secrets, keystores, recordings or home
address in the files or the history, and no history rewrite is needed.

- [ ] **Make the GitHub repository and the four Hugging Face repositories public at the same moment**
      (`Feleir/privateassistant-command-bert-l4-h256`, `-functiongemma-home`, `-talker-qwen3-0.6b-gguf`, and the
      dataset `-functiongemma-home-data`). Each card links to GitHub, and until they are public the app's Download
      answers "The model isn't available from Hugging Face yet".
- [ ] **One green CI run on `main`.** The workflow now uploads APKs only for a run started by hand, with 7 days'
      retention, runs the speech check as its own job and checks pull requests. Delete the artifacts stored before
      that (`gh api -X DELETE repos/<owner>/<repo>/actions/artifacts/<id>`), then add the CI badge to the README.
- [ ] **Model cards on Hugging Face.** The FunctionGemma card (`finetune/model-cards/functiongemma-home.md`) still
      says no text in the data was written by a model: say instead that no row was sampled from a language model and
      that the generator, its templates and word lists were written with Claude Code, as the command-model and
      dataset cards now do. Re-upload the three cards' READMEs (the weights are unchanged). Cross-link the cards (a
      Hugging Face collection), add to the command-model card that blind set 5 was used only for FunctionGemma, and
      replace the FunctionGemma card's "This file's own tablet run is pending" once it is measured.
- [ ] **One set of talker numbers.** The shipped configuration's run (replies 90th percentile 1.77 s, lookups' first
      word 1.15–1.16 s; [MEMORY.md](MEMORY.md), section 6) everywhere: MODEL-PLAN.md, TALKER.md's round-2 tables and
      the talker card still quote an earlier run (1.82 s, 1.14 s).
- [ ] **Release signing and a first release:** create the key and add the four `PA_KEYSTORE_*` secrets (sections 1
      and 2), then tag `v0.1.0` once CI is green, so there is an APK to point people at.
- [ ] **Repository settings:** a one-line description, topics (`on-device-ai`, `android`, `voice-assistant`,
      `llama-cpp`, `litert`, `functiongemma`, `qwen3`, `home-automation`), the Hugging Face collection as the
      website; decide whether to accept issues, and if so add a short `CONTRIBUTING.md` and a `SECURITY.md` (the app
      pairs with TVs and holds light keys).
- [ ] **Branches:** delete the merged remote branch `claude/private-device-assistant-lwfxdw`; work goes to `main`.
- [ ] **A filmed demo of the real tablet** for the README's placeholder. GitHub does not play a relative `.mp4`
      inline: upload it through GitHub's editor (a `user-attachments` address plays) and keep the GIF as the preview.
- [ ] **Before a post that says it runs on the tablet:** the measurements in [STATUS.md](STATUS.md), "Measurements
      to take before saying it runs without issues". Until then, say "runs" and give the measured numbers.
- [ ] *Optional:* the 172 Kotlin compiler warnings of a fresh build (38 in main sources: mostly missing
      `@OptIn(ExperimentalCoroutinesApi::class)` in tests, `!!` on non-null values, a deprecated `URL(String)` in
      `casambi/Http.kt`); a `CITATION.cff`; Git LFS for `nlu/assets/nlu/en/model.bin`, whose nine 11 MB copies are
      most of the history after the old screenshots.
