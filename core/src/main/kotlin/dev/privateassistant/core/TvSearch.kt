package dev.privateassistant.core

import java.net.URLEncoder

/**
 * "Search on the TV" (docs/TV.md): YouTube only, by its results link sent as an app link over the remote protocol (the
 * owner's decision of 29 November 2026, after trying the household's box). Nothing is looked up on the internet by the
 * tablet, and no developer tool on the TV is used.
 *
 * Why only YouTube: the box's SEARCH key opens the Google Assistant, which cannot search what to watch with Google TV
 * Home disabled; Netflix has no search link (its https `/search` is not routed to the app, and `nflx://…/search` makes it
 * exit); no other app has a known one. YouTube's link opened its results on the box.
 */
object TvSearch {
    /** Words longer than this are cut: a search box is not a place for a paragraph. */
    const val MAX_QUERY_CHARS = 100

    /** The YouTube app on Android TV and Google TV, the one that opens [youtubeLink]. */
    const val YOUTUBE_PACKAGE = "com.google.android.youtube.tv"

    /** YouTube's results for [query], URL-encoded: opened YouTube on its results on the household's box (29 November 2026). */
    fun youtubeLink(query: String): String = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, Charsets.UTF_8)

    /** [query] as sent: one line, single spaces, at most [MAX_QUERY_CHARS]; null when nothing is left. */
    fun clean(query: String?): String? =
        query?.replace(Regex("[\\p{Cntrl}\\s]+"), " ")?.trim()?.take(MAX_QUERY_CHARS)?.trim()?.takeIf { it.isNotEmpty() }
}
