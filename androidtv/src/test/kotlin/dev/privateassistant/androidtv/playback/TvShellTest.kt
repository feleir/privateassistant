package dev.privateassistant.androidtv.playback

import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The debugging link has shell rights on the TV, so what it may send is fixed in code. These run the real dadb client
 * against [FakeAdbd]: the only service it ever opens is the allowlisted read, and each way the TV can answer becomes the
 * failure Settings explains.
 */
class TvShellTest {
    private val dir: File = Files.createTempDirectory("adbkey").toFile()
    private val keys = AdbKeyFiles(dir)

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun theAllowlistIsOneReadAndNothingElse() {
        assertEquals(setOf("dumpsys media_session"), TvReadCommand.ALLOWED)
        assertEquals(listOf("dumpsys media_session"), TvReadCommand.entries.map { it.shell })
    }

    @Test
    fun readsWhatIsPlayingThroughTheRealClientAndOpensNothingElse() {
        val sample = javaClass.getResource("/media_session/android11-prime-playing.txt")!!.readText()
        FakeAdbd(FakeAdbd.Mode.ALLOWED, output = sample).use { tv ->
            DadbTvShell("127.0.0.1", keys, handshakeTimeoutMs = 5_000, port = tv.port).use { shell ->
                val text = shell.read(TvReadCommand.MEDIA_SESSIONS)
                assertEquals(MediaPlayback.PLAYING, MediaSessions.parse(text).nowPlaying("com.amazon.amazonvideo.livingroom")?.playback)
                shell.read(TvReadCommand.MEDIA_SESSIONS)
            }
            assertEquals(listOf("shell,v2,raw:dumpsys media_session", "shell,v2,raw:dumpsys media_session"), tv.opened.toList())
        }
    }

    @Test
    fun aClosedPortMeansNetworkDebuggingIsOff() {
        val port = ServerSocket(0).use { it.localPort }
        DadbTvShell("127.0.0.1", keys, handshakeTimeoutMs = 2_000, port = port).use { shell ->
            val e = assertFailsWith<TvLinkException> { shell.read(TvReadCommand.MEDIA_SESSIONS) }
            assertEquals(TvLinkFailure.UNREACHABLE, e.failure)
        }
    }

    @Test
    fun aKeyTheTvIsStillAskingAboutWaits() {
        FakeAdbd(FakeAdbd.Mode.ASKING).use { tv ->
            DadbTvShell("127.0.0.1", keys, handshakeTimeoutMs = 400, port = tv.port).use { shell ->
                val e = assertFailsWith<TvLinkException> { shell.read(TvReadCommand.MEDIA_SESSIONS) }
                assertEquals(TvLinkFailure.NOT_ALLOWED_YET, e.failure)
            }
            assertTrue(tv.publicKeyOffered, "the tablet offers its key so the TV can ask")
            assertTrue(tv.opened.isEmpty())
        }
    }

    @Test
    fun aKeyTheTvTurnsDownIsRefused() {
        FakeAdbd(FakeAdbd.Mode.DENIES).use { tv ->
            DadbTvShell("127.0.0.1", keys, handshakeTimeoutMs = 5_000, port = tv.port).use { shell ->
                val e = assertFailsWith<TvLinkException> { shell.read(TvReadCommand.MEDIA_SESSIONS) }
                assertEquals(TvLinkFailure.REFUSED, e.failure)
            }
        }
    }

    @Test
    fun theKeyIsMadeOnceAndCanBeForgotten() {
        assertFalse(keys.exists)
        keys.loadOrCreate()
        val first = File(dir, "adbkey.pub").readText()
        keys.loadOrCreate()
        assertEquals(first, File(dir, "adbkey.pub").readText())
        keys.forget()
        assertFalse(keys.exists)
    }

    /**
     * A guard on the source itself: dadb is used in one file, and nothing there calls the client's other powers
     * (install, push, pull, root, port forwarding, raw streams, an interactive shell).
     */
    @Test
    fun onlyTheShellFileTouchesDadbAndItCallsNothingButShell() {
        val main = File("src/main/kotlin")
        val users = main.walkTopDown().filter { it.isFile && it.extension == "kt" && "import dadb" in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("TvShell.kt"), users)
        val source = main.walkTopDown().first { it.name == "TvShell.kt" }.readText()
        val forbidden = Regex("""\bdadb\s*\.\s*(install|installMultiple|uninstall|push|pull|openSync|execCmd|abbExec|root|unroot|tcpForward|openShell|open)\s*\(""")
        assertEquals(emptyList(), forbidden.findAll(source).map { it.value }.toList())
        assertEquals(1, Regex("""\bdadb\s*\.\s*shell\s*\(""").findAll(source).count())
    }
}
