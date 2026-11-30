package dev.privateassistant.core.watch

import dev.privateassistant.core.Text
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URLDecoder

/**
 * A streaming service as the TV box knows it (`tv/watch-links.json`): Watchmode's source ids for it, the box's app
 * packages, and how its `web_url` becomes a link the box's app opens ([LinkRule]).
 *
 * @param packages the app's TV package first (as in `TvAppCatalog`), then other builds of it.
 * @param hosts the only hosts a `web_url` may have to be turned into a TV link; anything else gets none.
 * @param verified the TV link was opened on the household's box. False until probed: the screen says "untested".
 */
@Serializable
data class WatchService(
    val name: String,
    val sourceIds: List<Int>,
    val packages: List<String>,
    val link: String,
    val hosts: List<String> = emptyList(),
    val verified: Boolean = false,
    val note: String = "",
) {
    val rule: LinkRule get() = LinkRule.of(link)
}

@Serializable
data class WatchLinksData(val about: String = "", val countries: List<String>, val services: List<WatchService>)

/**
 * How a service's `web_url` becomes a link for the TV, sent as an app link over the remote protocol (an ACTION_VIEW of
 * the URI on the box: no extras, no intents). Each returns null when the address is not one it knows.
 */
enum class LinkRule(val key: String) {
    /** `netflix.com/title/<id>` or `/watch/<id>` (any locale prefix) → `https://www.netflix.com/title/<id>?source=30`. */
    NETFLIX("netflix") {
        override fun tvLink(uri: URI): String? =
            NETFLIX_PATH.find(uri.rawPath.orEmpty())?.groupValues?.get(1)?.let { "https://www.netflix.com/title/$it?source=30" }
    },

    /** The `amzn1.dv.gti.<uuid>` anywhere in a Prime Video or Amazon address → `https://app.primevideo.com/detail?gti=<gti>`. */
    PRIME_VIDEO("primevideo") {
        override fun tvLink(uri: URI): String? {
            val text = URLDecoder.decode(uri.rawPath.orEmpty() + "?" + uri.rawQuery.orEmpty(), Charsets.UTF_8)
            return PRIME_GTI.find(text)?.value?.let { "https://app.primevideo.com/detail?gti=${it.lowercase()}" }
        }
    },

    /** `youtube.com/watch?v=<id>` or `youtu.be/<id>` → `https://www.youtube.com/watch?v=<id>`. */
    YOUTUBE("youtube") {
        override fun tvLink(uri: URI): String? {
            val id = if (uri.host.equals("youtu.be", ignoreCase = true)) {
                uri.rawPath.orEmpty().trim('/')
            } else {
                uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
            }
            return id?.takeIf { YOUTUBE_ID.matches(it) }?.let { "https://www.youtube.com/watch?v=$it" }
        }
    },

    /** The address as Watchmode gave it (made https, its fragment dropped). */
    PASS_THROUGH("passthrough") {
        override fun tvLink(uri: URI): String = uri.toString()
    },
    ;

    /** [uri] is already https, on one of the service's hosts, without user info, port or fragment. */
    abstract fun tvLink(uri: URI): String?

    companion object {
        fun of(key: String): LinkRule = entries.firstOrNull { it.key == key } ?: PASS_THROUGH
    }
}

private val NETFLIX_PATH = Regex("""^/(?:[a-z]{2}(?:-[a-z]{2})?/)?(?:title|watch)/(\d{4,12})(?:/|$)""", RegexOption.IGNORE_CASE)
private val PRIME_GTI = Regex("""amzn1\.dv\.gti\.[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")
private val YOUTUBE_ID = Regex("""[A-Za-z0-9_-]{11}""")

/**
 * `tv/watch-links.json`: which countries the setting offers, and which of Watchmode's sources the TV box can open
 * (docs/TV.md, "What to watch"). Data, so a country or a service is added by editing the file.
 */
class WatchLinks(val data: WatchLinksData) {
    /** The countries Settings offers, Switzerland first (the default). */
    val countries: List<String> get() = data.countries

    /** The service for Watchmode's [sourceId], else one whose name is [name] (ignoring case, spaces and "+"). */
    fun service(sourceId: Int, name: String?): WatchService? =
        data.services.firstOrNull { sourceId in it.sourceIds }
            ?: name?.let { n -> data.services.firstOrNull { key(it.name) == key(n) } }

    /**
     * The link the TV box is sent for [webUrl] on [service]: https, on one of the service's [WatchService.hosts], in its
     * rule's form. Null for anything else (a missing, odd or foreign address): then nothing is sent but the app itself.
     */
    fun tvLink(service: WatchService, webUrl: String?): String? {
        val text = webUrl?.trim()?.takeIf { it.length in 12..MAX_LINK && it.none { c -> c.isWhitespace() || c.isISOControl() } } ?: return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)) return null
        if (service.hosts.none { it.equals(host, ignoreCase = true) }) return null
        val clean = "https://" + host + uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val link = runCatching { service.rule.tvLink(URI(clean)) }.getOrNull()
        return link?.takeIf { it.startsWith("https://") && it.length <= MAX_LINK }
    }

    companion object {
        /** Links longer than this are not sent: no service needs one. */
        const val MAX_LINK = 2_000

        private val json = Json { ignoreUnknownKeys = true }

        /** The file shipped in the app. */
        val default: WatchLinks by lazy { parse(read("/tv/watch-links.json")) }

        fun parse(text: String): WatchLinks = WatchLinks(json.decodeFromString(WatchLinksData.serializer(), text))

        private fun read(path: String): String =
            WatchLinks::class.java.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("$path is missing from the core module's resources")

        private fun key(name: String): String = Text.fold(name).replace("+", "plus").filter { it.isLetterOrDigit() }
    }
}
