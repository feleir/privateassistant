package dev.privateassistant.androidtv

/**
 * An app that can be launched with [AndroidTvRemote.launchApp].
 *
 * @param link deep link handled by the app. Best effort, see [AppLinks].
 * @param packageName Android TV package of the app; launching `market://launch?id=<package>`
 *        (see [marketLink]) is the fallback when the deep link doesn't work on a device.
 */
data class AppLink(val name: String, val link: String, val packageName: String) {
    /** Opens the app through the Play Store launcher intent; works for any installed app. */
    val marketLink: String get() = "market://launch?id=$packageName"
}

/**
 * Well-known app deep links as commonly used with the Android TV Remote protocol (they come
 * from the Home Assistant community, not from the protocol or the reference library).
 *
 * BEST EFFORT: whether a link works depends on the app version installed on the TV, and apps
 * change their link handling without notice. None of these were verified against a device.
 * If a link does nothing, use [AppLink.marketLink] or pass the package name to
 * [AndroidTvRemote.launchApp].
 */
object AppLinks {
    val NETFLIX = AppLink("Netflix", "https://www.netflix.com/title", "com.netflix.ninja")
    val YOUTUBE = AppLink("YouTube", "https://www.youtube.com", "com.google.android.youtube.tv")
    val PRIME_VIDEO = AppLink("Prime Video", "https://app.primevideo.com", "com.amazon.amazonvideo.livingroom")
    val DISNEY_PLUS = AppLink("Disney+", "https://www.disneyplus.com", "com.disney.disneyplus")
    val SPOTIFY = AppLink("Spotify", "spotify://", "com.spotify.tv.android")
    val PLEX = AppLink("Plex", "plex://", "com.plexapp.android")
    val KODI = AppLink("Kodi", "market://launch?id=org.xbmc.kodi", "org.xbmc.kodi")

    val all: List<AppLink> = listOf(NETFLIX, YOUTUBE, PRIME_VIDEO, DISNEY_PLUS, SPOTIFY, PLEX, KODI)

    /** Case insensitive lookup by display name, ignoring spaces and '+' ("disney+", "primevideo"). */
    fun byName(name: String): AppLink? {
        fun norm(s: String) = s.lowercase().replace("+", "plus").filter { it.isLetterOrDigit() }
        val wanted = norm(name)
        return all.firstOrNull { norm(it.name) == wanted }
    }

    /** The app whose package is [packageName], e.g. to label [AndroidTvRemote.currentApp]. */
    fun byPackage(packageName: String): AppLink? = all.firstOrNull { it.packageName == packageName }

    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /**
     * What the reference does in send_launch_app_command: anything with a URL scheme is sent
     * as is, anything else is taken as an app id and prefixed with `market://launch?id=`.
     */
    fun normalize(appLinkOrAppId: String): String =
        if (scheme.containsMatchIn(appLinkOrAppId)) appLinkOrAppId else "market://launch?id=$appLinkOrAppId"
}
