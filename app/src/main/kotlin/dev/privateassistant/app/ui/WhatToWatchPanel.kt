package dev.privateassistant.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.voice.DictationPhase
import dev.privateassistant.app.voice.Dictated
import dev.privateassistant.app.watch.WhatToWatch
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.watch.Offer
import dev.privateassistant.core.watch.WatchAnswer
import dev.privateassistant.core.watch.WatchChoiceState
import dev.privateassistant.core.watch.WatchKind
import dev.privateassistant.core.watch.WatchOption
import dev.privateassistant.core.watch.WatchOptions
import dev.privateassistant.core.watch.WatchPick
import dev.privateassistant.core.watch.WatchProblem
import dev.privateassistant.core.watch.WatchTitle
import dev.privateassistant.core.watch.said
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * What to watch (docs/TV.md), opened from the TV strip on Home or the TV remote: a search field (typed, or said with
 * its microphone), top picks before any search (popular in the chosen country, new on streaming), the titles found as
 * cards (name, year, film or series; no posters, which Watchmode's terms do not license), and for a title the ways to
 * watch it in the chosen country: the TV's apps first with "Play on TV", then apps the TV has not shown yet with "Try on
 * TV". Back steps from a title to the results or the top picks, then closes the panel.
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
    // The top picks, once each time the panel opens: kept ones cost nothing; fresh ones at most twice a day.
    LaunchedEffect(notReady) { if (notReady == null && search.top == null) search.top = watch.top() }
    SidePanel(stringResource(R.string.watch_title), onClose, maxWidth = 1040.dp) {
        // After the panel's own: Back leaves a title for the results before it closes the panel.
        BackHandler(enabled = picked != null) { picked = null }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            val title = picked
            when {
                notReady != null -> SetUp(notReady, onOpenSettings)
                title == null -> SearchView(graph, search) { picked = it }
                else -> TitleView(graph, title, backTo = stringResource(if (search.titles == null) R.string.watch_top_back else R.string.watch_results)) { picked = null }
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

    /** The top picks shown before any search; null until they have been looked up. */
    var top by mutableStateOf<WhatToWatch.Top?>(null)

    /** What the microphone came to when it did not fill the field: nothing heard, or why voice cannot listen. */
    var heard by mutableStateOf<String?>(null)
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
    val dictation = graph.dictation
    val hearing by dictation.phase.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    // "Voice off": no microphone in the field.
    val mic = settings.voiceEnabled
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
    // The microphone: a tap listens for one title (a second tap ends it); what was said fills the field and is looked
    // up at once, as Find would. It is never a request to the assistant.
    fun dictate() {
        if (hearing != DictationPhase.IDLE) {
            dictation.finish()
            return
        }
        keyboard?.hide()
        search.heard = null
        scope.launch {
            when (val said = dictation.once()) {
                is Dictated.Text -> {
                    search.words = said.text
                    find()
                }
                Dictated.Nothing -> search.heard = Say.Watch.dictationNothing()
                is Dictated.Unavailable -> search.heard = said.problem
            }
        }
    }
    fun clearSearch() {
        search.words = ""
        search.titles = null
        search.problem = null
        search.searched = null
        search.heard = null
    }
    // Leaving the panel while it listens ends the take; the wake phrase is listened for again.
    DisposableEffect(Unit) { onDispose { dictation.cancel() } }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val listening = hearing == DictationPhase.LISTENING
        val canClear = hearing == DictationPhase.IDLE && (search.words.isNotEmpty() || search.titles != null)
        OutlinedTextField(
            value = search.words,
            onValueChange = { next ->
                search.words = next
                if (next.isEmpty() && search.titles != null) clearSearch()
            },
            modifier = Modifier.weight(1f).heightIn(min = Dim.Touch),
            singleLine = true,
            readOnly = hearing != DictationPhase.IDLE,
            textStyle = MaterialTheme.typography.bodyLarge,
            label = {
                Text(
                    stringResource(
                        when (hearing) {
                            DictationPhase.IDLE -> R.string.watch_search_label
                            DictationPhase.LISTENING -> R.string.watch_listening
                            DictationPhase.RECOGNISING -> R.string.watch_recognising
                        },
                    ),
                    color = if (hearing == DictationPhase.IDLE) Color.Unspecified else Ink.Assistant,
                )
            },
            placeholder = { if (hearing == DictationPhase.IDLE) Text(stringResource(R.string.watch_search_hint), color = Ink.TextSecondary) },
            trailingIcon = if (mic || canClear) {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (canClear) {
                            IconButton(onClick = ::clearSearch) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.watch_clear_search))
                            }
                        }
                        if (mic) MicButton(hearing, onClick = ::dictate)
                    }
                }
            } else null,
            supportingText = if (listening) {
                { VoiceLevel(graph) }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { find() }),
            shape = RoundedCornerShape(Dim.ControlRadius),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = Ink.Card, focusedContainerColor = Ink.Card,
                unfocusedBorderColor = if (hearing == DictationPhase.IDLE) Ink.Outline else Ink.Assistant,
                focusedBorderColor = if (hearing == DictationPhase.IDLE) Color.Unspecified else Ink.Assistant,
            ),
        )
        val action = stringResource(R.string.watch_search_action)
        Button(
            onClick = { find() }, enabled = search.words.isNotBlank() && !search.busy && hearing == DictationPhase.IDLE,
            modifier = Modifier.height(Dim.Touch).semantics { contentDescription = action },
        ) {
            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(stringResource(if (search.busy) R.string.watch_searching else R.string.watch_search_button), modifier = Modifier.padding(start = 8.dp))
        }
    }
    search.heard?.let { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    val problem = search.problem
    val titles = search.titles
    when {
        problem != null -> Problem(problem)
        titles == null -> TopPicks(
            search.top, graph.whatToWatch.country,
            start = stringResource(if (mic) R.string.watch_start_hint_voice else R.string.watch_start_hint), onPick = onPick,
        )
        titles.isEmpty() -> {
            BackLink(stringResource(R.string.watch_back_to_picks)) { clearSearch() }
            Text(
                stringResource(R.string.watch_none_found, search.searched.orEmpty()), style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        else -> {
            BackLink(stringResource(R.string.watch_back_to_picks)) { clearSearch() }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                for (t in titles) TitleCard(t) { onPick(t) }
            }
        }
    }
}

/**
 * The microphone in the search field: "Say a film or series"; while it listens, a filled stop button in the assistant's
 * blue ("Stop listening"), which ends the take with what was said. 56 dp, like every control here.
 */
@Composable
private fun MicButton(hearing: DictationPhase, onClick: () -> Unit) {
    val listening = hearing == DictationPhase.LISTENING
    val label = stringResource(if (listening) R.string.watch_mic_stop else R.string.watch_mic)
    // The touch target is 56 dp; the filled circle inside it is smaller, clear of the field's outline.
    Box(
        Modifier
            .size(Dim.Touch)
            .clip(CircleShape)
            .focusRing()
            .clickable(enabled = hearing != DictationPhase.RECOGNISING, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (listening) Ink.Assistant else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (listening) Icons.Default.Stop else Icons.Default.Mic, contentDescription = null,
                tint = if (listening) Ink.Background else Ink.Text, modifier = Modifier.size(28.dp),
            )
        }
    }
}

/** How loud the voice is while the microphone listens, as a bar under the field (the assistant's level). */
@Composable
private fun VoiceLevel(graph: AppGraph) {
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val heard = stringResource(R.string.watch_listening)
    LinearProgressIndicator(
        progress = { voice.level.coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(6.dp).semantics { stateDescription = heard },
        color = Ink.Assistant,
        trackColor = Ink.Raised,
    )
}

/**
 * Before any search: popular in the chosen country, then new on streaming (the household's TV apps first), as text
 * cards, and when they were fetched. While offline or over quota the last ones kept are shown, with their time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopPicks(top: WhatToWatch.Top?, country: String, start: String, onPick: (WatchTitle) -> Unit) {
    Note(start)
    val picks = top?.picks
    when {
        top == null -> Note(stringResource(R.string.watch_top_loading))
        picks == null || picks.isEmpty -> top.problem?.let { Note(it.said()) }
        else -> {
            if (picks.popular.isNotEmpty()) {
                SubHeading(stringResource(R.string.watch_top_popular, countryName(country)))
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                    for (p in picks.popular) TitleCard(p.title, pickLine(p)) { onPick(p.title) }
                }
            }
            if (picks.released.isNotEmpty()) {
                SubHeading(stringResource(R.string.watch_top_new))
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                    for (p in picks.released) TitleCard(p.title, pickLine(p), if (p.onTv) stringResource(R.string.watch_pick_on_tv) else null) { onPick(p.title) }
                }
            }
            Text(
                stringResource(R.string.watch_top_updated, forecastTime(picks.updatedAt, AppClock.millis(), clock = LocalClockFormat.current)),
                style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary,
            )
        }
    }
}

/** A pick's line: "Series · 2022", or for a release "Series · Season 2 · Netflix". */
@Composable
private fun pickLine(p: WatchPick): String =
    listOfNotNull(kindAndYear(p.title), p.season?.let { stringResource(R.string.watch_pick_season, it) }, p.service).joinToString(" · ")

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

/**
 * Numbered What to watch choices shown after a spoken search (docs/TV.md, "What to watch by voice"). The household
 * can say a number, ordinal, app name or "play it" (resolved before the models while this is on screen) or tap any
 * card or button directly.
 */
@Composable
fun WatchVoicePanel(graph: AppGraph, session: WatchChoiceState, onClose: () -> Unit) {
    val busy by graph.watchVoice.busy.collectAsStateWithLifecycle()
    val status by graph.watchVoice.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    SidePanel(stringResource(R.string.watch_title), onClose, maxWidth = 1040.dp) {
        BackHandler(enabled = session is WatchChoiceState.Options && session.backTo != null) { graph.watchVoice.backToTitles() }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            when (session) {
                is WatchChoiceState.Titles -> {
                    Note(stringResource(R.string.watch_voice_titles_hint))
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                        session.titles.forEachIndexed { i, title ->
                            TitleCard(title, number = i + 1) { scope.launch { graph.watchVoice.pickTitleByTouch(title) } }
                        }
                    }
                }
                is WatchChoiceState.Options -> {
                    if (session.backTo != null) BackLink(stringResource(R.string.watch_results)) { graph.watchVoice.backToTitles() }
                    Column {
                        Text(session.title.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        Text(kindAndYear(session.title), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
                    }
                    if (session.choices.isNotEmpty()) {
                        Note(stringResource(if (session.suggested != null) R.string.watch_voice_confirm_hint else R.string.watch_voice_pick_hint))
                    }
                    val options = session.options
                    val countryName = session.countryName
                    SubHeading(stringResource(R.string.watch_on_your_tv, countryName))
                    when {
                        options.isEmpty -> Note(stringResource(R.string.watch_nowhere, countryName))
                        options.onTv.isEmpty() -> Note(stringResource(R.string.watch_none_on_tv, countryName))
                        else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            options.onTv.forEachIndexed { i, o ->
                                OptionRow(o, session.title.name, enabled = !busy, number = i + 1) {
                                    scope.launch { graph.watchVoice.playByTouch(o, session.title) }
                                }
                            }
                        }
                    }
                    if (options.toTry.isNotEmpty()) {
                        val numbered = options.onTv.isEmpty()
                        SubHeading(stringResource(R.string.watch_to_try))
                        Note(stringResource(R.string.watch_to_try_note))
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            options.toTry.forEachIndexed { i, o ->
                                OptionRow(o, session.title.name, enabled = !busy, number = if (numbered) i + 1 else null) {
                                    scope.launch { graph.watchVoice.playByTouch(o, session.title) }
                                }
                            }
                        }
                    }
                    if (options.elsewhere.isNotEmpty()) {
                        SubHeading(stringResource(R.string.watch_not_on_tv))
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (o in options.elsewhere) OptionRow(o, session.title.name, enabled = false, onPlay = null)
                        }
                    }
                    QuietButton(stringResource(R.string.watch_youtube), enabled = !busy) {
                        scope.launch {
                            graph.searchOnTv(session.title.name)
                            onClose()
                        }
                    }
                }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            WatchmodeCredit()
        }
    }
}

@Composable
private fun ChoiceNumberBadge(number: Int) {
    val label = stringResource(R.string.watch_voice_number, number)
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Ink.Assistant)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(number.toString(), style = MaterialTheme.typography.titleMedium, color = Ink.Background)
    }
}

@Composable
private fun TitleCard(title: WatchTitle, line: String = kindAndYear(title), mark: String? = null, number: Int? = null, onClick: () -> Unit) {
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
        if (number != null) {
            ChoiceNumberBadge(number)
        } else {
            Icon(if (title.kind == WatchKind.FILM) Icons.Default.Movie else Icons.Default.Tv, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(36.dp))
        }
        Column {
            Text(title.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(line, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
            mark?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = Ink.Text) }
        }
    }
}

@Composable
private fun TitleView(graph: AppGraph, title: WatchTitle, backTo: String, onBack: () -> Unit) {
    val watch = graph.whatToWatch
    val scope = rememberCoroutineScope()
    val country = watch.country
    val countryName = countryName(country)
    // Again when the TV apps change (an app tried and seen on the box moves to "On your TV"); the sources are kept, so
    // that sends nothing.
    val tvApps = graph.settings.settings.collectAsStateWithLifecycle().value.home.tvApps
    val answer by produceState<WatchAnswer<WatchOptions>?>(null, title.id, country, tvApps) { value = watch.options(title) }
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
    BackLink(backTo, onBack)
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
            if (options.toTry.isNotEmpty()) {
                // Apps the catalog knows that the box has not reported: tried, then watched for, read only.
                SubHeading(stringResource(R.string.watch_to_try))
                Note(stringResource(R.string.watch_to_try_note))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (o in options.toTry) OptionRow(o, title.name, enabled = !busy) {
                        run {
                            val sent = watch.play(o, title)
                            if (!sent.ok) {
                                sent.message
                            } else {
                                said = sent.message
                                watch.confirmTried(o)
                            }
                        }
                    }
                }
            }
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
 * One way to watch: the service, how it is offered, and its button: "Play on TV" for one of the TV's apps, "Try on TV"
 * for an app the TV has not shown yet, "Open <app>" when no link could be made. A service with no app on the TV
 * ([onPlay] null) is listed in the secondary colour without a button.
 */
@Composable
private fun OptionRow(o: WatchOption, title: String, enabled: Boolean, number: Int? = null, onPlay: (() -> Unit)?) {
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
        if (number != null) ChoiceNumberBadge(number)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(shown, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(offerLine(o), style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
        }
        if (onPlay != null) {
            val label = when {
                o.canTry -> stringResource(R.string.watch_try)
                o.tvLink == null -> stringResource(R.string.watch_open_app, shown)
                else -> stringResource(R.string.watch_play)
            }
            val description = if (o.tvLink == null && !o.canTry) label else stringResource(R.string.watch_play_label, title, shown) + " · " + label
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
    val openExternal = LocalOpenExternal.current
    Text(
        stringResource(R.string.watch_credit),
        style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.Underline),
        color = Ink.TextSecondary,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.watch_credit_label)) {
                openExternal { context.openWatchmode() }
            }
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
