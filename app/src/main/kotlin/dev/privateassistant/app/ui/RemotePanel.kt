package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvApps
import dev.privateassistant.core.TvKey
import kotlinx.coroutines.launch

/**
 * Navigation, transport and app shortcuts: what is needed to choose something to watch, not while watching.
 * [onWhatToWatch] opens What to watch (docs/TV.md) in its place; its button shows for a TV that opens app links.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemotePanel(tv: Device, graph: AppGraph, onWhatToWatch: (() -> Unit)? = null, onClose: () -> Unit) {
    fun key(k: TvKey) = graph.act(tv.id, Command.PressKey(k))
    SidePanel(tv.name, onClose) {
        val scroll = rememberScrollState()
        val nowPlaying = listOfNotNull(tv.state.currentApp, playbackWord(LocalContext.current, shownPlayback(graph, tv.state.playback))).joinToString(" · ")
        Box(Modifier.fillMaxSize()) {
        // Scrolls when it does not fit: with many apps and the search field, or with the tablet's keyboard up.
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 52.dp), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            if (nowPlaying.isNotEmpty()) Text(nowPlaying, style = MaterialTheme.typography.titleSmall, color = Ink.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabeledButton(Icons.Default.KeyboardArrowUp, stringResource(R.string.remote_up), { key(TvKey.UP) })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        LabeledButton(Icons.Default.KeyboardArrowLeft, stringResource(R.string.remote_left), { key(TvKey.LEFT) })
                        Box(
                            Modifier.size(88.dp).clip(CircleShape).background(Ink.Raised).border(2.dp, Ink.Outline, CircleShape)
                                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.remote_select)) { key(TvKey.OK) },
                            contentAlignment = Alignment.Center,
                        ) { Text(stringResource(R.string.remote_ok), style = MaterialTheme.typography.headlineSmall) }
                        LabeledButton(Icons.Default.KeyboardArrowRight, stringResource(R.string.remote_right), { key(TvKey.RIGHT) })
                    }
                    LabeledButton(Icons.Default.KeyboardArrowDown, stringResource(R.string.remote_down), { key(TvKey.DOWN) })
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LabeledButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.remote_back), { key(TvKey.BACK) }, Modifier.weight(1f))
                        LabeledButton(Icons.Default.Home, stringResource(R.string.remote_tv_home), { key(TvKey.HOME) }, Modifier.weight(1f))
                    }
                    // The panel covers the TV bar, so volume is repeated here.
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LabeledButton(Icons.AutoMirrored.Filled.VolumeDown, stringResource(R.string.remote_quieter), { key(TvKey.VOLUME_DOWN) }, Modifier.weight(1f))
                        LabeledButton(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.remote_louder), { key(TvKey.VOLUME_UP) }, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LabeledButton(muteIcon(tv.state.muted), muteLabel(LocalContext.current, tv.state.muted), { key(TvKey.MUTE) }, Modifier.weight(1f))
                        if (tv.can(Capability.ON_OFF)) {
                            LabeledButton(Icons.Default.PowerSettingsNew, stringResource(R.string.remote_power), {
                                graph.act(tv.id, Command.SetPower(tv.state.on != true))
                            }, Modifier.weight(1f))
                        }
                    }
                }
            }
            val button = playPause(LocalContext.current, shownPlayback(graph, tv.state.playback))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledButton(Icons.Default.SkipPrevious, stringResource(R.string.remote_previous), { key(TvKey.PREVIOUS) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.FastRewind, stringResource(R.string.remote_rewind), { key(TvKey.REWIND) }, Modifier.weight(1f))
                PlayPauseButton(button, Modifier.weight(1f)) {
                    key(button.key)
                    graph.tvGuess.expect(button.after)
                }
                LabeledButton(Icons.Default.FastForward, stringResource(R.string.remote_forward), { key(TvKey.FAST_FORWARD) }, Modifier.weight(1f))
                LabeledButton(Icons.Default.SkipNext, stringResource(R.string.remote_next), { key(TvKey.NEXT) }, Modifier.weight(1f))
            }
            TvAppButtons(graph) { app -> graph.act(tv.id, Command.LaunchApp(app.packageName)) }
            // YouTube's results link, and What to watch's title links, go as app links.
            if (tv.can(Capability.APP_LAUNCH)) {
                if (onWhatToWatch != null) WhatToWatchButton(onWhatToWatch)
                TvSearchRow(graph)
            }
        }
        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter), surface = Ink.Card)
        }
    }
}

/**
 * "Search YouTube" (docs/TV.md, "Search on the TV"): the words typed here open YouTube on the TV on its results, by
 * YouTube's results link; the results are on the TV's screen. It is the assistant's `search_tv` without an app, and its
 * sentence ("Searching YouTube for The Bear.", or why not) is shown under the field and read out by TalkBack.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun TvSearchRow(graph: AppGraph) {
    var words by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val answer = remember { BringIntoViewRequester() }
    fun search() {
        val query = words.trim()
        if (query.isEmpty() || busy) return
        keyboard?.hide()
        busy = true
        said = null
        scope.launch {
            try {
                said = graph.searchOnTv(query).message
            } finally {
                busy = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = words,
                onValueChange = { words = it },
                modifier = Modifier.weight(1f).heightIn(min = Dim.Touch),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge,
                label = { Text(stringResource(R.string.remote_search_label)) },
                placeholder = { Text(stringResource(R.string.remote_search_hint), color = Ink.TextSecondary) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                shape = RoundedCornerShape(Dim.ControlRadius),
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Ink.Card, focusedContainerColor = Ink.Card, unfocusedBorderColor = Ink.Outline),
            )
            val action = stringResource(R.string.remote_search_action)
            Button(
                onClick = { search() }, enabled = words.isNotBlank() && !busy,
                modifier = Modifier.height(Dim.Touch).semantics { contentDescription = action },
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(24.dp))
                Text(stringResource(if (busy) R.string.remote_searching else R.string.remote_search_button), modifier = Modifier.padding(start = 8.dp))
            }
        }
        said?.let {
            // The panel scrolls to the answer, which may be below its fold.
            LaunchedEffect(it) { answer.bringIntoView() }
            Text(
                it, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary,
                modifier = Modifier.bringIntoViewRequester(answer).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/**
 * The household's TV apps (Settings → Your home → TV apps), most recently used first, or a few well-known ones until the
 * TV has reported any. The order is taken when the panel opens, so a button never moves under a finger.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvAppButtons(graph: AppGraph, onOpen: (TvApp) -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val apps = TvApps.forPanel(settings.home.tvApps)
    val order = remember { apps.map { it.packageName } }
    val shown = apps.sortedBy { order.indexOf(it.packageName).let { i -> if (i < 0) Int.MAX_VALUE else i } }.take(MAX_APP_BUTTONS)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (app in shown) {
            Box(
                Modifier
                    .heightIn(min = Dim.Touch)
                    .widthIn(min = 96.dp, max = 260.dp)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .background(Ink.Raised)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.remote_open_app, app.name)) { onOpen(app) }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Text(app.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** Opens What to watch: one wide button with its name written out, above the YouTube search. */
@Composable
private fun WhatToWatchButton(onClick: () -> Unit) {
    val label = stringResource(R.string.watch_remote_button)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Dim.Touch)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(28.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

/** Two rows on the panel; the rest are a voice request away ("open …"). */
private const val MAX_APP_BUTTONS = 8

