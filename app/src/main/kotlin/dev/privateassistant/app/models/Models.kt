package dev.privateassistant.app.models

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import dev.privateassistant.app.R
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.voice.englishAccent
import dev.privateassistant.core.i18n.LanguagePack
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.ModelRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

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
) {
    /** False for a file that is not hosted anywhere yet ([ModelCatalog.notHosted]): it is installed from a file only. */
    val hosted: Boolean get() = !url.startsWith(ModelCatalog.NOT_HOSTED)
}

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

/** Whether a voice is a woman's or a man's, as its row says it. */
enum class VoiceSex(@StringRes val wordRes: Int) {
    FEMALE(R.string.models_voice_female),
    MALE(R.string.models_voice_male),
}

object ModelCatalog {
    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download"

    val WAKE = ModelSpec(
        "wake", R.string.models_wake_title, R.string.models_wake_purpose,
        "$SHERPA/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01", 17, true,
        sha256 = "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a", sizeBytes = 17_626_723L, bundled = true,
    )
    val VAD = ModelSpec(
        "vad", R.string.models_vad_title, R.string.models_vad_purpose,
        "$SHERPA/asr-models/silero_vad.onnx", ModelKind.FILE, "silero_vad.onnx", 1, true,
        sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6", sizeBytes = 643_854L, bundled = true,
        language = ANY_LANGUAGE,
    )
    val STT = ModelSpec(
        "stt", R.string.models_stt_title, R.string.models_stt_purpose,
        "$SHERPA/asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-tiny-en-int8", 105, true,
        sha256 = "d5fe6ec4334fef36255b2a4010412cad4c007e33103fec62fb5d17cad88086f2", sizeBytes = 107_600_538L, bundled = true,
    )
    val STT_BETTER = ModelSpec(
        "stt-better", R.string.models_stt_better_title, R.string.models_stt_better_purpose,
        "$SHERPA/asr-models/sherpa-onnx-moonshine-base-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-base-en-int8", 240, false,
        sha256 = "21870cecaa2e44e4e2bf63e02d1072bed183ccd10284871353bd9d24dad14e5e", sizeBytes = 250_807_309L,
    )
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
        ModelKind.ARCHIVE, "vits-piper-en_GB-cori-medium", 67, false,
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
        ModelKind.ARCHIVE, "vits-piper-en_US-norman-medium", 67, false,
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
        ModelKind.ARCHIVE, "vits-piper-en_GB-alba-medium", 67, false,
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
        ModelKind.ARCHIVE, "vits-piper-en_GB-northern_english_male-medium", 67, false,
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
     * The talker (docs/TALKER.md): our own fine-tune of Qwen3-0.6B (Apache 2.0), round 2 (`talker-v2.gguf`, "The
     * fine-tune, round 2": lookups on the intro's first paragraph, declines on related but wrong pages), Q8_0, run by llama.cpp (`:llamacpp`). It words the answer to a general question from the
     * looked-up Wikipedia text (ModelLookupAnswerer) and, when Settings → Tablet & privacy → Advanced → "Word replies
     * with the talker" is on, the spoken reply after the tools ran or to an acknowledgement (ModelReplyWriter). Both
     * are checked against what it was given, and the fixed sentences are spoken otherwise. Optional: without it a
     * looked-up answer is the start of the summary. It was trained on the app's prompts as they are (ReplyWriter.kt,
     * LookupAnswers.kt): change them and it needs retraining.
     *
     * It replaced round 1 (`talker-v1.gguf`, the same 639,446,976 bytes, `deec01cc…a2cd`), which replaced Qwen's untrained
     * Q8_0 file (`Qwen3-0.6B-Q8_0.gguf`, 639,446,688 bytes, `9465e63a…bb031`). A tablet still holding either reports it as
     * an earlier version (its marker holds the other hash) until the new file is installed over it. The file is not
     * hosted anywhere (and must not be uploaded), so Download fails with a note, and it is installed with "From file"
     * or by copying it to `files/models/talker.gguf` (docs/TESTING.md), where it is checked against this hash on start.
     */
    val TALKER = ModelSpec(
        "talker", R.string.models_talker_title, R.string.models_talker_purpose,
        notHosted("talker-v2.gguf"),
        ModelKind.FILE, "talker.gguf", 639, false,
        sha256 = "6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b", sizeBytes = 639_446_976L,
    )

    /**
     * The command tier (docs/MODEL-PLAN.md, "In the app" and "FunctionGemma data v4"): our own fine-tune of
     * FunctionGemma 270M (Gemma Terms of Use), round 4 ("v4", training data v4: acknowledgements answer `reply`, longer
     * "everything except" lists, on top of v3's kitchen tools and unmute), converted int8 with a 1,024-token KV cache
     * and four prefill sizes, 32/64/128/256 (`functiongemma-home_q8_ekv1024.litertlm` from `fg-v4-litertlm-mp`). It
     * replaced the v3 file of the same size and layout (`069e2b9b…405c`); in the whole stack on blind set 3, under the
     * data-v4 scorer, v4 gets 162 of 197 right with 5 wrong actions, against 159 and 6 for v3.
     * It answers what the command model passes on and stays loaded. Without it the command model answers alone.
     *
     * The file is not hosted anywhere yet, so Download fails with a note, and it is installed with "From file" or by
     * copying it to `files/models/command.litertlm` (docs/TESTING.md), where it is checked against this hash on start.
     */
    val COMMAND = ModelSpec(
        "command", R.string.models_command_title, R.string.models_command_purpose,
        notHosted("functiongemma-home-v4-mp"),
        ModelKind.FILE, "command.litertlm", 301, false,
        sha256 = "bc604ded3f4f042ee679612ef9445749ef758607843d600d756379bb7c010826", sizeBytes = 300_822_656L,
    )

    val all = listOf(WAKE, VAD, STT, TTS, STT_BETTER, COMMAND, TALKER, TTS_NORMAN, TTS_ALBA, TTS_NORTHERN)

    /** [ModelSpec.language] of a model every language uses. */
    const val ANY_LANGUAGE = "any"

    /** The model with [id], or null when the catalog has none. */
    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }

    /** How the address of a model that is not hosted anywhere begins; see [notHosted]. */
    const val NOT_HOSTED = "not-hosted:"

    /**
     * A placeholder download address for a file with no download yet (our own fine-tune, not to be uploaded to a
     * third party): Download fails at once with "not available for download yet" (models_not_hosted) and makes no request.
     */
    fun notHosted(name: String): String = NOT_HOSTED + name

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
    val wakePhraseSuggestions = listOf("hey computer", "hello house", "hey jarvis", "hey home")

    /**
     * Model downloads start at GitHub or Hugging Face and are handed on to their content servers,
     * whose names change (us.aws.cdn.hf.co, release-assets.githubusercontent.com, …). Anything under
     * these domains is allowed; everything else is refused.
     */
    private val downloadDomains = listOf("github.com", "githubusercontent.com", "huggingface.co", "hf.co")

    fun isDownloadHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return downloadDomains.any { h == it || h.endsWith(".$it") }
    }
}

/**
 * One language pack's models (docs/ADDING-A-LANGUAGE.md §2.4; the owner's decision 10 in docs/I18N-PLAN.md: one model set per language, installed
 * when the language is chosen): the [ModelCatalog] ids its pack.properties lists per role (`models.<role>`, the default
 * first), with the models every language shares. The app picks and checks its models through this: the Downloads
 * page, the voice, the wake word, the recogniser, the command tier and the talker. [of] the household's pack
 * (AppGraph.languageModels); [current] where no graph is at hand.
 */
class LanguageModels private constructor(val pack: LanguagePack) {
    private fun role(role: ModelRole): List<ModelSpec> {
        val ids = pack.models[role] ?: throw IllegalArgumentException("${pack.tag} names no ${role.key} model (models.${role.key} in pack.properties)")
        return ids.map { id -> ModelCatalog.byId(id) ?: throw IllegalArgumentException("${pack.tag}: no model \"$id\" in ModelCatalog") }
    }

    /** The wake-word model. */
    val wake: ModelSpec = role(ModelRole.WAKE).first()

    /** Voice detection, the same for every language. */
    val vad: ModelSpec = ModelCatalog.VAD

    /** The offline recognisers: the bundled one first, then optional ones, the preferred first. */
    val speech: List<ModelSpec> = role(ModelRole.SPEECH)

    /** What the voice needs before it can listen: the wake word, voice detection and the bundled recogniser. */
    val voiceModels: List<ModelSpec> = listOf(wake, vad, speech.first())

    /** The natural voices Settings → Voice → Speech offers, in the pack's order; the bundled one first. */
    val voices: List<NaturalVoice> = role(ModelRole.VOICE).map { spec ->
        ModelCatalog.naturalVoices.firstOrNull { it.spec == spec } ?: throw IllegalArgumentException("${pack.tag}: ${spec.id} is not a natural voice")
    }

    /** The voice answers fall back to when the chosen one is not installed. */
    val defaultVoice: NaturalVoice get() = voices.first()

    /** The command tier (FunctionGemma). */
    val command: ModelSpec = role(ModelRole.COMMAND).first()

    /** The talker. */
    val talker: ModelSpec = role(ModelRole.TALKER).first()

    /** Every model this language uses, the shared ones included, in the catalog's order: the Downloads page and setup. */
    val all: List<ModelSpec> = ModelRole.entries.flatMap { pack.models[it].orEmpty() }.toSet()
        .let { ids -> ModelCatalog.all.filter { it.language == ModelCatalog.ANY_LANGUAGE || it.id in ids } }

    /** The recogniser to transcribe with: the preferred optional one once it is installed, else the bundled one. */
    fun recogniser(isReady: (ModelSpec) -> Boolean): ModelSpec = speech.drop(1).firstOrNull(isReady) ?: speech.first()

    override fun toString(): String = "LanguageModels(${pack.tag})"

    companion object {
        private val made = java.util.concurrent.ConcurrentHashMap<String, LanguageModels>()

        /** [pack]'s models; throws when the pack names a role's model that is not in the catalog. */
        fun of(pack: LanguagePack): LanguageModels = made.getOrPut(pack.tag) { LanguageModels(pack) }

        /** The models of the pack in use ([Languages.current]: the household's, once AppGraph has read it). */
        val current: LanguageModels get() = of(Languages.current)
    }
}

/**
 * The words of a download that stopped, from the app's string resources ([of]): the reasons in [ModelState.Failed] are
 * shown on the Downloads page and in setup.
 */
interface ModelText {
    fun get(@StringRes id: Int, vararg args: Any): String
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String

    companion object {
        fun of(resources: Resources): ModelText = object : ModelText {
            override fun get(id: Int, vararg args: Any): String = resources.getString(id, *args)
            override fun plural(id: Int, count: Int, vararg args: Any): String = resources.getQuantityString(id, count, *args)
        }
    }
}

sealed interface ModelState {
    data object Missing : ModelState
    /** [verifying]: the checksum of the finished file is being checked. */
    data class Downloading(val fraction: Float?, val unpacking: Boolean = false, val verifying: Boolean = false) : ModelState
    data object Ready : ModelState
    data class Failed(val reason: String) : ModelState
}

/** Read access to the models shipped inside the APK; [AssetManager] in the app, a folder in tests. */
interface BundledAssets {
    /** Children of [path], empty for a file. */
    fun list(path: String): List<String>
    fun open(path: String): InputStream
}

private class AssetManagerBundle(private val am: AssetManager) : BundledAssets {
    override fun list(path: String): List<String> = am.list(path)?.toList().orEmpty()
    override fun open(path: String): InputStream = am.open(path)
}

/**
 * Downloads models once and keeps them in app-private storage. Nothing is fetched without a tap.
 *
 * Every model is pinned by SHA-256 and size ([ModelSpec.sha256]); a download or an imported file
 * that does not match is deleted and refused.
 *
 * @param appVersionCode the app's version code; bundled models are unpacked again when it changes.
 * @param text the words of a failed download ([ModelText.of] the app's resources).
 * @param bundle, specs, allowHost, requireHttps for tests only.
 */
class ModelManager(
    private val root: File,
    private val scope: CoroutineScope,
    assets: AssetManager? = null,
    private val appVersionCode: Long,
    private val text: ModelText,
    private val bundle: BundledAssets? = assets?.let { AssetManagerBundle(it) },
    private val specs: List<ModelSpec> = ModelCatalog.all,
    private val allowHost: (String?) -> Boolean = ModelCatalog::isDownloadHost,
    private val requireHttps: Boolean = true,
) {
    init {
        root.mkdirs()
    }

    private val _states = MutableStateFlow(specs.associate { it.id to initialState(it) })

    /** One running transfer. Only the current one for a model may change its state. */
    private class Transfer {
        lateinit var job: Job
        @Volatile var connection: HttpURLConnection? = null
        @Volatile var cancelled = false
    }

    /** Guarded by `this`. The current transfer per model id. */
    private val transfers = HashMap<String, Transfer>()

    /** Guarded by `this`. The last job that touches a model's files; the next one waits for it. */
    private val lastJob = HashMap<String, Job>()
    private var bundledJob: Job? = null

    val states: StateFlow<Map<String, ModelState>> = _states.asStateFlow()

    fun path(spec: ModelSpec): File = File(root, spec.dirName)

    fun isReady(spec: ModelSpec): Boolean = _states.value[spec.id] == ModelState.Ready

    /** For previews and screenshot tests only. */
    fun showReadyForPreview(spec: ModelSpec) = set(spec, ModelState.Ready)

    /** For previews and screenshot tests only: a download in progress, one that stopped, or none. */
    fun showStateForPreview(spec: ModelSpec, state: ModelState) = set(spec, state)

    private fun marker(spec: ModelSpec) = File(root, ".${spec.id}.ready")
    private fun partFile(spec: ModelSpec) = File(root, "${spec.id}.part")
    private fun metaFile(spec: ModelSpec) = File(root, "${spec.id}.part.meta")

    private fun bundledMarker() = "bundled:$appVersionCode"

    /**
     * Marker contents: `download:<sha256>` (or `ok` from older versions) for a downloaded or
     * imported model, `bundled:<versionCode>` for one unpacked from the APK. A bundled marker of
     * another app version is stale, so a model changed by an app update is unpacked again.
     */
    private fun markerValid(spec: ModelSpec): Boolean {
        val text = runCatching { marker(spec).readText().trim() }.getOrNull() ?: return false
        return when {
            text == "ok" -> true
            text.startsWith("download:") -> text.removePrefix("download:") == spec.sha256
            text.startsWith("bundled") -> text == bundledMarker()
            else -> false
        }
    }

    private fun initialState(spec: ModelSpec): ModelState =
        if (path(spec).exists() && markerValid(spec)) ModelState.Ready else ModelState.Missing

    /** Deletes the files and folders of models no longer in the catalog ([ModelCatalog.retiredFiles]); null when there are none. */
    fun removeRetired(): Job? {
        val found = ModelCatalog.retiredFiles.map { File(root, it) }.filter { it.exists() }
        if (found.isEmpty()) return null
        return scope.launch(Dispatchers.IO) { found.forEach { it.deleteRecursively() } }
    }

    /**
     * Accepts model files copied into place by hand, e.g. with adb (docs/TESTING.md), which have no marker: a file of
     * the pinned size is checked against its SHA-256 once, in the background, and becomes Ready with a marker
     * written, so later starts know it at once. A different file is reported and left unused (not deleted: it is
     * someone's copy); one the app installed for an earlier pin of the model (its marker holds another hash: Qwen's
     * untrained talker before our fine-tune) is reported as the earlier version. Returns the job, or null when there
     * is nothing to check.
     */
    @Synchronized
    fun adoptCopied(): Job? {
        val candidates = specs.filter { it.kind == ModelKind.FILE && !isReady(it) && path(it).isFile && transfers[it.id]?.job?.isActive != true }
        if (candidates.isEmpty()) return null
        return scope.launch(Dispatchers.IO) {
            for (spec in candidates) {
                val file = path(spec)
                val size = file.length()
                val earlier = earlierPin(spec)
                if (size != spec.sizeBytes) {
                    set(spec, ModelState.Failed(if (earlier) earlierReason(spec) else copiedReason(spec, sizeDetail(size, spec.sizeBytes, text))))
                    continue
                }
                set(spec, ModelState.Downloading(null, verifying = true))
                try {
                    if (sha256(file) != spec.sha256) {
                        set(spec, ModelState.Failed(if (earlier) earlierReason(spec) else copiedReason(spec, text.get(R.string.models_checksum_different))))
                        continue
                    }
                    writeSmall(marker(spec), "download:${spec.sha256}")
                    set(spec, ModelState.Ready)
                } catch (e: CancellationException) {
                    set(spec, ModelState.Missing)
                    throw e
                } catch (e: Exception) {
                    set(spec, ModelState.Failed(text.get(R.string.models_could_not_check, file.name, e.message ?: e.javaClass.simpleName)))
                }
            }
        }
    }

    private fun copiedReason(spec: ModelSpec, detail: String) =
        text.get(R.string.models_copied_not_expected, spec.dirName, text.get(spec.titleRes).lowercase(), detail)

    /** The file was installed by the app for another pin of this model: its marker holds that file's hash. */
    private fun earlierPin(spec: ModelSpec): Boolean {
        val text = runCatching { marker(spec).readText().trim() }.getOrNull() ?: return false
        return text.startsWith("download:") && text.removePrefix("download:") != spec.sha256
    }

    private fun earlierReason(spec: ModelSpec): String = text.get(
        if (spec.hosted) R.string.models_earlier_version_download else R.string.models_earlier_version_from_file,
        text.get(spec.titleRes).lowercase(), spec.dirName,
    )

    private fun set(spec: ModelSpec, state: ModelState) = _states.update { it + (spec.id to state) }

    /** Sets the state only if [t] is still the model's current transfer (a cancelled one stays silent). */
    private fun set(spec: ModelSpec, t: Transfer, state: ModelState) {
        synchronized(this) { if (transfers[spec.id] !== t) return }
        set(spec, state)
    }

    /**
     * Unpacks the models shipped inside the app into storage the speech engine can read.
     * Runs after install or update; afterwards it only checks that the files are there.
     * Single-flight: a second call while the first is still unpacking (the activity was
     * recreated) returns the running job.
     */
    @Synchronized
    fun installBundled(): Job? {
        val am = bundle ?: return null
        bundledJob?.takeIf { it.isActive }?.let { return it }
        val job = scope.launch(Dispatchers.IO) {
            val shipped = runCatching { am.list(ASSET_ROOT).toSet() }.getOrNull().orEmpty()
            for (spec in specs.filter { it.bundled && it.dirName in shipped && !isReady(it) }) {
                val downloading = synchronized(this@ModelManager) { transfers[spec.id]?.job?.isActive == true }
                if (downloading) continue
                set(spec, ModelState.Downloading(null, unpacking = true))
                val target = path(spec)
                val staging = File(root, "${spec.dirName}.unpacking")
                try {
                    marker(spec).delete()
                    staging.deleteRecursively()
                    copyAsset(am, "$ASSET_ROOT/${spec.dirName}", staging)
                    target.deleteRecursively()
                    if (!staging.renameTo(target)) throw IOException(text.get(R.string.models_could_not_move, spec.dirName))
                    writeSmall(marker(spec), bundledMarker())
                    set(spec, ModelState.Ready)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    staging.deleteRecursively()
                    set(spec, ModelState.Failed(text.get(R.string.models_could_not_unpack_bundled, e.message ?: e.javaClass.simpleName)))
                }
            }
        }
        bundledJob = job
        return job
    }

    private fun copyAsset(am: BundledAssets, assetPath: String, target: File) {
        val children = am.list(assetPath)
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            am.open(assetPath).use { input -> target.outputStream().use { input.copyTo(it, 1 shl 16) } }
        } else {
            target.mkdirs()
            for (child in children) copyAsset(am, "$assetPath/$child", File(target, child))
        }
    }

    /** Starts (or resumes) a download. Returns its job, or null when nothing was started. */
    @Synchronized
    fun download(spec: ModelSpec): Job? {
        if (transfers[spec.id]?.job?.isActive == true || isReady(spec)) return null
        if (spec.bundled && bundledJob?.isActive == true) return null
        val previous = lastJob[spec.id]
        val t = Transfer()
        t.job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            // A cancelled transfer may still be inside a blocking read: never share the file with it.
            previous?.join()
            set(spec, t, ModelState.Downloading(0f))
            val part = partFile(spec)
            try {
                if (!spec.hosted) throw IOException(text.get(R.string.models_not_hosted))
                fetch(spec, spec.url, part, t) { set(spec, t, ModelState.Downloading(it)) }
                set(spec, t, ModelState.Downloading(null, verifying = true))
                verify(spec, part, imported = false)
                install(spec, part) { set(spec, t, it) }
                metaFile(spec).delete()
                set(spec, t, ModelState.Ready)
            } catch (e: CancellationException) {
                // The partial file is kept so the next attempt resumes.
                set(spec, t, ModelState.Missing)
                throw e
            } catch (e: Exception) {
                set(spec, t, if (t.cancelled) ModelState.Missing else ModelState.Failed(e.message ?: e.javaClass.simpleName))
            } finally {
                synchronized(this@ModelManager) { if (transfers[spec.id] === t) transfers.remove(spec.id) }
            }
        }
        transfers[spec.id] = t
        lastJob[spec.id] = t.job
        t.job.start()
        return t.job
    }

    fun downloadRequired() = specs.filter { it.required }.forEach { download(it) }

    /** Stops a download at once: the connection is closed so a blocked read ends, and the old transfer no longer reports. */
    @Synchronized
    fun cancel(spec: ModelSpec) {
        val t = transfers.remove(spec.id) ?: return
        t.cancelled = true
        t.job.cancel()
        runCatching { t.connection?.disconnect() }
        set(spec, ModelState.Missing)
    }

    @Synchronized
    fun delete(spec: ModelSpec): Job {
        cancel(spec)
        marker(spec).delete()
        set(spec, ModelState.Missing)
        val previous = lastJob[spec.id]
        // Removes the files once whatever still used them has stopped.
        val job = scope.launch(Dispatchers.IO) {
            previous?.join()
            partFile(spec).delete()
            metaFile(spec).delete()
            marker(spec).delete()
            path(spec).deleteRecursively()
        }
        lastJob[spec.id] = job
        return job
    }

    /** Installs a model the user picked from storage, for when a download address is unavailable. */
    suspend fun import(spec: ModelSpec, open: () -> InputStream) {
        val previous = synchronized(this) {
            cancel(spec)
            lastJob[spec.id]
        }
        previous?.join()
        withContext(Dispatchers.IO) {
            set(spec, ModelState.Downloading(null))
            val tmp = File(root, "${spec.id}.import")
            try {
                open().use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
                set(spec, ModelState.Downloading(null, verifying = true))
                verify(spec, tmp, imported = true)
                install(spec, tmp) { set(spec, it) }
                set(spec, ModelState.Ready)
            } catch (e: CancellationException) {
                set(spec, ModelState.Missing)
                throw e
            } catch (e: Exception) {
                set(spec, ModelState.Failed(e.message ?: text.get(R.string.models_import_failed)))
            } finally {
                tmp.delete()
            }
        }
    }

    /**
     * Checks size and SHA-256 against the catalog. On a mismatch the file is deleted (a resumed
     * download would otherwise be stuck on the damaged copy) and the reason is thrown.
     */
    private suspend fun verify(spec: ModelSpec, file: File, imported: Boolean) {
        val size = file.length()
        if (size == spec.sizeBytes && sha256(file) == spec.sha256) return
        file.delete()
        metaFile(spec).delete()
        val detail = if (size != spec.sizeBytes) {
            sizeDetail(size, spec.sizeBytes, text)
        } else {
            text.get(R.string.models_checksum_different)
        }
        throw IOException(
            when {
                imported -> text.get(R.string.models_import_not_expected, text.get(spec.titleRes).lowercase(), detail)
                else -> text.get(R.string.models_download_damaged, detail)
            },
        )
    }

    private suspend fun install(spec: ModelSpec, downloaded: File, report: (ModelState) -> Unit) {
        marker(spec).delete()
        val target = path(spec)
        target.deleteRecursively()
        when (spec.kind) {
            ModelKind.FILE -> if (!downloaded.renameTo(target)) throw IOException(text.get(R.string.models_could_not_store, text.get(spec.titleRes)))
            ModelKind.ARCHIVE -> {
                report(ModelState.Downloading(null, unpacking = true))
                try {
                    unpack(downloaded)
                    if (!target.isDirectory) throw IOException(text.get(R.string.models_archive_missing, spec.dirName))
                } catch (e: CancellationException) {
                    target.deleteRecursively()
                    throw e
                } catch (e: Exception) {
                    // A complete file that cannot be unpacked must not be resumed forever.
                    target.deleteRecursively()
                    downloaded.delete()
                    metaFile(spec).delete()
                    throw IOException(text.get(R.string.models_could_not_unpack, text.get(spec.titleRes), e.message ?: e.javaClass.simpleName), e)
                }
                downloaded.delete()
            }
        }
        writeSmall(marker(spec), "download:${spec.sha256}")
    }

    /** What is stored next to a `.part` file so a resume only ever continues the same file. */
    private data class PartInfo(val url: String, val sha256: String, val validator: String?) {
        fun encode() = "url=$url\nsha256=$sha256\nvalidator=${validator.orEmpty()}\n"

        companion object {
            fun decode(text: String): PartInfo? {
                val map = text.lines().mapNotNull { line ->
                    line.indexOf('=').takeIf { it > 0 }?.let { line.substring(0, it) to line.substring(it + 1) }
                }.toMap()
                return PartInfo(map["url"] ?: return null, map["sha256"] ?: return null, map["validator"]?.takeIf { it.isNotEmpty() })
            }
        }
    }

    private fun readPartInfo(spec: ModelSpec): PartInfo? = runCatching { PartInfo.decode(metaFile(spec).readText()) }.getOrNull()

    private fun discardPart(spec: ModelSpec, part: File) {
        part.delete()
        metaFile(spec).delete()
    }

    /** A strong ETag, or else Last-Modified: what `If-Range` can use. Weak ETags are not allowed there. */
    private fun validatorOf(conn: HttpURLConnection): String? {
        val etag = conn.getHeaderField("ETag")?.trim()
        if (!etag.isNullOrEmpty() && !etag.startsWith("W/")) return etag
        return conn.getHeaderField("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private suspend fun fetch(spec: ModelSpec, url: String, part: File, t: Transfer, progress: (Float?) -> Unit) {
        // Only continue a partial file that came from the same address, for the same pinned file.
        val info = readPartInfo(spec)
        if (part.exists() && (info == null || info.url != url || info.sha256 != spec.sha256 || part.length() > spec.sizeBytes)) {
            discardPart(spec, part)
        }
        // Already complete: the checksum decides, no request needed (a server would answer 416).
        if (part.exists() && part.length() == spec.sizeBytes) return

        var current = url
        var restarts = 0
        var hops = 0
        while (true) {
            if (++hops > 8) throw IOException(text.get(R.string.models_too_many_redirects))
            val uri = URI(current)
            val hostOk = allowHost(uri.host)
            if ((requireHttps && uri.scheme != "https") || !hostOk) throw IOException(text.get(R.string.models_host_not_allowed, "${uri.host}"))
            val conn = uri.toURL().openConnection() as HttpURLConnection
            t.connection = conn
            if (t.cancelled) {
                conn.disconnect()
                throw CancellationException("Cancelled")
            }
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            // Carry on from where an interrupted download stopped: a 2.6 GB file should not start over.
            val have = if (part.exists()) part.length() else 0L
            val validator = readPartInfo(spec)?.validator
            if (have > 0) {
                conn.setRequestProperty("Range", "bytes=$have-")
                // The server sends the whole file instead if it changed since the part was fetched.
                if (validator != null) conn.setRequestProperty("If-Range", validator)
            }
            try {
                val code = try {
                    conn.responseCode
                } catch (e: IOException) {
                    if (t.cancelled) throw CancellationException("Cancelled")
                    throw e
                }
                when (code) {
                    in 300..399 -> {
                        current = uri.resolve(conn.getHeaderField("Location") ?: throw IOException(text.get(R.string.models_bad_redirect))).toString()
                        continue
                    }
                    416 -> {
                        // Nothing after what we hold. The checksum decides whether it is complete;
                        // a damaged copy is deleted there, so the next attempt starts over.
                        if (have > 0) return
                        throw IOException("HTTP 416") // i18n 0.3: left literal, a protocol status
                    }
                    200, 206 -> {
                        val resumed = code == 206
                        val range = parseContentRange(conn.getHeaderField("Content-Range"))
                        if (resumed) {
                            val newValidator = validatorOf(conn)
                            val sameEntity = validator == null || newValidator == null || newValidator == validator
                            if (range == null || range.first != have || !sameEntity) {
                                // Not a continuation of what we hold: start the file again.
                                discardPart(spec, part)
                                if (++restarts > 2) throw IOException(text.get(R.string.models_partial_mismatch))
                                current = url
                                hops = 0
                                continue
                            }
                        } else {
                            // A full answer: the file starts over (also when If-Range said it changed).
                            part.delete()
                            writeSmall(metaFile(spec), PartInfo(url, spec.sha256, validatorOf(conn)).encode())
                        }
                        // Content-Length may be absent (chunked); then the pinned size is the total.
                        val length = conn.contentLengthLong.takeIf { it >= 0 }
                        val total = when {
                            resumed -> range?.third?.takeIf { it > 0 } ?: length?.let { have + it }
                            else -> length
                        } ?: spec.sizeBytes
                        var done = if (resumed) have else 0L
                        var lastReport = done
                        try {
                            conn.inputStream.use { input ->
                                FileOutputStream(part, resumed).use { out ->
                                    val buf = ByteArray(1 shl 16)
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        if (t.cancelled) throw CancellationException("Cancelled")
                                        out.write(buf, 0, n)
                                        done += n
                                        if (done - lastReport > 1 shl 20) {
                                            lastReport = done
                                            progress(if (total > 0) (done.toFloat() / total).coerceAtMost(1f) else null)
                                        }
                                    }
                                    out.fd.sync()
                                }
                            }
                        } catch (e: IOException) {
                            // Closing the connection is how Cancel stops a blocked read.
                            if (t.cancelled) throw CancellationException("Cancelled")
                            throw e
                        }
                        if (done < total || done < spec.sizeBytes) throw IOException(text.get(R.string.models_interrupted))
                        return
                    }
                    401, 403 -> throw IOException(text.get(R.string.models_refused, code))
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                conn.disconnect()
                t.connection = null
            }
        }
    }

    private suspend fun unpack(archive: File) {
        val rootPath = root.canonicalFile.toPath()
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(1 shl 16))).use { tar ->
            while (true) {
                coroutineContext.ensureActive()
                val entry = tar.nextEntry ?: break
                val out = File(root, entry.name).canonicalFile
                // Never write outside the models directory, whatever the archive says.
                if (!out.toPath().startsWith(rootPath)) throw IOException(text.get(R.string.models_unsafe_path))
                when {
                    entry.isDirectory -> out.mkdirs()
                    entry.isSymbolicLink || entry.isLink -> {}
                    else -> {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { tar.copyTo(it, 1 shl 16) }
                    }
                }
            }
        }
    }

    private fun writeSmall(file: File, text: String) = DurableFiles.write(file, text.toByteArray(Charsets.UTF_8), keepBackup = false)

    companion object {
        private const val ASSET_ROOT = "models"

        private fun describeSize(bytes: Long, text: ModelText): String =
            if (bytes >= 10L shl 20) text.get(R.string.models_size_mb, bytes shr 20) else bytes(bytes, text, grouped = false)

        /**
         * "639,446,688 bytes". The plural is chosen by the number, capped at the largest Int (English says "bytes" for
         * any large number); the digits are grouped as before, the locale's own grouping waiting for step 0.5.
         */
        private fun bytes(n: Long, text: ModelText, grouped: Boolean = true): String =
            text.plural(R.plurals.models_size_bytes, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), if (grouped) "%,d".format(java.util.Locale.ROOT, n) else n.toString())

        /** "it is 609 MB, the expected file is 286 MB"; in bytes when both round to the same ("639,446,688 bytes"). */
        internal fun sizeDetail(actual: Long, expected: Long, text: ModelText): String {
            val (a, e) = describeSize(actual, text) to describeSize(expected, text)
            return if (a == e) text.get(R.string.models_size_detail, bytes(actual, text), bytes(expected, text)) else text.get(R.string.models_size_detail, a, e)
        }

        /** `bytes start-end/total` → (start, end, total); total is -1 when the server writes `*`. */
        internal fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
            val m = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").find(header ?: return null) ?: return null
            val (start, end, total) = m.destructured
            return Triple(start.toLong(), end.toLong(), if (total == "*") -1L else total.toLong())
        }

        /** Lower-case hex SHA-256 of [file]. */
        suspend fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
