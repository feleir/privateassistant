# Licensing audit: code, models, data and services

An audit of every third-party licence, model licence, data source, service and trademark the project touches, done
before the repository and its models are made public. It ends with the choice of the repository's own licence and
a checklist of fixes in priority order.

- **Done:** 29 November 2026, on branch `tablet-bringup` at `3bbdd01`.
- **Evidence:** the Gradle dependency tree (`:app:dependencies --configuration releaseRuntimeClasspath`), the POM and
  AAR files in the Gradle cache, a debug APK built from this tree (`app/build/outputs/apk/debug/app-debug.apk`,
  415 MB), the model archives `fetchSpeechModels` downloads, the installed Python virtualenvs' package metadata, and
  the official licence and terms pages linked below, read that day.
- **Not legal advice.** This is an engineering audit written to make a lawyer's review short, not to replace it.
- **Fixes:** the owner took every recommendation on 29 November 2026 (§8). Checklist items 1–13 and 17 were done the
  same day ([§7](#7-checklist-of-fixes-in-priority-order)); 14–16 and 18 stay open.

Contents: [Verdict](#verdict) · [1. Code dependencies](#1-code-dependencies) · [2. Models](#2-models) ·
[3. Data](#3-data) · [4. Services and protocols](#4-third-party-services-and-protocols) ·
[5. Trademarks](#5-trademarks) · [6. The repository's licence](#6-the-repositorys-own-licence) ·
[7. Checklist](#7-checklist-of-fixes-in-priority-order) · [8. Owner decisions](#8-decisions-for-the-owner)

---

## Verdict

**Yes, the repository can be published as it is, under Apache-2.0.** Nothing in the source tree is under a licence
that forbids publishing it or conflicts with Apache-2.0. The models on Hugging Face can be published as prepared in
[PUBLISHING-MODELS.md](PUBLISHING-MODELS.md): their licences are already right.

**The APK was the problem, not the repository.** An APK built before the fixes broke three licences' notice
conditions and did not meet the GPL-3.0's source-offer terms. Fixes 1 and 2 below are done (29 November 2026): the
APK carries the GPL text, the notices and an Open-source licences page, and the Release workflow attaches the
eSpeak NG and sherpa-onnx source with directions in the notes. No release has been made yet: the repository has no
tags. A public Actions artifact (`build.yml`) is also a distribution once the repository is public: it carries the
same notices, but the source directions are only in the release notes, so point people at Releases.

### Top risks, ranked

| # | Risk | Level | Fix |
|---|---|---|---|
| 1 | **eSpeak NG (GPL-3.0) is inside every APK.** It is compiled into sherpa-onnx's `libsherpa-onnx-jni.so` (48 `espeak` strings in the arm64 library), and its data files are in `assets/models/vits-piper-en_GB-cori-medium/espeak-ng-data/` (355 entries). So the APK as a whole must be passed on under GPL-3.0. Today it has no GPL text, no notice and no source offer, and README's "for that part" understates what is required. | **High** for APK releases; none for the source repository | Ship the GPL-3.0 text and a notice in the app. Give clear directions to the source next to each APK. Attach the eSpeak NG fork's source zip to each release. Fix the README wording ([§1.3](#13-the-gpl-30-question-espeak-ng-inside-the-apk)) |
| 2 | **No notices ship in the APK.** There is no open-source licences screen. `packaging.resources.excludes` drops `META-INF/LICENSE*` and `META-INF/NOTICE*`. `fetchSpeechModels` leaves out Moonshine's `LICENSE` file. As a result, missing from the APK are: four Apache NOTICE files (Commons Compress, IO, Codec, Lang), the MIT notices of llama.cpp, ONNX Runtime, Bouncy Castle, Moonshine and Silero VAD, and LiteRT-LM's 2.2 MB `THIRD_PARTY_NOTICE.txt`. | **Medium** (an Apache-2.0 §4 and MIT condition, not met) | Add an "Open-source licences" screen that reads `assets/licenses/`, filled at build time ([§7](#7-checklist-of-fixes-in-priority-order), items 2–4). A first draft is in [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md) |
| 3 | **The bundled wake-word model was trained on GigaSpeech.** k2-fsa tags the model Apache-2.0, but GigaSpeech's access terms say "only for non-commercial research and educational purposes". | **Medium-low** (low for a free, non-commercial project; higher for anyone who sells it) | Say so in the notices. Keep the planned retrain on CC BY / CC0 data ([WAKE-WORD.md](WAKE-WORD.md)) |
| 4 | **Open-Meteo weather.** The free API is for non-commercial use only, and its data is CC BY 4.0 with "a link next to any location Open-Meteo data are displayed". The app names Open-Meteo only in its privacy text. | **Medium-low** | Show "Weather data by Open-Meteo.com" (a link, CC BY 4.0) on the weather screen and in the licences screen. Tell forks that commercial use needs an Open-Meteo plan |
| 5 | **Casambi.** The BLE protocol is reverse-engineered (ported from Apache-2.0 projects), and the cloud endpoints are called without a Casambi developer API key or agreement. Casambi's app EULA forbids accessing its services "except through the interfaces expressly provided". | **Low-medium** | Keep the NOTICE disclaimer and repeat it in README. Each user uses their own network password. No Casambi logo. Optionally ask Casambi ([§4](#4-third-party-services-and-protocols)) |
| 6 | **Wikipedia text is committed under a licence other than Apache-2.0.** Lookup fixtures, `llmeval/tools/*wikipedia*.json`, the talker's answers to them, the Umami text in `DemoVideoFrames.kt` and `docs/media/demo.mp4` are all CC BY-SA 4.0. | **Low** | Mark these files as CC BY-SA 4.0 with attribution (a `REUSE.toml` or a README per folder), and add a credit line under the video |
| 7 | **No attribution for the news publishers**, and no contact in the Wikipedia User-Agent. | **Low** | Speak "From BBC News: …". Set `WikipediaSearch.CONTACT` to the public repository URL once it is public |

Everything else is **none or low**: every Gradle dependency is permissive, every model the APK carries allows
redistribution, and the Gemma terms are already met by the prepared Hugging Face repository. Section by section
below.

---

## 1. Code dependencies

### 1.1 What ships in the APK (release runtime classpath)

From `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` (200 coordinates, 114 distinct modules
after conflict resolution), with each module's licence read from its POM in the Gradle cache. Native libraries were
read from the APK (`lib/arm64-v8a/`).

| Component (version) | Licence (from) | In the APK as | What it requires of us | Comply today? | Risk |
|---|---|---|---|---|---|
| AndroidX, Jetpack Compose (BOM 2025.10.01: ui 1.9.4, material3 1.4.0, material-icons-extended 1.7.8, activity 1.11.0, lifecycle 2.9.4, …), `androidx.graphics.path` native lib | Apache-2.0 (POMs) | dex; `libandroidx.graphics.path.so` | A copy of the licence (§4a). No NOTICE files | Partly: 5 `META-INF/androidx/**/LICENSE.txt` files survive the exclude (it matches only the top level) | Low |
| Kotlin stdlib 2.4.0, kotlinx-coroutines 1.11.0, kotlinx-serialization 1.10.0, JetBrains annotations, JSpecify 1.0.0 | Apache-2.0 (POMs) | dex | Licence copy | No | Low |
| **sherpa-onnx v1.13.8** (`com.github.k2-fsa.sherpa-onnx:sherpa-onnx`, from JitPack) | Apache-2.0 (POM; [LICENSE](https://github.com/k2-fsa/sherpa-onnx/blob/master/LICENSE)) | `libsherpa-onnx-jni.so`, `-c-api.so`, `-cxx-api.so` | Licence copy, plus the licences of what it links in (next rows) | No | see §1.3 |
| ↳ **eSpeak NG** (sherpa-onnx's fork `csukuangfj/espeak-ng` at `ed530aa1…`, from [`cmake/espeak-ng-for-piper.cmake`](https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.8/cmake/espeak-ng-for-piper.cmake)) | **GPL-3.0-or-later** ([COPYING](https://github.com/espeak-ng/espeak-ng/blob/master/COPYING): "GNU GENERAL PUBLIC LICENSE Version 3, 29 June 2007") | linked into the sherpa-onnx libraries; data in `assets/models/…/espeak-ng-data/` | GPL-3.0 for the combined work: licence text, notices, Corresponding Source (§6), no further restrictions | **No** | **High** (APK releases) |
| ↳ piper-phonemize, kaldi-native-fbank, kaldi-decoder, kaldifst, OpenFst, simple-sentencepiece, nlohmann/json, fastclustering, cppjieba (the strings `piper`, `kaldi`, `fst::`, `kaldifst`, `sentencepiece`, `nlohmann`, `fastclust` are in the library) | MIT / Apache-2.0 / BSD (each project's LICENSE; the authoritative list is sherpa-onnx's [`cmake/`](https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.8/cmake)) | linked in | Notices | No | Low |
| ↳ **ONNX Runtime 1.28.2** (bundled by the sherpa-onnx AAR) | MIT, © Microsoft Corporation ([repository](https://github.com/microsoft/onnxruntime); its `ThirdPartyNotices.txt` lists more) | `libonnxruntime.so` (22 MB) | Copyright and permission notice, and its third-party notices | No | Low |
| **LiteRT-LM 0.19.1** (`com.google.ai.edge.litertlm:litertlm-android`) | Apache-2.0 (POM; [repository](https://github.com/google-ai-edge/LiteRT-LM)); the AAR ships `LICENSE` and a **2,250,200-byte `THIRD_PARTY_NOTICE.txt`** (about 200 components: TensorFlow Lite, XNNPACK, Abseil, BoringSSL (Apache-2.0), ICU, RE2, SentencePiece, tokenizers, MediaPipe, many Rust crates; one MPL-2.0 component; one "GPL 3 with special bison exception" parser skeleton, which the exception lets us use under any terms) | `liblitertlm_jni.so` (22.7 MB) | Licence copy plus that notice file | No (the notice file is in the AAR, not the APK) | Low-medium |
| Gson 2.14.0, Error Prone annotations 2.48.0, Guava listenablefuture 1.0 (from LiteRT-LM) | Apache-2.0 | dex | Licence copy | No | Low |
| **llama.cpp v1.1.0** (downloaded at build time by `llamacpp/src/main/cpp/CMakeLists.txt`, SHA-256 pinned, compiled statically) | MIT, "Copyright (c) 2023-2026 The ggml authors" ([LICENSE](https://github.com/ggml-org/llama.cpp/blob/master/LICENSE)) | `libpa_llama.so` (56.7 MB) | The copyright notice and permission notice | No | Low |
| dadb 2.0.0 (`dev.mobile:dadb`) | Apache-2.0, © mobile.dev inc. ([repository](https://github.com/mobile-dev-inc/dadb)) | dex | Licence copy | No | Low |
| Okio 2.10.0 (from dadb) | Apache-2.0 (POM) | dex | Licence copy | No | Low |
| **Bouncy Castle 1.87** (`bcprov`, `bcpkix`, `bcutil`, jdk18on) | Bouncy Castle Licence = MIT ("should be read in the same way as the MIT license", [licence page](https://www.bouncycastle.org/about/license/)); "Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc." | dex | "The above copyright notice and this permission notice shall be included in all copies" | No (`META-INF/LICENSE.md` is excluded from the APK) | Low |
| **Apache Commons** Compress 1.27.1, IO 2.16.1, Codec 1.17.1, Lang 3.16.0 | Apache-2.0 | dex | Licence copy, and **their `NOTICE.txt`** (Apache-2.0 §4(d)) | **No**: `META-INF/NOTICE*` is excluded by `app/build.gradle.kts` `packaging` | **Medium** (easy fix) |
| Material icon paths (`app/src/main/res/drawable/ic_mic.xml` is the Material "mic" glyph) | Apache-2.0 (Google Material Icons) | resource | Licence copy | Covered once the Apache text ships | None |

**No GPL, LGPL, AGPL, SSPL, non-commercial or unknown licence** in the Java/Kotlin graph. The only copyleft code in
the APK is eSpeak NG (GPL-3.0), plus LiteRT-LM's single MPL-2.0 component (file-level copyleft: covered by shipping
its notice and pointing to its source).

`gradle/libs.versions.toml` also declares `com.microsoft.onnxruntime:onnxruntime-android` 1.32.0, but no module uses
it. That is harmless: the ONNX Runtime in the APK is sherpa-onnx's own 1.28.2.

### 1.2 Build-time and test-only (not distributed)

| Component | Licence | Note |
|---|---|---|
| JUnit 4.13.2 + Hamcrest 1.3 | EPL-1.0 / BSD-3 | Tests only. EPL-1.0 is GPL-incompatible, but it never enters an APK |
| Robolectric 4.16.1, `android-all-instrumented`, Roborazzi 1.79.0, compose ui-test | Apache-2.0 (android-all: AOSP, Apache-2.0) | Tests only |
| `sherpa-onnx-jvm`, `sherpa-onnx-native-lib-linux-x64`, `sherpa-onnx-native-lib-osx-aarch64` (`:speechcheck`) | Apache-2.0, with eSpeak NG inside | Tests only. Not conveyed, so the GPL's distribution terms don't apply |
| `litertlm-jvm` 0.19.1 (`:llmeval`) | Apache-2.0 | A Mac tool, not distributed |
| AGP 8.13.2, Kotlin Gradle plugins, Gradle wrapper (`gradle/wrapper/gradle-wrapper.jar`, committed) | Apache-2.0 | The wrapper jar in git is Apache-2.0 and may be redistributed |
| Android NDK r29, CMake | Android SDK License Agreement / BSD-3 | Installed by each builder, never committed |
| `llamacpp/tools/stub-include/*.h` | Ours (hand-written declarations) | No third-party text |

**Python** (`finetune/`, `nlu/`, `voice-lab/`, `scripts/`; 105 distinct packages read from the four virtualenvs'
`METADATA`). Every package is MIT, BSD, Apache-2.0, PSF, ISC or HPND, except:

- `certifi` (MPL-2.0) and `tqdm` (MPL-2.0 AND MIT): file-level copyleft, only if we modified and distributed them.
- `namex` and `torchao`: no licence field in their metadata. Upstream they are Apache-2.0 and BSD-3.
- `soundfile` ships `libsndfile` (LGPL-2.1) inside its macOS wheel.
- `openwakeword` code is Apache-2.0, but its pretrained models and ACAV100M features are CC BY-NC-SA (already
  recorded in [WAKE-WORD.md](WAKE-WORD.md)).

None of these is vendored or redistributed: the requirements files only pin versions that each user installs, so
**no Python licence imposes anything on the repository**. Risk: none.

### 1.3 The GPL-3.0 question: eSpeak NG inside the APK

- **The facts.** sherpa-onnx's Android AAR is labelled Apache-2.0, but its native libraries are built with eSpeak NG
  compiled in, as Piper's phonemiser. The app uses that code on every spoken answer (Cori is a VITS Piper voice with
  `espeak-ng-data`).
- **The rule.** The FSF and most practitioners treat linking GPL code into one program, statically or dynamically in
  one process, as making a single combined work. Conveying that work's object code needs the GPL-3.0's terms for the
  whole, not "for that part" as README says today.
- **Why that is fine for us.**
  - Apache-2.0 is compatible with GPL-3.0 (one way), and so is everything else in the APK: MIT, BSD, Bouncy Castle,
    MPL-2.0 (not marked "Incompatible With Secondary Licenses"), the Bison exception and the Unicode licence.
  - Our own Kotlin stays Apache-2.0 in the repository. Only the APK, as a combined work, is passed on under
    GPL-3.0-or-later.
  - That costs nothing here, because the project is fully open anyway.
- **What GPL-3.0 §4–6 require for a GitHub Release** (or a public Actions artifact):
  1. the GPL-3.0 text and a notice saying the APK as a whole is under it, reachable in the app;
  2. **Corresponding Source** "through the same place at no further charge" (§6(d)), with "clear directions next to
     the object code saying where to find" it. For us that means:
     - the tag's own source archive, which GitHub attaches automatically;
     - the exact eSpeak NG fork source:
       `https://github.com/csukuangfj/espeak-ng/archive/ed530aa113046142eb5115cf2fc9157854d0ffe1.zip`;
     - sherpa-onnx at `v1.13.8`;
     - llama.cpp at `v1.1.0`;
     - LiteRT-LM at the tag of 0.19.1.

     §6(d) also says "you remain obligated to ensure that it is available", so attach at least the eSpeak NG zip
     (about 20 MB) and the sherpa-onnx source tarball to every release rather than relying only on links;
  3. no extra restrictions. Release signing is fine: GPL-3.0's "Installation Information" duty applies only to
     object code shipped in or with a "User Product" (hardware), not to an APK download.
- **Alternatives, not recommended:**
  - Build sherpa-onnx with `SHERPA_ONNX_ENABLE_TTS=OFF` and speak with Android's system TTS (the natural voice is
    lost).
  - Use a TTS that does not phonemise with eSpeak NG. Every English Piper, Kokoro and Matcha voice in sherpa-onnx uses
    it.

Complying is the cheaper path.

### 1.4 Ported code inside the repository

| Module | Ported from | Licence of the original | NOTICE | Risk |
|---|---|---|---|---|
| `casambi/` | [lkempf/casambi-bt](https://github.com/lkempf/casambi-bt) (Apache-2.0); [rankjie/casambi-bt](https://github.com/rankjie/casambi-bt) (Apache-2.0, its LICENSE: "Copyright 2022 Lukas Kempf"); [hellqvio86/casambi-classic-ble](https://github.com/hellqvio86/casambi-classic-ble) (Apache-2.0: "This project is licensed under the Apache License, Version 2.0") | Apache-2.0 | `casambi/NOTICE`: names all three, says what changed, disclaims affiliation | None |
| `androidtv/` | [tronikos/androidtvremote2](https://github.com/tronikos/androidtvremote2) 0.3.3 (Apache-2.0); `.proto` files recovered from its descriptors; polo from AOSP's `google-tv-pairing-protocol` (Apache-2.0) | Apache-2.0 | `androidtv/NOTICE` | None |
| `samsungtv/` | Written from the protocol. `SamsungTvRemote.kt` names "the protocol of … the samsungtvws library" | samsungtvws ([xchwarze/samsung-tv-ws-api](https://github.com/xchwarze/samsung-tv-ws-api)) is **LGPL-3.0** | none needed | None. **Settled 29 November 2026:** `samsungtv/` was written from the protocol, not translated from samsungtvws: its own Kotlin design, its own HTTP client, UPnP RenderingControl and token store. It is our Apache-2.0 code |

Apache-2.0 §4(b) asks that modified files carry "prominent notices stating that You changed the files". The module
NOTICE files say this for the whole module, which is the usual reading for a translation. A one-line header in each
ported file ("Ported from casambi-bt (Apache-2.0); modified") would make it watertight; optional.

---

## 2. Models

### 2.1 In the APK (we redistribute these)

| Model (exact file) | Source | Licence (evidence) | What it requires | Comply today? | Risk |
|---|---|---|---|---|---|
| **Wake word**: `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01` (encoder, decoder, joiner fp32, `tokens.txt`, `bpe.model`) | k2-fsa sherpa-onnx `kws-models` release, SHA-256 pinned | **Apache-2.0**: the archive's README front matter says `license: Apache License 2.0` ("训练数据为 gigaspeech XL (10000 小时)": trained on GigaSpeech XL) | Licence copy and attribution. The archive's README is not unpacked into the APK | No | **Medium-low**: see GigaSpeech, §3.2 |
| **Silero VAD** `silero_vad.onnx` | sherpa-onnx `asr-models` release | MIT, "Copyright (c) 2020-present Silero Team" ([LICENSE](https://github.com/snakers4/silero-vad/blob/master/LICENSE)) | Notice in copies | No | Low |
| **Moonshine Tiny (en, int8)** | sherpa-onnx `asr-models`; from [usefulsensors/moonshine](https://github.com/usefulsensors/moonshine) | MIT, "Copyright (c) 2024 Useful Sensors" (the archive's own `LICENSE`). Upstream README: "The models are MIT by default too … the only exceptions are the legacy non-streaming models for languages other than English" | Notice in copies; `fetchSpeechModels` drops the `LICENSE` file | No | Low |
| **Piper Cori (en_GB, medium)** `en_GB-cori-medium.onnx`, `tokens.txt`, `MODEL_CARD` | sherpa-onnx `tts-models` (the earlier public-domain model, pinned) | Recordings public domain (the archive's `MODEL_CARD`: "URL: https://librivox.org · License: public domain"). Weights: [rhasspy/piper-voices](https://huggingface.co/rhasspy/piper-voices) is `license: mit` | Nothing for the recordings; the MIT notice for the weights | `MODEL_CARD` is kept; MIT notice missing | Low |
| **eSpeak NG data** (`espeak-ng-data/`, 355 entries, in Cori's folder) | the same archive | GPL-3.0 | §1.3 | No | (part of risk 1) |
| **Command model** `nlu/assets/nlu/en/model.bin`, `vocab.txt`, `intents.json` (our BERT fine-tune) | ours; base [google/bert_uncased_L-4_H-256_A-4](https://huggingface.co/google/bert_uncased_L-4_H-256_A-4) | Base `license: apache-2.0`; the fine-tune is Apache-2.0. Trained partly on CLINC150 (CC BY 3.0) | Base licence; a modification notice; credit to CLINC150 (good practice) | Card prepared ([command-model.md](../finetune/model-cards/command-model.md)); nothing in the app | Low |

### 2.2 Downloaded on the tablet by the user (we only link; k2-fsa redistributes)

The app fetches these from `github.com/k2-fsa/sherpa-onnx/releases`, pinned by hash. The user downloads the copy, so
redistribution duties fall on k2-fsa. We still show the licence, which the app already does in Settings → Voice →
Speech and in the Downloads list.

| Model | Licence (evidence) | App shows | Risk |
|---|---|---|---|
| Moonshine Base (en, int8) | MIT (Useful Sensors) | "MIT" | None |
| Whisper tiny.en, base.en, small.en (int8) | MIT, "Copyright (c) 2022 OpenAI" ([LICENSE](https://github.com/openai/whisper/blob/main/LICENSE)) | "MIT" | None |
| distil-whisper distil-small.en | MIT ([card](https://huggingface.co/distil-whisper/distil-small.en): "inherits the MIT license from OpenAI's Whisper") | "MIT" | None |
| NVIDIA Parakeet TDT 0.6B v2 | **CC BY 4.0** ([card](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v2): "GOVERNING TERMS: Use of this model is governed by the CC-BY-4.0 license") | "CC BY 4.0, by NVIDIA" | None (attribution given) |
| Zipformer GigaSpeech 2023-12-12 | Apache-2.0 ([card](https://huggingface.co/k2-fsa/sherpa-onnx-zipformer-gigaspeech-2023-12-12)); trained on GigaSpeech | "Apache 2.0" | Low (GigaSpeech, §3.2) |
| Piper Norman (en_US) | Recordings public domain ([MODEL_CARD](https://huggingface.co/rhasspy/piper-voices/blob/main/en/en_US/norman/medium/MODEL_CARD): LibriVox); weights MIT | "Public domain" | None |
| Piper Alba (en_GB) | Recordings CC BY 4.0 (Edinburgh DataShare). The pinned archive was fine-tuned from Lessac, whose Blizzard 2013 data is research-only; upstream's current card says it was retrained from `hifi_tts_92` (Piper 1.5) | "CC BY 4.0, trained from Lessac" with a "not to be passed on" note | Low (we don't redistribute it) |
| Piper Northern English Male | Recordings CC BY-SA 4.0 (OpenSLR 83). The pinned archive was fine-tuned from Lessac; upstream's current card says retrained from `rdh` (CC0) | "CC BY-SA 4.0, trained from Lessac" | Low |
| Android on-device recogniser | The OS's own (Google / Amazon); used through `SpeechRecognizer` | — | None |

**Excluded on licence grounds** (already in code comments and docs, re-checked): Piper lessac, ryan, amy, hfc_*,
semaine (non-commercial or research only), voices whose card gives no licence, openWakeWord pretrained heads
(CC BY-NC-SA), microWakeWord (non-commercial), Picovoice, DaVoice. Good decisions; keep them.

### 2.3 Our fine-tunes, published on Hugging Face (not in the APK; downloaded by the app)

Prepared in [PUBLISHING-MODELS.md](PUBLISHING-MODELS.md), and uploaded as private repositories on 29 November 2026.

| Model | Base and its licence | Licence of our files | Conditions | Comply? | Risk |
|---|---|---|---|---|---|
| **FunctionGemma home v6** (`.litertlm`, int8) | `google/functiongemma-270m-it`: **Gemma Terms of Use** ([terms](https://gemma.ai/resources/terms/), "Last modified: April 1, 2026"; copy at `finetune/model-cards/GEMMA_TERMS.txt`) | Gemma Terms of Use (a "Model Derivative"; it can't be relicensed) | §3.1: pass on the §3.2 use restrictions as an enforceable provision; give recipients a copy of the terms; mark modified files; include a `NOTICE` with "Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms". §3.2: the [Prohibited Use Policy](https://gemma.ai/resources/prohibited-use/) ("Last modified: February 21, 2024"; nothing in it touches turning on lights or timers; its nearest item, "Making automated decisions in domains that affect material or individual rights or well-being", does not apply). §4.2: no trademark rights | **Yes**: `publish_hf.py` stages `GEMMA_TERMS.txt`, `NOTICE` with the exact sentence, a card that opens with "This is a modified version…" and a §3.2 box, and `license: gemma`. The app downloads it from there (pinned commit) and shows the notice, with links to the terms and the Prohibited Use Policy, on its Downloads row (§7 item 14) | Low |
| **Talker v2** (Qwen3-0.6B LoRA merge, GGUF Q8_0, plus Q4_K_M and Q5_K_M) | [Qwen/Qwen3-0.6B](https://huggingface.co/Qwen/Qwen3-0.6B): `license: apache-2.0` | Apache-2.0 | Licence copy (`LICENSE` staged); modification notice (card); attribution of data (Wikipedia, CC BY-SA, credited) | Yes | Low. One doc fix: the card says the teacher was Qwen3-4B, while `finetune/talker_teacher.py` and `.sh` default to Qwen3-8B. Both are Apache-2.0, so the licence is unaffected; make the card match what was run |
| **Command model** (BERT L4-H256) | Apache-2.0 | Apache-2.0 | As above; CLINC150 CC BY 3.0 credited in the card | Yes | None |
| FunctionGemma data v6 (dataset) | generated by our code | Apache-2.0 | none | Yes | None |

**Does Gemma reach the other models?** The Gemma terms also cover "any other machine learning model which is created
by transfer of patterns … or Output of Gemma … including … synthetic data Outputs by Gemma for training". So any
model trained on FunctionGemma's outputs would become a Gemma derivative.
- The code shows none was: the talker's reply inputs come from `llmeval --reply-data` (the project's tools run on
  random homes), its targets from a Qwen teacher, and the BERT data from templates and CLINC150.
- **Keep it that way.** Never train the talker or the command model on FunctionGemma outputs, or they inherit the
  Gemma terms.

**Does Gemma affect the repository's licence?** No.
- The repository holds no Gemma weights. It holds code that fine-tunes, converts and loads any `.litertlm` file, plus
  a verbatim copy of the terms (Google's text, which the terms themselves require us to pass on).
- Code is not a "Model Derivative", which is defined as a model. The model is a separate artifact under its own
  licence, as a font or a dataset would be.
- §3.1 also lets us put "additional or different terms" on our modifications. The Apache-2.0 code is not a
  modification of Gemma.

### 2.4 Models used only on the Mac

The Qwen3 teacher (Apache-2.0); `wikimedia/wikipedia` dumps; openWakeWord features (CC BY-NC-SA: only for heads that
are never published); Piper voices L2-ARCTIC (CC BY-NC) and LibriTTS-R / VCTK (CC BY) for test audio. None is
distributed. No audio derived from them is committed (no `.wav` in git). Risk: none.

---

## 3. Data

### 3.1 Training data of our fine-tunes

| Data | Licence | Used for | Effect on the model's licence | What to do |
|---|---|---|---|---|
| CLINC150 (`clinc/clinc_oos`, pinned revision `155b9c71…`) | CC BY 3.0 ([dataset card](https://huggingface.co/datasets/clinc/clinc_oos): `license: cc-by-3.0`) | 12,000 "not a home command" sentences, command model | None in practice: the classifier does not reproduce the sentences. CC BY asks for attribution if the data is shared, and the card gives it anyway | Credit it in the notices (done in the card) |
| Wikipedia article leads (`wikimedia/wikipedia` 20231101.en) | CC BY-SA 3.0 and GFDL (the [dataset card](https://huggingface.co/datasets/wikimedia/wikipedia)); Wikipedia text is now CC BY-SA 4.0 ([Terms of Use §7](https://foundation.wikimedia.org/wiki/Policy:Terms_of_Use)) | The talker's lookup data | See below | Credit "Wikipedia contributors" in the talker card (done) |
| Qwen3 teacher outputs | Apache-2.0 (no output restrictions) | The talker's targets | None | Fix the 4B / 8B wording |
| Synthetic rows from `TrainingData.kt` and `nlu/train/templates.py` | Ours, Apache-2.0 | FunctionGemma, BERT | None | See the note on Claude-written data, §8 |

**Does CC BY-SA training data make the talker ShareAlike?** Very probably not.
- ShareAlike binds "Adapted Material": a work that copies and transforms the licensed text.
- A model's weights are not generally such a work unless they reproduce substantial parts of the text. Training is
  also covered by text-and-data-mining exceptions in the EU (DSM Directive art. 3 and 4) and argued as fair use in
  the US.
- Major open models (Qwen among them) are trained on Wikipedia and released under Apache-2.0.
- So the weights stay Apache-2.0. Residual risk: low, and it shrinks further with what the talker is: a 0.6B model
  fine-tuned on 2,600 short leads, which it rewords rather than memorises.
- **The data, if published, is CC BY-SA 4.0**, as PUBLISHING-MODELS.md already says.
- **The talker's outputs** at run time paraphrase the Wikipedia text it was just handed, on the user's own tablet.
  That is private use, not "sharing", so no ShareAlike duty arises.

### 3.2 GigaSpeech (open question in WAKE-WORD.md, answered)

- **What the dataset's terms say.** The [dataset page](https://huggingface.co/datasets/speechcolab/gigaspeech):
  - "Researcher shall use the Database only for non-commercial research and educational purposes."
  - "SpeechColab does not own the copyright of the audio files."
  - "speech recognition models trained on the GigaSpeech dataset may be eligible for commercial license".
  - "SpeechColab is not responsible for the license of any machine learning model trained on the GigaSpeech
    dataset."

  The repository itself says it is exploring "new datasets with permissive licenses".
- **Reading.**
  - The research-only clause binds whoever accessed the data (k2-fsa, when training). It does not bind us: we never
    touched GigaSpeech.
  - The model is offered by k2-fsa under Apache-2.0, and SpeechColab expressly disclaims responsibility for trained
    models' licences.
  - Whether k2-fsa could grant Apache-2.0 for commercial use is k2-fsa's question. The weights hold no audio.
  - For a free, non-commercial, open-source project the practical risk is **low**. For someone selling a product
    built on this repository, it is **medium**: say so in the notices.
- **Fix.** Keep the plan in WAKE-WORD.md (a keyword-spotter retrained on CC BY / CC0 data). Until then, the notices
  name GigaSpeech and its terms. The same applies to the optional zipformer recogniser, which is not bundled.

### 3.3 Runtime sources

| Source | Terms (official page) | What the app does | Gap | Risk |
|---|---|---|---|---|
| **Wikipedia** search + extracts (`en.wikipedia.org/w/api.php`) | Text CC BY-SA 4.0. Attribution by "hyperlink (where possible) or URL to the page" ([Terms of Use §7](https://foundation.wikimedia.org/wiki/Policy:Terms_of_Use)). [User-Agent policy](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy): "Scripts should use an informative User-Agent string with contact information, or they may be blocked without notice" | Sends only the question; speaks "Wikipedia says: …"; UA `PrivateAssistant/<version> (Android home assistant)` with no contact | Speaking an excerpt to the person who asked is private use, not public sharing, so no CC duty. "Wikipedia says:" is good practice. The UA has no contact | Low. Set `WikipediaSearch.CONTACT` to the public repository URL. Optionally show the article title on screen |
| **Open-Meteo** forecast + geocoding | [Terms](https://open-meteo.com/en/terms): free API "for non-commercial use"; commercial means "Websites or apps that have subscriptions or display advertisements" or "Commercial products"; "Less than 10'000 API calls per day, 5'000 per hour and 600 per minute". [Licence](https://open-meteo.com/en/licence): data CC BY 4.0, "You must include a link next to any location Open-Meteo data are displayed", e.g. "Weather data by Open-Meteo.com" | Named in the privacy and setup texts; no attribution or link where the weather shows | **Attribution missing.** Use is non-commercial (free, no ads) and each tablet makes a handful of calls a day | **Medium-low**. Add the attribution line; README tells forks that commercial use needs an Open-Meteo plan |
| **News RSS** (`core/.../NewsFeeds.kt`): BBC News (default), The Guardian, NPR, Sky News, Al Jazeera English, El País, El Mundo, 20minutos | Each publisher's feed is offered for feed readers. The BBC's and the Guardian's pages could not be fetched automatically. The BBC's last published RSS guidance ([archived](https://webarchive.library.unt.edu/web/20080916170926/http://news.bbc.co.uk/1/hi/help/3223484.stm)) asks for attribution "BBC News" and forbids BBC logos | Fetches the chosen feed when asked; speaks "Here are the headlines. …"; publisher named only in Settings | No spoken or on-screen attribution; no logos used (good) | Low. Say "From BBC News: …" (the feed's name) and show it beside the headlines; re-read each publisher's feed terms before adding one |
| **Watchmode** (`api.watchmode.com/v1`: `autocomplete-search`, `title/{id}/sources`), What to watch, added 30 November 2026 | [Pricing](https://api.watchmode.com/pricing): the free Developer plan is "Non-commercial use, with attribution": "Free use must credit and link to Watchmode.com wherever its data is displayed"; 2,500 credits a month; sources in up to 3 countries. [Terms](https://api.watchmode.com/tc) (updated 24 October 2026): use the non-image data "in a software application that you own"; "You may not resell any of the data or share it with 3rd parties"; free-plan data may be cached "for up to 30 days"; stored data deleted when the account is cancelled; image URLs (posters) are "Third-Party Images" with no licence granted, and "hotlinking to images hosted on Watchmode's CDN … is prohibited" | Each household uses its own key (none ships in the repository), sealed on its tablet; searches only on Find; sources kept 24 h; no posters loaded; "Data from Watchmode" linking to watchmode.com on the panel and its Settings page, and in the licences page | None while the app is free and each household uses its own key. A fork that sells the app, or shares one key between households, needs a paid plan (commercial use, no attribution required) | Low. Keep the attribution and the no-poster rule; never ship a key |
| USDA FSIS / FoodKeeper tables (`core/.../Kitchen.kt`) | US federal government works: public domain (17 U.S.C. §105) | Cited in code | none | None |
| King Arthur Baking weight chart, USDA FoodData Central (unit conversions) | Facts (weights per cup), not copyrightable | Cited in code | none | None |
| CLDR plural rules (`core/.../ReplyFormat.kt`, from `cldr-core@46.0.0`) | Unicode License v3 (needs its copyright and permission notice with copies of the data) | Rules transcribed into Kotlin with a link | The notice is not reproduced | Low: add the Unicode notice to the third-party notices |
| Casambi cloud, Android TV box, Samsung TV | §4 | | | |

### 3.4 Wikipedia text and other non-Apache files committed to the repository

These files are in git, so publishing the repository republishes them. Apache-2.0 does not cover them; they are
CC BY-SA 4.0 (Wikipedia text) and need attribution and their own licence.

- `assistant/src/test/resources/lookup/*.json` (9 saved API responses)
- `llmeval/tools/general-questions-wikipedia.json`, `general-questions-wikipedia-top3.json`
- `llmeval/tools/general-questions-talker-v1-answers.jsonl`, `…-v2-answers.jsonl` (answers derived from those texts)
- `app/src/test/kotlin/…/DemoVideoFrames.kt`: the `UMAMI` constant. Its comment already gives the revision
  (1386835649) and CC BY-SA 4.0.
- `docs/media/demo.mp4` and `demo-preview.gif`: they show and speak that Umami text. The voices are Cori and Norman
  (public domain recordings, MIT weights); the captions are rendered with macOS system fonts, which allows rendering
  output. Give the video the credit "Includes text from the Wikipedia article 'Umami' (CC BY-SA 4.0)" and license
  the video CC BY-SA 4.0, or keep the quotation short enough to be a quotation.
- `finetune/model-cards/GEMMA_TERMS.txt`: Google's text, © Google, reproduced as the terms require. Not Apache-2.0.
- `nlu/assets/nlu/en/vocab.txt` (Google BERT's vocabulary, Apache-2.0) and `core/src/test/resources/kws-bpe.model`
  (from the k2-fsa KWS archive, Apache-2.0): third-party, but under the same licence. Name them in NOTICE.

**Fix:** a [`REUSE.toml`](https://reuse.software/spec/) at the root (or a short `LICENSE`/README note in each of
those folders) that marks these paths with their licence and attribution, plus the licence texts in `LICENSES/`.
Risk today: **low** (attribution exists in code comments, not where a reuser looks).

---

## 4. Third-party services and protocols

| Item | How it's used | Terms that apply | Risk | Fix |
|---|---|---|---|---|
| **Casambi BLE protocol** (`casambi/`) | Talks to the household's own lights. A Kotlin port of open-source reverse-engineered clients (casambi-bt and forks, Apache-2.0, public since 2022; casambi-bt says "The author is not associated with Casambi and the implementation is based on his own analysis of the protocol") | No published protocol licence. Interoperability reverse engineering is protected in the EU (Software Directive 2009/24/EC art. 6) and the US (17 U.S.C. §1201(f)). We did not decompile anything; we ported others' clean implementations | Low | None needed beyond the NOTICE disclaimer |
| **Casambi cloud** (`api.casambi.com`: `/network/uuid/{mac}`, `/network/{id}/session`, `/network/{id}/`, `/fixture/{id}`) | Fetches the network's keys and layout with the user's own network password, as the official app and casambi-bt do. **No API key in the code**: the only header is the per-login session (`X-Casambi-Session`), so there is no secret to leak | Casambi's [developer docs](https://docs.dev.casambi.com/developer-documentation/overview): "to use REST API or Casambi WebSocket one must have valid developer API key". An API agreement is signed through support ([PDF](https://casambi.com/wp-content/uploads/sites/2/2020/04/casambi-cloud-API-online.pdf)). The [Casambi Pro EULA](https://casambi.com/casambi-pro-eula/) §4 forbids users to "access the Services except through the interfaces expressly provided by Casambi Pro and Casambi App" and to "reverse engineer, decompile …" | **Low-medium.** The endpoints used are the app's, not the documented developer API, so the developer-key rule arguably doesn't apply; but the EULA clause binds users who accepted it, and Casambi could block the client or ask GitHub for a takedown. The long-standing public projects (casambi-bt, its Home Assistant integration) suggest they tolerate it | Keep "not affiliated, endorsed or supported" in README as well as NOTICE. Don't ship a shared credential or API key. Say users connect their own network with their own password. Optional: ask Casambi support for a developer key or a no-objection |
| **Android TV Remote v2 + polo pairing** (`androidtv/`) | Pairs with the code the TV shows, like Google's TV remote app | Google's protocol, published as AOSP code under Apache-2.0; port of androidtvremote2 (Apache-2.0) | None | — |
| **ADB over TCP** (dadb) | Optional "What's playing", after the user allows the RSA key on the box | User-enabled developer feature of their own device | None | — |
| **Samsung remote WebSocket + UPnP RenderingControl** (`samsungtv/`) | Pairs after the user presses Allow on the TV | Undocumented but widely implemented (samsungtvws, Home Assistant); UPnP is an open standard | Low | None: no samsungtvws (LGPL-3.0) code was copied (§1.4, settled) |
| **Amazon Fire tablet** | Runs as launcher and assistant; TESTING.md uses `adb shell pm enable --user 10 com.amazon.tablet.voiceassistant` (Alexa) | The owner's own device. No Amazon SDK, no Amazon Appstore distribution, no circumvention | None | — |
| **Google Play services** | Not used (no `com.google.android.gms` in the graph) | — | None | — |
| **Hugging Face, GitHub** | Hosting models and APKs | Their ToS; repositories must stay ungated for the app (PUBLISHING-MODELS §7) | None | — |

**Secrets:** a scan for hard-coded keys, tokens and passwords in `*.kt`, `*.py`, `*.kts`, `*.properties` and `*.json`
found none apart from test fixtures (a test TLS keystore, `samsungtv/src/test/resources/samsung/fake-tv.p12`). Release
signing comes from outside the repository (`PA_KEYSTORE_*`).

---

## 5. Trademarks

| Mark | Where | Use | Risk | Fix |
|---|---|---|---|---|
| Casambi | module name, UI, docs | Nominative (what it works with); disclaimer in `casambi/NOTICE` | Low | Repeat the disclaimer in README |
| Samsung, Tizen, Android TV, Google TV, Xiaomi | UI ("Connect the Samsung TV"), docs | Nominative | Low | Disclaimer |
| Netflix, YouTube, Disney+, Prime Video, BBC iPlayer, HBO Max, SkyShowtime, … (`core/.../TvApps.kt`) | Launches the app by package name; names spoken and shown | Nominative; no logos or icons bundled (the app has 4 drawables of its own and Material icons) | Low | Disclaimer. Never add their logos |
| BBC News, The Guardian, NPR, Sky News, Al Jazeera, El País, El Mundo, 20minutos | News feed list | Nominative | Low | As above; no logos |
| Watchmode (a trademark of Meteoric, LLC) and the streaming services in `tv/watch-links.json` | What to watch: "Data from Watchmode", service names as Watchmode gives them | Nominative; the attribution the free plan asks for; no Watchmode or service logos and no posters | Low | "Watchmode is not affiliated with this app" in the licences text; never add their logos |
| Gemma, FunctionGemma, Google | model card, repository names `…-functiongemma-home` | Gemma terms §4.2: "Nothing in this Agreement grants you any rights to use Google's trademarks … or to otherwise suggest endorsement". Naming the base in a derivative's name is common and descriptive | Low | Keep the cards' "modified version of Google's FunctionGemma" and add "not affiliated with or endorsed by Google" |
| Qwen, Whisper, Moonshine, Parakeet, NVIDIA, OpenAI, Piper | docs, Settings | Nominative attribution, required by their licences anyway | None | — |
| Amazon, Fire, Alexa | README, privacy texts | Nominative ("runs on an Amazon Fire tablet") | None | Disclaimer |
| Android | "Android app", "Android's recogniser" | Nominative. Google's brand rules allow "for Android" wording; don't use the robot logo | None | — |
| **The app's own name**: "Home" (launcher label), "PrivateAssistant" (project, package `dev.privateassistant`, User-Agent) | | "Home" is generic; "PrivateAssistant" is descriptive | Low. A store listing would need a more distinctive name; GitHub doesn't | Search the EUIPO/USPTO registers before any store listing |

**Suggested README line** (one paragraph under "Licence"): "Casambi, Samsung, Android, Google TV, Gemma, Amazon,
Fire, Alexa, Netflix, YouTube, BBC and other names are trademarks of their owners, used here only to say what the app
works with. This project is not affiliated with or endorsed by any of them."

---

## 6. The repository's own licence

### 6.1 What the licence must work with

| Constraint | Apache-2.0 | MIT | MPL-2.0 | GPL-3.0-or-later | AGPL-3.0-or-later |
|---|---|---|---|---|---|
| Ported Apache-2.0 code (`casambi/`, `androidtv/`) | Same licence | Allowed, but those files keep Apache-2.0 terms (NOTICE, change notices): a two-licence repository | Allowed (combined), files keep Apache terms | Allowed (Apache-2.0 → GPL-3.0 is one-way compatible) | Allowed |
| Apache-2.0 / MIT / BSD dependencies | Yes | Yes | Yes | Yes | Yes |
| eSpeak NG (GPL-3.0) linked into the APK | Yes: the APK is GPL-3.0 as a combined work, the source stays Apache | Yes, same | Yes, same (MPL-2.0 allows GPL as a "Secondary License") | Yes, and source and binary licences then match | Yes |
| LiteRT-LM third-party set (MPL-2.0 part, Bison exception, ICU, BoringSSL Apache) | Yes | Yes | Yes | Yes | Yes |
| GPL-2.0-only code (none today) | — | — | — | Would conflict | Would conflict |
| Gemma Terms (model only) | Unaffected: separate artifact | Unaffected | Unaffected | Unaffected: a model loaded at run time is data, not part of the program | Unaffected |
| CC BY-SA files in the repository | Marked separately | Marked separately | Marked separately | Marked separately (CC BY-SA 4.0 → GPL-3.0 is one-way compatible, but marking is clearer) | Same |

### 6.2 Comparison for this project

| | **Apache-2.0** (current) | MIT | MPL-2.0 | GPL-3.0 | AGPL-3.0 |
|---|---|---|---|---|---|
| Fully open source (OSI, FSF free) | Yes | Yes | Yes | Yes | Yes |
| Explicit patent grant, and its loss on a patent suit | **Yes** (§3) | No (implied at best) | Yes | Yes (§11) | Yes |
| Others may reuse modules (`casambi`, `androidtv`, `nlu`) in closed or permissive projects | Yes | Yes | Yes, file-level | No (their whole work becomes GPL) | No |
| Matches the base models' licences (BERT, Qwen: Apache-2.0) and the ported code | **Exactly** | Close | — | — | — |
| Forces forks of the app to stay open | No | No | Changed files only | Yes | Yes, and also for network use |
| Network clause relevant? | — | — | — | — | No: the app runs on the user's tablet, no one uses it "over a network" |
| Notice burden for us | NOTICE file; licence text | Copyright line | Header or notice per file | Licence text, source offer | Same, plus a network source offer |
| Owner's stated preference | "Apache-2.0 is ok" | | | | |

### 6.3 Recommendation

**Keep Apache-2.0 for the repository, and say plainly that the built APK is distributed under GPL-3.0-or-later as a
whole because it includes eSpeak NG.** Models keep their own licences.

- Apache-2.0 matches the code we ported and the two Apache-2.0 base models. It carries the patent grant MIT lacks,
  and lets the protocol modules be reused anywhere.
- GPL-3.0 would only add copyleft for forks, which the owner has not asked for. It would stop the Casambi and
  Android TV ports being reused by the permissive projects they came from.
- AGPL's network clause has nothing to bite on.
- MPL-2.0 adds per-file bookkeeping for little gain.
- The GPL-3.0 obligation on the APK exists whichever licence the source has. Choosing GPL for the source would not
  remove the release-time duties in §1.3, only make the wording simpler.

### 6.4 Files to add (none were changed by this audit except the two new documents)

| File | Content |
|---|---|
| `LICENSE` | Keep as is (the unmodified Apache-2.0 text). Its appendix's `[yyyy] [name]` placeholder is part of the official text; don't edit it |
| `NOTICE` (new, root) | A short Apache-2.0 §4(d) NOTICE: "PrivateAssistant. Copyright 2026 the PrivateAssistant authors." Then one line each for the ported code (pointing to `casambi/NOTICE`, `androidtv/NOTICE`), BERT's `vocab.txt` and `kws-bpe.model` (Apache-2.0, Google / k2-fsa), "The command model was trained in part on CLINC150 (CC BY 3.0, Larson et al. 2019)", and "Files listed in REUSE.toml carry other licences". Keep it short: everyone who redistributes must carry it |
| `THIRD_PARTY_NOTICES.md` (new, root) | **Draft added with this audit.** What the APK contains, with licence, copyright and source links. The same content goes into the APK as `assets/licenses/` |
| `LICENSES/` | Full texts: `Apache-2.0.txt`, `MIT.txt`, `GPL-3.0-or-later.txt`, `CC-BY-SA-4.0.txt`, `CC-BY-4.0.txt`, `CC-BY-3.0.txt`, `Unicode-3.0.txt`, `BSD-3-Clause.txt` (REUSE layout) |
| `REUSE.toml` (new, root) | Annotations for the non-Apache paths in §3.4 (Wikipedia fixtures, the demo video, `GEMMA_TERMS.txt`) |
| Per-file headers | **Not needed.** Apache-2.0 does not require them, and a root LICENSE + REUSE.toml covers the tree. Optional: an SPDX line in ported files (`casambi/`, `androidtv/`) with "modified" |
| README "Licence" section | Rewrite: source Apache-2.0; APK GPL-3.0-or-later as a combined work (eSpeak NG), with where the source is; models (table); data files (REUSE.toml); attribution (Open-Meteo, Wikipedia, news publishers); trademark paragraph (§5) |
| Model licence files | Already handled per Hugging Face repository by `finetune/publish_hf.py` (`LICENSE`, `GEMMA_TERMS.txt`, `NOTICE`) |
| `.github/workflows/release.yml` notes | "This APK includes eSpeak NG and is distributed under GPL-3.0-or-later as a whole. Source: this tag's source archive; eSpeak NG fork (attached); sherpa-onnx v1.13.8 (attached); llama.cpp v1.1.0; LiteRT-LM 0.19.1." |

---

## 7. Checklist of fixes, in priority order

**Before the first public APK (tag `v*` or a public Actions artifact):**

1. [x] **GPL compliance for the APK.** *Done 29 November 2026.*
   - Add `LICENSES/GPL-3.0-or-later.txt` to the app assets. *Done: `assets/licenses/GPL-3.0-or-later.txt`, the
     unmodified text from gnu.org.*
   - Add a line in the licences screen: "This app includes eSpeak NG (GPL-3.0-or-later); the app as distributed is
     licensed under GPL-3.0-or-later; source at <repository URL>/releases/tag/<tag>". *Done: "The app as a whole" on
     the Open-source licences page, with `Project.releaseUrl(versionName)`.*
   - Extend `release.yml` to attach the eSpeak NG fork zip (`csukuangfj/espeak-ng@ed530aa1`) and the sherpa-onnx
     `v1.13.8` source tarball, and to write the directions above into the release notes. *Done: both pinned in the
     workflow's `env` (it fails if `libs.versions.toml` pins another sherpa-onnx), attached as
     `espeak-ng-ed530aa1.zip` and `sherpa-onnx-v1.13.8.tar.gz`; the notes list all the Corresponding Source.*
   - Fix README's "for that part" wording. *Done (README, "Licence").*
2. [x] **Stop stripping notices.** *Done.*
   - In `app/build.gradle.kts`, replace the `META-INF/LICENSE*` and `META-INF/NOTICE*` excludes with
     `resources.merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")`, or keep the excludes and copy their text
     into `assets/licenses/`. *Done both ways: the merges (the jars' `META-INF/LICENSE*`, `NOTICE*` are in the APK,
     checked with `unzip -l`), and the Commons NOTICE texts are in `THIRD_PARTY_NOTICES.txt`.*
   - `META-INF/{AL2.0,LGPL2.1}` is the Android Studio template's exclude. No jar in the release classpath carries
     those files (checked), so it removes nothing; leave it.
3. [x] **Open-source licences screen** (a new Settings entry, e.g. under Tablet & privacy: "Open-source licences"). It shows
   `assets/licenses/THIRD_PARTY_NOTICES.txt`, the licence texts, LiteRT-LM's `THIRD_PARTY_NOTICE.txt` (extract it
   from the AAR with a small Gradle task) and ONNX Runtime's `ThirdPartyNotices.txt`. Plain text and a scroll view are
   enough; no Play services plugin. *Done: Settings → Tablet & privacy → Privacy → Open-source licences
   (`ui/Licences.kt`), filled by the `licenceAssets` Gradle task from NOTICE, THIRD_PARTY_NOTICES.md, LICENSES/, the
   LiteRT-LM AAR and `app/licenses/onnxruntime/` (ONNX Runtime's own files, from its 1.28.0 release: sherpa-onnx's
   AAR carries none, and 1.28.2 was never published on its own). Long texts are shown 300 lines a page.*
4. [x] **`fetchSpeechModels`:** also keep `*/LICENSE` and `*/README.md` from the Moonshine archive and `*/README.md`
   from the KWS archive (a few KB), and list Silero VAD's MIT notice and piper-voices' MIT notice in the notices file.
   *Done; the archives' SHA-256 checks are unchanged.*
5. [x] **Open-Meteo attribution:** "Weather data by Open-Meteo.com" with a link (CC BY 4.0) next to the weather on
   Home and in the notices; one README line for forks about the non-commercial free tier. *Done: under the weather on
   Home (every layout) and in the forecast panel, as a string resource; in the notices and on the licences page;
   README "Licence" tells forks. The idle clock and the screen saver also show the temperature without the line:
   decide whether they need it too.*

**Before or soon after making the repository public:**

6. [x] Root `NOTICE`, `LICENSES/`, `REUSE.toml` (§6.4); README "Licence" rewrite with the trademark paragraph.
   *Done. `LICENSES/` also holds `LicenseRef-Gemma-Terms-of-Use.txt` (a copy of `GEMMA_TERMS.txt`) for REUSE.*
7. [x] Credit line under the demo video in README (Umami, Wikipedia, CC BY-SA 4.0; voices Cori and Norman, public
   domain recordings). *Done; the video is CC BY-SA 4.0 (owner's decision) and marked so in REUSE.toml.*
8. [x] `WikipediaSearch.CONTACT` = the public repository URL (the User-Agent policy; it also lifts the rate limit).
   *Done: `Project.REPOSITORY_URL`, https://github.com/feleir/privateassistant.*
9. [x] Spoken and on-screen news attribution ("From BBC News: …"). *Done: `Say.News.headlinesFrom`, with the name from
   `NewsFeeds` by the feed's address; a custom feed is said as before, without a name.*
10. [x] Casambi disclaimer in README; decide whether to ask Casambi (§8). *Done; the owner chose to publish with the
    disclaimer, without asking.*
11. [x] Confirm `samsungtv/` contains no code translated from samsungtvws (LGPL-3.0). *Settled: written from the
    protocol (own Kotlin design, own HTTP client, UPnP, token store); §1.4.*
12. [x] Talker card: teacher model name (Qwen3-4B or 8B, whichever ran for round 2). *Qwen3-4B: the teacher server's
    log of round 2 (28 November 2026) loaded `Qwen3-4B-Q4_K_M.gguf`, as finetune/README.md's commands pass it. The
    card already said 4B; the scripts' default (8B) was what was wrong, and now says 4B.*
13. [x] Hugging Face cards: add "not affiliated with or endorsed by Google / Alibaba" (trademark hygiene). *Done in all
    four cards (nothing uploaded).*
14. [x] When the app downloads FunctionGemma from Hugging Face (PUBLISHING-MODELS §7.4): show "Gemma Terms of Use"
    with the notice sentence and links to the terms and the Prohibited Use Policy on the Downloads row. *Done
    (29 November 2026): the app downloads it from `Feleir/privateassistant-functiongemma-home` at a pinned commit, and
    the row shows "Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms."
    with the links "Gemma Terms of Use" (https://gemma.ai/resources/terms/) and "Prohibited Use Policy"
    (https://gemma.ai/resources/prohibited-use/), in every state of the row (`ModelCatalog.GEMMA_NOTICE`,
    `DownloadsNoticeTest`).*

**Later:**

15. [ ] Retrain the wake-word spotter on CC BY / CC0 audio, which settles GigaSpeech (WAKE-WORD.md plan, step 5).
16. [ ] Switch Alba and Northern English to upstream's retrained models once sherpa-onnx converts them; drop the
    Lessac note.
17. [x] Drop the unused `onnxruntime` entry from `gradle/libs.versions.toml` (cosmetic). *Done; no module used it.*
18. [ ] Re-run this audit when a dependency, model or data source is added. The quick checks are the Gradle
    `releaseRuntimeClasspath` tree, `unzip -l` of the APK for `lib/` and `assets/models/`, and each new model's own
    card.

---

## 8. Decisions for the owner

**Decided on 29 November 2026:** every recommendation below. The source stays Apache-2.0 and the APK is
GPL-3.0-or-later as a whole (1); the Casambi code is published with the "not affiliated" disclaimer (2); the demo
video is CC BY-SA 4.0 with a credit line (3); the GigaSpeech-trained wake model stays for now, with the note in the
notices (4); the copyright holder is "the PrivateAssistant authors" (6).

1. **Accept that the APK is GPL-3.0-or-later** (recommended; it costs nothing for an open project). Or drop the
   natural voice and use Android's system TTS to keep the APK Apache-only.
2. **Casambi.** Publish as is with the disclaimer (recommended; matches what casambi-bt has done since 2022), or
   first ask Casambi support for a developer key or a no-objection.
3. **The demo video's licence:** CC BY-SA 4.0 (simplest, because it contains Wikipedia text), or re-record it with a
   question whose answer is not Wikipedia text.
4. **GigaSpeech:** accept the bundled wake model for now with the note in the notices (recommended), or make the
   retrain a release blocker.
5. **Claude-written training data.** Most of the code, including the phrase lists in `TrainingData.kt` and
   `nlu/train/templates.py` that FunctionGemma and the command model were trained on, was written with Claude Code
   (nearly every commit carries a Claude co-author line: 459 of 484 on 29 November 2026).
   - Anthropic's [consumer terms](https://www.anthropic.com/legal/consumer-terms) (§3, effective 8 October 2025)
     forbid using the services "to develop any products or services that compete with our Services, including to
     develop or train any artificial intelligence or machine learning algorithms or models". The commercial terms
     have a similar competing-product clause.
   - A home-command classifier and a 270M home-control model for one kitchen tablet are not plausibly "competing"
     with Claude, so the risk is **low**.
   - The talker's targets came from Qwen, not Claude.
   - The owner may want to confirm which terms their plan is under.
6. **Copyright holder wording** for NOTICE: "the PrivateAssistant authors" (recommended: no personal name in the
   repository), or a name of the owner's choosing.
