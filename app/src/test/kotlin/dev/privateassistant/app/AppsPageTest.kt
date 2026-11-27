package dev.privateassistant.app

import dev.privateassistant.app.data.LauncherApp
import dev.privateassistant.app.ui.AppSearch
import dev.privateassistant.app.ui.AppsPage
import dev.privateassistant.app.ui.Favourites
import dev.privateassistant.app.ui.TabletSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-page Apps screen: favourites on top, every app below, and a search that narrows both. */
class AppsPageTest {
    private fun app(label: String) = LauncherApp(label, "com.example." + label.lowercase().filter { it.isLetterOrDigit() }, "Main")
    private val apps = listOf("Calendar", "Camera", "Chrome", "Clock", "Google Maps", "Netflix", "Play Store", "Spotify", "YouTube", "Café Menu").map(::app)
    private fun labels(list: List<LauncherApp>) = list.map { it.label }

    @Test
    fun searchMatchesTheStartOfTheNameFirstThenTheStartOfAWordThenAnywhere() {
        assertEquals(listOf("Café Menu", "Calendar", "Camera"), labels(AppSearch.filter(apps, "ca")))
        // "Maps" is the second word of "Google Maps".
        assertEquals(listOf("Google Maps"), labels(AppSearch.filter(apps, "maps")))
        assertEquals(listOf("Play Store"), labels(AppSearch.filter(apps, "store")))
        // The name's start, then a word's start, then anywhere in the name.
        assertEquals(listOf("Spotify", "Play Store", "Google Maps"), labels(AppSearch.filter(apps, "s")))
        assertEquals("YouTube", labels(AppSearch.filter(apps, "tube")).single())
    }

    @Test
    fun searchIgnoresCaseAccentsAndSpaces() {
        assertEquals(listOf("Café Menu"), labels(AppSearch.filter(apps, "CAFE")))
        assertEquals(listOf("Café Menu"), labels(AppSearch.filter(apps, "  café  ")))
        assertEquals(listOf("YouTube"), labels(AppSearch.filter(apps, "you tube")))
        assertTrue(AppSearch.filter(apps, "zzz").isEmpty())
        // Nothing typed: every app, alphabetically.
        assertEquals(apps.sortedBy { it.label.lowercase() }, AppSearch.filter(apps, " "))
    }

    @Test
    fun theLayoutPutsFavouritesFirstInTheirOrderAndEveryAppBelow() {
        val favourites = listOf(apps[5], apps[8]).map { it.key } + "com.gone/Main"
        val layout = AppsPage.layout(apps, favourites, query = "")
        // Uninstalled favourites drop out; the household's order is kept.
        assertEquals(listOf("Netflix", "YouTube"), labels(layout.favourites))
        // All apps is everything, A to Z, favourites included (it is the full drawer).
        assertEquals(apps.sortedBy { it.label.lowercase() }, layout.all)
        assertNull(layout.results)
    }

    @Test
    fun searchingShowsOneListOfMatches() {
        val layout = AppsPage.layout(apps, listOf(apps[5].key), query = "net")
        assertEquals(listOf("Netflix"), labels(layout.results!!))
        assertTrue(layout.favourites.isEmpty())
        assertTrue(layout.all.isEmpty())
    }

    @Test
    fun columnsFitTheWidthWithoutGoingBelowAComfortableTile() {
        assertEquals(7, AppsPage.columns(widthDp = 1100f, minTileDp = 152f))
        assertEquals("never fewer than three", 3, AppsPage.columns(widthDp = 400f, minTileDp = 152f))
        assertEquals(5, AppsPage.columns(widthDp = 1100f, minTileDp = 200f, max = 5))
    }

    @Test
    fun pressAndHoldPinsAndUnpins() {
        val one = Favourites.toggle(emptyList(), "a/A")
        assertEquals(listOf("a/A"), one)
        assertEquals(emptyList<String>(), Favourites.toggle(one, "a/A"))
        // Full: pinning one more does nothing, unpinning still works.
        val full = (1..Favourites.MAX).map { "p$it/A" }
        assertEquals(full, Favourites.toggle(full, "x/A"))
        assertEquals(full - "p3/A", Favourites.toggle(full, "p3/A"))
    }

    /** Android's own Settings is not a launcher app on the tablet; searching for it still finds "Tablet settings". */
    @Test
    fun searchingForSettingsFindsTheTabletsSettings() {
        for (q in listOf("settings", "Sett", "tablet", "tablet settings", "android", "wifi", "Wi-Fi", "bluetooth", "system")) {
            assertTrue(q, TabletSettings.matches(q))
        }
        for (q in listOf("", " ", "net", "spotify", "zzz", "s")) {
            assertFalse(q, TabletSettings.matches(q))
        }
    }
}
