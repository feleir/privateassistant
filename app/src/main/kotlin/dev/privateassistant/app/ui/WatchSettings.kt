package dev.privateassistant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.data.StoredKey
import dev.privateassistant.core.watch.WatchOnTv
import dev.privateassistant.core.watch.WatchProblem
import dev.privateassistant.core.watch.said

/**
 * Settings → Your home → What to watch (docs/TV.md): the switch, the household's Watchmode key (shown only as "•••• "
 * and its last four characters, with Replace and Remove), the country, and the optional OK on a profile screen.
 *
 * The key typed or pasted here is kept in plain `remember`, never `rememberSaveable`, so it is not written into the
 * activity's saved state; the field masks it, and it is cleared once saved.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WatchSettingsPage(graph: AppGraph) {
    val watch = graph.whatToWatch
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val key by watch.vault.state.collectAsStateWithLifecycle()
    var replacing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    Text(stringResource(R.string.watch_settings_intro), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    RowGroup {
        SwitchRow(stringResource(R.string.watch_switch), settings.watchOnline, stringResource(R.string.watch_switch_hint)) { watch.setOn(it) }
    }

    SubHeading(stringResource(R.string.watch_key_heading))
    when (val k = key) {
        is StoredKey.Stored -> {
            RowGroup { ValueRow(stringResource(R.string.watch_key_title), stringResource(R.string.watch_key_masked, k.last4), hint = stringResource(R.string.watch_key_stored_hint)) }
            if (!replacing) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    QuietButton(stringResource(R.string.watch_key_replace)) { replacing = true; saved = false }
                    ConfirmButton(stringResource(R.string.watch_key_remove), stringResource(R.string.watch_key_remove_question), stringResource(R.string.watch_key_remove)) {
                        watch.removeKey()
                        saved = false
                    }
                }
            }
        }
        StoredKey.Unreadable -> Problem(WatchProblem.KEY_UNREADABLE.said())
        StoredKey.None -> Note(stringResource(R.string.watch_key_none))
    }
    if (key !is StoredKey.Stored || replacing) {
        KeyEntry(
            onSave = { text ->
                watch.storeKey(text).also { ok -> if (ok) { replacing = false; saved = true } }
            },
            onCancel = if (key is StoredKey.Stored) ({ replacing = false }) else null,
        )
    }
    if (saved) Text(stringResource(R.string.watch_key_saved), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Note(stringResource(R.string.watch_key_how))

    SubHeading(stringResource(R.string.watch_country_heading))
    // The countries tv/watch-links.json lists, by their names in the tablet's language.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (code in watch.links.countries) ChoiceChip(countryName(code), watch.country == code, { watch.setCountry(code) })
    }
    Note(stringResource(R.string.watch_country_note))

    SubHeading(stringResource(R.string.watch_tv_heading))
    RowGroup {
        SwitchRow(
            stringResource(R.string.watch_press_ok), settings.watchPressOk,
            stringResource(R.string.watch_press_ok_hint, (WatchOnTv.PROFILE_OK_DELAY_MILLIS / 1000).toInt()),
        ) { watch.setPressOk(it) }
    }
    WatchmodeCredit()
}

/**
 * The key's field: masked, no suggestions, pasted or typed. [onSave] answers whether it was taken; a refusal says why
 * in a fixed sentence and keeps the field.
 */
@Composable
private fun KeyEntry(onSave: (String) -> Boolean, onCancel: (() -> Unit)?) {
    var text by remember { mutableStateOf("") }
    var refused by remember { mutableStateOf(false) }
    fun save() {
        if (text.isBlank()) return
        if (onSave(text)) text = "" else refused = true
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; refused = false },
        label = { Text(stringResource(R.string.watch_key_field)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save() }),
        modifier = Modifier.fillMaxWidth(),
    )
    if (refused) Problem(stringResource(R.string.watch_key_invalid))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BigButton(stringResource(R.string.watch_key_save), enabled = text.isNotBlank()) { save() }
        if (onCancel != null) QuietButton(stringResource(R.string.watch_key_cancel)) { text = ""; onCancel() }
    }
}

/** The row on Settings → Your home → TV that opens this page: "Off", or "On · Switzerland". */
@Composable
internal fun WatchSettingsRow(graph: AppGraph, onClick: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val value = if (settings.watchOnline) stringResource(R.string.watch_row_on, countryName(graph.whatToWatch.country)) else stringResource(R.string.watch_row_off)
    RowGroup { NavRow(stringResource(R.string.settingsnav_section_watch), value, hint = stringResource(R.string.watch_row_hint), onClick = onClick) }
}
