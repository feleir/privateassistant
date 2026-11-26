package dev.privateassistant.app.ui

import dev.privateassistant.app.data.LauncherApp
import java.text.Normalizer

/** Finding an app by typing part of its name. Pure, so it is unit-tested. */
object AppSearch {
    private val marks = Regex("\\p{Mn}+")

    /** Lower case without accents, so "cafe" finds "Café". */
    fun normalise(text: String): String = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase().trim()

    /**
     * The apps whose name holds [query], best first: the name starts with it, then a word of the name does,
     * then it is anywhere in the name; alphabetical within each. Spaces don't matter ("you tube" finds YouTube).
     * An empty query gives every app, A to Z.
     */
    fun filter(apps: List<LauncherApp>, query: String): List<LauncherApp> {
        val q = normalise(query)
        val sorted = apps.sortedBy { normalise(it.label) }
        if (q.isEmpty()) return sorted
        val compact = q.replace(" ", "")
        fun rank(app: LauncherApp): Int? {
            val name = normalise(app.label)
            val whole = name.replace(" ", "")
            return when {
                whole.startsWith(compact) -> 0
                name.split(' ', '-', '.').any { it.startsWith(q) } -> 1
                whole.contains(compact) -> 2
                else -> null
            }
        }
        return sorted.mapNotNull { app -> rank(app)?.let { it to app } }.sortedBy { it.first }.map { it.second }
    }
}

/** What the Apps page shows: favourites on top and every app below, or, while searching, one list of matches. */
data class AppsLayout(val favourites: List<LauncherApp>, val all: List<LauncherApp>, val results: List<LauncherApp>?)

object AppsPage {
    fun layout(apps: List<LauncherApp>, favouriteKeys: List<String>, query: String): AppsLayout {
        if (query.isNotBlank()) return AppsLayout(emptyList(), emptyList(), AppSearch.filter(apps, query))
        val byKey = apps.associateBy { it.key }
        val favourites = Favourites.present(favouriteKeys, byKey.keys).mapNotNull { byKey[it] }
        return AppsLayout(favourites, AppSearch.filter(apps, ""), null)
    }

    /** As many columns as fit tiles of at least [minTileDp], never fewer than three nor more than [max]. */
    fun columns(widthDp: Float, minTileDp: Float, max: Int = Int.MAX_VALUE): Int = (widthDp / minTileDp).toInt().coerceIn(3, maxOf(3, max))
}
