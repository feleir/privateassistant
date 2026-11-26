package dev.privateassistant.app.ui

/**
 * The household's chosen apps, as an ordered list of "package/activity" keys.
 * Pure list logic, kept apart from the screen so it can be unit-tested.
 */
object Favourites {
    /** Enough for two rows of large tiles; more would turn it back into a full app drawer. */
    const val MAX = 10

    fun key(packageName: String, activity: String) = "$packageName/$activity"

    fun add(list: List<String>, key: String): List<String> =
        if (key in list || list.size >= MAX) list else list + key

    fun remove(list: List<String>, key: String): List<String> = list - key

    /** Press and hold, or a tap while editing: pins [key], or unpins it if it was pinned. Full lists stay as they are. */
    fun toggle(list: List<String>, key: String): List<String> = if (key in list) remove(list, key) else add(list, key)

    /** Moves [key] one place earlier ([by] = -1) or later ([by] = 1). */
    fun move(list: List<String>, key: String, by: Int): List<String> {
        val from = list.indexOf(key)
        val to = from + by
        if (from < 0 || to !in list.indices) return list
        return list.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Drops apps that have been uninstalled, keeping the order of the rest. */
    fun present(list: List<String>, installed: Set<String>): List<String> = list.filter { it in installed }
}
