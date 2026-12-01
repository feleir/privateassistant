package dev.privateassistant.lights.casambi

import dev.privateassistant.casambi.CasambiStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

@Serializable
data class CachedGroup(
    val id: Int,
    val name: String,
    val unitIds: List<Int> = emptyList(),
    val isOn: Boolean = false,
    /** Average dimmer level of lit units in 0..255. */
    val level: Int = 0,
    val supportsDimmer: Boolean = true,
)

@Serializable
data class CachedUnit(
    val id: Int,
    val name: String,
    val address: String = "",
    val groupId: Int? = null,
    val isOn: Boolean = false,
    /** Brightness in 0..255. */
    val level: Int = 0,
    val colorTempK: Int? = null,
    val minColorTempK: Int? = null,
    val maxColorTempK: Int? = null,
    val supportsDimmer: Boolean = false,
    val supportsColorTemp: Boolean = false,
    val online: Boolean = false,
)

@Serializable
data class CachedScene(
    val id: Int,
    val name: String,
)

/**
 * Persisted snapshot of the configured Casambi network, last known light/group states,
 * and user-pinned widget items so the widget and Android Device Controls render immediately
 * even while BLE is disconnected.
 */
@Serializable
data class LightsSnapshot(
    val networkAddress: String? = null,
    val networkName: String? = null,
    /** Address of the most recently reachable Casambi node, tried directly before scanning on reconnect. */
    val lastGatewayAddress: String? = null,
    val groups: List<CachedGroup> = emptyList(),
    val units: List<CachedUnit> = emptyList(),
    val scenes: List<CachedScene> = emptyList(),
    /** Pinned widget item IDs in display order (`group:<id>`, `scene:<id>`, `unit:<id>`). */
    val pinnedIds: List<String> = emptyList(),
    /** Quick Settings tile slot index (0..7) -> item ID (`group:<id>`, `unit:<id>`, `scene:<id>`). */
    val quickTileIds: Map<Int, String> = emptyMap(),
    /** Optional custom icon key per Quick Settings tile slot (0..7); auto-matched by name when absent. */
    val quickTileIcons: Map<Int, String> = emptyMap(),
) {
    val isConfigured: Boolean get() = !networkAddress.isNullOrBlank()
}

/**
 * Private atomic file storage for Casambi keys/network cache ([CasambiStore]) and the lightweight
 * [LightsSnapshot] used by the widget, Device Controls, and UI.
 */
class LightsStore(rootDir: File) : CasambiStore {
    private val casambiDir = File(rootDir, "casambi").apply { mkdirs() }
    private val snapshotFile = File(rootDir, "snapshot.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun keyFile(key: String): File =
        File(casambiDir, key.replace(Regex("[^A-Za-z0-9._-]"), "_"))

    @Synchronized
    override fun get(key: String): String? {
        val f = keyFile(key)
        if (f.isFile) return f.readText(Charsets.UTF_8)
        return DurableFiles.backupOf(f).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    }

    @Synchronized
    override fun put(key: String, value: String) {
        DurableFiles.write(keyFile(key), value.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    override fun remove(key: String) {
        val f = keyFile(key)
        f.delete()
        DurableFiles.backupOf(f).delete()
    }

    @Synchronized
    fun loadSnapshot(): LightsSnapshot {
        val candidates = listOf(snapshotFile, DurableFiles.backupOf(snapshotFile))
        for (file in candidates) {
            if (!file.isFile) continue
            val parsed = runCatching {
                json.decodeFromString(LightsSnapshot.serializer(), file.readText(Charsets.UTF_8))
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return LightsSnapshot()
    }

    @Synchronized
    fun saveSnapshot(snapshot: LightsSnapshot) {
        val encoded = json.encodeToString(LightsSnapshot.serializer(), snapshot)
        DurableFiles.write(snapshotFile, encoded.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun clearSnapshot() {
        snapshotFile.delete()
        DurableFiles.backupOf(snapshotFile).delete()
    }
}

/** Crash-safe atomic file writer: write temp file, fsync, backup previous file, atomic rename. */
internal object DurableFiles {
    fun backupOf(file: File): File = File(file.parentFile, "${file.name}.bak")

    fun write(file: File, bytes: ByteArray, keepBackup: Boolean = true) {
        val dir = file.absoluteFile.parentFile ?: throw IOException("No parent directory")
        dir.mkdirs()
        val tmp = File(dir, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (tmp.length() != bytes.size.toLong()) throw IOException("Short write")
        if (keepBackup && file.isFile) {
            Files.move(file.toPath(), backupOf(file).toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            // Fallback when filesystem does not support ATOMIC_MOVE across the same directory.
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        if (!file.isFile || file.length() != bytes.size.toLong()) throw IOException("File replacement failed")
        runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }
}
