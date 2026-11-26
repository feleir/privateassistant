package dev.privateassistant.app.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.data.AppIcons
import dev.privateassistant.app.data.LauncherApp
import kotlinx.coroutines.delay

private fun Context.launch(app: LauncherApp) {
    val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setClassName(app.packageName, app.activity)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    runCatching { startActivity(launch) }
}

private enum class AppsView { FAVOURITES, ALL, CHOOSE }

/**
 * What the page shows while it knows no apps at all (only on a first start, before Android's list is read).
 * A fast read shows nothing in between; only one that takes longer than [PLACEHOLDER_AFTER_MILLIS]
 * gets a quiet placeholder, never a "Loading…" line.
 */
object AppsLoading {
    const val PLACEHOLDER_AFTER_MILLIS = 400L

    fun showPlaceholder(known: Boolean, waitedMillis: Long): Boolean = !known && waitedMillis >= PLACEHOLDER_AFTER_MILLIS
}

/**
 * The household's few apps as large tiles, like a TV home screen. Everything
 * else installed on the tablet stays one tap away under "All apps", so this
 * launcher can still fully replace the stock one. [onLaunch] runs a launch, or holds it for Android's
 * unlock if the tablet locked meanwhile (another app never opens over the lock screen).
 *
 * The list comes from [AppGraph.launcherApps], read when the app starts and kept up to date, so the page
 * draws at once. The selected rail item already names the page; its title is there for TalkBack only.
 */
@Composable
fun AppsScreen(graph: AppGraph, onLaunch: (launch: () -> Unit) -> Unit = { it() }) {
    val context = LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val apps by graph.launcherApps.apps.collectAsStateWithLifecycle()
    val iconsVersion by graph.appIcons.version.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(AppsView.FAVOURITES) }
    // Back from All apps or Choose returns to the tiles before it leaves the screen.
    BackHandler(enabled = view != AppsView.FAVOURITES) { view = AppsView.FAVOURITES }
    fun update(transform: (List<String>) -> List<String>) = graph.settings.update { it.copy(favouriteApps = transform(it.favouriteApps)) }

    Column(Modifier.fillMaxSize().semantics { paneTitle = "Apps" }, verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        val list = apps
        if (list == null) {
            QuietPlaceholder()
            return@Column
        }
        val byKey = remember(list) { list.associateBy { it.key } }
        val chosen = Favourites.present(settings.favouriteApps, byKey.keys).mapNotNull { byKey[it] }
        val icon: @Composable (LauncherApp, Dp) -> Unit = { app, size -> AppIcon(app, graph.appIcons, iconsVersion, size) }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when (view) {
                AppsView.FAVOURITES -> {
                    // No visible title: the selected rail item already says Apps. TalkBack still gets the heading.
                    Box(Modifier.weight(1f).heightIn(min = Dim.Touch).semantics { heading(); contentDescription = "Apps" })
                    if (chosen.isNotEmpty()) QuietButton("Choose apps") { view = AppsView.CHOOSE }
                    QuietButton("All apps") { view = AppsView.ALL }
                }
                else -> {
                    Text(
                        if (view == AppsView.ALL) "All apps" else "Choose your apps",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    BigButton("Done") { view = AppsView.FAVOURITES }
                }
            }
        }

        when (view) {
            AppsView.FAVOURITES ->
                if (chosen.isEmpty()) EmptyFavourites(hasApps = list.isNotEmpty()) { view = AppsView.CHOOSE }
                else FavouriteTiles(chosen, icon) { app -> onLaunch { context.launch(app) } }
            AppsView.ALL ->
                if (list.isEmpty()) Note("No other apps are installed on this tablet.")
                else AllApps(list, icon) { app -> onLaunch { context.launch(app) } }
            AppsView.CHOOSE -> ChooseApps(
                list = list,
                chosen = chosen,
                icon = icon,
                onToggle = { app, on -> update { if (on) Favourites.add(it, app.key) else Favourites.remove(it, app.key) } },
                onMove = { app, by -> update { Favourites.move(Favourites.present(it, byKey.keys), app.key, by) } },
            )
        }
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
    Row(
        Modifier.fillMaxWidth().padding(top = Dim.Touch + Dim.Gap + 16.dp).semantics { contentDescription = "Finding your apps" },
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        repeat(5) {
            Box(Modifier.weight(1f).height(200.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card.copy(alpha = 0.5f)))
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

@Composable
private fun EmptyFavourites(hasApps: Boolean, onChoose: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.widthIn(max = 560.dp)) {
            Icon(Icons.Default.Apps, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(56.dp))
            Text("Pick the apps you use", style = MaterialTheme.typography.headlineMedium)
            Text(
                if (hasApps) "They appear here as large tiles. Everything else stays under All apps."
                else "No other apps are installed on this tablet yet.",
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.TextSecondary,
                textAlign = TextAlign.Center,
            )
            if (hasApps) BigButton("Choose apps", onClick = onChoose)
        }
    }
}

/** Large rounded tiles, at most five to a row, centred: read and hit from across the kitchen. */
@Composable
private fun FavouriteTiles(apps: List<LauncherApp>, icon: @Composable (LauncherApp, Dp) -> Unit, onOpen: (LauncherApp) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(200.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
    ) {
        items(apps, key = { it.key }) { app ->
            Column(
                Modifier
                    .clip(RoundedCornerShape(Dim.CardRadius))
                    .background(Ink.Card)
                    .cardEdge()
                    .clickable(role = Role.Button, onClickLabel = "Open ${app.label}") { onOpen(app) }
                    .padding(vertical = 24.dp, horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                icon(app, 112.dp)
                Spacer(Modifier.height(16.dp))
                Text(app.label, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun AllApps(apps: List<LauncherApp>, icon: @Composable (LauncherApp, Dp) -> Unit, onOpen: (LauncherApp) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(140.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(apps, key = { it.key }) { app ->
            Column(
                Modifier
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .clickable(role = Role.Button, onClickLabel = "Open ${app.label}") { onOpen(app) }
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                icon(app, 80.dp)
                Spacer(Modifier.height(8.dp))
                Text(app.label, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * Left: the chosen apps in the order they appear, with buttons to move or remove each.
 * Right: every installed app with a tick box. Buttons rather than dragging, so it works with a shaky hand.
 */
@Composable
private fun ChooseApps(
    list: List<LauncherApp>,
    chosen: List<LauncherApp>,
    icon: @Composable (LauncherApp, Dp) -> Unit,
    onToggle: (LauncherApp, Boolean) -> Unit,
    onMove: (LauncherApp, Int) -> Unit,
) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Shown on the Apps screen (${chosen.size} of ${Favourites.MAX})", style = MaterialTheme.typography.titleMedium)
            if (chosen.isEmpty()) Note("Tick apps on the right to add them.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(chosen, key = { it.key }) { app ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        icon(app, 40.dp)
                        Text(app.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val index = chosen.indexOf(app)
                        IconButton(onClick = { onMove(app, -1) }, enabled = index > 0, modifier = Modifier.size(Dim.Touch)) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Move ${app.label} earlier")
                        }
                        IconButton(onClick = { onMove(app, 1) }, enabled = index < chosen.lastIndex, modifier = Modifier.size(Dim.Touch)) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Move ${app.label} later")
                        }
                        IconButton(onClick = { onToggle(app, false) }, modifier = Modifier.size(Dim.Touch)) {
                            Icon(Icons.Default.Close, contentDescription = "Remove ${app.label}")
                        }
                    }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Installed apps", style = MaterialTheme.typography.titleMedium)
            val full = chosen.size >= Favourites.MAX
            if (full) Note("That's the most the screen shows. Remove one to add another.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(list, key = { it.key }) { app ->
                    val on = chosen.any { it.key == app.key }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = Dim.Touch)
                            .clip(RoundedCornerShape(Dim.ControlRadius))
                            .toggleable(value = on, enabled = on || !full, role = Role.Checkbox) { onToggle(app, it) }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        icon(app, 40.dp)
                        Text(app.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Checkbox(checked = on, onCheckedChange = null, enabled = on || !full)
                    }
                }
            }
        }
    }
}

