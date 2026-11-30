package dev.privateassistant.app.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.TvApps

/**
 * Settings → TV, below the paired TV: the household's TV apps. They are learned from what the TV shows,
 * and their names are what the remote's buttons and voice use. Rename, hide, remove, or add an app the TV has: picked
 * from [TvAppCatalog] (every app it knows that is not on the list yet, never a launcher), or typed by name or package,
 * for an app the box has not reported since it was paired (the remote protocol cannot list installed apps).
 * [standalone] is Settings → Your home → TV apps, a page of its own with its title above; otherwise it follows the
 * paired TV in setup.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvAppsSection(graph: AppGraph, standalone: Boolean = false) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val apps = settings.home.tvApps
    fun edit(transform: (List<TvApp>) -> List<TvApp>) = graph.settings.update { it.copy(home = it.home.copy(tvApps = transform(it.home.tvApps))) }

    if (standalone) {
        Note(stringResource(R.string.tvappspage_note_standalone))
    } else {
        HorizontalDivider(color = Ink.Hairline)
        Text(SettingsSection.TV_APPS.title, style = MaterialTheme.typography.headlineSmall)
        Note(stringResource(R.string.tvappspage_note))
    }
    // Most recent first, in the order they had when the page was opened: rows never jump under a finger.
    val order = remember { apps.sortedByDescending { it.lastUsedAt }.map { it.packageName } }
    val rows = apps.sortedWith(compareBy<TvApp> { order.indexOf(it.packageName).let { i -> if (i < 0) -1 else i } }.thenByDescending { it.lastUsedAt })
    if (rows.isEmpty()) Text(stringResource(R.string.tvappspage_none), style = MaterialTheme.typography.bodyLarge)
    val now = AppClock.millis()
    for (app in rows) {
        TvAppRow(
            app, now,
            onRename = { name -> edit { TvApps.rename(it, app.packageName, name) } },
            onHidden = { hidden -> edit { TvApps.setHidden(it, app.packageName, hidden) } },
            onRemove = { edit { TvApps.remove(it, app.packageName) } },
        )
    }

    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    fun add(nameOrPackage: String) {
        val next = TvApps.add(graph.settings.value.home.tvApps, nameOrPackage, AppClock.millis())
        if (next == null) {
            problem = context.getString(R.string.tvappspage_unknown_app, nameOrPackage.trim())
        } else {
            edit { next }
            problem = null
            text = ""
        }
    }
    Text(stringResource(R.string.tvappspage_add_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    Note(stringResource(R.string.tvappspage_add_note))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = text, onValueChange = { text = it; problem = null },
            label = { Text(stringResource(R.string.tvappspage_add_label)) }, singleLine = true, modifier = Modifier.weight(1f),
        )
        BigButton(stringResource(R.string.tvappspage_add), enabled = text.isNotBlank()) { add(text) }
    }
    Problem(problem)
    // Every app the catalog knows that is not on the list yet; typing narrows them.
    val typed = TvApps.key(text)
    val suggestions = TvAppCatalog.choices(apps)
        .filter { e -> typed.isEmpty() || (listOf(e.name) + e.aliases).any { TvApps.key(it).contains(typed) } }
    if (suggestions.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (e in suggestions) ChoiceChip(e.name, false, { add(e.name) })
        }
    }
}

@Composable
private fun TvAppRow(app: TvApp, now: Long, onRename: (String) -> Unit, onHidden: (Boolean) -> Unit, onRemove: () -> Unit) {
    var renaming by remember(app.packageName) { mutableStateOf(false) }
    var newName by remember(app.packageName) { mutableStateOf(app.name) }
    BackHandler(enabled = renaming) { renaming = false; newName = app.name }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (renaming) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text(stringResource(R.string.tvappspage_app_name)) }, singleLine = true, modifier = Modifier.weight(1f))
                BigButton(stringResource(R.string.tvappspage_save), enabled = newName.isNotBlank()) { onRename(newName); renaming = false }
                QuietButton(stringResource(R.string.tvappspage_cancel)) { renaming = false; newName = app.name }
            }
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(app.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (app.hidden) Ink.TextSecondary else Ink.Text)
                Text(
                    (if (app.hidden) stringResource(R.string.tvappspage_hidden) else lastUsed(LocalContext.current, app.lastUsedAt, now)) + " · " + app.packageName,
                    style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            QuietButton(stringResource(R.string.tvappspage_rename)) { newName = app.name; renaming = true }
            QuietButton(stringResource(if (app.hidden) R.string.tvappspage_show else R.string.tvappspage_hide)) { onHidden(!app.hidden) }
            // Not asked twice: a removed app comes back by itself the next time the TV shows it.
            QuietButton(stringResource(R.string.tvappspage_remove), onClick = onRemove)
        }
    }
}

/** "Opened today", "Opened yesterday", "Opened 3 days ago"; "Not opened yet" for one added by hand. */
internal fun lastUsed(context: Context, at: Long, now: Long): String {
    if (at <= 0L) return context.getString(R.string.tvappspage_not_opened)
    val zone = java.time.ZoneId.systemDefault()
    fun day(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(day(at), day(now)).coerceAtLeast(0L)
    return when (days) {
        0L -> context.getString(R.string.tvappspage_opened_today)
        1L -> context.getString(R.string.tvappspage_opened_yesterday)
        else -> context.resources.getQuantityString(R.plurals.tvappspage_opened_days_ago, days.toInt(), days.toInt())
    }
}
