package dev.privateassistant.core

import dev.privateassistant.core.i18n.Words
import kotlinx.serialization.Serializable

/**
 * An app on the household's TV, kept in [HomeConfig.tvApps]: learned from what the TV reports as
 * its current app, opened from the tablet, or added by hand in Settings → TV.
 *
 * @param name what the app is called on the remote and by voice; the catalog's name unless renamed.
 * @param lastUsedAt when the TV last showed it or the tablet opened it (epoch millis).
 * @param hidden left off the remote panel and the assistant's list of apps, but kept so it is not learned again.
 */
@Serializable
data class TvApp(
    val packageName: String,
    val name: String,
    val lastUsedAt: Long = 0L,
    val hidden: Boolean = false,
)

/**
 * Common Android TV apps: their package, the names people call them by and, where one is known,
 * a deep link. The Android TV remote protocol cannot list the apps installed on a TV, so this is
 * how "open Netflix" works before the TV has ever reported Netflix as its current app.
 *
 * Package names were taken from community usage (Home Assistant's Android TV Remote integration
 * and app store listings) and NOT checked against a TV. Entries marked "unsure" are the ones most
 * likely to differ on a TV; a wrong one corrects itself once the app has been opened on the TV,
 * because the household's list then has the package the TV reported ([TvApps.learn]).
 */
object TvAppCatalog {
    /**
     * @param packages the app's Android TV package first; any others are other builds of it
     *        (older, regional or phone builds that some TVs run), recognised but never launched.
     * @param link a deep link the app is registered for, used only when [LAUNCH_ORDER] puts links first.
     * @param launcher a home screen (Google TV Home, Projectivy), not an app: never learned as one of the household's TV
     *        apps ([TvApps.learn]), removed from the list if an older version learned it ([TvApps.tidy]), never offered
     *        or opened by name. Listed so that its package is recognised.
     */
    data class Entry(
        val name: String,
        val packages: List<String>,
        val aliases: List<String> = emptyList(),
        val link: String? = null,
        val launcher: Boolean = false,
    ) {
        val packageName: String get() = packages.first()
    }

    enum class Launch { PACKAGE, LINK }

    /**
     * How an app is opened: by the catalog's link where it has one, else by package
     * (`market://launch?id=<package>`). Measured on the household's Xiaomi TV Box (26 November 2026):
     * it ignores `market://launch` for every app, and opens Netflix and YouTube by link within 3 s.
     * The protocol does not say whether a launch worked, so the TV driver watches the current app
     * and sends the next way ([launchTargets]) when the first did not open it.
     */
    val LAUNCH_ORDER: List<Launch> = listOf(Launch.LINK, Launch.PACKAGE)

    /** Everything the catalog knows, apps and [Entry.launcher]s. */
    private val known: List<Entry> = listOf(
        // Streaming
        Entry("Netflix", listOf("com.netflix.ninja"), link = "https://www.netflix.com/title"),
        Entry("YouTube", listOf("com.google.android.youtube.tv"), link = "https://www.youtube.com"),
        Entry("YouTube Kids", listOf("com.google.android.youtube.tvkids")),
        Entry("YouTube Music", listOf("com.google.android.youtube.tvmusic")),
        Entry("Prime Video", listOf("com.amazon.amazonvideo.livingroom"), listOf("prime", "amazon", "amazon prime", "amazon prime video", "amazon video", "freevee"), link = "https://app.primevideo.com"),
        Entry("Disney+", listOf("com.disney.disneyplus"), listOf("disney"), link = "https://www.disneyplus.com"),
        // Max is HBO Max again since 2025; the package stayed. com.hbo.hbonow: the older HBO Max app.
        Entry("HBO Max", listOf("com.wbd.stream", "com.hbo.hbonow"), listOf("max", "hbo")),
        Entry("Apple TV", listOf("com.apple.atve.androidtv.appletv"), listOf("apple tv plus")),
        Entry("Paramount+", listOf("com.cbs.ott"), listOf("paramount")),
        Entry("SkyShowtime", listOf("com.skyshowtime.skyshowtime.google")), // unsure
        Entry("Crunchyroll", listOf("com.crunchyroll.crunchyroid")),
        Entry("DAZN", listOf("com.dazn")),
        Entry("Pluto TV", listOf("tv.pluto.android"), listOf("pluto")),
        Entry("Tubi", listOf("com.tubitv")), // unsure: TV build may differ
        Entry("Rakuten TV", listOf("tv.wuaki.apptv", "tv.wuaki"), listOf("rakuten", "wuaki")), // unsure
        Entry("MUBI", listOf("com.mubi")),
        Entry("Twitch", listOf("tv.twitch.android.app", "tv.twitch.android.viewer")), // unsure: TV build
        Entry("Google TV", listOf("com.google.android.videos"), listOf("play movies", "google play movies", "google play movies and tv")),
        // Spain
        Entry("Movistar Plus+", listOf("es.plus.yomvi"), listOf("movistar", "movistar plus", "movistar tv")), // unsure: TV build
        Entry("RTVE Play", listOf("com.rtve.androidtv", "com.rtve.rtveplay"), listOf("rtve", "tve")), // unsure
        Entry("ATRESplayer", listOf("com.a3.sgt"), listOf("atres", "antena 3", "antena tres")), // unsure: TV build
        Entry("Mitele", listOf("es.mediaset.mitele", "com.mediaset.mitele"), listOf("telecinco")), // unsure
        Entry("Filmin", listOf("com.filmin.filmin")), // unsure
        // Switzerland
        Entry("Play Suisse", listOf("ch.srgssr.playsuisse")), // unsure: not seen on a TV yet
        // Seen on the household's box (30 November 2026); without an entry it was named "Player" after its package.
        Entry("RSI Play", listOf("ch.rsi.player"), listOf("rsi")),
        // United Kingdom
        Entry("BBC iPlayer", listOf("uk.co.bbc.iplayer", "bbc.iplayer.android"), listOf("iplayer", "bbc")), // unsure: TV build
        // Music
        Entry("Spotify", listOf("com.spotify.tv.android"), link = "spotify://"),
        Entry("Deezer", listOf("deezer.android.tv")),
        // Own media and players
        Entry("Plex", listOf("com.plexapp.android"), link = "plex://"),
        Entry("Kodi", listOf("org.xbmc.kodi")),
        Entry("VLC", listOf("org.videolan.vlc")),
        Entry("Jellyfin", listOf("org.jellyfin.androidtv")),
        Entry("Emby", listOf("tv.emby.embyatv")),
        Entry("Stremio", listOf("com.stremio.one")),
        Entry("SmartTube", listOf("com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta")),
        // The TV itself
        Entry("Play Store", listOf("com.android.vending"), listOf("google play", "google play store")),
        // Home screens: the TV reports them as its current app, but they are not apps anyone opens (Entry.launcher).
        Entry("Google TV Home", listOf("com.google.android.apps.tv.launcherx"), launcher = true),
        Entry("Android TV Home", listOf("com.google.android.tvlauncher"), launcher = true),
        Entry("Leanback Launcher", listOf("com.google.android.leanbacklauncher"), launcher = true),
        // Seen on the household's box (30 November 2026), where it had been learned as an app ("Projengmenu").
        Entry("Projectivy Launcher", listOf("com.spocky.projengmenu"), launcher = true),
        Entry("FLauncher", listOf("me.efesser.flauncher"), launcher = true), // unsure
        Entry("Fire TV Home", listOf("com.amazon.tv.launcher", "com.amazon.firetv.launcher"), launcher = true),
        Entry("Android TV Launcher", listOf("com.android.tv.launcher", "com.android.launcher"), launcher = true),
    )

    /** The apps: what the remote, voice, Settings and the models are offered. No [Entry.launcher] is among them. */
    val entries: List<Entry> = known.filterNot { it.launcher }

    /** Home screens ([Entry.launcher]): recognised by package, never learned or offered as apps. */
    val launchers: List<Entry> = known.filter { it.launcher }

    /** Every name and alias, for training data that should see many app names (llmeval, nlu). */
    val spokenNames: List<String> = entries.flatMap { listOf(it.name) + it.aliases }

    /** Every name and alias by its [TvApps.key], made with the words of the language it was made for. */
    @Volatile
    private var keyed: Pair<Words, Map<String, Entry>>? = null

    private fun byKey(): Map<String, Entry> {
        val words = Words.current
        keyed?.takeIf { it.first === words }?.let { return it.second }
        val keys = entries.flatMap { e -> (listOf(e.name) + e.aliases).map { TvApps.key(it) to e } }.toMap()
        keyed = words to keys
        return keys
    }

    /** The app called [spoken], by its name or an alias, ignoring case, spaces, "+" and "the … app". Never a near miss. */
    fun byName(spoken: String): Entry? = TvApps.key(spoken).takeIf { it.isNotEmpty() }?.let(byKey()::get)

    /** The app (or [Entry.launcher]) of [packageName], also when it is another build ("<package>.tv") of a catalog one. */
    fun byPackage(packageName: String): Entry? =
        known.firstOrNull { packageName in it.packages }
            ?: known.firstOrNull { e -> e.packages.any { packageName.startsWith("$it.") } }

    /** [packageName] is a home screen, not an app ([Entry.launcher]). */
    fun isLauncher(packageName: String): Boolean = byPackage(packageName)?.launcher == true

    /**
     * Settings → TV apps, "Add an app the TV has": the catalog's apps that are not already among [apps] (by any of
     * their packages, or another build of one), in the catalog's order. Never a launcher.
     */
    fun choices(apps: List<TvApp>): List<Entry> =
        entries.filter { e -> apps.none { a -> a.packageName in e.packages || byPackage(a.packageName) === e } }

    /** What to send to the TV to open [packageName], following [order]. */
    fun launchTarget(packageName: String, order: List<Launch> = LAUNCH_ORDER): String = launchTargets(packageName, order).first()

    /** Every way to open [packageName], in [order]: the first, then what to try if it did not open the app. */
    fun launchTargets(packageName: String, order: List<Launch> = LAUNCH_ORDER): List<String> {
        val byPackage = "market://launch?id=$packageName"
        val ways = order.mapNotNull { way ->
            when (way) {
                Launch.PACKAGE -> byPackage
                // A link belongs to the catalog's own build of the app.
                Launch.LINK -> entries.firstOrNull { it.packageName == packageName }?.link
            }
        }
        return (ways + byPackage).distinct()
    }
}

/** The household's TV apps ([HomeConfig.tvApps]): learning, editing, and finding one by a spoken name. */
object TvApps {
    /** The list keeps at most this many; the least recently used go first. */
    const val MAX_APPS = 40

    /** Shown on the remote until the household has used any app. */
    private val PANEL_DEFAULTS = listOf("Netflix", "YouTube", "Prime Video", "Disney+", "Spotify")

    /** Package segments that say nothing about which app it is. */
    private val GENERIC = setOf(
        "com", "org", "net", "io", "co", "uk", "es", "de", "fr", "it", "nl", "eu", "tv", "air",
        "android", "androidtv", "atv", "app", "apps", "mobile", "leanback", "google", "ott", "client", "phone",
    )

    /**
     * Not apps anyone asks for: settings, the screensaver, the assistant, input pickers and makers' system apps. The TV
     * reports them as its current app like any other. Home screens are the catalog's [TvAppCatalog.Entry.launcher]s.
     */
    private val SYSTEM_PREFIXES = listOf(
        "com.google.android.backdrop", "com.google.android.katniss", "com.google.android.tungsten", "com.google.android.apps.tv.dreamx",
        "com.google.android.tv.remote", "com.google.android.inputmethod", "com.google.android.gms", "com.google.android.tv.overlay",
        "com.android.tv.settings", "com.android.systemui", "com.android.settings",
        "com.android.providers", "com.android.packageinstaller", "com.android.permissioncontroller", "com.android.tv.inputs",
        "com.mitv.", "com.xiaomi.mitv.", "com.sony.dtv.", "com.tcl.", "com.nvidia.tegrazone",
    )

    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    fun looksLikePackage(text: String): Boolean = PACKAGE.matches(text.trim())

    /**
     * Words of a spoken or written name, lowercase, without the pack's `tv_app_filler`: "the Disney+ app" → "disney plus".
     * "+" is "plus" in every language: it is part of the brand names ("Disney+", "Movistar Plus+").
     */
    fun words(text: String): List<String> {
        val filler = Words.current.values.names.tvAppFiller
        return Text.fold(text).replace("+", " plus ").replace(Regex("[^\\p{L}0-9 ]"), " ").split(' ').filter { it.isNotBlank() && it !in filler }
    }

    /** A name for comparing: its [words] run together, so "you tube" and "YouTube" are the same. */
    fun key(text: String): String = words(text).joinToString("")

    /** Not an app anyone opens: a system screen, or a home screen ([TvAppCatalog.isLauncher]). Never learned. */
    fun isSystem(packageName: String): Boolean = TvAppCatalog.isLauncher(packageName) || SYSTEM_PREFIXES.any { p ->
        if (p.endsWith('.')) packageName.startsWith(p) else packageName == p || packageName.startsWith("$p.")
    }

    /** The catalog's name for [packageName], or one made from the package: "com.example.cooking.tv" → "Cooking". */
    fun nameFor(packageName: String): String = TvAppCatalog.byPackage(packageName)?.name ?: madeUpName(packageName)

    /** A name made from the package alone, as [nameFor] gives for an app the catalog does not know. */
    fun madeUpName(packageName: String): String {
        val segments = packageName.split('.').filter { it.isNotBlank() }
        val telling = segments.filterNot { it.lowercase() in GENERIC }
        val pick = telling.lastOrNull() ?: segments.lastOrNull() ?: packageName
        return pick.replaceFirstChar { it.uppercase() }
    }

    /** What the household calls [packageName]: its own name for it, else [nameFor]. */
    fun displayName(packageName: String, apps: List<TvApp>): String =
        apps.firstOrNull { it.packageName == packageName }?.name ?: nameFor(packageName)

    /**
     * [packageName] was on the TV or opened from the tablet [at] (epoch millis): added if new, its time
     * updated if known. Names and hidden apps stay as the household left them. System screens are ignored.
     */
    fun learn(apps: List<TvApp>, packageName: String, at: Long): List<TvApp> {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || !looksLikePackage(pkg) || isSystem(pkg)) return apps
        if (apps.any { it.packageName == pkg }) return apps.map { if (it.packageName == pkg) it.copy(lastUsedAt = at) else it }
        return trim(apps + TvApp(pkg, nameFor(pkg), lastUsedAt = at))
    }

    /**
     * The household's list as it should be, for a list kept by an older version (applied once at start): system and home
     * screens are removed ([isSystem]: they are never learned now), and a name that was only made from the package
     * ([madeUpName], "Player" for `ch.rsi.player`) becomes the catalog's ("RSI Play"). A name the household chose stays.
     */
    fun tidy(apps: List<TvApp>): List<TvApp> = apps
        .filterNot { isSystem(it.packageName) }
        .map { app ->
            val catalog = TvAppCatalog.byPackage(app.packageName)?.name
            if (catalog != null && app.name != catalog && app.name == madeUpName(app.packageName)) app.copy(name = catalog) else app
        }

    /**
     * Adds an app by its catalog name or alias, or by package. Null if [nameOrPackage] is neither, or is a system or home
     * screen. A hidden app is shown again.
     */
    fun add(apps: List<TvApp>, nameOrPackage: String, at: Long): List<TvApp>? {
        val text = nameOrPackage.trim()
        val pkg = TvAppCatalog.byName(text)?.packageName ?: text.takeIf(::looksLikePackage)?.takeUnless(::isSystem) ?: return null
        if (apps.any { it.packageName == pkg }) return apps.map { if (it.packageName == pkg) it.copy(lastUsedAt = at, hidden = false) else it }
        return trim(apps + TvApp(pkg, nameFor(pkg), lastUsedAt = at))
    }

    fun rename(apps: List<TvApp>, packageName: String, name: String): List<TvApp> {
        val clean = name.trim()
        if (clean.isEmpty()) return apps
        return apps.map { if (it.packageName == packageName) it.copy(name = clean) else it }
    }

    fun setHidden(apps: List<TvApp>, packageName: String, hidden: Boolean): List<TvApp> =
        apps.map { if (it.packageName == packageName) it.copy(hidden = hidden) else it }

    /** Forgets an app. It is learned again the next time the TV shows it; hide it to keep it away. */
    fun remove(apps: List<TvApp>, packageName: String): List<TvApp> = apps.filterNot { it.packageName == packageName }

    private fun trim(apps: List<TvApp>): List<TvApp> {
        if (apps.size <= MAX_APPS) return apps
        val drop = apps.filterNot { it.hidden }.ifEmpty { apps }.minBy { it.lastUsedAt }
        return trim(apps - drop)
    }

    /** The remote's app buttons: the household's apps, most recently used first; a few well-known ones until there are any. */
    fun forPanel(apps: List<TvApp>): List<TvApp> {
        val shown = apps.filterNot { it.hidden }.sortedByDescending { it.lastUsedAt }
        if (shown.isNotEmpty()) return shown
        return PANEL_DEFAULTS.mapNotNull { TvAppCatalog.byName(it) }.map { TvApp(it.packageName, it.name) }
    }

    /**
     * The names given to the models ("TV apps: …"). Sorted by name, not by use, so that the
     * instructions only change when an app is added, renamed or hidden.
     */
    fun promptNames(apps: List<TvApp>): List<String> =
        apps.filterNot { it.hidden }.map { it.name }.distinct().sortedBy { it.lowercase() }

    /** Every name [app] answers to: the household's name, and the catalog's name and aliases for its package. */
    fun spokenNames(app: TvApp): List<String> {
        val entry = TvAppCatalog.byPackage(app.packageName)
        return listOf(app.name) + (entry?.let { listOf(it.name) + it.aliases }.orEmpty())
    }

    /**
     * The app the user means by [spoken], or null: then nothing is launched.
     *
     * 1. A household app by its name or a catalog alias of its package ("hbo" for HBO Max), hidden ones included.
     * 2. A household app, not hidden, by a near miss ("netflics") or by part of its name ("cooking" for
     *    "Cooking Channel") when only one fits, as speech recognition gets names slightly wrong.
     * 3. A catalog app by its exact name or alias, for apps the TV has not reported yet. Never a near
     *    miss: an app the household has not used is not worth guessing at.
     * 4. A package name, taken as said.
     */
    fun resolve(spoken: String, apps: List<TvApp>): TvApp? {
        val key = key(spoken)
        if (key.isEmpty()) return null
        apps.firstOrNull { a -> spokenNames(a).any { key(it) == key } }?.let { return it }

        val shown = apps.filterNot { it.hidden }
        val near = shown.mapNotNull { a ->
            val distance = spokenNames(a).map(::key).filter { EntityResolver.similar(it, key) }.minOfOrNull { EntityResolver.levenshtein(it, key) }
            distance?.let { a to it }
        }
        if (near.isNotEmpty()) {
            val best = near.minOf { it.second }
            near.filter { it.second == best }.singleOrNull()?.let { return it.first }
        }
        val said = words(spoken).toSet()
        shown.filter { a -> spokenNames(a).any { words(it).toSet().containsAll(said) } }.singleOrNull()?.let { return it }

        TvAppCatalog.byName(spoken)?.let { e -> return TvApp(e.packageName, e.name) }
        spoken.trim().takeIf(::looksLikePackage)?.let { return TvApp(it, displayName(it, apps)) }
        return null
    }

    /** True when [spoken] names an app [resolve] would open; for the rule-based path ([TvAppTool.knownApps]). */
    fun isKnown(spoken: String, apps: List<TvApp>): Boolean = resolve(spoken, apps) != null
}
