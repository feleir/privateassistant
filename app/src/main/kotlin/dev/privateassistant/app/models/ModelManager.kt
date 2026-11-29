package dev.privateassistant.app.models

import android.content.res.AssetManager
import android.content.res.Resources
import android.util.Log
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import dev.privateassistant.app.R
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
 * @param huggingFaceHost which hosts are Hugging Face's, whose refusals mean the file is not public there yet.
 * @param bundle, specs, allowHost, huggingFaceHost, requireHttps for tests only.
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
    private val huggingFaceHost: (String?) -> Boolean = ModelCatalog::isHuggingFaceHost,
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
            am.open(assetPath).use { input -> target.outputStream().use { input.copyTo(it, COPY_BUFFER_BYTES) } }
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
                open().use { input -> tmp.outputStream().use { input.copyTo(it, COPY_BUFFER_BYTES) } }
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
                    unpack(downloaded, spec.keep)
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
            if (++hops > MAX_REDIRECTS) throw IOException(text.get(R.string.models_too_many_redirects))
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
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            // Carry on from where an interrupted download stopped: a large file should not start over.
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
                            if (!resumeMatches(range, have, validator, validatorOf(conn))) {
                                // Not a continuation of what we hold: start the file again.
                                discardPart(spec, part)
                                if (++restarts > MAX_RESUME_RESTARTS) throw IOException(text.get(R.string.models_partial_mismatch))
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
                        val done = copyBody(conn, part, resumed, if (resumed) have else 0L, total, t, progress)
                        if (done < total || done < spec.sizeBytes) throw IOException(text.get(R.string.models_interrupted))
                        return
                    }
                    // A private or gated Hugging Face repository answers 401 (the app sends no token), a missing file 404.
                    // Until our repositories are public that is the expected answer, said plainly; the log gets the
                    // status only, not the address.
                    401, 403, 404 -> {
                        if (huggingFaceHost(uri.host)) {
                            Log.w(TAG, "Hugging Face answered HTTP $code")
                            throw IOException(text.get(R.string.models_not_on_hugging_face))
                        }
                        throw IOException(if (code == 404) "HTTP $code" else text.get(R.string.models_refused, code))
                    }
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                conn.disconnect()
                t.connection = null
            }
        }
    }

    /**
     * Writes the body of [conn]'s answer to [part], appended when [resumed] (the file then holds [start] bytes), reporting
     * progress towards [total] every [PROGRESS_STEP_BYTES]. Returns how many bytes [part] holds afterwards.
     */
    private suspend fun copyBody(conn: HttpURLConnection, part: File, resumed: Boolean, start: Long, total: Long, t: Transfer, progress: (Float?) -> Unit): Long {
        var done = start
        var lastReport = done
        try {
            conn.inputStream.use { input ->
                FileOutputStream(part, resumed).use { out ->
                    val buf = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (t.cancelled) throw CancellationException("Cancelled")
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastReport > PROGRESS_STEP_BYTES) {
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
        return done
    }

    private suspend fun unpack(archive: File, keep: List<String>) {
        val rootPath = root.canonicalFile.toPath()
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(COPY_BUFFER_BYTES))).use { tar ->
            while (true) {
                coroutineContext.ensureActive()
                val entry = tar.nextEntry ?: break
                val out = File(root, entry.name).canonicalFile
                // Never write outside the models directory, whatever the archive says.
                if (!out.toPath().startsWith(rootPath)) throw IOException(text.get(R.string.models_unsafe_path))
                when {
                    // With a list of files to keep, folders are made for the kept files only.
                    entry.isDirectory -> if (keep.isEmpty()) out.mkdirs()
                    entry.isSymbolicLink || entry.isLink -> {}
                    keep.isNotEmpty() && out.name !in keep -> {}
                    else -> {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { tar.copyTo(it, COPY_BUFFER_BYTES) }
                    }
                }
            }
        }
    }

    private fun writeSmall(file: File, text: String) = DurableFiles.write(file, text.toByteArray(Charsets.UTF_8), keepBackup = false)

    companion object {
        private const val TAG = "ModelManager"
        private const val ASSET_ROOT = "models"

        /** Redirects followed for one download before it is given up ([fetch]). */
        private const val MAX_REDIRECTS = 8
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000

        /** Times a resumed download may start over because the server's answer did not continue the part file. */
        private const val MAX_RESUME_RESTARTS = 2

        /** The buffer for copying, unpacking and hashing model files. */
        private const val COPY_BUFFER_BYTES = 1 shl 16

        /** A download reports its progress after each this many bytes. */
        private const val PROGRESS_STEP_BYTES = 1 shl 20

        /**
         * Whether a 206 answer continues the [have] bytes of the part file: its Content-Range ([range], [parseContentRange])
         * starts there, and the file has not changed since the part was fetched ([validator], stored with the part, and
         * [newValidator], the answer's; either missing counts as the same file).
         */
        private fun resumeMatches(range: Triple<Long, Long, Long>?, have: Long, validator: String?, newValidator: String?): Boolean {
            val sameEntity = validator == null || newValidator == null || newValidator == validator
            return range != null && range.first == have && sameEntity
        }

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
                val buf = ByteArray(COPY_BUFFER_BYTES)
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
