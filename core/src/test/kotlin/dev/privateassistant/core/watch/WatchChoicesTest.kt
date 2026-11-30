package dev.privateassistant.core.watch

import dev.privateassistant.core.TvApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which ways to watch a title the detail sheet shows, from Watchmode's sources (written from the documented shape,
 * `src/test/resources/watchmode/`) and the household's TV apps: the chosen country only, one row per service and offer,
 * the TV's apps first, subscription and free before rent and buy.
 */
class WatchChoicesTest {
    private fun sources(name: String) = WatchmodeClient.parseSources(WatchmodeFixtures.read(name))

    private val swissTv = listOf(
        TvApp("com.netflix.ninja", "Netflix", 4),
        TvApp("com.disney.disneyplus", "Disney+", 3),
        TvApp("com.apple.atve.androidtv.appletv", "Apple TV", 2),
        TvApp("com.amazon.amazonvideo.livingroom", "Prime", 1),
    )

    @Test
    fun theBearInSwitzerland() {
        val options = WatchChoices.of(sources("sources-the-bear-ch.json"), "CH", swissTv)
        // On the TV: subscription first, then buy, by name; the Spanish row is not here.
        assertEquals(
            listOf(
                WatchOption(
                    "Disney+", Offer.SUB, appName = "Disney+", packageName = "com.disney.disneyplus",
                    tvLink = "https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001",
                    formats = listOf("4K", "HD"), seasons = 3, episodes = 28,
                ),
                WatchOption(
                    "Apple TV", Offer.BUY, appName = "Apple TV", packageName = "com.apple.atve.androidtv.appletv",
                    tvLink = "https://tv.apple.com/ch/show/the-bear/umc.cmc.0000000000000000000000001",
                    formats = listOf("HD"), seasons = 3, episodes = 28,
                ),
                WatchOption(
                    // Amazon's purchase opens in the household's Prime Video app, called by its own name.
                    "Prime Video", Offer.BUY, appName = "Prime", packageName = "com.amazon.amazonvideo.livingroom",
                    tvLink = "https://app.primevideo.com/detail?gti=amzn1.dv.gti.00000000-0000-4000-8000-0000000000aa",
                    formats = listOf("HD"), seasons = 2, episodes = 18,
                ),
            ),
            options.onTv,
        )
        // Not on the TV: a service the TV has not got, and one the file does not know, by Watchmode's name.
        assertEquals(listOf("Somewhere Else TV" to Offer.FREE, "Rakuten TV" to Offer.RENT), options.elsewhere.map { it.name to it.offer })
        assertTrue(options.elsewhere.all { it.tvLink == null && it.packageName == null })
    }

    @Test
    fun aFilmInSpain() {
        val tv = listOf(
            TvApp("com.netflix.ninja", "Netflix"),
            TvApp("es.plus.yomvi", "Movistar Plus+"),
            TvApp("com.rtve.androidtv", "RTVE Play"),
            TvApp("com.amazon.amazonvideo.livingroom", "Prime Video"),
        )
        val options = WatchChoices.of(sources("sources-film-es.json"), "ES", tv)
        assertEquals(
            listOf(
                // The tested link first among the subscriptions.
                Triple("Netflix", Offer.SUB, "https://www.netflix.com/title/80000001?source=30"),
                Triple("Movistar Plus+", Offer.SUB, "https://ver.movistarplus.es/ficha/una-pelicula/0000001/"),
                Triple("Prime Video", Offer.SUB, "https://app.primevideo.com/detail?gti=amzn1.dv.gti.00000000-0000-4000-8000-0000000000bb"),
                Triple("RTVE Play", Offer.FREE, "https://www.rtve.es/play/videos/una-pelicula/0000001/"),
                // No gti in the address: no link, the app itself is opened.
                Triple("Prime Video", Offer.RENT, null),
            ),
            options.onTv.map { Triple(it.name, it.offer, it.tvLink) },
        )
        assertEquals(listOf(true, false, false, false, false), options.onTv.map { it.verified })
        assertEquals(listOf("SkyShowtime"), options.elsewhere.map { it.name })
    }

    @Test
    fun otherCountriesRowsAreLeftOut() {
        val options = WatchChoices.of(sources("sources-the-bear-ch.json"), "ES", swissTv)
        assertEquals(listOf("Disney+"), options.onTv.map { it.name })
        assertEquals(listOf("HD"), options.onTv.single().formats)
        assertTrue(options.elsewhere.isEmpty())
    }

    @Test
    fun anotherBuildOfTheAppOrAHiddenOneCounts() {
        val tv = listOf(TvApp("com.disney.disneyplus.tv", "Disney Plus"), TvApp("com.hbo.hbonow", "HBO", hidden = true))
        val rows = listOf(
            WatchSource(372, "Disney+", Offer.SUB, "CH", "https://www.disneyplus.com/browse/entity-1", null, null, null),
            WatchSource(387, "HBO Max", Offer.SUB, "CH", "https://play.hbomax.com/movie/1", null, null, null),
        )
        val options = WatchChoices.of(rows, "CH", tv)
        assertEquals(listOf("com.disney.disneyplus.tv", "com.hbo.hbonow"), options.onTv.map { it.packageName })
        assertEquals(listOf("Disney Plus", "HBO"), options.onTv.map { it.appName })
    }

    @Test
    fun noAppsOnTheTvListsEverythingApart() {
        val options = WatchChoices.of(sources("sources-film-es.json"), "ES", emptyList())
        assertTrue(options.onTv.isEmpty())
        assertEquals(6, options.elsewhere.size)
        // Subscription and free before rent.
        assertEquals(Offer.RENT, options.elsewhere.last().offer)
    }
}
