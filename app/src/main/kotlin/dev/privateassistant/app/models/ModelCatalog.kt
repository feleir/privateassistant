package dev.privateassistant.app.models

import android.content.Context
import androidx.annotation.StringRes
import dev.privateassistant.app.R
import dev.privateassistant.app.voice.englishAccent
import dev.privateassistant.core.i18n.Languages

enum class ModelKind { ARCHIVE, FILE }

/**
 * A model the app can fetch. [dirName] is the folder (for archives: the folder
 * inside the tarball) or file name it ends up as under the models directory.
 */
data class ModelSpec(
    val id: String,
    /** Its name on the Downloads page, e.g. "Wake word". */
    @StringRes val titleRes: Int,
    /** What it is for, under its name. */
    @StringRes val purposeRes: Int,
    val url: String,
    val kind: ModelKind,
    val dirName: String,
    val sizeMb: Int,
    val required: Boolean,
    /** SHA-256 (lower-case hex) of the file as downloaded: the archive for [ModelKind.ARCHIVE]. */
    val sha256: String,
    /** Exact size in bytes of the file as downloaded. */
    val sizeBytes: Long,
    /** Shipped inside the app and unpacked on first start, so no download is needed. */
    val bundled: Boolean = false,
    /**
     * The language the model is for (docs/ADDING-A-LANGUAGE.md §2.4; the owner's decision 10 in docs/I18N-PLAN.md, one model set per language): a
     * language pack's BCP 47 tag, or [ModelCatalog.ANY_LANGUAGE] for a model every language uses (voice detection).
     * The default pack's (English) unless given: a pack lists its own ids (`models.<role>` in its pack.properties),
     * and ModelCatalogTest checks that each has that pack's language and that no other model lacks one.
     */
    val language: String = Languages.DEFAULT_TAG,
    /**
     * For an archive: the only files kept from it, by name inside its folder; empty keeps everything. Whisper's archives
     * hold full-precision graphs and test recordings beside the int8 graphs the app runs.
     */
    val keep: List<String> = emptyList(),
    /**
     * For a command tier (FunctionGemma): the training data version its file was trained on (docs/MODEL-PLAN.md,
     * "FunctionGemma rounds"). The assistant gives it only the tools that data teaches ([dev.privateassistant.core.ToolSpec.firstCommandData],
     * [dev.privateassistant.core.ToolRegistry.specsFor]), so a tool added for a later round stays hidden from it. 0 for
     * every other model.
     */
    val commandData: Int = 0,
    /** A notice the model's licence asks to be shown beside it, on its Downloads row ([ModelCatalog.GEMMA_NOTICE]); null for most. */
    val notice: ModelNotice? = null,
) {
    /** False for a file that is not hosted anywhere yet ([ModelCatalog.notHosted]): it is installed from a file only. */
    val hosted: Boolean get() = !url.startsWith(ModelCatalog.NOT_HOSTED)
}

/** A licence notice shown under a model's Downloads row: its words, then links to the documents it names. */
data class ModelNotice(@StringRes val textRes: Int, val links: List<ModelLink>)

/** A link under a [ModelNotice]: its label and the page it opens in the browser. */
data class ModelLink(@StringRes val labelRes: Int, val url: String)

/**
 * A Piper voice the answers can be spoken in. Its name and region come from the voice's own Piper name, which
 * sherpa-onnx keeps as the folder (`vits-piper-en_GB-cori-medium`: region en_GB, voice "cori"); [name] and [accentRes]
 * replace them where those words read badly ([name] is a voice's name, the same in every language). [sex] is not in
 * Piper's metadata, so the catalog says it. [licenceRes] is the licence of the voice's recordings, from its model card;
 * [lineageRes] says what the model was trained from when that has a licence of its own to know about. Both are shown in
 * Settings → Voice → Speech (docs/SPEECH.md, "Voice licences"). The words are string resources: read them with a context.
 */
data class NaturalVoice(
    val spec: ModelSpec,
    val sex: VoiceSex,
    val name: String? = null,
    @StringRes val accentRes: Int? = null,
    @StringRes val licenceRes: Int,
    @StringRes val lineageRes: Int? = null,
) {
    private val parts = spec.dirName.removePrefix("vits-piper-").split('-')

    /** The Piper region code, e.g. "en_GB". */
    val locale: String get() = parts.first()

    /** "Cori", "Northern English". */
    val displayName: String
        get() = name ?: parts.getOrNull(1).orEmpty().split('_').joinToString(" ").replaceFirstChar { it.uppercase() }

    fun accentWords(context: Context): String =
        accentRes?.let { context.getString(it) } ?: englishAccent(context, java.util.Locale.forLanguageTag(locale.replace('_', '-')))

    /** "Cori · British English, female". */
    fun title(context: Context): String = context.getString(R.string.models_voice_title, displayName, accentWords(context), context.getString(sex.wordRes))

    /** "Public domain", "CC BY 4.0". */
    fun licence(context: Context): String = context.getString(licenceRes)

    /** "built on Lessac, a research-only voice"; null when there is nothing to say. */
    fun lineage(context: Context): String? = lineageRes?.let { context.getString(it) }
}

/** How sherpa-onnx runs an offline recogniser: which of its model configurations, and which files in the folder. */
enum class RecogniserFamily {
    /** Moonshine: preprocessor, encoder and two decoders. */
    MOONSHINE,

    /** Whisper: `<prefix>-encoder.int8.onnx`, `<prefix>-decoder.int8.onnx`, `<prefix>-tokens.txt`. */
    WHISPER,

    /** NVIDIA NeMo transducer (Parakeet TDT): encoder, decoder and joiner, `model_type = nemo_transducer`. */
    NEMO_TRANSDUCER,

    /** icefall zipformer transducer: modified beam search, so it can be biased with hotwords. */
    ZIPFORMER_TRANSDUCER,
}

/**
 * An offline recogniser the app can transcribe with ([dev.privateassistant.app.voice.Transcriber]): its download,
 * how it is run, its product name ("Whisper base.en", the same in every language) and its licence, which Settings →
 * Voice → Speech shows beside it. [prefix] is Whisper's file-name prefix; [hotwords] says it is biased with the home's
 * names. [whisperTail] is how many 10 ms frames of silence sherpa-onnx gives Whisper's encoder after the request: 3,000
 * is Whisper's own 30 s window, the only setting at which tiny.en and base.en stopped repeating a short command
 * ("Open Netflix Open Netflix …") on the tablet; small.en was as accurate at 50, sherpa-onnx's recommendation, and
 * 2.5 times faster (docs/SPEECH.md, "More recognisers, measured").
 */
data class OfflineRecogniser(
    val spec: ModelSpec,
    val family: RecogniserFamily,
    val name: String,
    @StringRes val licenceRes: Int,
    val prefix: String = "",
    val hotwords: Boolean = false,
    val whisperTail: Int = 0,
)

/** Whether a voice is a woman's or a man's, as its row says it. */
enum class VoiceSex(@StringRes val wordRes: Int) {
    FEMALE(R.string.models_voice_female),
    MALE(R.string.models_voice_male),
}

object ModelCatalog {
    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download"

    /**
     * The wake phrase [WAKE] listens for until another is chosen: the Settings default, the fallback when the chosen
     * phrase cannot be split into the model's pieces (VoiceController), and the first of [wakePhraseSuggestions].
     */
    const val DEFAULT_WAKE_PHRASE = "hey computer"

    val WAKE = ModelSpec(
        "wake", R.string.models_wake_title, R.string.models_wake_purpose,
        "$SHERPA/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01", sizeMb = 17, required = true,
        sha256 = "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a", sizeBytes = 17_626_723L, bundled = true,
    )
    val VAD = ModelSpec(
        "vad", R.string.models_vad_title, R.string.models_vad_purpose,
        "$SHERPA/asr-models/silero_vad.onnx", ModelKind.FILE, "silero_vad.onnx", sizeMb = 1, required = true,
        sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6", sizeBytes = 643_854L, bundled = true,
        language = ANY_LANGUAGE,
    )
    val STT = ModelSpec(
        "stt", R.string.models_stt_title, R.string.models_stt_purpose,
        "$SHERPA/asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-tiny-en-int8", sizeMb = 105, required = true,
        sha256 = "d5fe6ec4334fef36255b2a4010412cad4c007e33103fec62fb5d17cad88086f2", sizeBytes = 107_600_538L, bundled = true,
    )
    val STT_BETTER = ModelSpec(
        "stt-better", R.string.models_stt_better_title, R.string.models_stt_better_purpose,
        "$SHERPA/asr-models/sherpa-onnx-moonshine-base-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-base-en-int8", sizeMb = 240, required = false,
        sha256 = "21870cecaa2e44e4e2bf63e02d1072bed183ccd10284871353bd9d24dad14e5e", sizeBytes = 250_807_309L,
    )

    // Advanced recognisers (docs/SPEECH.md, "More recognisers, measured"): optional downloads from k2-fsa's asr-models
    // release, used only when chosen in Settings -> Voice -> Speech. Pinned by the archive's SHA-256 (28 November 2026);
    // only the int8 graphs and the tokens are unpacked ([ModelSpec.keep]). Licences from each model's own card.

    /** OpenAI Whisper tiny.en, int8. Licence: MIT (openai/whisper). 104 MB unpacked. */
    val STT_WHISPER_TINY = whisper(
        "stt-whisper-tiny", "tiny.en", R.string.models_stt_whisper_tiny_title, sizeMb = 118,
        sha256 = "2bd6cf965c8bb3e068ef9fa2191387ee63a9dfa2a4e37582a8109641c20005dd", sizeBytes = 118_071_777L,
    )

    /** OpenAI Whisper base.en, int8. Licence: MIT. 161 MB unpacked. */
    val STT_WHISPER_BASE = whisper(
        "stt-whisper-base", "base.en", R.string.models_stt_whisper_base_title, sizeMb = 209,
        sha256 = "475bc7052ce299c007f6d5d5407ba8601f819a2867f6eecee510ed17df581542", sizeBytes = 208_576_005L,
    )

    /** OpenAI Whisper small.en, int8. Licence: MIT. 375 MB unpacked. */
    val STT_WHISPER_SMALL = whisper(
        "stt-whisper-small", "small.en", R.string.models_stt_whisper_small_title, sizeMb = 636,
        sha256 = "0cdba2b8aaab69e04847f3427cc9709574112e67913a1a84b7fec3a8729faa9a", sizeBytes = 635_693_775L,
    )

    /** Hugging Face's distil-whisper distil-small.en, int8. Licence: MIT (distil-whisper/distil-small.en). 299 MB unpacked. */
    val STT_WHISPER_DISTIL = whisper(
        "stt-whisper-distil-small", "distil-small.en", R.string.models_stt_whisper_distil_title, sizeMb = 454,
        sha256 = "1483a4ddd62ea2e892a366262740f4dd5e24fc6effecbdf277c5b2d34600f7f1", sizeBytes = 453_710_017L,
    )

    /**
     * NVIDIA Parakeet TDT 0.6B v2, int8, English. Licence: CC BY 4.0 (the archive's README and nvidia/parakeet-tdt-0.6b-v2):
     * attribution to NVIDIA, which the README table and Settings give. 661 MB unpacked. v3 (25 languages, Spanish among
     * them) is the same size and layout, `sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8`, for a Spanish pack later.
     */
    val STT_PARAKEET = ModelSpec(
        "stt-parakeet", R.string.models_stt_parakeet_title, R.string.models_stt_parakeet_purpose,
        "$SHERPA/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8", sizeMb = 482, required = false,
        sha256 = "6fc4426b54aa549a0019b8a75b8dea59164e71790a37ac56a045ad57f915f714", sizeBytes = 482_440_461L,
        keep = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
    )

    /**
     * icefall's zipformer transducer trained on GigaSpeech (10,000 hours of podcasts and YouTube), the same tokens as the
     * wake model, decoded with hotwords: the home's names (sherpa-onnx's contextual biasing). Licence: Apache 2.0 (the
     * archive's README). The int8 encoder and joiner with the full-precision decoder (2 MB), as sherpa-onnx's own
     * examples run it; 74 MB unpacked. The archive has no `bpe.vocab`, which hotwords need: it is written from
     * `bpe.model` the first time ([dev.privateassistant.app.voice.Transcriber]).
     */
    val STT_ZIPFORMER = ModelSpec(
        "stt-zipformer", R.string.models_stt_zipformer_title, R.string.models_stt_zipformer_purpose,
        "$SHERPA/asr-models/sherpa-onnx-zipformer-gigaspeech-2023-12-12.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-zipformer-gigaspeech-2023-12-12", sizeMb = 310, required = false,
        sha256 = "a1e475bc1eec748c14ad2c73caf3a218d32c92d570bbba53c6a576331769758e", sizeBytes = 310_495_365L,
        keep = listOf("encoder-epoch-30-avg-1.int8.onnx", "decoder-epoch-30-avg-1.onnx", "joiner-epoch-30-avg-1.int8.onnx", "tokens.txt", "bpe.model"),
    )

    private fun whisper(id: String, name: String, @StringRes title: Int, sizeMb: Int, sha256: String, sizeBytes: Long) = ModelSpec(
        id, title, R.string.models_stt_whisper_purpose,
        "$SHERPA/asr-models/sherpa-onnx-whisper-$name.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-whisper-$name", sizeMb = sizeMb, required = false,
        sha256 = sha256, sizeBytes = sizeBytes,
        keep = listOf("$name-encoder.int8.onnx", "$name-decoder.int8.onnx", "$name-tokens.txt"),
    )

    /**
     * Every offline recogniser and how sherpa-onnx runs it: Moonshine Tiny (bundled) and Base, the defaults, then the
     * advanced choices. [OfflineRecogniser.name] is a product name, the same in every language.
     */
    val recognisers: List<OfflineRecogniser> by lazy {
        listOf(
            OfflineRecogniser(STT, RecogniserFamily.MOONSHINE, "Moonshine Tiny", R.string.models_licence_mit),
            OfflineRecogniser(STT_BETTER, RecogniserFamily.MOONSHINE, "Moonshine Base", R.string.models_licence_mit),
            OfflineRecogniser(STT_WHISPER_TINY, RecogniserFamily.WHISPER, "Whisper tiny.en", R.string.models_licence_mit, prefix = "tiny.en", whisperTail = 3000),
            OfflineRecogniser(STT_WHISPER_BASE, RecogniserFamily.WHISPER, "Whisper base.en", R.string.models_licence_mit, prefix = "base.en", whisperTail = 3000),
            OfflineRecogniser(STT_WHISPER_SMALL, RecogniserFamily.WHISPER, "Whisper small.en", R.string.models_licence_mit, prefix = "small.en", whisperTail = 50),
            OfflineRecogniser(STT_WHISPER_DISTIL, RecogniserFamily.WHISPER, "Whisper distil-small.en", R.string.models_licence_mit, prefix = "distil-small.en", whisperTail = 1000),
            OfflineRecogniser(STT_PARAKEET, RecogniserFamily.NEMO_TRANSDUCER, "Parakeet TDT 0.6B v2", R.string.models_licence_cc_by_nvidia),
            OfflineRecogniser(STT_ZIPFORMER, RecogniserFamily.ZIPFORMER_TRANSDUCER, "Zipformer GigaSpeech", R.string.models_licence_apache, hotwords = true),
        )
    }
    /**
     * The bundled natural voice, Piper "cori" (medium): Bryce Beattie's voice trained from scratch on Cori Samuel's
     * LibriVox recordings (about 24 hours), British English. Licence: public domain, from the MODEL_CARD in this archive
     * and on rhasspy/piper-voices at the revision it was converted from (checked 27 November 2026). It replaced
     * Lessac, whose recordings (Blizzard 2013) are licensed for research only; Lessac is no longer shipped or offered.
     *
     * The id is the one Cori had as a download, so a tablet that downloaded it keeps that copy and its choice.
     * Upstream retrained Cori in November 2026 (Hi-Fi TTS recordings, CC BY 4.0, Piper 1.5 only); this is the earlier,
     * public-domain model, pinned by hash.
     */
    val TTS = ModelSpec(
        "tts-cori", R.string.models_tts_cori_title, R.string.models_tts_cori_purpose,
        "$SHERPA/tts-models/vits-piper-en_GB-cori-medium.tar.bz2",
        ModelKind.ARCHIVE, "vits-piper-en_GB-cori-medium", sizeMb = 67, required = false,
        sha256 = "49c9a5361bbdd95d7ca9687c4de11e5908481f65e7c7c368960df79949fdac2b", sizeBytes = 67_257_412L, bundled = true,
    )

    // Optional natural voices: official sherpa-onnx conversions of Piper voices (k2-fsa's tts-models release), each
    // checked against its own MODEL_CARD in the archive (November 2026). Voices whose recordings are licensed for
    // non-commercial or research use only (lessac, ryan, amy, hfc_female, hfc_male, semaine) are left out, as are those
    // whose card gives no licence (southern_english_male, alan, jenny_dioco: "see URL").

    /** Piper "norman" (medium): trained from scratch on LibriVox recordings. Licence: public domain. */
    val TTS_NORMAN = ModelSpec(
        "tts-norman", R.string.models_tts_norman_title, R.string.models_tts_norman_purpose,
        "$SHERPA/tts-models/vits-piper-en_US-norman-medium.tar.bz2",
        ModelKind.ARCHIVE, "vits-piper-en_US-norman-medium", sizeMb = 67, required = false,
        sha256 = "1f32065d480abe9abc7c7f91442125d0b34c1cc065d1e600466cac408eabf3b8", sizeBytes = 67_203_672L,
    )

    /**
     * Piper "alba" (medium), a Scottish speaker. Licence: recordings CC BY 4.0 (CSTR, University of Edinburgh,
     * https://datashare.ed.ac.uk/handle/10283/3270); the model was fine-tuned from the Lessac voice, whose own
     * recordings are licensed for research only, so the weights carry that question with them. Kept as a download
     * with that said beside it (docs/SPEECH.md, "Voice licences").
     */
    val TTS_ALBA = ModelSpec(
        "tts-alba", R.string.models_tts_alba_title, R.string.models_tts_alba_purpose,
        "$SHERPA/tts-models/vits-piper-en_GB-alba-medium.tar.bz2",
        ModelKind.ARCHIVE, "vits-piper-en_GB-alba-medium", sizeMb = 67, required = false,
        sha256 = "fcd45962906933eec4431d3688f7d74aaac8713c87c6717f91fd3b23463aa1a1", sizeBytes = 67_212_349L,
    )

    /**
     * Piper "northern_english_male" (medium). Licence: recordings CC BY-SA 4.0 (Google's crowd-sourced UK and
     * Ireland English dataset, OpenSLR 83, http://www.openslr.org/83/); the model was fine-tuned from the Lessac
     * voice, as Alba. The only British male Piper voice with an open licence.
     */
    val TTS_NORTHERN = ModelSpec(
        "tts-northern-male", R.string.models_tts_northern_male_title, R.string.models_tts_northern_male_purpose,
        "$SHERPA/tts-models/vits-piper-en_GB-northern_english_male-medium.tar.bz2",
        ModelKind.ARCHIVE, "vits-piper-en_GB-northern_english_male-medium", sizeMb = 67, required = false,
        sha256 = "2bb2c1e709f58c11f17c693b3b38f500e110e7f54f2651774ec48b8d41f12c55", sizeBytes = 67_210_490L,
    )

    /**
     * The voices Settings → Voice → Speech offers, the bundled one first. "Northern English" is the voice's name (Piper's
     * northern_english_male), kept as it is; the licence names (CC BY 4.0) are not translated either.
     */
    val naturalVoices = listOf(
        NaturalVoice(TTS, VoiceSex.FEMALE, licenceRes = R.string.models_licence_public_domain),
        NaturalVoice(TTS_NORMAN, VoiceSex.MALE, licenceRes = R.string.models_licence_public_domain),
        NaturalVoice(
            TTS_ALBA, VoiceSex.FEMALE, accentRes = R.string.models_accent_scottish,
            licenceRes = R.string.models_licence_cc_by, lineageRes = R.string.models_voice_from_lessac,
        ),
        NaturalVoice(
            TTS_NORTHERN, VoiceSex.MALE, name = "Northern English",
            licenceRes = R.string.models_licence_cc_by_sa, lineageRes = R.string.models_voice_from_lessac,
        ),
    )
    /**
     * The talker (docs/TALKER.md): our own fine-tune of Qwen3-0.6B (Apache 2.0), round 2 (`talker-v2.gguf`; its data
     * and scores are in docs/TALKER.md, "The fine-tune, round 2"), Q8_0, run by llama.cpp (`:llamacpp`). It words the answer to a general question from the
     * looked-up Wikipedia text (ModelLookupAnswerer) and, when Settings → Tablet & privacy → Advanced → "Word replies
     * with the talker" is on, the spoken reply after the tools ran or to an acknowledgement (ModelReplyWriter). Both
     * are checked against what it was given, and the fixed sentences are spoken otherwise. Optional: without it a
     * looked-up answer is the start of the summary. It was trained on the app's prompts as they are (ReplyWriter.kt,
     * LookupAnswers.kt): change them and it needs retraining.
     *
     * It replaced round 1 (`talker-v1.gguf`, the same 639,446,976 bytes, `deec01cc…a2cd`), which replaced Qwen's untrained
     * Q8_0 file (`Qwen3-0.6B-Q8_0.gguf`, 639,446,688 bytes, `9465e63a…bb031`). A tablet still holding either reports it as
     * an earlier version (its marker holds the other hash) until the new file is installed over it.
     *
     * Downloaded from our Hugging Face repository (Apache-2.0) at the upload's commit (docs/PUBLISHING-MODELS.md, "After
     * the upload"), so a later push to the repository never changes what the app fetches; the file is still checked
     * against this hash and size. "From file", or a copy to `files/models/talker.gguf` (docs/TESTING.md) checked against
     * this hash on start, install it without the download.
     */
    val TALKER = ModelSpec(
        "talker", R.string.models_talker_title, R.string.models_talker_purpose,
        huggingFace("Feleir/privateassistant-talker-qwen3-0.6b-gguf", "a890e339439d7c1c2ae0fec568d778ff0390e913", "talker-v2.gguf"),
        ModelKind.FILE, "talker.gguf", sizeMb = 639, required = false,
        sha256 = "6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b", sizeBytes = 639_446_976L,
    )

    /** The Gemma Terms of Use, as the notice names them (ai.google.dev/gemma/terms redirects here). */
    const val GEMMA_TERMS_URL = "https://gemma.ai/resources/terms/"

    /** The Gemma Prohibited Use Policy, which section 3.2 of the terms makes part of them. */
    const val GEMMA_PROHIBITED_USE_URL = "https://gemma.ai/resources/prohibited-use/"

    /**
     * The notice the Gemma Terms of Use (section 3.1) require with every redistribution of a Model Derivative, our
     * FunctionGemma fine-tune among them: the exact sentence of the terms, with links to them and to the Prohibited Use
     * Policy (docs/LICENSING.md, checklist item 14). Declared before [COMMAND_TIER], which uses it.
     */
    val GEMMA_NOTICE = ModelNotice(
        R.string.models_gemma_notice,
        listOf(ModelLink(R.string.models_gemma_terms, GEMMA_TERMS_URL), ModelLink(R.string.models_gemma_prohibited_use, GEMMA_PROHIBITED_USE_URL)),
    )

    /**
     * The command tier (docs/MODEL-PLAN.md, "In the app"): our own fine-tune of FunctionGemma 270M (Gemma Terms of Use),
     * round 8 on training data v8, converted int8 with a 1,024-token KV cache and four prefill sizes, 32/64/128/256
     * (`functiongemma-home_q8_ekv1024.litertlm` from `fg-v8-litertlm-mp`). It replaced v7 (`3b6070a6…7e40`, Hugging Face
     * commit `4dbc7949…`), which replaced v6 (`ca91e617…c513`). Round 8 cleared every part of its pre-set bar: higher
     * right answers and fewer wrong actions across built-in, blind sets 2–6, and fresh blind set 7, plus the new
     * `what_to_watch` tool. What each round's data adds, its scores and why it shipped are in docs/MODEL-PLAN.md.
     * It answers what the command model passes on and stays loaded. Without it the command model answers alone.
     *
     * Downloaded from our Hugging Face repository at the upload's commit (docs/PUBLISHING-MODELS.md, "After the upload"),
     * so a later push never changes what the app fetches; the file is still checked against this hash and size. It is a
     * Gemma Model Derivative, so its row shows [GEMMA_NOTICE]. "From file", or a copy to `files/models/command.litertlm`
     * (docs/TESTING.md) checked against this hash on start, install it without the download.
     *
     * It was trained on data v8 ([ModelSpec.commandData] = 8), so it is given every tool including `what_to_watch`.
     */
    val COMMAND_TIER = ModelSpec(
        "command", R.string.models_command_title, R.string.models_command_purpose,
        huggingFace("Feleir/privateassistant-functiongemma-home", "0a52d75687efab05420083c8ed726b0fd8322b9f", "functiongemma-home_q8_ekv1024.litertlm"),
        ModelKind.FILE, "command.litertlm", sizeMb = 301, required = false,
        sha256 = "87e2ecbe7d3fd7b24806af685671d4c16c8f0dfbba84a9411c14bd288715dee0", sizeBytes = 300_822_656L,
        commandData = 8, notice = GEMMA_NOTICE,
    )

    val all = listOf(
        WAKE, VAD, STT, TTS, STT_BETTER, COMMAND_TIER, TALKER, TTS_NORMAN, TTS_ALBA, TTS_NORTHERN,
        STT_WHISPER_TINY, STT_WHISPER_BASE, STT_WHISPER_SMALL, STT_WHISPER_DISTIL, STT_PARAKEET, STT_ZIPFORMER,
    )

    /** [ModelSpec.language] of a model every language uses. */
    const val ANY_LANGUAGE = "any"

    /** The model with [id], or null when the catalog has none. */
    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }

    /** How the address of a model that is not hosted anywhere begins; see [notHosted]. */
    const val NOT_HOSTED = "not-hosted:"

    /**
     * A placeholder download address for a file with no download yet (a new round of a fine-tune before its upload; no
     * model in the catalog uses it now): Download fails at once with "not available for download yet"
     * (models_not_hosted) and makes no request.
     */
    fun notHosted(name: String): String = NOT_HOSTED + name

    /**
     * A file in a Hugging Face model repository at one commit: `resolve/<commit>/`, never a branch, so what an
     * installed app fetches cannot change. Hugging Face answers with a redirect to its file servers (us.aws.cdn.hf.co
     * on 29 November 2026), which [isDownloadHost] allows and [ModelManager] checks like every hop.
     */
    private fun huggingFace(repo: String, commit: String, file: String): String {
        require(Regex("[0-9a-f]{40}").matches(commit)) { "a Hugging Face address names a full commit: $commit" }
        return "https://huggingface.co/$repo/resolve/$commit/$file"
    }

    /**
     * Files of models the app no longer uses, deleted at start ([ModelManager.removeRetired]), each with its marker and
     * any half-finished download of it: Gemma 4 E2B (2.6 GB, dropped on 26 November 2026), the reply writer's
     * Gemma 3 270M (304 MB, replaced by the talker the same night) and the Lessac voice (78 MB unpacked, model id
     * "tts", the bundled voice until 27 November 2026; research-only recordings, replaced by Cori).
     */
    val retiredFiles = listOf(
        "llm.litertlm", ".llm.ready", "llm.part", "llm.part.meta", "reply.litertlm", ".reply.ready", "reply.part", "reply.part.meta",
        "vits-piper-en_US-lessac-medium", "vits-piper-en_US-lessac-medium.unpacking", ".tts.ready", "tts.part", "tts.part.meta", "tts.import",
    )

    /** The model id of Lessac, the bundled voice before Cori: a choice of it is read as the bundled voice. */
    const val RETIRED_BUNDLED_VOICE_ID = "tts"

    /** Suggestions only: any English phrase can be typed in Settings. */
    val wakePhraseSuggestions = listOf(DEFAULT_WAKE_PHRASE, "hello house", "hey jarvis", "hey home")

    /**
     * Model downloads start at GitHub or Hugging Face and are handed on to their content servers,
     * whose names change (us.aws.cdn.hf.co, release-assets.githubusercontent.com, …). Anything under
     * these domains is allowed; everything else is refused.
     */
    private val downloadDomains = listOf("github.com", "githubusercontent.com", "huggingface.co", "hf.co")

    /** Hugging Face's site and its file servers (us.aws.cdn.hf.co, cas-bridge.xethub.hf.co, cdn-lfs.hf.co, …). */
    private val huggingFaceDomains = listOf("huggingface.co", "hf.co")

    fun isDownloadHost(host: String?): Boolean = under(host, downloadDomains)

    /** Whether [host] is Hugging Face's: a refusal from it means the file is not public there (yet). */
    fun isHuggingFaceHost(host: String?): Boolean = under(host, huggingFaceDomains)

    private fun under(host: String?, domains: List<String>): Boolean {
        val h = host?.lowercase() ?: return false
        return domains.any { h == it || h.endsWith(".$it") }
    }
}
