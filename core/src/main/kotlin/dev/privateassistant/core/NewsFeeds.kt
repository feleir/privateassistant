package dev.privateassistant.core

/**
 * A publisher's own news feed, offered in Settings → Advanced → News feed. [language] is a BCP 47 tag ("en", "es-ES"):
 * the list is grouped by it, and a language pack can later offer its own first.
 */
data class NewsFeed(val name: String, val url: String, val language: String)

/**
 * The feeds the household can pick from, and the one place their addresses are kept. Each is the publisher's own
 * official RSS address, fetched once from a Mac on 28 November 2026 (no redirect, HTTP 200, UTF-8, parsed by
 * [NewsProvider] into headlines from that week). The app does not follow redirects ([AllowlistHttp]), so an address
 * here must answer directly. Left out: RTVE, whose feed (api2.rtve.es/rss/temas_noticias.xml) still answers but last
 * changed in June 2022.
 *
 * Whatever is picked is stored as its address in [HomeConfig.newsFeeds], as a typed address always was, so a stored
 * address that matches an entry shows as that entry and any other shows as a custom address. Its host is allowed
 * because the household chose it (AppGraph.allowedHosts).
 */
object NewsFeeds {
    val ALL: List<NewsFeed> = listOf(
        NewsFeed("BBC News", "https://feeds.bbci.co.uk/news/rss.xml", "en"),
        NewsFeed("The Guardian", "https://www.theguardian.com/world/rss", "en"),
        NewsFeed("NPR", "https://feeds.npr.org/1001/rss.xml", "en"),
        NewsFeed("Sky News", "https://feeds.skynews.com/feeds/rss/home.xml", "en"),
        NewsFeed("Al Jazeera English", "https://www.aljazeera.com/xml/rss/all.xml", "en"),
        NewsFeed("El País", "https://feeds.elpais.com/mrss-s/pages/ep/site/elpais.com/portada", "es-ES"),
        NewsFeed("El Mundo", "https://e00-elmundo.uecdn.es/elmundo/rss/portada.xml", "es-ES"),
        NewsFeed("20minutos", "https://www.20minutos.es/rss", "es-ES"),
    )

    /** BBC News, the feed a new tablet reads. */
    val DEFAULT: NewsFeed = ALL.first()

    /** [ALL] by language, in the order the languages first appear. */
    val byLanguage: Map<String, List<NewsFeed>> = ALL.groupBy { it.language }

    /** The entry a stored address is, or null for a custom address (or none). */
    fun byUrl(url: String?): NewsFeed? = url?.trim()?.takeIf { it.isNotEmpty() }?.let { u -> ALL.firstOrNull { it.url == u } }

    /** A typed address is accepted as it always was: https only, since nothing else is fetched. */
    fun isValidCustom(url: String): Boolean = url.startsWith("https://")
}
