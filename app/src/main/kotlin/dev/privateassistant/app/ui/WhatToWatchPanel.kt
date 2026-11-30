package dev.privateassistant.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.watch.Offer
import dev.privateassistant.core.watch.WatchAnswer
import dev.privateassistant.core.watch.WatchKind
import dev.privateassistant.core.watch.WatchOption
import dev.privateassistant.core.watch.WatchOptions
import dev.privateassistant.core.watch.WatchProblem
import dev.privateassistant.core.watch.WatchTitle
import dev.privateassistant.core.watch.said
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * What to watch (docs/TV.md), opened from the TV remote: a search field, the titles found as cards (name, year, film or
 * series; no posters, which Watchmode's terms do not license), and for a title the ways to watch it in the chosen
 * country, the TV's apps first, each with "Play on TV". Back steps from a title to the results, then closes the panel.
 *
 * Until it is switched on with a key, it explains itself and opens Settings → Your home → What to watch.
 */
@Composable
fun WhatToWatchPanel(graph: AppGraph, onOpenSettings: () -> Unit, onClose: () -> Unit) {
    val watch = graph.whatToWatch
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val key by watch.vault.state.collectAsStateWithLifecycle()
    val notReady = remember(settings.watchOnline, key) { watch.notReady() }
    val search = remember { WatchSearch() }
    var picked by remember { mutableStateOf<WatchTitle?>(null) }
    SidePanel(stringResource(R.string.watch_title), onClose, maxWidth = 1040.dp) {
        // After the panel's own: Back leaves a title for the results before it closes the panel.
        BackHandler(enabled = picked != null) { picked = null }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            val title = picked
            when {
                notReady != null -> SetUp(notReady, onOpenSettings)
                title == null -> SearchView(graph, search) { picked = it }
                else -> TitleView(graph, title) { picked = null }
            }
            WatchmodeCredit()
        }
    }
}

/** The search's words, its answer and what is shown for it; kept while a title is open, so Back finds the results. */
@Stable
private class WatchSearch {
    var words by mutableStateOf("")
    var busy by mutableStateOf(false)

    /** The words of the search whose [titles] are shown. */
    var searched by mutableStateOf<String?>(null)
    var titles by mutableStateOf<List<WatchTitle>?>(null)
    var problem by mutableStateOf<String?>(null)
}

@Composable
private fun SetUp(problem: WatchProblem, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Raised).padding(Dim.Pad),
        verticalArrangement = Arrangement.spacedBy(Dim.Gap),
    ) {
        Icon(Icons.Default.Movie, contentDescription = null, tint = Ink.Assistant, modifier = Modifier.size(48.dp))
        Text(stringResource(R.string.watch_setup_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            if (problem == WatchProblem.OFF) stringResource(R.string.watch_setup_off) else problem.said(),
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure),
        )
        BigButton(stringResource(R.string.watch_setup_button), onClick = onOpenSettings)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchView(graph: AppGraph, search: WatchSearch, onPick: (WatchTitle) -> Unit) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    fun find() {
        val words = search.words.trim()
        if (words.isEmpty() || search.busy) return
        keyboard?.hide()
        search.busy = true
        scope.launch {
            try {
                when (val answer = graph.whatToWatch.search(words)) {
                    is WatchAnswer.Found -> {
                        search.titles = answer.value
                        search.searched = words
                        search.problem = null
                    }
                    is WatchAnswer.Failed -> search.problem = answer.problem.said()
                }
            } finally {
                search.busy = false
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = search.words,
            onValueChange = { search.words = it },
            modifier = Modifier.weight(1f).heightIn(min = Dim.Touch),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            label = { Text(stringResource(R.string.watch_search_label)) },
            placeholder = { Text(stringResource(R.string.watch_search_hint), color = Ink.TextSecondary) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { find() }),
            shape = RoundedCornerShape(Dim.ControlRadius),
            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Ink.Card, focusedContainerColor = Ink.Card, unfocusedBorderColor = Ink.Outline),
        )
        val action = stringResource(R.string.watch_search_action)
        Button(
            onClick = { find() }, enabled = search.words.isNotBlank() && !search.busy,
            modifier = Modifier.height(Dim.Touch).semantics { contentDescription = action },
        ) {
            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(stringResource(if (search.busy) R.string.watch_searching else R.string.watch_search_button), modifier = Modifier.padding(start = 8.dp))
        }
    }
    val problem = search.problem
    val titles = search.titles
    when {
        problem != null -> Problem(problem)
        titles == null -> Note(stringResource(R.string.watch_start_hint))
        titles.isEmpty() -> Text(
            stringResource(R.string.watch_none_found, search.searched.orEmpty()), style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        else -> FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            for (t in titles) TitleCard(t) { onPick(t) }
        }
    }
}

/** "Series · 2022": what the title is, and its year when known. */
@Composable
private fun kindAndYear(title: WatchTitle): String {
    val kind = stringResource(
        when (title.kind) {
            WatchKind.FILM -> R.string.watch_kind_film
            WatchKind.SERIES -> R.string.watch_kind_series
            WatchKind.SPECIAL -> R.string.watch_kind_special
        },
    )
    return listOfNotNull(kind, title.year?.toString()).joinToString(" · ")
}

@Composable
private fun TitleCard(title: WatchTitle, onClick: () -> Unit) {
    Row(
        Modifier
            .width(300.dp)
            .heightIn(min = 96.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.watch_card_open, title.name), onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(if (title.kind == WatchKind.FILM) Icons.Default.Movie else Icons.Default.Tv, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(36.dp))
        Column {
            Text(title.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(kindAndYear(title), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
        }
    }
}

@Composable
private fun TitleView(graph: AppGraph, title: WatchTitle, onBack: () -> Unit) {
    val watch = graph.whatToWatch
    val scope = rememberCoroutineScope()
    val country = watch.country
    val countryName = countryName(country)
    val answer by produceState<WatchAnswer<WatchOptions>?>(null, title.id, country) { value = watch.options(title) }
    var said by remember(title.id) { mutableStateOf<String?>(null) }
    var busy by remember(title.id) { mutableStateOf(false) }
    fun run(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                said = action()
            } finally {
                busy = false
            }
        }
    }
    BackLink(stringResource(R.string.watch_results), onBack)
    Column {
        Text(title.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(kindAndYear(title), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
    }
    when (val a = answer) {
        null -> Note(stringResource(R.string.watch_loading_sources))
        is WatchAnswer.Failed -> Problem(a.problem.said())
        is WatchAnswer.Found -> {
            val options = a.value
            SubHeading(stringResource(R.string.watch_on_your_tv, countryName))
            when {
                options.isEmpty -> Note(stringResource(R.string.watch_nowhere, countryName))
                options.onTv.isEmpty() -> Note(stringResource(R.string.watch_none_on_tv, countryName))
                else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (o in options.onTv) OptionRow(o, title.name, enabled = !busy) { run { watch.play(o, title).message } }
                }
            }
            if (options.onTv.any { it.tvLink != null && !it.verified }) Note(stringResource(R.string.watch_untested_note))
            if (options.elsewhere.isNotEmpty()) {
                SubHeading(stringResource(R.string.watch_not_on_tv))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (o in options.elsewhere) OptionRow(o, title.name, enabled = false, onPlay = null)
                }
            }
        }
    }
    // YouTube's results link, as the remote's Search YouTube sends it: trailers, clips, or the film itself.
    QuietButton(stringResource(R.string.watch_youtube), enabled = !busy) { run { graph.searchOnTv(title.name).message } }
    said?.let { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}

/** "Subscription · 4K, HD · 3 seasons". */
@Composable
private fun offerLine(o: WatchOption): String {
    val offer = stringResource(
        when (o.offer) {
            Offer.SUB -> R.string.watch_offer_sub
            Offer.FREE -> R.string.watch_offer_free
            Offer.TVE -> R.string.watch_offer_tve
            Offer.RENT -> R.string.watch_offer_rent
            Offer.BUY -> R.string.watch_offer_buy
        },
    )
    val seasons = o.seasons?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.watch_seasons, it, it) }
    return listOfNotNull(offer, o.formats.joinToString(", ").ifEmpty { null }, seasons).joinToString(" · ")
}

/**
 * One way to watch: the service, how it is offered, and for an app on the TV its button: "Play on TV" for a tested
 * link, "Play on TV (untested)" for one not yet tried on the household's box, "Open <app>" with no link. A service not
 * on the TV ([onPlay] null) is listed in the secondary colour without a button.
 */
@Composable
private fun OptionRow(o: WatchOption, title: String, enabled: Boolean, onPlay: (() -> Unit)?) {
    val shown = o.appName ?: o.name
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(if (onPlay != null) Ink.Raised else Ink.Card)
            .then(if (onPlay == null) Modifier.offOutline(Dim.ControlRadius) else Modifier)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val ink = if (onPlay != null) Ink.Text else Ink.TextSecondary
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(shown, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(offerLine(o), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
        }
        if (onPlay != null) {
            val label = when {
                o.tvLink == null -> stringResource(R.string.watch_open_app, shown)
                o.verified -> stringResource(R.string.watch_play)
                else -> stringResource(R.string.watch_play_untested)
            }
            val description = if (o.tvLink == null) label else stringResource(R.string.watch_play_label, title, shown) + " · " + label
            Button(onClick = onPlay, enabled = enabled, modifier = Modifier.heightIn(min = Dim.Touch).semantics { contentDescription = description }) {
                Text(label)
            }
        }
    }
}

/**
 * "Data from Watchmode", linking to Watchmode.com: the free plan's terms ask for credit and a link wherever its data is
 * shown. It opens the browser only when tapped.
 */
@Composable
internal fun WatchmodeCredit() {
    val context = LocalContext.current
    Text(
        stringResource(R.string.watch_credit),
        style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.Underline),
        color = Ink.TextSecondary,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.watch_credit_label)) { context.openWatchmode() }
            .padding(vertical = 12.dp),
    )
}

private fun Context.openWatchmode() {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WATCHMODE_SITE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Where the credit links: Watchmode's own site. */
private const val WATCHMODE_SITE = "https://www.watchmode.com"

/** [code]'s country name in the app's language ("Switzerland", "Suiza"): from the platform, so nothing to translate. */
@Composable
internal fun countryName(code: String): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val region = runCatching { Locale.Builder().setRegion(code).build() }.getOrNull() ?: return code
    return region.getDisplayCountry(locale).ifEmpty { code }
}
