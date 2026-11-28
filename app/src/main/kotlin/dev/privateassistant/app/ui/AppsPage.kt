package dev.privateassistant.app.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import dev.privateassistant.app.R
import dev.privateassistant.app.data.LauncherApp
import dev.privateassistant.core.Text

/** Finding an app by typing part of its name. Pure, so it is unit-tested. */
object AppSearch {
    /** Lower case without accents, so "cafe" finds "Café". */
    fun normalise(text: String): String = Text.fold(text).trim()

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

/**
 * Android's own Settings, from the Apps page. On the tablet it is not among the launcher's apps, and this app's
 * Settings (behind its own lock) is not where Wi-Fi or Bluetooth live. Opening it from Apps goes through Android's
 * unlock like any other app ([Destination.OTHER_APP]); Android's Settings keeps its own PIN prompts.
 */
object TabletSettings {
    /** Its name on the Apps page and in Settings → Tablet & privacy. */
    @StringRes
    val LABEL: Int = R.string.appspage_tablet_settings

    /** What TalkBack says its button does. */
    @StringRes
    val DESCRIPTION: Int = R.string.appspage_tablet_settings_description

    /** Words someone may type looking for Android's Settings. */
    private val WORDS = listOf("tablet", "settings", "tabletsettings", "android", "androidsettings", "system", "wifi", "bluetooth")

    /** Whether a search should offer Tablet settings: three letters or more starting one of [WORDS]. */
    fun matches(query: String): Boolean {
        val q = AppSearch.normalise(query).filter { it.isLetterOrDigit() }
        return q.length >= 3 && WORDS.any { it.startsWith(q) }
    }

    /** Android's Settings, then the Settings app by name, then its network page: the first that opens is used. */
    fun intents(): List<Intent> = listOf(
        Intent(Settings.ACTION_SETTINGS),
        Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.Settings"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )

    /** Starts the first of [intents] that this tablet can open; false if none could be. */
    fun open(context: Context): Boolean = intents().any { intent ->
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}
