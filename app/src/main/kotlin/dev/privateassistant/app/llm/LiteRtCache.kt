package dev.privateassistant.app.llm

import java.io.File

/**
 * LiteRT-LM's own cache files (docs/MEMORY.md F4): the XNNPACK weight cache it writes beside a model on its first load
 * (273 MB for FunctionGemma, `<model>_<mtime seconds>_<bytes>.xnnpack_cache`) and the GPU's `_mldrift_` caches. They
 * live in the no-backup folder, which Android never clears to free space as it does the cache folder: a cleared cache
 * means a rebuild at the next load, about 1 GB at its peak instead of 0.7 GB. Being kept, the files of a model that
 * has since been replaced are deleted here instead.
 */
internal object LiteRtCache {
    /** The folder for the command tier's caches, under the app's no-backup folder. */
    fun dir(noBackupFilesDir: File): File = File(noBackupFilesDir, "litert")

    fun isCache(name: String): Boolean = name.endsWith(".xnnpack_cache") || name.contains("_mldrift_")

    /** Whether [name] is a cache LiteRT-LM made for exactly this [model] file (its name, time and size). */
    fun isFor(name: String, model: File): Boolean =
        name.startsWith("${model.name}_${model.lastModified() / 1000}_${model.length()}")

    /**
     * The caches among [names] that belong to no model in [current]. Nothing when none of them is a current model's:
     * then the naming is not what was measured, and the cache in use must not be taken for an old one.
     */
    fun stale(names: List<String>, current: List<File>): List<String> {
        val caches = names.filter(::isCache)
        val mine = caches.filter { n -> current.any { isFor(n, it) } }
        if (mine.isEmpty()) return emptyList()
        return caches - mine.toSet()
    }

    /** Deletes [dir]'s caches of models other than [current] (see [stale]). */
    fun deleteStale(dir: File, current: List<File>) {
        val names = dir.list()?.toList() ?: return
        stale(names, current).forEach { File(dir, it).delete() }
    }

    /** Deletes every LiteRT-LM cache in [dir]: the cache folder, where they were kept before. */
    fun deleteAll(dir: File) {
        dir.listFiles { f -> f.isFile && isCache(f.name) }?.forEach { it.delete() }
    }
}
