package dev.privateassistant.core.watch

import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppCatalog

/**
 * One way to watch a title, as the detail sheet lists it.
 *
 * @param name the service as Watchmode names it ("Disney+").
 * @param appName the household's name for the app on the TV, when it is there.
 * @param packageName the app's package as the TV reported it, when it is there: opened when there is no [tvLink].
 * @param tvLink the link sent to the TV ([WatchLinks.tvLink]); null when the address could not be made into one.
 * @param verified the service's link was opened on the household's box ([WatchService.verified]).
 * @param formats the formats offered, best first ("4K", "HD").
 */
data class WatchOption(
    val name: String,
    val offer: Offer,
    val appName: String? = null,
    val packageName: String? = null,
    val tvLink: String? = null,
    val verified: Boolean = false,
    val formats: List<String> = emptyList(),
    val seasons: Int? = null,
    val episodes: Int? = null,
) {
    /** The app is on the household's TV. */
    val onTv: Boolean get() = packageName != null
}

/** Where a title can be watched in one country: [onTv] can be opened on the TV; [elsewhere] are services the TV has not got. */
data class WatchOptions(val onTv: List<WatchOption>, val elsewhere: List<WatchOption>) {
    val isEmpty: Boolean get() = onTv.isEmpty() && elsewhere.isEmpty()
}

/**
 * Turns a title's sources into what the detail sheet shows (docs/TV.md, "What to watch"):
 * - only [country]'s rows (Watchmode is asked for one country; a row for another is dropped);
 * - one row per service and way of offering it, its formats gathered ("4K, HD");
 * - on the TV first when the service's app is in the household's TV apps ([WatchLinks] maps Watchmode's source to
 *   the app's packages; a hidden app still counts, it is still on the TV), the rest listed apart as not on the TV;
 * - subscription, then free, then with a TV login, then rent, then buy ([Offer]'s order); a tested link before an
 *   untested one; then by name.
 */
object WatchChoices {
    fun of(sources: List<WatchSource>, country: String, tvApps: List<TvApp>, links: WatchLinks = WatchLinks.default): WatchOptions {
        val inCountry = sources.filter { it.region == null || it.region.equals(country, ignoreCase = true) }
        val grouped = inCountry.groupBy { (links.service(it.sourceId, it.name)?.name ?: it.name) to it.offer }
        val options = grouped.map { (_, rows) ->
            val first = rows.first()
            val service = links.service(first.sourceId, first.name)
            val app = service?.let { installed(it, tvApps) }
            WatchOption(
                name = service?.name ?: first.name,
                offer = first.offer,
                appName = app?.name,
                packageName = app?.packageName,
                tvLink = service?.takeIf { app != null }?.let { s -> rows.firstNotNullOfOrNull { links.tvLink(s, it.webUrl) } },
                verified = service?.verified == true,
                formats = rows.mapNotNull { it.format?.trim()?.takeIf(String::isNotEmpty) }.distinct().sortedBy { FORMAT_ORDER.indexOf(it.uppercase()).let { i -> if (i < 0) FORMAT_ORDER.size else i } },
                seasons = rows.mapNotNull { it.seasons }.maxOrNull(),
                episodes = rows.mapNotNull { it.episodes }.maxOrNull(),
            )
        }
        val order = compareBy<WatchOption>({ it.offer.ordinal }, { !(it.verified && it.tvLink != null) }, { it.name.lowercase() })
        return WatchOptions(options.filter { it.onTv }.sortedWith(order), options.filterNot { it.onTv }.sortedWith(order))
    }

    /**
     * The household's app for [service]: one of its packages, or another build of a catalog app with one of them
     * (`TvAppCatalog.byPackage`), as the TV reported it.
     */
    fun installed(service: WatchService, tvApps: List<TvApp>): TvApp? =
        tvApps.firstOrNull { it.packageName in service.packages }
            ?: tvApps.firstOrNull { app -> TvAppCatalog.byPackage(app.packageName)?.packages?.any { it in service.packages } == true }

    private val FORMAT_ORDER = listOf("4K", "UHD", "HD", "SD")
}
