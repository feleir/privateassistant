package dev.privateassistant.core.watch

import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppCatalog

/**
 * One way to watch a title, as the detail sheet lists it.
 *
 * @param name the service as Watchmode names it ("Disney+").
 * @param appName the app's name on the TV: the household's, or for an app the box has not reported yet the catalog's.
 * @param packageName what is opened when there is no [tvLink]: the package the TV reported, or for a [Reach.TRY] the
 *   catalog's TV package. Null for a service with no known app ([Reach.NONE]).
 * @param tvLink the link sent to the TV ([WatchLinks.tvLink]); null when the address could not be made into one.
 * @param verified the service's link was opened on the household's box ([WatchService.verified]). Data only: the
 *   screen shows "Play on TV" either way.
 * @param formats the formats offered, best first ("4K", "HD").
 * @param reach whether the app is one of the household's TV apps, one the catalog knows but the box has not reported, or
 *   no app the TV is known to have.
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
    val reach: Reach = if (packageName != null) Reach.ON_TV else Reach.NONE,
    /** Every package the service's app may have on the TV ([WatchService.packages]); empty for [Reach.NONE]. */
    val packages: List<String> = listOfNotNull(packageName),
) {
    /** The app is among the household's TV apps: "Play on TV". */
    val onTv: Boolean get() = reach == Reach.ON_TV

    /** The catalog knows the service's TV app but the box has not reported it yet: "Try on TV". */
    val canTry: Boolean get() = reach == Reach.TRY

    enum class Reach {
        /** One of the household's TV apps (learned from the box, or added in Settings → TV apps). */
        ON_TV,

        /** An app the TV app catalog knows for the service, not reported by the box yet: it may not be installed. */
        TRY,

        /** No TV app is known for the service. Listed, never sent. */
        NONE,
    }
}

/**
 * Where a title can be watched in one country: [onTv] are the household's TV apps; [toTry] are services whose app the
 * catalog knows but the box has not reported yet; [elsewhere] are services with no known TV app.
 */
data class WatchOptions(val onTv: List<WatchOption>, val elsewhere: List<WatchOption>, val toTry: List<WatchOption> = emptyList()) {
    val isEmpty: Boolean get() = onTv.isEmpty() && toTry.isEmpty() && elsewhere.isEmpty()
}

/**
 * Turns a title's sources into what the detail sheet shows (docs/TV.md, "What to watch"):
 * - only [country]'s rows (Watchmode is asked for one country; a row for another is dropped);
 * - one row per service and way of offering it, its formats gathered ("4K, HD");
 * - on the TV when the service's app is in the household's TV apps ([WatchLinks] maps Watchmode's source to the app's
 *   packages; a hidden app still counts, it is still on the TV); to try when the service's app is in the TV app catalog
 *   ([TvAppCatalog]) but the box has not reported it, which happens to an app installed and not opened since the
 *   tablet was paired (the remote protocol cannot list installed apps); the rest apart, with no button;
 * - subscription, then free, then with a TV login, then rent, then buy ([Offer]'s order); then by name. Whether a link
 *   was tried on the household's box ([WatchService.verified]) changes nothing on screen.
 */
object WatchChoices {
    fun of(sources: List<WatchSource>, country: String, tvApps: List<TvApp>, links: WatchLinks = WatchLinks.default): WatchOptions {
        val inCountry = sources.filter { it.region == null || it.region.equals(country, ignoreCase = true) }
        val grouped = inCountry.groupBy { (links.service(it.sourceId, it.name)?.name ?: it.name) to it.offer }
        val options = grouped.map { (_, rows) ->
            val first = rows.first()
            val service = links.service(first.sourceId, first.name)
            val app = service?.let { installed(it, tvApps) }
            val catalog = service?.takeIf { app == null }?.let { catalogApp(it) }
            val reach = when {
                app != null -> WatchOption.Reach.ON_TV
                catalog != null -> WatchOption.Reach.TRY
                else -> WatchOption.Reach.NONE
            }
            WatchOption(
                name = service?.name ?: first.name,
                offer = first.offer,
                appName = app?.name ?: catalog?.name,
                packageName = app?.packageName ?: catalog?.let { service.packages.first() },
                tvLink = service?.takeIf { reach != WatchOption.Reach.NONE }?.let { s -> rows.firstNotNullOfOrNull { links.tvLink(s, it.webUrl) } },
                verified = service?.verified == true,
                formats = rows.mapNotNull { it.format?.trim()?.takeIf(String::isNotEmpty) }.distinct().sortedBy { FORMAT_ORDER.indexOf(it.uppercase()).let { i -> if (i < 0) FORMAT_ORDER.size else i } },
                seasons = rows.mapNotNull { it.seasons }.maxOrNull(),
                episodes = rows.mapNotNull { it.episodes }.maxOrNull(),
                reach = reach,
                packages = if (reach == WatchOption.Reach.NONE) emptyList() else service?.packages.orEmpty(),
            )
        }
        val order = compareBy<WatchOption>({ it.offer.ordinal }, { it.name.lowercase() })
        return WatchOptions(
            onTv = options.filter { it.reach == WatchOption.Reach.ON_TV }.sortedWith(order),
            elsewhere = options.filter { it.reach == WatchOption.Reach.NONE }.sortedWith(order),
            toTry = options.filter { it.reach == WatchOption.Reach.TRY }.sortedWith(order),
        )
    }

    /**
     * The household's app for [service]: one of its packages, or another build of a catalog app with one of them
     * (`TvAppCatalog.byPackage`), as the TV reported it.
     */
    fun installed(service: WatchService, tvApps: List<TvApp>): TvApp? =
        tvApps.firstOrNull { it.packageName in service.packages }
            ?: tvApps.firstOrNull { app -> TvAppCatalog.byPackage(app.packageName)?.packages?.any { it in service.packages } == true }

    /** The TV app catalog's app for [service] (by its TV package), when the catalog knows it and it is not a launcher. */
    fun catalogApp(service: WatchService): TvAppCatalog.Entry? =
        service.packages.firstOrNull()?.let { TvAppCatalog.byPackage(it) }?.takeUnless { it.launcher }

    /** [packageName], reported by the TV, is [option]'s app: one of its packages, or another build of one. */
    fun isApp(option: WatchOption, packageName: String?): Boolean {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return false
        return option.packages.any { pkg == it || pkg.startsWith("$it.") } ||
            TvAppCatalog.byPackage(pkg)?.packages?.any { it in option.packages } == true
    }

    private val FORMAT_ORDER = listOf("4K", "UHD", "HD", "SD")
}

/**
 * A card among the top picks (docs/TV.md, "What to watch"): [title]; for a release, the [service] it came out on, on
 * [date], [season] for a series' new season, and whether that service's app is one of the household's TV apps ([onTv]).
 */
data class WatchPick(
    val title: WatchTitle,
    val service: String? = null,
    val onTv: Boolean = false,
    val season: Int? = null,
    val date: String? = null,
)

/**
 * What the panel shows before any search, from [WatchTop]. Watchmode is asked by country and dates only; which services
 * the household has is applied here, on the tablet, never sent.
 */
object WatchPicks {
    /** Popular titles shown: three rows of three cards. */
    const val POPULAR_SHOWN = 9

    /** New releases shown: two rows of three cards. */
    const val RELEASED_SHOWN = 6

    /** Popular in the country, most popular first. */
    fun popular(top: WatchTop): List<WatchPick> = top.popular.take(POPULAR_SHOWN).map { WatchPick(it) }

    /**
     * New on streaming: only releases on a service the TV box can have ([WatchLinks]: the others, such as US-only
     * services, are left out), one card per title, those on the household's TV apps first, then the newest; none of the
     * titles already shown as popular.
     */
    fun released(top: WatchTop, tvApps: List<TvApp>, links: WatchLinks = WatchLinks.default): List<WatchPick> {
        val popular = top.popular.take(POPULAR_SHOWN).map { it.id }.toSet()
        return top.released
            .filter { it.title.id !in popular }
            .mapNotNull { r ->
                val service = links.service(r.sourceId, r.service) ?: return@mapNotNull null
                WatchPick(r.title, service.name, WatchChoices.installed(service, tvApps) != null, r.season, r.date)
            }
            .sortedWith(compareBy<WatchPick> { !it.onTv }.thenByDescending { it.date.orEmpty() })
            .distinctBy { it.title.id }
            .take(RELEASED_SHOWN)
    }
}
