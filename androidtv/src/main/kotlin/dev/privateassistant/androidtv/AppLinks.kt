package dev.privateassistant.androidtv

/**
 * An app that can be launched with [AndroidTvRemote.launchApp].
 *
 * @param link deep link handled by the app. Best effort: whether it works depends on the app version.
 * @param packageName Android TV package of the app; launching `market://launch?id=<package>`
 *        (see [marketLink]) opens any installed app.
 */
data class AppLink(val name: String, val link: String, val packageName: String) {
    /** Opens the app through the Play Store launcher intent; works for any installed app. */
    val marketLink: String get() = "market://launch?id=$packageName"
}

/**
 * How launch requests are written. The protocol has no way to list a TV's apps; the app's catalog
 * of common Android TV apps and their packages is `TvAppCatalog` in :core, which this protocol
 * library does not depend on.
 */
object AppLinks {
    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /**
     * What the reference does in send_launch_app_command: anything with a URL scheme is sent
     * as is, anything else is taken as an app id and prefixed with `market://launch?id=`.
     */
    fun normalize(appLinkOrAppId: String): String =
        if (scheme.containsMatchIn(appLinkOrAppId)) appLinkOrAppId else "market://launch?id=$appLinkOrAppId"
}
