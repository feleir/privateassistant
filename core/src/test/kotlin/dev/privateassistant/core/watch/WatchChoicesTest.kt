package dev.privateassistant.core.watch

import dev.privateassistant.core.TvApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Which ways to watch a title the detail sheet shows, from Watchmode's sources (written from the documented shape,
 * `src/test/resources/watchmode/`) and the household's TV apps: the chosen country only, one row per service and offer,
 * the TV's apps first, then the catalog's apps the box has not reported (to try), then services with no TV app;
 * subscription and free before rent and buy.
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
                    tvLink = "https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001", verified = true,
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
                    tvLink = "https://app.primevideo.com/detail?gti=amzn1.dv.gti.00000000-0000-4000-8000-0000000000aa", verified = true,
                    formats = listOf("HD"), seasons = 2, episodes = 18,
                ),
            ),
            options.onTv,
        )
        assertTrue(options.onTv.all { it.onTv && !it.canTry })
        // Rakuten TV's app is in the catalog but the box has not reported it: to try, with the catalog's package and name.
        assertEquals(
            listOf(
                WatchOption(
                    "Rakuten TV", Offer.RENT, appName = "Rakuten TV", packageName = "tv.wuaki.apptv",
                    tvLink = "https://www.rakuten.tv/ch/tv_shows/the-bear", formats = listOf("SD"), seasons = 1, episodes = 8,
                    reach = WatchOption.Reach.TRY, packages = listOf("tv.wuaki.apptv", "tv.wuaki"),
                ),
            ),
            options.toTry,
        )
        assertTrue(options.toTry.single().canTry)
        // A service the file does not know, by Watchmode's name: no app, no link, no button.
        assertEquals(listOf("Somewhere Else TV" to Offer.FREE), options.elsewhere.map { it.name to it.offer })
        assertTrue(options.elsewhere.all { it.tvLink == null && it.packageName == null && it.reach == WatchOption.Reach.NONE && it.packages.isEmpty() })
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
                // By offer, then by name: a link tried on the box no longer goes first.
                Triple("Movistar Plus+", Offer.SUB, "https://ver.movistarplus.es/ficha/una-pelicula/0000001/"),
                Triple("Netflix", Offer.SUB, "https://www.netflix.com/title/80000001?source=30"),
                Triple("Prime Video", Offer.SUB, "https://app.primevideo.com/detail?gti=amzn1.dv.gti.00000000-0000-4000-8000-0000000000bb"),
                Triple("RTVE Play", Offer.FREE, "https://www.rtve.es/play/videos/una-pelicula/0000001/"),
                // No gti in the address: no link, the app itself is opened.
                Triple("Prime Video", Offer.RENT, null),
            ),
            options.onTv.map { Triple(it.name, it.offer, it.tvLink) },
        )
        // Kept as data: Netflix and Prime Video were opened on the box.
        assertEquals(listOf(false, true, true, false, true), options.onTv.map { it.verified })
        // SkyShowtime's app is in the catalog: to try.
        assertEquals(listOf("SkyShowtime"), options.toTry.map { it.name })
        assertEquals("com.skyshowtime.skyshowtime.google", options.toTry.single().packageName)
        assertTrue(options.elsewhere.isEmpty())
    }

    @Test
    fun otherCountriesRowsAreLeftOut() {
        val options = WatchChoices.of(sources("sources-the-bear-ch.json"), "ES", swissTv)
        assertEquals(listOf("Disney+"), options.onTv.map { it.name })
        assertEquals(listOf("HD"), options.onTv.single().formats)
        assertTrue(options.elsewhere.isEmpty() && options.toTry.isEmpty())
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
    fun noAppsReportedYetEveryCatalogAppIsToTry() {
        // Disney+ installed but not opened since the tablet was paired was "not on your TV"; now the catalog's apps can be tried.
        val options = WatchChoices.of(sources("sources-film-es.json"), "ES", emptyList())
        assertTrue(options.onTv.isEmpty())
        assertTrue(options.elsewhere.isEmpty())
        assertEquals(6, options.toTry.size)
        assertTrue(options.toTry.all { it.canTry && it.packageName != null && it.packages.isNotEmpty() })
        assertEquals(listOf("Movistar Plus+", "Netflix", "Prime Video", "SkyShowtime", "RTVE Play", "Prime Video"), options.toTry.map { it.appName })
        // Subscription and free before rent.
        assertEquals(Offer.RENT, options.toTry.last().offer)
    }

    @Test
    fun aServiceWhoseAppTheCatalogDoesNotKnowIsListedApart() {
        val links = WatchLinks.parse(
            """{"countries": ["CH"], "services": [
                {"name": "Some Service", "sourceIds": [5001], "packages": ["com.example.someservice"], "link": "passthrough", "hosts": ["www.someservice.example"], "note": "test"}
            ]}""",
        )
        val rows = listOf(WatchSource(5001, "Some Service", Offer.SUB, "CH", "https://www.someservice.example/title/1", null, null, null))
        val options = WatchChoices.of(rows, "CH", emptyList(), links)
        assertEquals(listOf("Some Service"), options.elsewhere.map { it.name })
        assertEquals(null, options.elsewhere.single().tvLink)
        // Once the box has reported the package, it is on the TV.
        val reported = WatchChoices.of(rows, "CH", listOf(TvApp("com.example.someservice", "Some")), links)
        assertEquals("https://www.someservice.example/title/1", reported.onTv.single().tvLink)
    }

    @Test
    fun theAppIsRecognisedWhenTheBoxReportsIt() {
        val options = WatchChoices.of(sources("sources-the-bear-ch.json"), "CH", emptyList())
        val disney = options.toTry.first { it.name == "Disney+" }
        assertTrue(WatchChoices.isApp(disney, "com.disney.disneyplus"))
        assertTrue(WatchChoices.isApp(disney, "com.disney.disneyplus.tv"), "another build of it")
        assertFalse(WatchChoices.isApp(disney, "com.netflix.ninja"))
        assertFalse(WatchChoices.isApp(disney, "com.spocky.projengmenu"))
        assertFalse(WatchChoices.isApp(disney, null))
        val rakuten = options.toTry.first { it.name == "Rakuten TV" }
        assertTrue(WatchChoices.isApp(rakuten, "tv.wuaki"), "the app's other package")
    }

    // ---- Top picks

    private fun top(): WatchTop = WatchTop(
        popular = WatchmodeClient.parsePopular(WatchmodeFixtures.read("list-titles-popular-ch.json")),
        released = WatchmodeClient.parseReleases(WatchmodeFixtures.read("releases.json")),
        updatedAt = 1,
    )

    @Test
    fun popularIsShownAsListed() {
        val picks = WatchPicks.popular(top())
        assertEquals(WatchPicks.POPULAR_SHOWN, picks.size)
        assertEquals("Glass House", picks.first().title.name)
        assertTrue(picks.all { it.service == null && !it.onTv })
    }

    @Test
    fun newReleasesOnTheHouseholdsAppsComeFirstAndOnlyServicesATvCanHave() {
        val picks = WatchPicks.released(top(), listOf(TvApp("com.disney.disneyplus", "Disney+")))
        // Disney+'s first (on the TV), then the newest; the US-only service is left out, and so is a title already popular.
        assertEquals(
            listOf("The Lantern Keepers" to "Disney+", "North Ridge" to "Netflix", "Small Hours" to "Apple TV", "Paper Moons" to "Prime Video"),
            picks.map { it.title.name to it.service },
        )
        assertEquals(listOf(true, false, false, false), picks.map { it.onTv })
        assertEquals(2, picks.first { it.title.name == "North Ridge" }.season)
        assertFalse(picks.any { it.service == "Hulu" })
        assertFalse(picks.any { it.title.name == "Glass House" })
        // Without any TV app the order is simply the newest first.
        assertEquals("North Ridge", WatchPicks.released(top(), emptyList()).first().title.name)
    }
}
