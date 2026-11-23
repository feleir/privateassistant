package dev.privateassistant.app.models

import android.content.res.AssetManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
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
    /** Shipped inside the app and unpacked on first start, so no download is needed. */
    val bundled: Boolean = false,
)

object ModelCatalog {
    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download"

    val WAKE = ModelSpec(
        "wake", "Wake word", "Listens for the wake phrase",
        "$SHERPA/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01", 17, true, bundled = true,
    )
    val VAD = ModelSpec(
        "vad", "Voice detection", "Detects when you start and stop speaking",
        "$SHERPA/asr-models/silero_vad.onnx", ModelKind.FILE, "silero_vad.onnx", 1, true, bundled = true,
    )
    val STT = ModelSpec(
        "stt", "Speech recognition", "Moonshine Tiny, English. Fast",
        "$SHERPA/asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-tiny-en-int8", 105, true, bundled = true,
    )
    val STT_BETTER = ModelSpec(
        "stt-better", "More accurate speech recognition", "Moonshine Base, English. Optional: mishears less, answers a little slower",
        "$SHERPA/asr-models/sherpa-onnx-moonshine-base-en-int8.tar.bz2",
        ModelKind.ARCHIVE, "sherpa-onnx-moonshine-base-en-int8", 240, false,
    )
    val TTS = ModelSpec(
        "tts", "Voice", "Piper voice. Without it the tablet's built-in voice is used",
        "$SHERPA/tts-models/vits-piper-en_US-lessac-medium.tar.bz2",
        ModelKind.ARCHIVE, "vits-piper-en_US-lessac-medium", 65, false, bundled = true,
    )
    val LLM = ModelSpec(
        "llm", "Language model", "Gemma 4 E2B. Needed for anything beyond simple commands",
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        ModelKind.FILE, "llm.litertlm", 2600, false,
    )

    val all = listOf(WAKE, VAD, STT, TTS, STT_BETTER, LLM)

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
    data class Downloading(val fraction: Float?, val unpacking: Boolean = false) : ModelState
    data object Ready : ModelState
    data class Failed(val reason: String) : ModelState
}

/** Downloads models once and keeps them in app-private storage. Nothing is fetched without a tap. */
class ModelManager(
    private val root: File,
    private val scope: CoroutineScope,
    private val assets: AssetManager? = null,
    private val llmUrlOverride: () -> String?,
) {
    private val _states = MutableStateFlow(ModelCatalog.all.associate { it.id to initialState(it) })
    private val jobs = HashMap<String, Job>()

    val states: StateFlow<Map<String, ModelState>> = _states.asStateFlow()

    init {
        root.mkdirs()
    }

    fun path(spec: ModelSpec): File = File(root, spec.dirName)

    fun isReady(spec: ModelSpec): Boolean = _states.value[spec.id] == ModelState.Ready

    /** For previews and screenshot tests only. */
    fun showReadyForPreview(spec: ModelSpec) = set(spec, ModelState.Ready)

    private fun marker(spec: ModelSpec) = File(root, ".${spec.id}.ready")

    private fun initialState(spec: ModelSpec): ModelState =
        if (marker(spec).exists() && path(spec).exists()) ModelState.Ready else ModelState.Missing

    private fun set(spec: ModelSpec, state: ModelState) = _states.update { it + (spec.id to state) }

    /**
     * Unpacks the models shipped inside the app into storage the speech engine can read.
     * Runs once after install or update; afterwards it only checks that the files are there.
     */
    fun installBundled() {
        val am = assets ?: return
        scope.launch(Dispatchers.IO) {
            val shipped = runCatching { am.list(ASSET_ROOT)?.toSet() }.getOrNull().orEmpty()
            for (spec in ModelCatalog.all.filter { it.bundled && it.dirName in shipped && !isReady(it) }) {
                set(spec, ModelState.Downloading(null, unpacking = true))
                try {
                    val target = path(spec)
                    target.deleteRecursively()
                    copyAsset(am, "$ASSET_ROOT/${spec.dirName}", target)
                    marker(spec).writeText("bundled")
                    set(spec, ModelState.Ready)
                } catch (e: Exception) {
                    set(spec, ModelState.Failed("Could not unpack: ${e.message ?: e.javaClass.simpleName}"))
                }
            }
        }
    }

    private fun copyAsset(am: AssetManager, assetPath: String, target: File) {
        val children = am.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            am.open(assetPath).use { input -> target.outputStream().use { input.copyTo(it, 1 shl 16) } }
        } else {
            target.mkdirs()
            for (child in children) copyAsset(am, "$assetPath/$child", File(target, child))
        }
    }

    @Synchronized
    fun download(spec: ModelSpec) {
        if (jobs[spec.id]?.isActive == true || isReady(spec)) return
        jobs[spec.id] = scope.launch(Dispatchers.IO) {
            set(spec, ModelState.Downloading(0f))
            val tmp = File(root, "${spec.id}.part")
            try {
                val url = if (spec.id == ModelCatalog.LLM.id) llmUrlOverride()?.takeIf { it.isNotBlank() } ?: spec.url else spec.url
                fetch(url, tmp) { set(spec, ModelState.Downloading(it)) }
                install(spec, tmp)
                set(spec, ModelState.Ready)
            } catch (e: CancellationException) {
                set(spec, ModelState.Missing)
                throw e
            } catch (e: Exception) {
                set(spec, ModelState.Failed(e.message ?: e.javaClass.simpleName))
            }
            // The partial file is kept on failure or cancellation so the next attempt resumes;
            // install() moves or consumes it on success.
            if (isReady(spec)) tmp.delete()
        }
    }

    fun downloadRequired() = ModelCatalog.all.filter { it.required }.forEach(::download)

    @Synchronized
    fun cancel(spec: ModelSpec) {
        jobs.remove(spec.id)?.cancel()
    }

    @Synchronized
    fun delete(spec: ModelSpec) {
        cancel(spec)
        File(root, "${spec.id}.part").delete()
        marker(spec).delete()
        path(spec).deleteRecursively()
        set(spec, ModelState.Missing)
    }

    /** Installs a model the user picked from storage, for when a download address is unavailable. */
    suspend fun import(spec: ModelSpec, open: () -> InputStream) = withContext(Dispatchers.IO) {
        set(spec, ModelState.Downloading(null))
        val tmp = File(root, "${spec.id}.part")
        try {
            open().use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            install(spec, tmp)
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

    private suspend fun install(spec: ModelSpec, downloaded: File) {
        marker(spec).delete()
        val target = path(spec)
        target.deleteRecursively()
        when (spec.kind) {
            ModelKind.FILE -> if (!downloaded.renameTo(target)) throw IOException("Could not store ${spec.title}")
            ModelKind.ARCHIVE -> {
                set(spec, ModelState.Downloading(null, unpacking = true))
                unpack(downloaded)
                if (!target.isDirectory) throw IOException("Archive did not contain ${spec.dirName}")
            }
        }
        marker(spec).writeText("ok")
    }

    private suspend fun fetch(url: String, target: File, progress: (Float?) -> Unit) {
        var current = url
        repeat(6) {
            val uri = URI(current)
            if (uri.scheme != "https" || !ModelCatalog.isDownloadHost(uri.host)) {
                throw IOException("Download host not allowed: ${uri.host}")
            }
            val conn = uri.toURL().openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            // Carry on from where an interrupted download stopped: a 2.6 GB file should not start over.
            val have = if (target.exists()) target.length() else 0L
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            try {
                when (val code = conn.responseCode) {
                    in 300..399 -> {
                        current = URI(current).resolve(conn.getHeaderField("Location") ?: throw IOException("Bad redirect")).toString()
                        return@repeat
                    }
                    416 -> {
                        // The server has nothing after what we hold: the earlier attempt had finished.
                        if (have > 0) return
                        throw IOException("HTTP 416")
                    }
                    200, 206 -> {
                        val resumed = code == 206
                        val total = if (resumed) have + conn.contentLengthLong else conn.contentLengthLong
                        var done = if (resumed) have else 0L
                        var lastReport = done
                        conn.inputStream.use { input ->
                            java.io.FileOutputStream(target, resumed).use { out ->
                                val buf = ByteArray(1 shl 16)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (done - lastReport > 1 shl 20) {
                                        lastReport = done
                                        progress(if (total > 0) done.toFloat() / total else null)
                                    }
                                }
                            }
                        }
                        if (total > 0 && done != total) throw IOException("The download was interrupted. Try again to continue it.")
                        return
                    }
                    401, 403 -> throw IOException("The server refused the download (HTTP $code). Import the file instead.")
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private companion object {
        const val ASSET_ROOT = "models"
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
}
