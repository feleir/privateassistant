package dev.privateassistant.core.watch

import dev.privateassistant.core.TvAppCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `tv/watch-links.json` and the TV link made from each service's `web_url` (docs/TV.md, "What to watch"). The
 * addresses are written in the shapes the services use (30 November 2026), with made-up ids. Netflix's, Prime Video's
 * and Disney+'s links were opened on the household's box (`verified`, data only: the screen says "Play on TV" for all).
 */
class WatchLinksTest {
    private val links = WatchLinks.default

    private fun link(sourceId: Int, webUrl: String?): String? = links.tvLink(assertNotNull(links.service(sourceId, null), "source $sourceId"), webUrl)

    // ---- The file

    @Test
    fun theCountriesAreSwitzerlandFirstThenSpain() {
        assertEquals(listOf("CH", "ES"), links.countries)
    }

    @Test
    fun everyServiceIsComplete() {
        val ids = links.data.services.flatMap { it.sourceIds }
        assertEquals(ids.distinct(), ids, "a Watchmode source belongs to one service")
        for (s in links.data.services) {
            assertTrue(s.packages.isNotEmpty(), s.name)
            assertTrue(s.hosts.isNotEmpty(), s.name)
            assertEquals(s.link, s.rule.key, "${s.name}: a rule the code knows")
            assertTrue(s.note.isNotBlank(), s.name)
        }
    }

    @Test
    fun netflixPrimeVideoAndDisneyAreVerifiedOnTheBox() {
        // Netflix on 29 November, Prime Video and Disney+ on 30 November 2026 (the owner, with Play on TV).
        assertEquals(listOf("Netflix", "Prime Video", "Disney+"), links.data.services.filter { it.verified }.map { it.name })
    }

    @Test
    fun everyServicesAppIsInTheTvAppCatalog() {
        // The file names the catalog's TV package first, so "on the TV" means the same app, and a service whose app the
        // box has not reported yet can be tried (WatchChoices). None is a launcher.
        for (s in links.data.services) {
            val entry = assertNotNull(TvAppCatalog.byPackage(s.packages.first()), "${s.name}: ${s.packages.first()} is in TvAppCatalog")
            assertEquals(entry.packageName, s.packages.first(), s.name)
            assertTrue(!entry.launcher, s.name)
        }
        assertEquals("com.netflix.ninja", links.service(203, null)?.packages?.first())
    }

    @Test
    fun aServiceIsFoundByIdThenByName() {
        assertEquals("Prime Video", links.service(24, "Amazon")?.name)
        assertEquals("Disney+", links.service(123456, "disney +")?.name)
        assertNull(links.service(123456, "Somewhere Else TV"))
    }

    // ---- Netflix: verified (title page with source=30)

    @Test
    fun netflixTitleAndWatchAddressesBecomeTheTitleLink() {
        val expected = "https://www.netflix.com/title/80000001?source=30"
        for (web in listOf(
            "https://www.netflix.com/title/80000001",
            "https://www.netflix.com/es/title/80000001",
            "https://www.netflix.com/ch-en/title/80000001",
            "https://www.netflix.com/watch/80000001?trackId=12345",
            "http://netflix.com/title/80000001/",
            "https://www.netflix.com/title/80000001#episodes",
        )) assertEquals(expected, link(203, web), web)
    }

    @Test
    fun otherNetflixAddressesHaveNoLink() {
        for (web in listOf(
            "https://www.netflix.com/browse",
            "https://www.netflix.com/search?q=the+bear",
            "https://www.netflix.com/title/abc",
            "https://www.netflix.com.example.invalid/title/80000001",
            "https://example.invalid/www.netflix.com/title/80000001",
        )) assertNull(link(203, web), web)
    }

    // ---- Prime Video: the gti, as app.primevideo.com's detail link

    @Test
    fun primeVideoAddressesBecomeTheDetailLinkByGti() {
        val gti = "amzn1.dv.gti.00000000-0000-4000-8000-0000000000aa"
        val expected = "https://app.primevideo.com/detail?gti=$gti"
        for (web in listOf(
            "https://watch.amazon.de/detail?gti=$gti&ref_=atv_dp_share",
            "https://www.primevideo.com/detail/$gti/ref=atv_dp",
            "https://www.primevideo.com/-/es/detail/$gti",
            "https://app.primevideo.com/detail?gti=$gti",
            "https://watch.amazon.com/detail?gti=${gti.uppercase().replace("AMZN1.DV.GTI.", "amzn1.dv.gti.")}",
        )) assertEquals(expected, link(26, web), web)
        // Amazon's rent and buy go to the same app.
        assertEquals(expected, link(24, "https://watch.amazon.es/detail?gti=$gti"))
    }

    @Test
    fun aPrimeAddressWithoutAGtiHasNoLink() {
        assertNull(link(24, "https://www.amazon.es/gp/video/detail/B000000001"))
        assertNull(link(26, "https://www.primevideo.com/region/eu/storefront"))
    }

    // ---- Passed through

    @Test
    fun theOtherServicesPassTheirAddressThrough() {
        for ((id, web) in listOf(
            372 to "https://www.disneyplus.com/browse/entity-00000000-0000-4000-8000-000000000001",
            387 to "https://play.hbomax.com/movie/00000000-0000-4000-8000-000000000002",
            387 to "https://play.max.com/movie/00000000-0000-4000-8000-000000000002",
            371 to "https://tv.apple.com/ch/movie/a-film/umc.cmc.0000000000000000000000001",
            464 to "https://www.skyshowtime.com/es/stream/movies/una-pelicula/00000000-0000-4000-8000-0000000000cc",
            456 to "https://ver.movistarplus.es/ficha/una-pelicula/0000001/",
            653 to "https://www.rtve.es/play/videos/una-pelicula/0000001/",
            546 to "https://www.atresplayer.com/antena3/series/una-serie/",
            616 to "https://www.playsuisse.ch/watch/0000001",
        )) assertEquals(web, link(id, web), web)
    }

    @Test
    fun aPassedThroughAddressIsMadeHttpsWithoutItsFragment() {
        assertEquals("https://www.disneyplus.com/browse/entity-1", link(372, "http://www.DisneyPlus.com/browse/entity-1#top"))
    }

    @Test
    fun youTubeWatchAndShortAddressesBecomeTheWatchLink() {
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk", link(369, "https://www.youtube.com/watch?v=abcdefghijk&t=10"))
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk", link(369, "https://youtu.be/abcdefghijk"))
        assertNull(link(369, "https://www.youtube.com/results?search_query=x"))
    }

    // ---- Never sent

    @Test
    fun oddOrForeignAddressesAreNeverSent() {
        for (web in listOf(
            null,
            "",
            "Deeplinks available for paid plans only.",
            "TV links available for paid plans only.",
            "intent://www.disneyplus.com/browse#Intent;scheme=https;end",
            "javascript:alert(1)",
            "disneyplus://browse/entity-1",
            "https://user:secret@www.disneyplus.com/browse/entity-1",
            "https://www.disneyplus.com:8443/browse/entity-1",
            "https://www.disneyplus.com/browse/entity 1",
            "https://www.disneyplus.com.example.invalid/browse/entity-1",
            "https://www.disneyplus.com/" + "a".repeat(WatchLinks.MAX_LINK),
        )) assertNull(link(372, web), web.toString())
    }
}
