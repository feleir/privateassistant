package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.R

// The few pieces every Settings page is built from: rows in a group, each one line of name, at most one
// line of help, and its value on the right. A whole row is the touch target; there is no "Open ›" label.

private val RowPadH = 24.dp
private val RowPadV = 12.dp
private val RowMin = 72.dp

/** Rows that belong together, on one raised surface, split by thin gaps of the page colour. */
@Composable
fun RowGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised), content = content)
}

@Composable
fun RowGap() = HorizontalDivider(thickness = 2.dp, color = Ink.Card)

/**
 * A row that opens a page: its name, at most one line of [hint], and its [value] ("4 rooms", "On").
 * The whole row is the button, and TalkBack hears "Lights, 8 lights".
 */
@Composable
fun NavRow(title: String, value: String?, hint: String? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = RowMin)
            .focusRing()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(start = RowPadH, end = 12.dp, top = RowPadV, bottom = RowPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (value != null) {
            Text(value, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 320.dp))
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(28.dp))
    }
}

/** A row that shows a value, or offers one action in its place (e.g. "Allow"). Not itself a button. */
@Composable
fun ValueRow(title: String, value: String?, hint: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = RowMin).semantics(mergeDescendants = action == null) {}
            .padding(start = RowPadH, end = if (action == null) 12.dp else RowPadH, top = RowPadV, bottom = RowPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (value != null) Text(value, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary, maxLines = 1, textAlign = TextAlign.End)
        // Values line up with those of the rows that open a page, whose arrow sits in this space.
        if (action == null) Spacer(Modifier.width(28.dp)) else action()
    }
}

/** A switch row inside a [RowGroup]; one focus stop that announces its state. */
@Composable
fun SwitchRow(title: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = RowMin)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = RowPadH, vertical = RowPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** The way back from a page to its group, above the page's title. */
@Composable
fun BackLink(to: String, onClick: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.settingsparts_back_to, to), onClick = onClick)
            .padding(end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(28.dp))
        Text(to, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary)
    }
}

/** A longer explanation, folded away behind a small "About this" until it is asked for. */
@Composable
fun MoreInfo(text: String, label: String = stringResource(R.string.settingsparts_about_this)) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    val shownWord = stringResource(if (open) R.string.settingsparts_shown else R.string.settingsparts_hidden)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(Dim.ControlRadius))
                .focusRing()
                .clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = shownWord }
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
        }
        if (open) Note(text)
    }
}

/** A small count beside a group's name, in the text colour: noticeable without the alarm of red. */
@Composable
fun CountBadge(count: Int) {
    val needs = pluralStringResource(R.plurals.settingsparts_things_need_you, count, count)
    Box(
        Modifier.heightIn(min = 28.dp).widthIn(min = 28.dp).clip(RoundedCornerShape(14.dp)).background(Ink.Text).padding(horizontal = 8.dp)
            .semantics { contentDescription = needs },
        contentAlignment = Alignment.Center,
    ) {
        Text("$count", style = MaterialTheme.typography.labelMedium, color = Ink.Background)
    }
}
