package dev.privateassistant.app.routines

import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.core.Routine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable
private data class RoutineFile(val version: Int = 1, val routines: List<Routine> = emptyList())

/**
 * The household's routines as their own JSON file (`routines.json`), written atomically like the
 * settings. The built-ins are created only when no file exists yet, so routines the household
 * deleted or changed stay that way.
 */
class RoutineStore(private val file: File, private val seed: () -> List<Routine>) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    /** Why the routines were not loaded from the main file, or why the last save failed; null when all went well. */
    var problem: String? = null
        private set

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
            DurableFiles.write(file, json.encodeToString(RoutineFile.serializer(), RoutineFile(routines = list)).toByteArray(Charsets.UTF_8))
            problem = null
        } catch (e: IOException) {
            problem = "Routines could not be saved: ${e.message}"
        }
    }

    private fun parse(f: File): List<Routine>? = try {
        if (f.isFile) json.decodeFromString(RoutineFile.serializer(), f.readText(Charsets.UTF_8)).routines else null
    } catch (e: Exception) {
        null
    }

    private fun load(): List<Routine> {
        parse(file)?.let { return it }
        val backup = DurableFiles.backupOf(file)
        parse(backup)?.let {
            problem = "Routines restored from the backup."
            return it
        }
        if (file.exists()) {
            // Damaged and no backup: keep the damaged file for inspection rather than overwrite it with the built-ins.
            val corrupt = File(file.parentFile, file.name + ".corrupt")
            corrupt.delete()
            file.renameTo(corrupt)
            problem = "The routines file was damaged and has been kept as ${corrupt.name}; the built-in routines were created again."
        }
        return seed().also { save(it) }
    }
}
