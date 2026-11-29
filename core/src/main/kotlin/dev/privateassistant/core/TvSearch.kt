package dev.privateassistant.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

/**
 * "Search on the TV" (docs/TV.md): how a search reaches the TV, over the remote protocol only. The TV box's own installed
 * apps and its own search are the source of truth; nothing is looked up on the internet by the tablet, and no developer
 * tool on the TV is used.
 *
 * Per app, the behaviour is data (`core/src/main/resources/tv/search.json`), so a probe on the household's TV can fill it
 * in without a code change: an app link that opens the app's search with the words, whether that link is known to work,
 * and what the SEARCH key does with the app in front.
 */
object TvSearch {
    /** Words longer than this are cut: a search box is not a place for a paragraph. */
    const val MAX_QUERY_CHARS = 100

    /** Where the words go in a [AppWay.link]. */
    const val QUERY = "{query}"

    /** What is known of an app's search link. Only [usable] ones are sent. */
    @Serializable
    enum class LinkStatus(val usable: Boolean) {
        /** Probed on the household's TV: it opened the app's results. */
        @SerialName("verified") VERIFIED(true),

        /** The service documents the address; used, not yet probed on the TV. */
        @SerialName("documented") DOCUMENTED(true),

        /** From a manifest or a forum: not used until a probe marks it verified. */
        @SerialName("unverified") UNVERIFIED(false),

        /** Probed: it did not search. */
        @SerialName("fails") FAILS(false),

        /** No link known. */
        @SerialName("none") NONE(false),
    }

    /** What the SEARCH key does with the app in front. */
    @Serializable
    enum class SearchKey {
        /** It opens the app's own search box. */
        @SerialName("app") APP,

        /** It opens the TV's own search: opening the app first gains nothing. */
        @SerialName("global") GLOBAL,

        /** Not probed yet. */
        @SerialName("unknown") UNKNOWN,
    }

    /** One row of the table. [source] says where the link comes from; [checked] is the date of the probe on the TV. */
    @Serializable
    data class AppWay(
        @SerialName("package") val packageName: String,
        val name: String,
        val link: String? = null,
        @SerialName("link_status") val linkStatus: LinkStatus = LinkStatus.NONE,
        @SerialName("search_key") val searchKey: SearchKey = SearchKey.UNKNOWN,
        val checked: String? = null,
        val source: String? = null,
    ) {
        /** The link to send, when there is one that may be used. */
        val usableLink: String? get() = link?.takeIf { linkStatus.usable && QUERY in it }
    }

    @Serializable
    private data class Table(val apps: List<AppWay>)

    private val json = Json { ignoreUnknownKeys = true }

    /** Reads a table in the format of `tv/search.json`. */
    fun parse(text: String): List<AppWay> = json.decodeFromString(Table.serializer(), text).apps

    /** The shipped table. */
    val table: List<AppWay> by lazy {
        val stream = TvSearch::class.java.classLoader?.getResourceAsStream("tv/search.json") ?: error("tv/search.json is missing")
        parse(stream.use { it.readBytes().decodeToString() })
    }

    /** The row for [packageName], if the table has one. */
    fun wayFor(packageName: String, table: List<AppWay> = this.table): AppWay? = table.firstOrNull { it.packageName == packageName }

    /** [link] with [query] in place of [QUERY], URL-encoded. */
    fun fill(link: String, query: String): String = link.replace(QUERY, URLEncoder.encode(query, Charsets.UTF_8))

    /** [query] as typed or sent: one line, single spaces, at most [MAX_QUERY_CHARS]; null when nothing is left. */
    fun clean(query: String?): String? =
        query?.replace(Regex("[\\p{Cntrl}\\s]+"), " ")?.trim()?.take(MAX_QUERY_CHARS)?.trim()?.takeIf { it.isNotEmpty() }

    /** How one search goes. */
    sealed interface Plan {
        /** The TV's own search: SEARCH, type, Enter ([Command.SearchTv]). */
        data object Global : Plan

        /** The app's search link, which opens the app with its results. */
        data class Link(val app: TvApp, val url: String) : Plan

        /**
         * Open the app (the usual way, [Command.LaunchApp]), then SEARCH, type, Enter. [ownSearch]: the probe found that the
         * key opens the app's own search; otherwise it is not known which search opens.
         */
        data class OpenThenSearch(val app: TvApp, val ownSearch: Boolean) : Plan

        /** The app's SEARCH key opens the TV's search anyway, so the TV's search it is. */
        data class GlobalForApp(val app: TvApp) : Plan
    }

    /** How to search for [query] in [app], or on the whole TV when [app] is null. */
    fun plan(query: String, app: TvApp?, table: List<AppWay> = this.table): Plan {
        if (app == null) return Plan.Global
        val way = wayFor(app.packageName, table)
        way?.usableLink?.let { return Plan.Link(app, fill(it, query)) }
        return when (way?.searchKey ?: SearchKey.UNKNOWN) {
            SearchKey.GLOBAL -> Plan.GlobalForApp(app)
            SearchKey.APP -> Plan.OpenThenSearch(app, ownSearch = true)
            SearchKey.UNKNOWN -> Plan.OpenThenSearch(app, ownSearch = false)
        }
    }
}
