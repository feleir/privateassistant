package dev.privateassistant.app.routines

import android.util.Log
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.core.BuiltInRoutines
import dev.privateassistant.core.Routine
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** [version] missing means 1, the first format. */
@Serializable
private data class RoutineFile(val version: Int = 1, val routines: List<Routine> = emptyList())

/**
 * The household's routines as their own JSON file (`routines.json`), written atomically like the
 * settings. The built-ins are created only when no file exists yet, so routines the household
 * deleted or changed stay that way.
 *
 * Versions: 1 had Goodnight as "all lights off, TV off". 2 brought Do Not Disturb, fades from the
 * current level and "except"; loading a version 1 file replaces a Goodnight or Good morning that is
 * still exactly as version 1 made it ([BuiltInRoutines.upgradeV1]) and writes the file back as 2,
 * so the upgrade happens once and never overwrites the household's own edits.
 *
 * A save that fails shows a fixed sentence ([Say.SavedRoutines.notSaved]) and is logged at WARN ([warn], tag `Routines`)
 * by the exception's type only, as the settings are: its message can name the file's path.
 *
 * @param warn where that line goes; Android's log, or a list in tests.
 */
class RoutineStore(
    private val file: File,
    private val warn: (String) -> Unit = { Log.w(TAG, it) },
    private val seed: () -> List<Routine>,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    // One of the Say.SavedRoutines sentences, said in the household's language when read.
    private var why: (() -> String)? = null

    /**
     * Why the routines were not loaded from the main file, or why the last save failed, shown on the Routines page;
     * null when all went well. A [Say.SavedRoutines] sentence.
     */
    val problem: String? get() = why?.invoke()

    private val _routines = MutableStateFlow(load())
    val routines: StateFlow<List<Routine>> = _routines.asStateFlow()
    val value: List<Routine> get() = _routines.value

    @Synchronized
    fun update(transform: (List<Routine>) -> List<Routine>) {
        val next = transform(_routines.value)
        if (next == _routines.value) return
        _routines.value = next
        save(next)
    }

    fun put(routine: Routine) = update { list -> if (list.any { it.id == routine.id }) list.map { if (it.id == routine.id) routine else it } else list + routine }
    fun remove(id: String) = update { list -> list.filterNot { it.id == id } }

    private fun save(list: List<Routine>) {
        try {
            DurableFiles.write(file, json.encodeToString(RoutineFile.serializer(), RoutineFile(VERSION, list)).toByteArray(Charsets.UTF_8))
            why = null
        } catch (e: IOException) {
            why = { Say.SavedRoutines.notSaved() }
            warn("Routines could not be saved (${e.javaClass.name})")
        }
    }

    private fun parse(f: File): RoutineFile? = try {
        if (f.isFile) json.decodeFromString(RoutineFile.serializer(), f.readText(Charsets.UTF_8)) else null
    } catch (e: Exception) {
        null
    }

    /** An older file's routines brought up to [VERSION] and written back; a current one as it is. */
    private fun current(loaded: RoutineFile): List<Routine> {
        if (loaded.version >= VERSION) return loaded.routines
        return loaded.routines.map(BuiltInRoutines::upgradeV1).also { save(it) }
    }

    private fun load(): List<Routine> {
        parse(file)?.let { return current(it) }
        val backup = DurableFiles.backupOf(file)
        parse(backup)?.let {
            val list = current(it)
            why = { Say.SavedRoutines.restored() }
            return list
        }
        if (file.exists()) {
            // Damaged and no backup: keep the damaged file for inspection rather than overwrite it with the built-ins.
            val corrupt = File(file.parentFile, file.name + ".corrupt")
            corrupt.delete()
            file.renameTo(corrupt)
            why = { Say.SavedRoutines.kept(corrupt.name) }
        }
        return seed().also { save(it) }
    }

    companion object {
        /** The format this build writes. */
        const val VERSION = 2

        private const val TAG = "Routines"
    }
}
