package dev.privateassistant.app.watch

import dev.privateassistant.app.data.ApiKeyVault
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.data.StoredKey
import dev.privateassistant.core.HeaderHttp
import dev.privateassistant.core.Home
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.watch.SourcesStore
import dev.privateassistant.core.watch.WatchAnswer
import dev.privateassistant.core.watch.WatchChoices
import dev.privateassistant.core.watch.WatchLinks
import dev.privateassistant.core.watch.WatchOnTv
import dev.privateassistant.core.watch.WatchOption
import dev.privateassistant.core.watch.WatchOptions
import dev.privateassistant.core.watch.WatchProblem
import dev.privateassistant.core.watch.WatchTitle
import dev.privateassistant.core.watch.WatchmodeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What to watch (docs/TV.md): search for a film or series on this tablet with Watchmode and the household's own key,
 * see where it streams in the chosen country on the TV's apps, and open it on the TV box. The screen and Settings call
 * this; a future assistant tool would call the same [search], [options] and [play].
 *
 * Nothing goes out unless "Find what to watch online" is on, a key is stored and readable, and the tablet is [online].
 * Only the words searched for, a title id and the country go to Watchmode (with the key in a header); the household's
 * apps and anything else stay here.
 *
 * @param http the door to Watchmode: the app's [dev.privateassistant.core.AllowlistHttp] open to
 *   [WatchmodeClient.HOST] alone. Read for every request, so a test can put a fake Watchmode in its place.
 * @param log one line per request: host and status (WatchmodeClient's), never the key, a URL or the words.
 */
class WhatToWatch(
    private val settings: SettingsStore,
    val vault: ApiKeyVault,
    private val home: Home,
    sourcesDir: File,
    private val scope: CoroutineScope,
    online: () -> Boolean,
    http: HeaderHttp,
    log: (String) -> Unit,
    val links: WatchLinks = WatchLinks.default,
) {
    /** Whether the tablet can reach the internet now. Replaced by the screenshot tests, which are offline. */
    internal var online: () -> Boolean = online

    internal var http: HeaderHttp = http

    private val store = SourcesStore(sourcesDir)
    private val client = WatchmodeClient(
        http = { url, headers -> this.http.get(url, headers) },
        key = vault::read,
        store = store,
        log = log,
    )
    private val player = WatchOnTv(home, scope)

    init {
        // What an older run kept past its time is deleted at start, whether or not anyone searches again.
        scope.launch(Dispatchers.IO) {
            store.purge(System.currentTimeMillis())
            // Opens the key once, off the main thread, for Settings' "•••• last four".
            vault.state
        }
    }

    /** Why nothing can be looked up before anything is sent: off, no key, or a key that cannot be read; null when ready. */
    fun notReady(): WatchProblem? = when {
        !settings.value.watchOnline -> WatchProblem.OFF
        else -> when (vault.state.value) {
            StoredKey.None -> WatchProblem.NO_KEY
            StoredKey.Unreadable -> WatchProblem.KEY_UNREADABLE
            is StoredKey.Stored -> null
        }
    }

    /** The country the sources are for: the setting, if the data file offers it, else the file's first (Switzerland). */
    val country: String get() = settings.value.watchCountry.takeIf { it in links.countries } ?: links.countries.first()

    /** Films and series called [query]. Only the words are sent. */
    suspend fun search(query: String): WatchAnswer<List<WatchTitle>> {
        whyNot()?.let { return WatchAnswer.Failed(it) }
        return withContext(Dispatchers.IO) { client.search(query) }
    }

    /** Where [title] streams in [country], on the TV's apps first. */
    suspend fun options(title: WatchTitle): WatchAnswer<WatchOptions> {
        whyNot()?.let { return WatchAnswer.Failed(it) }
        val where = country
        return when (val answer = withContext(Dispatchers.IO) { client.sources(title.id, where) }) {
            is WatchAnswer.Failed -> answer
            is WatchAnswer.Found -> WatchAnswer.Found(WatchChoices.of(answer.value, where, settings.value.home.tvApps, links))
        }
    }

    /** Opens [option] for [title] on the TV, with the OK press after it if the household asked for one. */
    suspend fun play(option: WatchOption, title: WatchTitle): ToolResult = player.play(option, title.name, settings.value.watchPressOk)

    /** Stores the household's key (sealed, docs/TV.md); false when it does not look like a key. */
    fun storeKey(key: String): Boolean {
        val stored = vault.store(key)
        if (stored) forget()
        return stored
    }

    /** Deletes the key and everything kept from Watchmode. */
    fun removeKey() {
        vault.remove()
        forget()
    }

    /** "Find what to watch online": switched off, everything kept from Watchmode is deleted. */
    fun setOn(on: Boolean) {
        settings.update { it.copy(watchOnline = on) }
        if (!on) forget()
    }

    fun setCountry(country: String) {
        if (country in links.countries) settings.update { it.copy(watchCountry = country) }
    }

    fun setPressOk(on: Boolean) = settings.update { it.copy(watchPressOk = on) }

    private fun forget() {
        scope.launch(Dispatchers.IO) { client.forget() }
    }

    private fun whyNot(): WatchProblem? = notReady() ?: WatchProblem.OFFLINE.takeIf { !online() }

    companion object {
        /** The app and its version, never a person. */
        fun userAgent(version: String): String = "PrivateAssistant/$version (Android home assistant)"
    }
}
