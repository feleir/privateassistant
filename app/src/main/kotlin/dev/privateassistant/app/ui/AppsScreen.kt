package dev.privateassistant.app.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.data.AppIcons
import dev.privateassistant.app.data.LauncherApp
import kotlinx.coroutines.delay

private fun Context.launch(app: LauncherApp) {
    val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setClassName(app.packageName, app.activity)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    runCatching { startActivity(launch) }
}

/**
 * What the page shows while it knows no apps at all (only on a first start, before Android's list is read).
 * A fast read shows nothing in between; only one that takes longer than [PLACEHOLDER_AFTER_MILLIS]
 * gets a quiet placeholder, never a "Loading…" line.
 */
object AppsLoading {
    const val PLACEHOLDER_AFTER_MILLIS = 400L

    fun showPlaceholder(known: Boolean, waitedMillis: Long): Boolean = !known && waitedMillis >= PLACEHOLDER_AFTER_MILLIS
}

/** Favourite tiles in a row: five across, large enough to read and hit from across the kitchen. */
private const val FAVOURITES_PER_ROW = 5
private val GridTile = 152.dp

/**
 * One page: the household's favourite apps as large tiles on top, then every installed app A to Z, with
 * a search field (the keyboard comes up only when it is tapped). Press and hold any app to pin or unpin
 * it; Edit shows the same as marks on every app, and arrows to reorder the favourites. [onLaunch] runs a
 * launch, or holds it for Android's unlock if the tablet locked meanwhile (another app never opens over
 * the lock screen).
 *
 * The list comes from [AppGraph.launcherApps], read when the app starts and kept up to date, so the page
 * draws at once. The selected rail item already names the page: there is no title, only a heading for TalkBack.
 */
@Composable
fun AppsScreen(graph: AppGraph, onLaunch: (launch: () -> Unit) -> Unit = { it() }) {
    val context = LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val apps by graph.launcherApps.apps.collectAsStateWithLifecycle()
    val iconsVersion by graph.appIcons.version.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    // Back leaves editing, then clears the search, before it leaves the screen.
    BackHandler(enabled = editing || query.isNotEmpty()) {
        if (editing) editing = false else {
            query = ""
            focus.clearFocus()
        }
    }
    fun update(transform: (List<String>) -> List<String>) = graph.settings.update { it.copy(favouriteApps = transform(it.favouriteApps)) }
    val appsTitle = stringResource(R.string.appsscreen_title)

    Column(Modifier.fillMaxSize().semantics { paneTitle = appsTitle }, verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        val list = apps
        if (list == null) {
            QuietPlaceholder()
            return@Column
        }
        val layout = AppsPage.layout(list, settings.favouriteApps, query)
        val pinned = settings.favouriteApps.toSet()
        val full = Favourites.present(settings.favouriteApps, list.map { it.key }.toSet()).size >= Favourites.MAX
        val open: (LauncherApp) -> Unit = { app -> onLaunch { context.launch(app) } }
        // Like another app: Android's unlock first when the tablet has locked meanwhile, and Android's own Settings
        // keeps asking for the tablet's PIN where it does.
        val openTabletSettings: () -> Unit = { onLaunch { TabletSettings.open(context) } }
        val toggle: (LauncherApp) -> Unit = { app -> update { Favourites.toggle(Favourites.present(it, list.map { a -> a.key }.toSet()), app.key) } }
        val icon: @Composable (LauncherApp, Dp) -> Unit = { app, size -> AppIcon(app, graph.appIcons, iconsVersion, size) }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // No visible title: the selected rail item already says Apps. TalkBack still gets the heading.
            Box(Modifier.size(1.dp).semantics { heading(); contentDescription = appsTitle })
            SearchField(query, { query = it }, Modifier.width(480.dp)) {
                focus.clearFocus()
                AppSearch.filter(list, query).singleOrNull()?.let(open)
            }
            Spacer(Modifier.weight(1f))
            // Android's own Settings is not a launcher app on the tablet: always here, through Android's unlock.
            if (!editing) TabletSettingsButton(openTabletSettings)
            if (list.isNotEmpty()) {
                if (editing) BigButton(stringResource(R.string.appsscreen_done)) { editing = false } else QuietButton(stringResource(R.string.appsscreen_edit)) { editing = true }
            }
        }

        val state = rememberLazyListState()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val columns = AppsPage.columns(maxWidth.value, GridTile.value)
                val cell: @Composable (LauncherApp, Modifier) -> Unit = { app, modifier ->
                    AppCell(app, icon, pinned = app.key in pinned, editing = editing, canPin = !full, modifier = modifier, onOpen = { open(app) }, onToggle = { toggle(app) })
                }
                LazyColumn(state = state, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    val results = layout.results
                    if (results != null) {
                        val offerSettings = TabletSettings.matches(query)
                        if (offerSettings) item { TabletSettingsResult(openTabletSettings) }
                        if (results.isEmpty()) {
                            if (!offerSettings) item { NoMatches(query) }
                        } else {
                            item { SectionLabel(pluralStringResource(R.plurals.appsscreen_results, results.size, results.size)) }
                            items(results.chunked(columns), key = { row -> "r:" + row.first().key }) { row -> GridRow(row, columns, cell) }
                        }
                    } else {
                        item {
                            FavouritesRow(
                                apps = layout.favourites,
                                anyApps = list.isNotEmpty(),
                                editing = editing,
                                full = full,
                                icon = icon,
                                onOpen = open,
                                onUnpin = toggle,
                                onMove = { app, by -> update { Favourites.move(Favourites.present(it, list.map { a -> a.key }.toSet()), app.key, by) } },
                            )
                        }
                        if (layout.all.isNotEmpty()) {
                            item { SectionLabel(stringResource(R.string.appsscreen_all_apps)) }
                            items(layout.all.chunked(columns), key = { row -> "a:" + row.first().key }) { row -> GridRow(row, columns, cell) }
                        }
                    }
                }
            }
            LazyScrollCue(state, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, modifier: Modifier, onSearch: () -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = modifier.heightIn(min = Dim.Touch),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text(stringResource(R.string.appsscreen_search), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Ink.TextSecondary) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { onChange("") }, modifier = Modifier.size(Dim.Touch)) { Icon(Icons.Default.Close, contentDescription = stringResource(R.string.appsscreen_clear_search)) } }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        shape = RoundedCornerShape(Dim.ControlRadius),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Ink.Card, focusedContainerColor = Ink.Card, unfocusedBorderColor = Ink.Outline),
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() })
}

/** A row of the A-to-Z grid; a short last row keeps the columns lined up. */
@Composable
private fun GridRow(row: List<LauncherApp>, columns: Int, cell: @Composable (LauncherApp, Modifier) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (app in row) cell(app, Modifier.weight(1f))
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

/**
 * The favourites, as large tiles five to a row. With none yet, a line that says how to add them, in
 * place of the tiles (the full list is right below, so the page is never empty).
 */
@Composable
private fun FavouritesRow(
    apps: List<LauncherApp>,
    anyApps: Boolean,
    editing: Boolean,
    full: Boolean,
    icon: @Composable (LauncherApp, Dp) -> Unit,
    onOpen: (LauncherApp) -> Unit,
    onUnpin: (LauncherApp) -> Unit,
    onMove: (LauncherApp, Int) -> Unit,
) {
    if (apps.isEmpty()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).cardEdge().padding(horizontal = 32.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Icon(Icons.Default.PushPin, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(40.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(if (anyApps) R.string.appsscreen_pin_most else R.string.appsscreen_none_installed), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(if (anyApps) R.string.appsscreen_pin_how else R.string.appsscreen_none_installed_detail),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Ink.TextSecondary,
                )
            }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (editing) {
            SectionLabel(stringResource(if (full) R.string.appsscreen_favourites_full else R.string.appsscreen_favourites, apps.size, Favourites.MAX))
        }
        for (row in apps.chunked(FAVOURITES_PER_ROW)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (app in row) {
                    val index = apps.indexOf(app)
                    FavouriteTile(
                        app, icon, editing, Modifier.weight(1f),
                        canMoveEarlier = index > 0, canMoveLater = index < apps.lastIndex,
                        onOpen = { onOpen(app) }, onUnpin = { onUnpin(app) }, onMove = { by -> onMove(app, by) },
                    )
                }
                repeat(FAVOURITES_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A favourite: a large tile that opens the app. While editing: unpin at its corner, and move earlier or later below. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavouriteTile(
    app: LauncherApp,
    icon: @Composable (LauncherApp, Dp) -> Unit,
    editing: Boolean,
    modifier: Modifier,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    onOpen: () -> Unit,
    onUnpin: () -> Unit,
    onMove: (Int) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Box(modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Dim.CardRadius))
                .background(Ink.Card)
                .cardEdge()
                .focusRing(Dim.CardRadius)
                .combinedClickable(
                    enabled = !editing,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.appsscreen_open, app.label),
                    onLongClickLabel = stringResource(R.string.appsscreen_unpin, app.label),
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onUnpin() },
                    onClick = onOpen,
                )
                .padding(top = 24.dp, bottom = if (editing) 8.dp else 24.dp, start = 16.dp, end = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            icon(app, 96.dp)
            Spacer(Modifier.height(16.dp))
            Text(app.label, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            if (editing) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = { onMove(-1) }, enabled = canMoveEarlier, modifier = Modifier.size(Dim.Touch)) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.appsscreen_move_earlier, app.label))
                    }
                    IconButton(onClick = { onMove(1) }, enabled = canMoveLater, modifier = Modifier.size(Dim.Touch)) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.appsscreen_move_later, app.label))
                    }
                }
            }
        }
        if (editing) {
            IconButton(
                onClick = onUnpin,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(48.dp),
            ) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(Ink.Text), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.appsscreen_unpin, app.label), tint = Ink.Background, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/**
 * An app in the A-to-Z grid. A tap opens it, or while editing pins or unpins it; press and hold pins or
 * unpins it at any time. While editing each one carries its mark: filled for pinned, an outline to add.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(
    app: LauncherApp,
    icon: @Composable (LauncherApp, Dp) -> Unit,
    pinned: Boolean,
    editing: Boolean,
    canPin: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val canToggle = pinned || canPin
    val pinLabel = stringResource(if (pinned) R.string.appsscreen_unpin else R.string.appsscreen_pin, app.label)
    val pinnedWord = stringResource(R.string.appsscreen_pinned)
    Column(
        modifier
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .focusRing()
            .combinedClickable(
                role = Role.Button,
                onClickLabel = if (editing) pinLabel else stringResource(R.string.appsscreen_open, app.label),
                onLongClickLabel = pinLabel.takeIf { canToggle },
                onLongClick = if (canToggle) { { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onToggle() } } else null,
                onClick = { if (!editing) onOpen() else if (canToggle) onToggle() },
            )
            .semantics { if (pinned) stateDescription = pinnedWord }
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            icon(app, 72.dp)
            if (editing) {
                val mark = Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-10).dp).size(28.dp).clip(CircleShape)
                if (pinned) {
                    Box(mark.background(Ink.Text), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Ink.Background, modifier = Modifier.size(18.dp))
                    }
                } else {
                    Box(mark.background(Ink.Card).border(2.dp, if (canPin) Ink.Text else Ink.Outline, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = if (canPin) Ink.Text else Ink.Outline, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(app.label, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** The page's way to Android's own Settings, beside Edit: a quiet button with the settings mark. */
@Composable
private fun TabletSettingsButton(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.heightIn(min = Dim.Touch).focusRing(Dim.Touch / 2)) {
        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(TabletSettings.LABEL))
    }
}

/** A search for "settings", "Wi-Fi" or the like: Android's Settings, first, as a card that says what it holds. */
@Composable
private fun TabletSettingsResult(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dim.CardRadius))
            .background(Ink.Card)
            .cardEdge()
            .focusRing(Dim.CardRadius)
            .clickable(role = Role.Button, onClickLabel = stringResource(TabletSettings.DESCRIPTION), onClick = onClick)
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Icon(Icons.Outlined.Settings, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(40.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(TabletSettings.LABEL), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.appsscreen_tablet_settings_detail), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
        }
    }
}

@Composable
private fun NoMatches(query: String) {
    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.appsscreen_no_match, query.trim()), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.appsscreen_no_match_detail), style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
    }
}

/** [ScrollCue] for a lazy list: a fade and "More below" while more apps lie below. */
@Composable
private fun LazyScrollCue(state: LazyListState, modifier: Modifier) {
    if (!state.canScrollForward) return
    Row(
        modifier.fillMaxWidth().height(48.dp).background(Brush.verticalGradient(listOf(Ink.Background.copy(alpha = 0f), Ink.Background, Ink.Background))),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.Bottom,
    ) {
        Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(24.dp))
        Text(stringResource(R.string.appsscreen_more_below), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
    }
}

/**
 * Nothing at all for a fast first read; after [AppsLoading.PLACEHOLDER_AFTER_MILLIS] faint tile shapes,
 * never words that flash.
 */
@Composable
private fun QuietPlaceholder() {
    var waited by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        delay(AppsLoading.PLACEHOLDER_AFTER_MILLIS)
        waited = AppsLoading.PLACEHOLDER_AFTER_MILLIS
    }
    if (!AppsLoading.showPlaceholder(known = false, waitedMillis = waited)) return
    val finding = stringResource(R.string.appsscreen_finding)
    Row(
        Modifier.fillMaxWidth().padding(top = Dim.Touch + Dim.Gap).semantics { contentDescription = finding },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        repeat(FAVOURITES_PER_ROW) {
            Box(Modifier.weight(1f).height(184.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card.copy(alpha = 0.5f)))
        }
    }
}

/** An app's icon, drawn at once when it is already decoded, otherwise faded in once it is. */
@Composable
private fun AppIcon(app: LauncherApp, icons: AppIcons, version: Int, size: Dp) {
    val bitmap by produceState(icons.cached(app.key), app.key, version) { value = icons.cached(app.key) ?: icons.get(app) }
    val alpha by animateFloatAsState(if (bitmap != null) 1f else 0f, Motion.spec(rememberMotion()), label = "icon")
    Box(Modifier.size(size)) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) }
    }
}
