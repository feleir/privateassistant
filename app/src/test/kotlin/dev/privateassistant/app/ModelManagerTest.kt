package dev.privateassistant.app

import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.BundledAssets
import dev.privateassistant.app.models.ModelKind
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.app.models.ModelSpec
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.models.ModelText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The reasons in the app's own words (Robolectric reads the string resources). */
    private val text = ModelText.of(ApplicationProvider.getApplicationContext<android.content.Context>().resources)

    private val content = Random(7).nextBytes(300_000)
    private val other = Random(8).nextBytes(300_000)
    private lateinit var server: ServerSocket
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = ArrayList<Map<String, String?>>()

    /** What the server answers; tests change it. */
    @Volatile private var body: ByteArray = content
    @Volatile private var etag: String? = "\"v1\""
    @Volatile private var sendLength = true
    @Volatile private var honourRange = true
    @Volatile private var slowAfter: Int = Int.MAX_VALUE
    private val slowReached = CountDownLatch(1)
    private val release = CountDownLatch(1)

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val url get() = "http://127.0.0.1:${server.localPort}/model.bin"

    private fun spec(id: String = "llm", bytes: ByteArray = content, kind: ModelKind = ModelKind.FILE, url: String = this.url) =
        ModelSpec(id, R.string.models_talker_title, R.string.models_talker_purpose, url, kind, "$id.bin", 1, false, sha256 = sha(bytes), sizeBytes = bytes.size.toLong())

    private fun manager(
        spec: ModelSpec,
        version: Long = 1,
        bundle: BundledAssets? = null,
        allowHost: (String?) -> Boolean = { it == "127.0.0.1" },
        huggingFace: (String?) -> Boolean = { false },
    ) = ModelManager(
        File(tmp.root, "models"), scope, null, appVersionCode = version, text = text, bundle = bundle,
        specs = listOf(spec), allowHost = allowHost, huggingFaceHost = huggingFace, requireHttps = false,
    )

    /** Paths the server answers with a redirect, to the address given (Hugging Face's `resolve` → its file server). */
    private val redirects = ConcurrentHashMap<String, String>()

    /** Paths the server refuses, with the status given (a private or gated Hugging Face repository: 401). */
    private val refusals = ConcurrentHashMap<String, Int>()

    /** A second server, reached by the name "localhost": the file server a redirect hands over to. */
    private var fileServer: ServerSocket? = null

    private fun listen(address: InetAddress): ServerSocket {
        val socket = ServerSocket(0, 50, address)
        Thread {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                Thread { client.use { serve(it) } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        return socket
    }

    @Before
    fun startServer() {
        server = listen(InetAddress.getByName("127.0.0.1"))
    }

    @After
    fun stop() {
        release.countDown()
        scope.cancel()
        server.close()
        fileServer?.close()
    }

    /** A minimal HTTP/1.1 server: one request per connection, Range and If-Range like a CDN. */
    private fun serve(socket: Socket) {
        try {
            val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val path = input.readLine()?.split(' ')?.getOrNull(1)?.substringBefore('?') ?: return
            val h = HashMap<String, String>()
            while (true) {
                val line = input.readLine() ?: return
                if (line.isEmpty()) break
                h[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
            }
            synchronized(requests) { requests += mapOf("path" to path, "host" to h["host"]?.substringBefore(':'), "range" to h["range"], "ifRange" to h["if-range"]) }
            val out = socket.getOutputStream()
            fun head(status: String, headers: List<String>) =
                out.write(("HTTP/1.1 $status\r\n" + (headers + "Connection: close").joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
            redirects[path]?.let {
                head("302 Found", listOf("Location: $it", "Content-Length: 0"))
                return
            }
            refusals[path]?.let {
                head("$it Refused", listOf("Content-Length: 0"))
                return
            }
            if (path == "/other.bin") {
                head("200 OK", listOf("Content-Length: ${other.size}"))
                out.write(other)
                return
            }
            val data = body
            val headers = ArrayList<String>()
            etag?.let { headers += "ETag: $it" }
            val range = h["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull()
            val ifRange = h["if-range"]
            val partial = honourRange && range != null && (ifRange == null || ifRange == etag)
            val start = if (partial) range!! else 0
            if (partial && start >= data.size) {
                head("416 Range Not Satisfiable", headers + "Content-Length: 0")
                return
            }
            if (partial) headers += "Content-Range: bytes $start-${data.size - 1}/${data.size}"
            // Without Content-Length the body simply ends when the connection closes.
            if (sendLength) headers += "Content-Length: ${data.size - start}"
            head(if (partial) "206 Partial Content" else "200 OK", headers)
            var pos = start
            while (pos < data.size) {
                if (pos >= slowAfter) {
                    out.flush()
                    slowReached.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return
                }
                val n = minOf(8192, data.size - pos)
                out.write(data, pos, n)
                pos += n
            }
            out.flush()
        } catch (_: Exception) {
        }
    }

    private fun part(id: String = "llm") = File(tmp.root, "models/$id.part")
    private fun meta(id: String = "llm") = File(tmp.root, "models/$id.part.meta")
    private fun installed(id: String = "llm") = File(tmp.root, "models/$id.bin")

    private fun run(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun downloadsVerifiesAndInstalls() = run {
        val s = spec()
        val m = manager(s)
        m.download(s)!!.join()
        assertEquals(ModelState.Ready, m.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
        assertFalse(part().exists())
        assertFalse(meta().exists())
        assertTrue(manager(s).isReady(s))
    }

    @Test
    fun resumeSendsIfRangeAndAcceptsA206WithoutContentLength() = run {
        val s = spec()
        File(tmp.root, "models").mkdirs()
        part().writeBytes(content.copyOf(100_000))
        meta().writeText("url=$url\nsha256=${s.sha256}\nvalidator=\"v1\"\n")
        sendLength = false
        val m = manager(s)
        m.download(s)!!.join()
        assertEquals(ModelState.Ready, m.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
        assertEquals("bytes=100000-", requests.last()["range"])
        assertEquals("\"v1\"", requests.last()["ifRange"])
    }

    @Test
    fun aChangedFileOnTheServerIsNotSplicedOntoTheOldPart() = run {
        val s = spec()
        File(tmp.root, "models").mkdirs()
        part().writeBytes(other.copyOf(100_000)) // from an older version of the file
        meta().writeText("url=$url\nsha256=${s.sha256}\nvalidator=\"v0\"\n")
        val m = manager(s)
        m.download(s)!!.join()
        // If-Range did not match: the server sent the whole file, which replaced the part.
        assertEquals(ModelState.Ready, m.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
    }

    @Test
    fun aPartFromAnotherAddressIsDiscarded() = run {
        val s = spec()
        File(tmp.root, "models").mkdirs()
        part().writeBytes(other.copyOf(100_000))
        meta().writeText("url=https://example.com/elsewhere\nsha256=${s.sha256}\nvalidator=\"v1\"\n")
        val m = manager(s)
        m.download(s)!!.join()
        assertArrayEquals(content, installed().readBytes())
        assertNull(requests.single()["range"])
    }

    @Test
    fun aCompleteButCorruptPartIsDeletedSoTheRetryWorks() = run {
        val s = spec()
        File(tmp.root, "models").mkdirs()
        part().writeBytes(other) // same size, wrong content
        meta().writeText("url=$url\nsha256=${s.sha256}\nvalidator=\"v1\"\n")
        val m = manager(s)
        m.download(s)!!.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "damaged" in failed.reason)
        assertFalse(part().exists())
        m.download(s)!!.join()
        assertEquals(ModelState.Ready, m.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
    }

    @Test
    fun anArchiveThatCannotBeUnpackedIsDeleted() = run {
        val garbage = Random(3).nextBytes(5000)
        body = garbage
        val s = spec(id = "stt", bytes = garbage, kind = ModelKind.ARCHIVE)
        val m = manager(s)
        m.download(s)!!.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "unpack" in failed.reason)
        assertFalse(part("stt").exists())
    }

    @Test
    fun importIsVerified() = run {
        val s = spec()
        val m = manager(s)
        m.import(s) { ByteArrayInputStream(other) }
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "not the expected" in failed.reason)
        assertFalse(installed().exists())
        m.import(s) { ByteArrayInputStream(content) }
        assertEquals(ModelState.Ready, m.states.value[s.id])
    }

    @Test
    fun cancelStopsABlockedReadAndANewDownloadDoesNotShareTheFile() = run {
        val s = spec()
        slowAfter = 150_000
        val m = manager(s)
        val first = m.download(s)!!
        assertTrue(slowReached.await(10, TimeUnit.SECONDS))
        m.cancel(s)
        assertEquals(ModelState.Missing, m.states.value[s.id])
        // The blocked read ends because the connection was closed, not because the server let go.
        withTimeout(5_000) { first.join() }
        assertEquals(ModelState.Missing, m.states.value[s.id])
        slowAfter = Int.MAX_VALUE
        m.download(s)!!.join()
        assertEquals(ModelState.Ready, m.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
    }

    private class FakeBundle(private val files: Map<String, ByteArray>) : BundledAssets {
        val opens = AtomicInteger()
        override fun list(path: String): List<String> {
            val prefix = "$path/"
            return files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBefore('/') }.distinct()
        }

        override fun open(path: String): InputStream {
            opens.incrementAndGet()
            Thread.sleep(50)
            return ByteArrayInputStream(files.getValue(path))
        }
    }

    @Test
    fun bundledModelsUnpackOncePerAppVersion() = run {
        val s = ModelSpec("wake", R.string.models_wake_title, R.string.models_wake_purpose, url, ModelKind.ARCHIVE, "wake-model", 1, true, sha256 = "x", sizeBytes = 1, bundled = true)
        val bundle = FakeBundle(mapOf("models/wake-model/a.onnx" to byteArrayOf(1), "models/wake-model/b.txt" to byteArrayOf(2)))
        val m = manager(s, version = 5, bundle = bundle)
        val first = m.installBundled()
        val second = m.installBundled() // the activity was recreated while unpacking
        assertTrue(first === second)
        first!!.join()
        assertEquals(2, bundle.opens.get())
        assertEquals(ModelState.Ready, m.states.value[s.id])

        // Same version: nothing to do.
        val again = manager(s, version = 5, bundle = bundle)
        assertTrue(again.isReady(s))
        again.installBundled()!!.join()
        assertEquals(2, bundle.opens.get())

        // An app update unpacks again.
        val updated = manager(s, version = 6, bundle = bundle)
        assertFalse(updated.isReady(s))
        updated.installBundled()!!.join()
        assertEquals(4, bundle.opens.get())
        assertTrue(updated.isReady(s))
        assertEquals(listOf(2.toByte()), File(tmp.root, "models/wake-model/b.txt").readBytes().toList())
    }

    @Test
    fun contentRangeParsing() {
        assertEquals(Triple(5L, 9L, 10L), ModelManager.parseContentRange("bytes 5-9/10"))
        assertEquals(Triple(5L, 9L, -1L), ModelManager.parseContentRange("bytes 5-9/*"))
        assertNull(ModelManager.parseContentRange(null))
        assertNotNull(ModelManager.parseContentRange("bytes 0-0/1"))
    }

    /** A model file copied into place with adb (docs/TESTING.md), with no marker: checked once, then Ready and kept Ready. */
    @Test
    fun aFileCopiedIntoPlaceIsCheckedAndAccepted() = run {
        val s = spec()
        File(tmp.root, "models").mkdirs()
        installed().writeBytes(content)
        val m = manager(s)
        assertEquals(ModelState.Missing, m.states.value[s.id])
        m.adoptCopied()?.join()
        assertEquals(ModelState.Ready, m.states.value[s.id])
        // The marker is written, so the next start knows it at once without reading the file again.
        assertEquals(ModelState.Ready, manager(s).states.value[s.id])
        assertNull(manager(s).adoptCopied())
    }

    @Test
    fun aDifferentFileCopiedIntoPlaceIsNotUsed() = run {
        val s = spec()
        File(tmp.root, "models").mkdirs()
        installed().writeBytes(other)
        val m = manager(s)
        m.adoptCopied()?.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "not the expected" in failed.reason)
        assertFalse(m.isReady(s))
        // Of another size it is not even read.
        installed().writeBytes(other.copyOf(1000))
        val again = manager(s)
        again.adoptCopied()?.join()
        assertTrue(again.states.value[s.id] is ModelState.Failed)
    }

    /**
     * A model whose pin changed (the talker: Qwen's untrained file replaced by our fine-tune): the file the
     * app installed before, with its marker, is not used, and the Downloads row says it is the earlier version and how
     * to install the new one. "From file" then replaces it; a copy of the new file over it is accepted at start.
     */
    @Test
    fun aFileOfAnEarlierPinIsReportedAsTheEarlierVersionAndNotUsed() = run {
        val old = spec(bytes = other)
        val s = spec(url = dev.privateassistant.app.models.ModelCatalog.notHosted("llm-v1"))
        File(tmp.root, "models").mkdirs()
        installed().writeBytes(other)
        File(tmp.root, "models/.llm.ready").writeText("download:${old.sha256}")
        val m = manager(s)
        assertFalse(m.isReady(s))
        m.adoptCopied()?.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "earlier version" in failed.reason && "From file" in failed.reason)
        assertFalse(m.isReady(s))
        // Of another size too, and not read.
        installed().writeBytes(other.copyOf(1000))
        val again = manager(s)
        again.adoptCopied()?.join()
        assertTrue((again.states.value[s.id] as ModelState.Failed).reason.contains("earlier version"))
        again.import(s) { ByteArrayInputStream(content) }
        assertTrue(again.isReady(s))
        assertArrayEquals(content, installed().readBytes())
        assertTrue(manager(s).isReady(s))
        // The new file copied over the old one, old marker still there: checked and accepted.
        File(tmp.root, "models/.llm.ready").writeText("download:${old.sha256}")
        val copied = manager(s)
        copied.adoptCopied()?.join()
        assertTrue(copied.isReady(s))
    }

    /** Qwen's file and the fine-tune differ by 288 bytes: "609 MB, the expected file is 609 MB" would say nothing. */
    @Test
    fun sizesThatLookTheSameInMegabytesAreGivenInBytes() {
        val detail = ModelManager.sizeDetail(639_446_688L, 639_446_976L, text)
        assertTrue(detail, "639,446,688 bytes" in detail && "639,446,976 bytes" in detail)
        assertEquals("it is 609 MB, the expected file is 286 MB", ModelManager.sizeDetail(639_446_688L, 300_822_656L, text))
        assertEquals("it is 1000 bytes, the expected file is 300000 bytes", ModelManager.sizeDetail(1000L, 300_000L, text))
    }

    /**
     * Gemma 4 E2B is no longer in the catalog: a tablet that still holds its 2.6 GB file, its marker or a half-finished
     * download gets them deleted at start. The other models' files are left alone.
     */
    @Test
    fun theRetiredGemmaFilesAreDeletedAndNothingElse() = run {
        val s = spec(id = "command")
        val dir = File(tmp.root, "models").apply { mkdirs() }
        val retired = listOf("llm.litertlm", ".llm.ready", "llm.part", "llm.part.meta").map { File(dir, it).apply { writeText("x") } }
        installed("command").writeBytes(content)
        val m = manager(s)
        m.removeRetired()?.join()
        assertTrue(retired.none { it.exists() })
        assertTrue(installed("command").exists())
        // Nothing to do the next time.
        assertNull(manager(s).removeRetired())
    }

    /**
     * Lessac, the bundled voice until 27 November 2026, is no longer in the catalog or the APK: a tablet that unpacked
     * it has the whole folder (78 MB, with espeak-ng-data inside) deleted at start, with its marker.
     */
    @Test
    fun theRetiredLessacFolderIsDeletedWithEverythingInIt() = run {
        val s = spec(id = "command")
        val dir = File(tmp.root, "models").apply { mkdirs() }
        val lessac = File(dir, "vits-piper-en_US-lessac-medium")
        File(lessac, "espeak-ng-data/en_dict").apply { parentFile.mkdirs(); writeText("x") }
        File(lessac, "en_US-lessac-medium.onnx").writeText("x")
        val marker = File(dir, ".tts.ready").apply { writeText("bundled:42") }
        installed("command").writeBytes(content)
        manager(s).removeRetired()?.join()
        assertFalse(lessac.exists())
        assertFalse(marker.exists())
        assertTrue(installed("command").exists())
    }

    /**
     * Cori was a download before it became the bundled voice. A tablet that downloaded it keeps that copy (its marker
     * holds the same hash): it is Ready at once and not unpacked a second time from the APK.
     */
    @Test
    fun aDownloadedVoiceThatIsNowBundledIsNotUnpackedAgain() = run {
        val s = ModelSpec("tts-cori", R.string.models_tts_cori_title, R.string.models_tts_cori_purpose, url, ModelKind.ARCHIVE, "cori-voice", 1, false, sha256 = "abc", sizeBytes = 1, bundled = true)
        val dir = File(tmp.root, "models").apply { mkdirs() }
        File(dir, "cori-voice/cori.onnx").apply { parentFile.mkdirs(); writeText("downloaded") }
        File(dir, ".tts-cori.ready").writeText("download:abc")
        val bundle = FakeBundle(mapOf("models/cori-voice/cori.onnx" to byteArrayOf(1)))
        val m = manager(s, version = 7, bundle = bundle)
        assertTrue(m.isReady(s))
        m.installBundled()!!.join()
        assertEquals("downloaded", File(dir, "cori-voice/cori.onnx").readText())
        assertEquals("download:abc", File(dir, ".tts-cori.ready").readText())
    }

    /** A model that is not hosted anywhere yet (our own fine-tune) fails its download at once, saying how to install it. */
    @Test
    fun aModelThatIsNotHostedFailsItsDownloadCleanly() = run {
        val s = spec(url = dev.privateassistant.app.models.ModelCatalog.notHosted("command"))
        assertFalse(s.hosted)
        val m = manager(s)
        m.download(s)?.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "not available for download" in failed.reason && "From file" in failed.reason)
        assertTrue(requests.isEmpty())
        m.import(s) { ByteArrayInputStream(content) }
        assertEquals(ModelState.Ready, m.states.value[s.id])
    }

    /** The address a model starts at: `resolve/<commit>/<file>` on this test's "Hugging Face". */
    private val resolveUrl get() = "http://127.0.0.1:${server.localPort}/resolve/0123abcd/model.bin"

    /** Hugging Face's `resolve` hands the download to its file server under another name (us.aws.cdn.hf.co). */
    private fun redirectToFileServer() {
        val files = listen(InetAddress.getByName("localhost")).also { fileServer = it }
        redirects["/resolve/0123abcd/model.bin"] = "http://localhost:${files.localPort}/model.bin"
    }

    /**
     * A download from Hugging Face: `resolve` answers with a redirect to its file server. The file server's host is
     * checked before anything is asked of it (every hop is), the file comes from there, and it is checked against its
     * pinned SHA-256 and size before it is installed. The part's record holds the address the download started at, not
     * the file server's, whose signed address changes every time.
     */
    @Test
    fun aRedirectToTheFileServerIsCheckedFollowedAndVerified() = run {
        redirectToFileServer()
        val checked = java.util.Collections.synchronizedList(ArrayList<String?>())
        val s = spec(url = resolveUrl)
        val m = manager(s, allowHost = { checked += it; it == "127.0.0.1" || it == "localhost" })
        m.download(s)!!.join()
        assertEquals(ModelState.Ready, m.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
        assertEquals(listOf("127.0.0.1", "localhost"), checked.toList())
        assertEquals(listOf("127.0.0.1" to "/resolve/0123abcd/model.bin", "localhost" to "/model.bin"), requests.map { it["host"] to it["path"] })
        assertFalse(meta().exists())

        // An interrupted download resumes through the redirect, from the address it started at.
        File(tmp.root, "models/.llm.ready").delete()
        installed().delete()
        part().writeBytes(content.copyOf(100_000))
        meta().writeText("url=$resolveUrl\nsha256=${s.sha256}\nvalidator=\"v1\"\n")
        requests.clear()
        val again = manager(s, allowHost = { it == "127.0.0.1" || it == "localhost" })
        again.download(s)!!.join()
        assertEquals(ModelState.Ready, again.states.value[s.id])
        assertArrayEquals(content, installed().readBytes())
        assertEquals("bytes=100000-", requests.last()["range"])
        assertEquals("localhost", requests.last()["host"])
    }

    /** The file server sends a file that is not the pinned one: it is deleted and refused, and nothing is installed. */
    @Test
    fun aWrongFileFromTheFileServerIsRefusedByItsHash() = run {
        redirectToFileServer()
        val s = spec(bytes = other, url = resolveUrl) // the same size as what the server sends, another hash
        val m = manager(s, allowHost = { it == "127.0.0.1" || it == "localhost" })
        m.download(s)!!.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "damaged" in failed.reason)
        assertFalse(installed().exists())
        assertFalse(part().exists())
        assertFalse(meta().exists())
        assertFalse(m.isReady(s))
    }

    /** A redirect to a host that is not allowed is refused before anything is asked of that host. */
    @Test
    fun aRedirectToAHostThatIsNotAllowedIsRefused() = run {
        redirectToFileServer()
        val s = spec(url = resolveUrl)
        val m = manager(s) // 127.0.0.1 only
        m.download(s)!!.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "not allowed" in failed.reason && "localhost" in failed.reason)
        assertEquals(listOf("/resolve/0123abcd/model.bin"), requests.map { it["path"] })
        assertFalse(installed().exists())
    }

    /**
     * Until the repositories are public, Hugging Face answers 401 (private or gated), and 404 or 403 for a file that is
     * not there: the row says plainly that the model is not on Hugging Face yet, and the log gets the status only, never
     * the address. Another server's refusal keeps its own words.
     */
    @Test
    fun aRefusalFromHuggingFaceSaysTheModelIsNotThereYetAndLogsOnlyTheStatus() = run {
        for (code in listOf(401, 403, 404)) {
            refusals["/resolve/0123abcd/model.bin"] = code
            val s = spec(url = resolveUrl)
            val m = manager(s, huggingFace = { it == "127.0.0.1" })
            ShadowLog.clear()
            m.download(s)!!.join()
            val failed = m.states.value[s.id] as ModelState.Failed
            assertEquals("The model isn't available from Hugging Face yet. Try again later, or install the file with From file.", failed.reason)
            assertEquals(listOf("Hugging Face answered HTTP $code"), ShadowLog.getLogsForTag("ModelManager").map { it.msg })
            assertFalse(installed().exists())
            assertFalse(part().exists())
        }
        refusals["/resolve/0123abcd/model.bin"] = 401
        val s = spec(url = resolveUrl)
        val m = manager(s)
        m.download(s)!!.join()
        val failed = m.states.value[s.id] as ModelState.Failed
        assertTrue(failed.reason, "refused" in failed.reason && "401" in failed.reason)
        // The same file installed with From file works as before.
        m.import(s) { ByteArrayInputStream(content) }
        assertEquals(ModelState.Ready, m.states.value[s.id])
    }

    /**
     * Whisper's archives hold the full-precision graphs beside the int8 ones the app uses: only the files a model
     * names ([ModelSpec.keep]) are unpacked, so a 636 MB download takes 375 MB on the tablet, not twice that.
     */
    @Test
    fun anArchiveKeepsOnlyTheFilesTheModelNames() = run {
        val buffer = java.io.ByteArrayOutputStream()
        org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(
            org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream(buffer),
        ).use { tar ->
            fun dir(name: String) {
                tar.putArchiveEntry(org.apache.commons.compress.archivers.tar.TarArchiveEntry(name))
                tar.closeArchiveEntry()
            }
            fun file(name: String, bytes: ByteArray) {
                tar.putArchiveEntry(org.apache.commons.compress.archivers.tar.TarArchiveEntry(name).apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
            dir("asr/")
            file("asr/model.int8.onnx", byteArrayOf(1, 2))
            file("asr/model.onnx", ByteArray(1000))
            file("asr/tokens.txt", "a 0\n".toByteArray())
            dir("asr/test_wavs/")
            file("asr/test_wavs/0.wav", ByteArray(100))
        }
        val archive = buffer.toByteArray()
        val s = ModelSpec(
            "asr", R.string.models_stt_title, R.string.models_stt_purpose, url, ModelKind.ARCHIVE, "asr", 1, false,
            sha256 = sha(archive), sizeBytes = archive.size.toLong(), keep = listOf("model.int8.onnx", "tokens.txt"),
        )
        val m = manager(s)
        m.import(s) { ByteArrayInputStream(archive) }
        assertEquals(ModelState.Ready, m.states.value[s.id])
        val folder = File(tmp.root, "models/asr")
        assertEquals(setOf("model.int8.onnx", "tokens.txt"), folder.list()!!.toSet())
        assertArrayEquals(byteArrayOf(1, 2), File(folder, "model.int8.onnx").readBytes())
    }

    @Test
    fun stateWaitsAreBounded() = run {
        val s = spec()
        val m = manager(s)
        m.download(s)
        withTimeout(10_000) { m.states.first { it[s.id] == ModelState.Ready } }
    }
}
