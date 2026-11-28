package dev.privateassistant.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings → Advanced → News feed: a list of publishers' own feeds, plus a custom address. */
class NewsFeedsTest {
    @Test
    fun theDefaultIsStillBbcNews() {
        assertEquals("https://feeds.bbci.co.uk/news/rss.xml", NewsFeeds.DEFAULT.url)
        assertEquals(listOf(NewsFeeds.DEFAULT.url), HomeConfig().newsFeeds)
        assertEquals("BBC News", NewsFeeds.DEFAULT.name)
    }

    @Test
    fun aStoredAddressShowsAsItsEntryAndAnyOtherAsCustom() {
        assertEquals("El País", NewsFeeds.byUrl("https://feeds.elpais.com/mrss-s/pages/ep/site/elpais.com/portada")?.name)
        assertEquals("BBC News", NewsFeeds.byUrl(" https://feeds.bbci.co.uk/news/rss.xml ")?.name)
        assertNull(NewsFeeds.byUrl("https://example.org/feed.xml"))
        assertNull(NewsFeeds.byUrl(null))
        assertNull(NewsFeeds.byUrl(""))
    }

    @Test
    fun theListIsGroupedByLanguageAndEveryEntryIsHttps() {
        assertEquals(listOf("en", "es-ES"), NewsFeeds.byLanguage.keys.toList())
        assertTrue(NewsFeeds.byLanguage.getValue("en").any { it.name == "BBC News" })
        assertTrue(NewsFeeds.byLanguage.getValue("es-ES").any { it.name == "El País" })
        assertEquals(NewsFeeds.ALL.size, NewsFeeds.ALL.map { it.url }.toSet().size)
        for (feed in NewsFeeds.ALL) {
            assertTrue(feed.url.startsWith("https://"), feed.url)
            assertTrue(AllowlistHttp.hostOf(feed.url) != null, feed.url)
        }
    }

    @Test
    fun aCustomAddressIsCheckedAsBefore() {
        assertTrue(NewsFeeds.isValidCustom("https://example.org/feed.xml"))
        assertFalse(NewsFeeds.isValidCustom("http://example.org/feed.xml"))
        assertFalse(NewsFeeds.isValidCustom(""))
    }
}
