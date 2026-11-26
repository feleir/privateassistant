package dev.privateassistant.app.models

import android.content.res.AssetManager
import dev.privateassistant.app.data.DurableFiles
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
    val title: String,
    val purpose: String,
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
) {
    /** False for a file that is not hosted anywhere yet ([ModelCatalog.notHosted]): it is installed from a file only. */
    val hosted: Boolean get() = !url.startsWith(ModelCatalog.NOT_HOSTED)
}

object ModelCatalog {
    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download"

    val WAKE = ModelSpec(
        "wake", "Wake word", "Listens for the wake phrase",
        "$SHERPA/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01", 17, true,
        sha256 = "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a", sizeBytes = 17_626_723L, bundled = true,
    )
    val VAD = ModelSpec(
        "vad", "Voice detection", "Detects when you start and stop speaking",
        "$SHERPA/asr-models/silero_vad.onnx", ModelKind.FILE, "silero_vad.onnx", 1, true,
        sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6", sizeBytes = 643_854L, bundled = true,
    )
    val STT = ModelSpec(
        "stt", "Speech recognition", "Moonshine Tiny, English. Fast",
        "$SHERPA/asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-tiny-en-int8", 105, true,
        sha256 = "d5fe6ec4334fef36255b2a4010412cad4c007e33103fec62fb5d17cad88086f2", sizeBytes = 107_600_538L, bundled = true,
    )
    val STT_BETTER = ModelSpec(
        "stt-better", "More accurate speech recognition", "Moonshine Base, English. Optional: mishears less, answers a little slower",
        "$SHERPA/asr-models/sherpa-onnx-moonshine-base-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-base-en-int8", 240, false,
        sha256 = "21870cecaa2e44e4e2bf63e02d1072bed183ccd10284871353bd9d24dad14e5e", sizeBytes = 250_807_309L,
    )
    val TTS = ModelSpec(
        "tts", "Voice", "Piper voice. Without it the tablet's built-in voice is used",
        "$SHERPA/tts-models/vits-piper-en_US-lessac-medium.tar.bz2",
        ModelKind.ARCHIVE, "vits-piper-en_US-lessac-medium", 65, false,
        sha256 = "9e3febfacf0abf4270172d2958bcec246032b7e88efc2720840cc80c93de334e", sizeBytes = 67_230_653L, bundled = true,
    )
    val LLM = ModelSpec(
        "llm", "Language model", "Gemma 4 E2B. Needed for anything beyond simple commands",
        // Pinned to a revision so the file behind the address cannot change under the checksum.
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/2e12bfd869b2962984f97a1f2a26807316d534cc/gemma-4-E2B-it.litertlm",
        ModelKind.FILE, "llm.litertlm", 2600, false,
        // Hugging Face's LFS object id, which is the file's SHA-256.
        sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c", sizeBytes = 2_588_147_712L,
    )

    /**
     * The reply writer's small model (Settings → Advanced, "Word replies with a small model"; docs/MODEL-PLAN.md,
     * "Reply writer"). Google's LiteRT build of Gemma 3 270M IT, int8, Gemma Terms of Use. The official repository
     * (litert-community/gemma-3-270m-it) is gated: it needs a Hugging Face login that has accepted the Gemma Terms,
     * which the app does not have, so this download fails until that is solved. Deliberately not a third-party copy:
     * the licence gate is the owner's to accept, not something to route around. Off by default and not recommended
     * (docs/MODEL-PLAN.md, "Reply writer").
     */
    val REPLY = ModelSpec(
        "reply", "Reply model", "Gemma 3 270M. Optional: words the assistant's replies more naturally",
        "https://huggingface.co/litert-community/gemma-3-270m-it/resolve/9d20932/gemma3-270m-it-q8.litertlm",
        ModelKind.FILE, "reply.litertlm", 304, false,
        sha256 = "757e9119fa5bd667a2774fb470ac4afcd3190a21c677f8e69a5d6bc908abdd63", sizeBytes = 304_005_120L,
    )

    /**
     * The command tier (docs/MODEL-PLAN.md, "In the app"): our own fine-tune of FunctionGemma 270M (Gemma Terms of Use),
     * round 2 ("v2"), converted int8 with a 1,024-token KV cache and four prefill sizes, 32/64/128/256
     * (`functiongemma-home_q8_ekv1024.litertlm` from `fg-v2-litertlm-mp`). The same weights as the first v2 file, which
     * had only a 256-token prefill and so padded every request to 256: this one takes 0.37 s a command on the tablet
     * against 0.95 s, with the same answers (blind set 3: 153 of 197 right and 15 wrong actions, against 152 and 15).
     * It answers what the command model passes on and stays loaded. Without it the command model answers alone.
     *
     * The file is not hosted anywhere yet, so Download fails with a note, and it is installed with "From file" or by
     * copying it to `files/models/command.litertlm` (docs/TESTING.md), where it is checked against this hash on start.
     */
    val COMMAND = ModelSpec(
        "command", "Fast language model", "FunctionGemma 270M, fine-tuned for this assistant. Answers most requests the command model can't, in under half a second",
        notHosted("functiongemma-home-v2-mp"),
        ModelKind.FILE, "command.litertlm", 301, false,
        sha256 = "b38ce0bf6d4d9e013ec6fba2a77b396a77454ec700f6b6979d63a7f533e7d3f8", sizeBytes = 300_822_656L,
    )

    val all = listOf(WAKE, VAD, STT, TTS, STT_BETTER, COMMAND, LLM, REPLY)

    /** How the address of a model that is not hosted anywhere begins; see [notHosted]. */
    const val NOT_HOSTED = "not-hosted:"

    /**
     * A placeholder download address for a file with no download yet (our own fine-tune, not to be uploaded to a
     * third party): Download fails at once with [NOT_HOSTED_REASON] and makes no request.
     */
    fun notHosted(name: String): String = NOT_HOSTED + name

    const val NOT_HOSTED_REASON = "This file is not available for download yet. Install it with From file, or copy it onto the tablet."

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
 * that does not match is deleted and refused. Because of that a custom download address for the
 * language model works as a mirror (any https host) but cannot install a different file.
 *
 * @param appVersionCode the app's version code; bundled models are unpacked again when it changes.
 * @param bundle, specs, allowHost, requireHttps for tests only.
 */
class ModelManager(
    private val root: File,
    private val scope: CoroutineScope,
    assets: AssetManager? = null,
    private val appVersionCode: Long,
    private val bundle: BundledAssets? = assets?.let { AssetManagerBundle(it) },
    private val specs: List<ModelSpec> = ModelCatalog.all,
    private val allowHost: (String?) -> Boolean = ModelCatalog::isDownloadHost,
    private val requireHttps: Boolean = true,
    private val llmUrlOverride: () -> String?,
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

    /**
     * Accepts model files copied into place by hand, e.g. with adb (docs/TESTING.md), which have no marker: a file of
     * the pinned size is checked against its SHA-256 once, in the background, and becomes Ready with a marker
     * written, so later starts know it at once. A different file is reported and left unused (not deleted: it is
     * someone's copy). Returns the job, or null when there is nothing to check.
     */
    @Synchronized
    fun adoptCopied(): Job? {
        val candidates = specs.filter { it.kind == ModelKind.FILE && !isReady(it) && path(it).isFile && transfers[it.id]?.job?.isActive != true }
        if (candidates.isEmpty()) return null
        return scope.launch(Dispatchers.IO) {
            for (spec in candidates) {
                val file = path(spec)
                val size = file.length()
                if (size != spec.sizeBytes) {
                    set(spec, ModelState.Failed(copiedReason(spec, "it is ${describeSize(size)}, the expected file is ${describeSize(spec.sizeBytes)}")))
                    continue
                }
                set(spec, ModelState.Downloading(null, verifying = true))
                try {
                    if (sha256(file) != spec.sha256) {
                        set(spec, ModelState.Failed(copiedReason(spec, "its checksum is different")))
                        continue
                    }
                    writeSmall(marker(spec), "download:${spec.sha256}")
                    set(spec, ModelState.Ready)
                } catch (e: CancellationException) {
                    set(spec, ModelState.Missing)
                    throw e
                } catch (e: Exception) {
                    set(spec, ModelState.Failed("Could not check ${file.name}: ${e.message ?: e.javaClass.simpleName}"))
                }
            }
        }
    }

    private fun copiedReason(spec: ModelSpec, detail: String) =
        "The file copied to models/${spec.dirName} is not the expected ${spec.title.lowercase()} ($detail), so it is not used."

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
                    if (!staging.renameTo(target)) throw IOException("Could not move ${spec.dirName} into place")
                    writeSmall(marker(spec), bundledMarker())
                    set(spec, ModelState.Ready)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    staging.deleteRecursively()
                    set(spec, ModelState.Failed("Could not unpack: ${e.message ?: e.javaClass.simpleName}"))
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
            val override = if (spec.id == ModelCatalog.LLM.id) llmUrlOverride()?.trim()?.takeIf { it.isNotBlank() && it != spec.url } else null
            try {
                if (override == null && !spec.hosted) throw IOException(ModelCatalog.NOT_HOSTED_REASON)
                fetch(spec, override ?: spec.url, custom = override != null, part, t) { set(spec, t, ModelState.Downloading(it)) }
                set(spec, t, ModelState.Downloading(null, verifying = true))
                verify(spec, part, custom = override != null, imported = false)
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
                verify(spec, tmp, custom = false, imported = true)
                install(spec, tmp) { set(spec, it) }
                set(spec, ModelState.Ready)
            } catch (e: CancellationException) {
                set(spec, ModelState.Missing)
                throw e
            } catch (e: Exception) {
                set(spec, ModelState.Failed(e.message ?: "Import failed"))
            } finally {
                tmp.delete()
            }
        }
    }

    /**
     * Checks size and SHA-256 against the catalog. On a mismatch the file is deleted (a resumed
     * download would otherwise be stuck on the damaged copy) and the reason is thrown.
     */
    private suspend fun verify(spec: ModelSpec, file: File, custom: Boolean, imported: Boolean) {
        val size = file.length()
        if (size == spec.sizeBytes && sha256(file) == spec.sha256) return
        file.delete()
        metaFile(spec).delete()
        val detail = if (size != spec.sizeBytes) {
            "it is ${describeSize(size)}, the expected file is ${describeSize(spec.sizeBytes)}"
        } else {
            "its checksum is different"
        }
        val what = spec.title.lowercase()
        throw IOException(
            when {
                imported -> "That file is not the expected $what ($detail), so it was not installed."
                custom -> "The file at the custom download address is not the expected $what ($detail), so it was not installed. Only a mirror of the same file can be used."
                else -> "The download was damaged ($detail). It was deleted; try again."
            },
        )
    }

    private fun describeSize(bytes: Long): String = if (bytes >= 10L shl 20) "${bytes shr 20} MB" else "$bytes bytes"

    private suspend fun install(spec: ModelSpec, downloaded: File, report: (ModelState) -> Unit) {
        marker(spec).delete()
        val target = path(spec)
        target.deleteRecursively()
        when (spec.kind) {
            ModelKind.FILE -> if (!downloaded.renameTo(target)) throw IOException("Could not store ${spec.title}")
            ModelKind.ARCHIVE -> {
                report(ModelState.Downloading(null, unpacking = true))
                try {
                    unpack(downloaded)
                    if (!target.isDirectory) throw IOException("Archive did not contain ${spec.dirName}")
                } catch (e: CancellationException) {
                    target.deleteRecursively()
                    throw e
                } catch (e: Exception) {
                    // A complete file that cannot be unpacked must not be resumed forever.
                    target.deleteRecursively()
                    downloaded.delete()
                    metaFile(spec).delete()
                    throw IOException("Could not unpack ${spec.title}: ${e.message ?: e.javaClass.simpleName}", e)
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

    private suspend fun fetch(spec: ModelSpec, url: String, custom: Boolean, part: File, t: Transfer, progress: (Float?) -> Unit) {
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
            if (++hops > 8) throw IOException("Too many redirects")
            val uri = URI(current)
            // A custom address is only a mirror: the checksum protects it, so any https host may serve it.
            val hostOk = custom || allowHost(uri.host)
            if ((requireHttps && uri.scheme != "https") || !hostOk) throw IOException("Download host not allowed: ${uri.host}")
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
                        current = uri.resolve(conn.getHeaderField("Location") ?: throw IOException("Bad redirect")).toString()
                        continue
                    }
                    416 -> {
                        // Nothing after what we hold. The checksum decides whether it is complete;
                        // a damaged copy is deleted there, so the next attempt starts over.
                        if (have > 0) return
                        throw IOException("HTTP 416")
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
                                if (++restarts > 2) throw IOException("The server's partial answers don't fit together.")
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
                        if (done < total || done < spec.sizeBytes) throw IOException("The download was interrupted. Try again to continue it.")
                        return
                    }
                    401, 403 -> throw IOException("The server refused the download (HTTP $code). Import the file instead.")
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
                if (!out.toPath().startsWith(rootPath)) throw IOException("Unsafe path in archive")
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
