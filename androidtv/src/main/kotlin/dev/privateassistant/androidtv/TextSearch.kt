package dev.privateassistant.androidtv

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Tunables of [typeIntoSearch]. */
data class TextSearchTiming(
    /** How long the TV has to report a focused text field after SEARCH (the proposal's 3 s; docs/TV-SEARCH.md §3.1). */
    val fieldTimeoutMillis: Long = 3_000,
    /** A pause after the field is reported, before typing: its keyboard is still coming up. */
    val beforeTypingMillis: Long = 300,
    /** A pause after typing, before Enter, so the field holds the words when Enter arrives. */
    val beforeEnterMillis: Long = 300,
)

/**
 * Searches on the TV the way its own remote's search button would, with nothing but the remote protocol
 * (docs/TV.md, "Search on the TV"):
 * 1. presses SEARCH (with an app in front that has its own search, the app may open that one);
 * 2. waits until the TV reports a text field taking focus ([AndroidTvRemote.textFieldsFocused]);
 * 3. types [query] into it ([AndroidTvRemote.sendText]);
 * 4. presses Enter.
 *
 * Returns false, having typed nothing, when no text field took focus within [TextSearchTiming.fieldTimeoutMillis]:
 * the SEARCH key opened a voice-only panel, or nothing. What the household's box does is for its probe.
 *
 * @throws ConnectionClosedException if not connected.
 */
suspend fun AndroidTvRemote.typeIntoSearch(query: String, timing: TextSearchTiming = TextSearchTiming()): Boolean {
    require(query.isNotBlank()) { "Nothing to search for" }
    val before = textFieldsFocused.value
    sendKey(KeyCode.SEARCH)
    withTimeoutOrNull(timing.fieldTimeoutMillis) { textFieldsFocused.first { it > before } } ?: return false
    delay(timing.beforeTypingMillis)
    sendText(query)
    delay(timing.beforeEnterMillis)
    sendKey(KeyCode.ENTER)
    return true
}
