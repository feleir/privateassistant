package dev.privateassistant.app

import dev.privateassistant.app.llm.LiteRtCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** LiteRT-LM's weight cache kept in the no-backup folder, and old models' caches deleted (docs/MEMORY.md F4). */
class LiteRtCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The command tier's model as on the tablet: 300,822,656 bytes (a short stand-in here), modified at 1795814587 s. */
    private fun model(name: String = "command.litertlm", seconds: Long = 1_795_814_587L, bytes: Int = 16): File =
        tmp.newFile(name).apply {
            writeBytes(ByteArray(bytes))
            setLastModified(seconds * 1000 + 250)
        }

    @Test
    fun theCacheIsInTheNoBackupFolder() {
        val noBackup = File("/data/user/10/dev.privateassistant.app/no_backup")
        assertEquals(File(noBackup, "litert"), LiteRtCache.dir(noBackup))
    }

    /** The names LiteRT-LM gives its caches, as found on the tablet. */
    @Test
    fun aCacheIsKnownByItsModelsNameTimeAndSize() {
        val m = model()
        assertTrue(LiteRtCache.isFor("command.litertlm_1795814587_16.xnnpack_cache", m))
        assertFalse(LiteRtCache.isFor("command.litertlm_1795814586_16.xnnpack_cache", m))
        assertFalse(LiteRtCache.isFor("command.litertlm_1795814587_17.xnnpack_cache", m))
        assertTrue(LiteRtCache.isCache("llm.litertlm_1795551720_2588147712_mldrift_program_cache.bin"))
        assertFalse(LiteRtCache.isCache("command.litertlm"))
    }

    /** A replaced model (same name and size, another time: v3 and v4 have the same size) leaves its cache behind: deleted. */
    @Test
    fun theCachesOfReplacedModelsAreStale() {
        val m = model()
        val names = listOf(
            "command.litertlm_1795814587_16.xnnpack_cache",
            "command.litertlm_1795714872_16.xnnpack_cache",
            "fg-v2.litertlm_1795672468_284117632.xnnpack_cache",
            "settings.json",
        )
        assertEquals(names.subList(1, 3), LiteRtCache.stale(names, listOf(m)))
    }

    /** When no cache is the current model's, the naming is not the one measured: nothing is deleted. */
    @Test
    fun nothingIsStaleWhenTheCurrentCacheIsNotRecognised() {
        val m = model()
        assertEquals(emptyList<String>(), LiteRtCache.stale(listOf("command.litertlm.cache-v2", "fg-v2.litertlm_1_2.xnnpack_cache"), listOf(m)))
    }

    @Test
    fun deletingKeepsTheCurrentCacheAndOtherFiles() {
        val m = model()
        val dir = tmp.newFolder("litert")
        val current = File(dir, "command.litertlm_1795814587_16.xnnpack_cache").apply { writeText("x") }
        val old = File(dir, "command.litertlm_1795714872_16.xnnpack_cache").apply { writeText("x") }
        val other = File(dir, "notes.txt").apply { writeText("x") }
        LiteRtCache.deleteStale(dir, listOf(m))
        assertTrue(current.exists())
        assertFalse(old.exists())
        assertTrue(other.exists())
    }

    /** The old place, the cache folder: every LiteRT-LM cache there goes, nothing else. */
    @Test
    fun theOldCachesInTheCacheFolderAreAllDeleted() {
        val cache = tmp.newFolder("cache")
        val a = File(cache, "command.litertlm_1795814587_300822656.xnnpack_cache").apply { writeText("x") }
        val b = File(cache, "llm.litertlm_1795551720_2588147712_mldrift_weight_cache.bin").apply { writeText("x") }
        val wake = File(cache, "wake").apply { mkdirs() }
        LiteRtCache.deleteAll(cache)
        assertFalse(a.exists())
        assertFalse(b.exists())
        assertTrue(wake.exists())
    }
}
