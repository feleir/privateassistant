# Third-party notices

What a built APK of PrivateAssistant contains that is not ours, with each item's licence, copyright line and source,
made from the audit in [docs/LICENSING.md](docs/LICENSING.md) (29 November 2026). The APK carries this file as
`assets/licenses/THIRD_PARTY_NOTICES.txt`, with the full licence texts beside it, and shows them in Settings → Tablet &
privacy → Privacy → Open-source licences. Update it whenever a dependency, model or data source changes.

The source code in this repository is licensed under the Apache License 2.0 ([LICENSE](LICENSE), [NOTICE](NOTICE)).
Model files, voices and data keep their own licences, listed below. The full licence texts are in
[LICENSES/](LICENSES).

## The APK as a whole: GPL-3.0-or-later

The app includes **eSpeak NG**, licensed under the GNU General Public License version 3 or later, compiled into the
sherpa-onnx native libraries (`libsherpa-onnx-jni.so`, `libsherpa-onnx-c-api.so`, `libsherpa-onnx-cxx-api.so`) and
shipped as data in `assets/models/vits-piper-en_GB-cori-medium/espeak-ng-data/`. The APK, as a combined work, is
therefore distributed under the **GNU General Public License version 3 or later** (`LICENSES/GPL-3.0-or-later.txt`).
Every other component below is under a licence compatible with it. The app's own source code is also available
under the Apache License 2.0.

Corresponding Source for each release, at https://github.com/feleir/privateassistant/releases/tag/v<version>:
- this repository at the release's tag (GitHub's source archive of the tag);
- eSpeak NG as built by sherpa-onnx, attached to the release as `espeak-ng-ed530aa1.zip`, from
  https://github.com/csukuangfj/espeak-ng/archive/ed530aa113046142eb5115cf2fc9157854d0ffe1.zip
  (pinned by sherpa-onnx's `cmake/espeak-ng-for-piper.cmake` at v1.13.8);
- sherpa-onnx v1.13.8, attached to the release as `sherpa-onnx-v1.13.8.tar.gz`, from
  https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.8;
- llama.cpp v1.1.0: https://github.com/ggml-org/llama.cpp/tree/v1.1.0;
- LiteRT-LM 0.19.1: https://github.com/google-ai-edge/LiteRT-LM.

## Libraries in the APK

| Component | Version | Licence | Copyright / notice | Source |
|---|---|---|---|---|
| eSpeak NG (sherpa-onnx fork) | `ed530aa1` | GPL-3.0-or-later | The eSpeak NG authors | https://github.com/csukuangfj/espeak-ng |
| sherpa-onnx | 1.13.8 | Apache-2.0 | Copyright (c) Xiaomi Corporation (the source files' headers) and the sherpa-onnx contributors | https://github.com/k2-fsa/sherpa-onnx |
| piper-phonemize, kaldi-native-fbank, kaldi-decoder, kaldifst, OpenFst, simple-sentencepiece, nlohmann/json, cppjieba and the other libraries sherpa-onnx links (see its `cmake/` directory) | as pinned by sherpa-onnx 1.13.8 | MIT / Apache-2.0 / BSD | their authors | https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.8/cmake |
| ONNX Runtime | 1.28.2 (bundled by sherpa-onnx) | MIT | Copyright (c) Microsoft Corporation; its third-party notices are shipped as `assets/licenses/onnxruntime-ThirdPartyNotices.txt` (taken from the 1.28.0 release, the nearest one published) | https://onnxruntime.ai |
| LiteRT-LM | 0.19.1 | Apache-2.0 | Google LLC; the AAR's `THIRD_PARTY_NOTICE.txt` (about 200 components, among them one MPL-2.0 component and one GPL-3.0 parser skeleton under the Bison exception) is shipped unchanged as `assets/licenses/LiteRT-LM-THIRD_PARTY_NOTICE.txt` | https://github.com/google-ai-edge/LiteRT-LM |
| llama.cpp / ggml | v1.1.0 | MIT | Copyright (c) 2023-2026 The ggml authors | https://github.com/ggml-org/llama.cpp |
| AndroidX and Jetpack Compose (activity, annotation, collection, compose ui/foundation/material3/material-icons, core, emoji2, lifecycle, savedstate, startup, tracing, profileinstaller, …) | Compose BOM 2025.10.01 | Apache-2.0 | The Android Open Source Project | https://android.googlesource.com/platform/frameworks/support |
| Material icons (`ic_mic` glyph, material-icons-extended) | 1.7.8 | Apache-2.0 | Google LLC | https://github.com/google/material-design-icons |
| Kotlin standard library, kotlin-reflect | 2.4.0 | Apache-2.0 | JetBrains s.r.o. and Kotlin Programming Language contributors | https://github.com/JetBrains/kotlin |
| kotlinx.coroutines | 1.11.0 | Apache-2.0 | JetBrains s.r.o. and contributors | https://github.com/Kotlin/kotlinx.coroutines |
| kotlinx.serialization | 1.10.0 | Apache-2.0 | JetBrains s.r.o. and contributors | https://github.com/Kotlin/kotlinx.serialization |
| JetBrains annotations | 23.0.0 | Apache-2.0 | JetBrains s.r.o. | https://github.com/JetBrains/java-annotations |
| JSpecify | 1.0.0 | Apache-2.0 | The JSpecify Authors | https://github.com/jspecify/jspecify |
| Gson | 2.14.0 | Apache-2.0 | Google Inc. | https://github.com/google/gson |
| Error Prone annotations | 2.48.0 | Apache-2.0 | Google Inc. | https://github.com/google/error-prone |
| Guava listenablefuture | 1.0 | Apache-2.0 | Google Inc. | https://github.com/google/guava |
| dadb | 2.0.0 | Apache-2.0 | Copyright (c) 2021 mobile.dev inc. | https://github.com/mobile-dev-inc/dadb |
| Okio | 2.10.0 | Apache-2.0 | Square, Inc. | https://github.com/square/okio |
| Bouncy Castle (bcprov, bcpkix, bcutil, jdk18on) | 1.87 | MIT (Bouncy Castle Licence) | Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org) | https://www.bouncycastle.org |
| Apache Commons Compress | 1.27.1 | Apache-2.0 | NOTICE below | https://commons.apache.org/proper/commons-compress/ |
| Apache Commons IO | 2.16.1 | Apache-2.0 | NOTICE below | https://commons.apache.org/proper/commons-io/ |
| Apache Commons Codec | 1.17.1 | Apache-2.0 | NOTICE below | https://commons.apache.org/proper/commons-codec/ |
| Apache Commons Lang | 3.16.0 | Apache-2.0 | NOTICE below | https://commons.apache.org/proper/commons-lang/ |
| Unicode CLDR plural rules (transcribed in `core/.../i18n/ReplyFormat.kt`) | cldr-core 46.0.0 | Unicode License v3 | Copyright © 2015-2024 Unicode, Inc. (the notice is reproduced below) | https://github.com/unicode-org/cldr-json |

The jars' own `META-INF/LICENSE*` and `META-INF/NOTICE*` files are also kept in the APK.

### Code ported into this repository

| Module | Ported from | Licence |
|---|---|---|
| `casambi/` | casambi-bt (the casambi-bt authors), casambi-bt-revamped (the casambi-bt-revamped authors), casambi-classic-ble (the casambi-classic-ble authors) | Apache-2.0; see [`casambi/NOTICE`](casambi/NOTICE) |
| `androidtv/` | androidtvremote2 0.3.3 (the androidtvremote2 authors); Google TV pairing protocol (AOSP) | Apache-2.0; see [`androidtv/NOTICE`](androidtv/NOTICE) |

`samsungtv/` is our own code, written from the protocol (its own Kotlin design, HTTP client, UPnP control and token
store); no code or tests were translated from the samsungtvws library (LGPL-3.0).

## Models and data in the APK

| File(s) | Licence | Credit / notes | Source |
|---|---|---|---|
| Wake word: `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01` (its `README.md` is kept beside it) | Apache-2.0 (the model's README) | Trained with icefall by the k2-fsa project on GigaSpeech XL. **Note:** GigaSpeech's own terms restrict *the dataset* to "non-commercial research and educational purposes", and SpeechColab "is not responsible for the license of any machine learning model trained on" it. This free, non-commercial project uses the model as k2-fsa licenses it; anyone using this app commercially should evaluate GigaSpeech's terms first. A replacement trained on CC BY / CC0 audio is planned (docs/WAKE-WORD.md) | https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models |
| Silero VAD (`silero_vad.onnx`) | MIT | Copyright (c) 2020-present Silero Team | https://github.com/snakers4/silero-vad |
| Moonshine Tiny, English, int8 (its `LICENSE` and `README.md` are kept beside it) | MIT | Copyright (c) 2024 Useful Sensors; ONNX conversion by sherpa-onnx | https://github.com/usefulsensors/moonshine |
| Piper voice "cori" (en_GB, medium; its `MODEL_CARD` is kept beside it) | Weights: MIT (rhasspy/piper-voices, `license: mit`). Recordings: public domain (LibriVox) | Trained by the voice's author from LibriVox recordings (see the MODEL_CARD); sherpa-onnx conversion | https://huggingface.co/rhasspy/piper-voices |
| eSpeak NG data (`espeak-ng-data/`) | GPL-3.0-or-later | See "The APK as a whole" | https://github.com/csukuangfj/espeak-ng |
| Command model (`assets/nlu/en/model.bin`, `vocab.txt`, `intents.json`) | Apache-2.0 | A modified (fine-tuned, int8) version of Google's BERT `bert_uncased_L-4_H-256_A-4` (Apache-2.0); `vocab.txt` is BERT's. Trained in part on CLINC150 (Larson et al., 2019; CC BY 3.0) | https://huggingface.co/google/bert_uncased_L-4_H-256_A-4 |

## Models the app downloads when chosen (not in the APK)

Downloaded from the k2-fsa sherpa-onnx releases, pinned by SHA-256. The app shows each licence where it is chosen.

| Model | Licence | Credit |
|---|---|---|
| Moonshine Base, English | MIT | Useful Sensors |
| Whisper tiny.en, base.en, small.en | MIT | Copyright (c) 2022 OpenAI |
| distil-whisper distil-small.en | MIT | Hugging Face (distil-whisper) |
| Parakeet TDT 0.6B v2 | CC BY 4.0 | NVIDIA (`nvidia/parakeet-tdt-0.6b-v2`) |
| Zipformer transducer, GigaSpeech, 2023-12-12 | Apache-2.0 | k2-fsa icefall; trained on GigaSpeech (see the wake word's note) |
| Piper "norman" | MIT weights; public-domain recordings (LibriVox) | rhasspy/piper-voices |
| Piper "alba" | Recordings CC BY 4.0 (CSTR, University of Edinburgh) | Fine-tuned from Piper "lessac", whose Blizzard 2013 recordings are licensed for research use only |
| Piper "northern_english_male" | Recordings CC BY-SA 4.0 (OpenSLR 83) | Fine-tuned from Piper "lessac", as above |

## Models downloaded separately (not in the APK; from Hugging Face, or installed by hand)

| Model | Licence | Notice |
|---|---|---|
| FunctionGemma home (our fine-tune of `google/functiongemma-270m-it`) | **Gemma Terms of Use** | Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms. Use is subject to the Gemma Prohibited Use Policy (gemma.ai/resources/prohibited-use). A copy of the terms: [`finetune/model-cards/GEMMA_TERMS.txt`](finetune/model-cards/GEMMA_TERMS.txt) |
| Talker (our fine-tune of `Qwen/Qwen3-0.6B`) | Apache-2.0 | A modified version of Qwen3-0.6B (© Alibaba Cloud, Apache-2.0). Trained in part on Wikipedia text (© Wikipedia contributors, CC BY-SA) |

## Online sources

| Source | Terms | Attribution |
|---|---|---|
| Weather and place search | Open-Meteo (https://open-meteo.com/), data under CC BY 4.0; the free API is for non-commercial use only | "Weather data by Open-Meteo.com", shown under the weather on Home and in the forecast |
| General questions | Wikipedia text, CC BY-SA 4.0 | "Wikipedia says:" before each answer; text by Wikipedia contributors |
| News headlines | Each publisher's own RSS feed (BBC News by default) | The publisher's name before its headlines: "From BBC News: …" |
| What to watch: films and series, and where they stream | Watchmode (https://www.watchmode.com), queried with each household's own key. The free plan is for non-commercial use with attribution ("Free use must credit and link to Watchmode.com wherever its data is displayed"); terms at https://api.watchmode.com/tc. No images are used. Watchmode is not affiliated with this project | "Data from Watchmode", linking to watchmode.com, on the What to watch panel and its Settings page |
| Kitchen safety and storage tables | USDA FSIS and FoodKeeper data: US government works, public domain | Cited in `core/.../Kitchen.kt` |

## Files in this repository under other licences

Marked in [REUSE.toml](REUSE.toml):

| Path | Licence |
|---|---|
| `assistant/src/test/resources/lookup/*.json`, `llmeval/tools/general-questions-wikipedia*.json`, `llmeval/tools/general-questions-talker-v*-answers.jsonl` | CC BY-SA 4.0: text from English Wikipedia, © Wikipedia contributors |
| The `UMAMI` text in `app/src/test/kotlin/dev/privateassistant/app/DemoVideoFrames.kt`, and `docs/media/demo.mp4`, `docs/media/demo-preview.gif` | CC BY-SA 4.0: they include text from the Wikipedia article "Umami" (revision 1386835649) |
| `finetune/model-cards/GEMMA_TERMS.txt` | © Google LLC; reproduced as the Gemma Terms of Use require |
| `app/licenses/onnxruntime/*` | ONNX Runtime's own licence and notices (MIT, © Microsoft Corporation) |

## Trademarks

Casambi, Samsung, Android, Google TV, Gemma, Amazon, Fire, Alexa, Netflix, YouTube, BBC, Watchmode and other names are
trademarks of their owners, used only to say what the app works with. This project is not affiliated with or
endorsed by any of them. In particular, the Casambi support is an independent implementation, not affiliated with,
endorsed by or supported by Casambi Technologies Oy.

---

## NOTICE files reproduced (Apache License 2.0, section 4(d))

```
Apache Commons Compress
Copyright 2002-2024 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

```
Apache Commons IO
Copyright 2002-2024 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

```
Apache Commons Codec
Copyright 2002-2024 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

```
Apache Commons Lang
Copyright 2001-2024 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

## The MIT License (for the components marked MIT above, each with its copyright line)

```
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Unicode CLDR (Unicode License v3), as cldr-json 46.0.0 states it

```
UNICODE LICENSE V3

COPYRIGHT AND PERMISSION NOTICE

Copyright © 2015-2024 Unicode, Inc.

NOTICE TO USER: Carefully read the following legal agreement. BY
DOWNLOADING, INSTALLING, COPYING OR OTHERWISE USING DATA FILES, AND/OR
SOFTWARE, YOU UNEQUIVOCALLY ACCEPT, AND AGREE TO BE BOUND BY, ALL OF THE
TERMS AND CONDITIONS OF THIS AGREEMENT. IF YOU DO NOT AGREE, DO NOT
DOWNLOAD, INSTALL, COPY, DISTRIBUTE OR USE THE DATA FILES OR SOFTWARE.

Permission is hereby granted, free of charge, to any person obtaining a
copy of data files and any associated documentation (the "Data Files") or
software and any associated documentation (the "Software") to deal in the
Data Files or Software without restriction, including without limitation
the rights to use, copy, modify, merge, publish, distribute, and/or sell
copies of the Data Files or Software, and to permit persons to whom the
Data Files or Software are furnished to do so, provided that either (a)
this copyright and permission notice appear with all copies of the Data
Files or Software, or (b) this copyright and permission notice appear in
associated Documentation.

THE DATA FILES AND SOFTWARE ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF
THIRD PARTY RIGHTS.

IN NO EVENT SHALL THE COPYRIGHT HOLDER OR HOLDERS INCLUDED IN THIS NOTICE
BE LIABLE FOR ANY CLAIM, OR ANY SPECIAL INDIRECT OR CONSEQUENTIAL DAMAGES,
OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION,
ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THE DATA
FILES OR SOFTWARE.

Except as contained in this notice, the name of a copyright holder shall
not be used in advertising or otherwise to promote the sale, use or other
dealings in these Data Files or Software without prior written
authorization of the copyright holder.
```

## Full licence texts

In this repository under [LICENSES/](LICENSES), and in the APK under `assets/licenses/`: the Apache License 2.0,
the GNU General Public License version 3, the MIT License, the BSD 3-Clause License, Creative Commons Attribution 4.0
(CC BY 4.0), Attribution-ShareAlike 4.0 (CC BY-SA 4.0) and Attribution 3.0 (CC BY 3.0), and the Unicode License v3.
