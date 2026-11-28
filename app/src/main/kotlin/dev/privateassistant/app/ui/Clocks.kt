package dev.privateassistant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.ClockStyle
import java.time.temporal.TemporalAccessor

/**
 * How the screens write a time (Settings → Your home → Units and clock): every clock and time on screen goes through it. Provided
 * from [AppGraph.clockFormat] at the root ([ProvideClockFormat]); without it (a test that draws one screen) it is
 * [ClockFormat.current], which the app keeps equal.
 */
val LocalClockFormat = compositionLocalOf { ClockFormat.current }

@Composable
fun ProvideClockFormat(graph: AppGraph, content: @Composable () -> Unit) {
    val format by graph.clockFormat.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalClockFormat provides format, content = content)
}

/**
 * A big clock: the digits in [style], and in 12-hour the am/pm marker beside them at under half the size, so "7:05 PM"
 * reads as a clock and still fits where "19:05" did. Read aloud as one time.
 */
@Composable
fun ClockText(at: TemporalAccessor, style: TextStyle, color: Color = Color.Unspecified, modifier: Modifier = Modifier) {
    val format = LocalClockFormat.current
    val (digits, marker) = format.clockParts(at)
    if (marker == null) {
        Text(digits, style = style, color = color, maxLines = 1, modifier = modifier)
        return
    }
    val spoken = format.clock(at)
    Row(modifier.clearAndSetSemantics { contentDescription = spoken }) {
        Text(digits, style = style, color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
        Text(" $marker", style = style.copy(fontSize = style.fontSize * 0.4f), color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
    }
}

/** Settings → Your home → Units and clock, in the words of its choices. "Like the tablet" says which the tablet uses now. */
@Composable
fun ClockStyle.label(tabletUses24Hour: Boolean): String = when (this) {
    ClockStyle.TABLET -> stringResource(R.string.clocks_like_the_tablet, hourWord(tabletUses24Hour))
    ClockStyle.H24 -> hourWord(true)
    ClockStyle.H12 -> hourWord(false)
}

/** "24-hour" or "12-hour". */
@Composable
private fun hourWord(uses24Hour: Boolean): String = stringResource(if (uses24Hour) R.string.clocks_24_hour else R.string.clocks_12_hour)

/** What the "Units and clock" row on Your home says under its name. */
val UNITS_HINT: String
    @Composable get() = stringResource(R.string.clocks_units_hint)

/** Whether the tablet's own clock is 24-hour right now (Android's setting, else its language's habit). */
@Composable
private fun tabletUses24Hour(): Boolean = android.text.format.DateFormat.is24HourFormat(LocalContext.current)

/** The clock choice in words; [short] says only what it comes to ("24-hour"), for a row's value. */
@Composable
fun clockSummary(key: String, short: Boolean = false): String {
    val style = ClockStyle.fromKey(key)
    val tablet24 = tabletUses24Hour()
    if (!short) return style.label(tablet24)
    return hourWord(ClockFormat(style, tabletUses24Hour = { tablet24 }).uses24Hour)
}

/**
 * Settings → Your home → Units and clock, its Clock part: 24-hour or 12-hour, or like the tablet. Every clock on screen and every time it says
 * follows it: the home clocks, alarms, reminders, routines, "what time is it?".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClockOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val chosen = ClockStyle.fromKey(settings.clockFormat)
    val tablet24 = tabletUses24Hour()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (style in ClockStyle.entries) {
            ChoiceChip(style.label(tablet24), chosen == style, { graph.settings.update { it.copy(clockFormat = style.key) } })
        }
    }
    // An example in the chosen form, so the choice is seen as well as named.
    val example = ClockFormat(chosen, tabletUses24Hour = { tablet24 })
    Note(stringResource(R.string.clocks_example, example.time(EXAMPLE_TIME)))
}

/** Half past seven in the evening: 19:30 or 7:30 PM, plainly different. */
private val EXAMPLE_TIME = java.time.LocalTime.of(19, 30)
