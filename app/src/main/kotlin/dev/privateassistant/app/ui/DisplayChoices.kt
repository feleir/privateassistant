package dev.privateassistant.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import kotlin.math.sin

/*
 * Settings → Display → Home layout and Voice feedback, chosen by eye as the theme is: each choice is a card with a
 * small picture of the tablet's screen showing that choice, its name under it, and the chosen one ringed and ticked.
 * The pictures are drawn, not stored: Home's blocks sit where the layout code puts them ([HomeGeometry]), and the
 * voice feedback uses the real drawing ([washOrb], [edgeBand], [waveform]) and colours, all in the current theme.
 */

/** Settings → Display → Home layout: what Home puts first. Every layout has the same rooms, scenes, timers and lists. */
@Composable
fun HomeLayoutOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val layout = HomeLayout.fromKey(settings.homeLayout)
    PictureChoices(HomeLayout.entries) { option, modifier ->
        PictureChoice(
            option.label, layout == option, modifier, description = option.description,
            onClick = { graph.settings.update { it.copy(homeLayout = option.key) } },
        ) { HomeLayoutPicture(option) }
    }
    Note(layout.description)
}

/** Settings → Display → Voice feedback: how the screen shows a voice request, each drawn over this home's own layout. */
@Composable
fun VoiceFeedbackOptions(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val feedback = VoiceFeedbackStyle.fromKey(settings.voiceFeedback)
    val home = HomeLayout.fromKey(settings.homeLayout)
    PictureChoices(VoiceFeedbackStyle.entries) { style, modifier ->
        PictureChoice(
            style.label, feedback == style, modifier,
            detail = stringResource(R.string.displaychoices_recommended).takeIf { style == VoiceFeedbackStyle.DEFAULT },
            description = style.description,
            onClick = { graph.settings.update { it.copy(voiceFeedback = style.key) } },
        ) { VoiceFeedbackPicture(style, home) }
    }
    Note(feedback.description)
}

/**
 * Cards side by side, as many as fit at [minWidth] each (all of them on the tablet), wrapping onto more rows when
 * the page is narrow. Cards in a row share its width and its height.
 */
@Composable
internal fun <T> PictureChoices(options: List<T>, minWidth: Dp = 144.dp, card: @Composable RowScope.(T, Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 12.dp
        val columns = ((maxWidth + gap) / (minWidth + gap)).toInt().coerceIn(1, options.size.coerceAtLeast(1))
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in options.chunked(columns)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (option in row) card(option, Modifier.weight(1f).fillMaxHeight())
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * One choice shown by eye: its [picture], then its name, the chosen one with a thick ring in the text colour and a
 * tick (so "chosen" never rests on colour alone). The whole card is one radio button; with a [description], that is
 * what a screen reader says for it, after the name.
 */
@Composable
internal fun PictureChoice(
    name: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    detail: String? = null,
    description: String? = null,
    onClick: () -> Unit,
    picture: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(Dim.ControlRadius)
    Column(
        modifier
            .clip(shape)
            .background(Ink.Raised)
            .then(if (selected) Modifier.border(3.dp, Ink.Text, shape) else Modifier)
            .focusRing()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .then(
                if (description == null) Modifier
                else Modifier.semantics { contentDescription = listOfNotNull(name, detail, description).joinToString(". ") },
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        picture()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // The tick is decoration for a screen reader: the card already announces "selected".
            if (selected) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The tablet's screen in landscape, in dp: the pictures are laid out at this size and then scaled down to fit. */
private val ScreenWidth = 1280.dp
private val ScreenHeight = 800.dp

/**
 * A small picture of the whole screen. [content] is laid out at the tablet's own size, so it can use the real
 * measures (a 72 dp bar, a 152 dp row of tiles), and is then drawn scaled to the card's width. It is only a
 * picture: nothing in it can be touched or is read out.
 */
@Composable
private fun MiniScreen(content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(ScreenWidth / ScreenHeight)
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Background)
            .clearAndSetSemantics {},
    ) {
        Box(
            Modifier.layout { measurable, constraints ->
                val full = measurable.measure(Constraints.fixed(ScreenWidth.roundToPx(), ScreenHeight.roundToPx()))
                val scale = constraints.maxWidth / full.width.toFloat()
                layout(constraints.maxWidth, constraints.maxHeight) {
                    full.placeWithLayer(0, 0) {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0f)
                    }
                }
            },
            content = content,
        )
    }
}

// ---- Home ----

/** Home arranged as [layout], in a moment every layout shows: two rooms lit of four, a timer running, an alarm and a list. */
@Composable
internal fun HomeLayoutPicture(layout: HomeLayout) {
    MiniScreen { MiniHome(layout, listening = false) }
}

/** The rail, Home in [layout] and the assistant bar, as [AppRoot] arranges them. */
@Composable
private fun MiniHome(layout: HomeLayout, listening: Boolean) {
    Row(Modifier.fillMaxSize().background(Ink.Background)) {
        MiniRail()
        Column(
            Modifier.weight(1f).fillMaxHeight().padding(end = Dim.Pad, top = Dim.Pad, bottom = Dim.Gap),
            verticalArrangement = Arrangement.spacedBy(Dim.Gap),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // Exhaustive, so a new layout cannot be offered without a picture.
                when (layout) {
                    HomeLayout.CLASSIC -> MiniClassic()
                    HomeLayout.CLOCK_FIRST -> MiniClockFirst()
                    HomeLayout.BANDS -> MiniBands()
                }
            }
            MiniAssistantBar(listening)
        }
    }
}

/** The sample rooms: lit or not. */
private val SampleRooms = listOf(true, true, false, false)

/** Rooms first: the clock's column, then scenes, the room cards two by two and the TV. */
@Composable
private fun MiniClassic() {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
        Column(Modifier.width(HomeGeometry.ClassicClockColumn).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            MiniClockFace(digits = 80.dp)
            MiniTimer(Modifier.fillMaxWidth())
            MiniAgenda(Modifier.fillMaxWidth(), list = false)
            MiniAgenda(Modifier.fillMaxWidth(), list = true)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            MiniScenes(height = 64.dp)
            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                for (pair in SampleRooms.chunked(2)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                        for (on in pair) MiniRoomCard(on, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            MiniTv()
        }
    }
}

/** Clock first: the large clock and what is happening on the reading side; the strip, scenes and room rows beside it. */
@Composable
private fun MiniClockFirst() {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(HomeGeometry.ClockFirstGap)) {
        Column(Modifier.weight(HomeGeometry.ClockFirstReading).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Pad)) {
            MiniClockFace(digits = 130.dp)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MiniTimer(Modifier.fillMaxWidth())
                MiniAgenda(Modifier.fillMaxWidth(), list = false)
                MiniAgenda(Modifier.fillMaxWidth(), list = true)
            }
        }
        Column(Modifier.weight(HomeGeometry.ClockFirstActing).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            MiniChips()
            MiniScenes(height = Dim.Touch, wrap = true)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (on in SampleRooms) MiniRoomRow(on)
            }
        }
    }
}

/** Bands: the time across the top, today under it, then the strip, the scenes and one row of room tiles. */
@Composable
private fun MiniBands() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dim.Pad * 2)) {
            MiniClock(130.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MiniLine(400.dp, 26.dp, Ink.TextSecondary)
                MiniWeather()
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalAlignment = Alignment.CenterVertically) {
            MiniTimer(Modifier.weight(1f))
            MiniAgenda(Modifier.weight(1f), list = false)
            MiniAgenda(Modifier.weight(1f), list = true)
        }
        MiniChips()
        MiniScenes(height = Dim.Touch)
        Row(Modifier.fillMaxWidth().height(HomeGeometry.BandsTiles), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (on in SampleRooms) MiniRoomTile(on, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** A line of text, drawn as a rounded bar of its cap height. */
@Composable
private fun MiniLine(width: Dp, height: Dp, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(width, height).clip(RoundedCornerShape(height / 2)).background(color))
}

/** The time as four outlined figures and a colon, [digits] tall, in a light weight as the clock is. */
@Composable
private fun MiniClock(digits: Dp) {
    val stroke = digits * 0.09f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(digits * 0.14f)) {
        for (i in 0 until 4) {
            if (i == 2) {
                Column(verticalArrangement = Arrangement.spacedBy(digits * 0.3f)) {
                    repeat(2) { Box(Modifier.size(stroke * 1.4f).clip(CircleShape).background(Ink.Text)) }
                }
            }
            Box(Modifier.size(digits * 0.56f, digits).border(stroke, Ink.Text, RoundedCornerShape(digits * 0.28f)))
        }
    }
}

/** The clock, the date and the weather, as [ClockFace] stacks them. */
@Composable
private fun MiniClockFace(digits: Dp) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(vertical = digits * 0.15f)) { MiniClock(digits) }
        MiniLine(340.dp, 24.dp, Ink.TextSecondary)
        Spacer(Modifier.height(8.dp))
        MiniWeather()
    }
}

@Composable
private fun MiniWeather() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(48.dp, 32.dp).border(4.dp, Ink.Text, RoundedCornerShape(16.dp)))
        MiniLine(56.dp, 30.dp, Ink.Text)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MiniLine(180.dp, 20.dp, Ink.Text)
            MiniLine(120.dp, 20.dp, Ink.TextSecondary)
        }
    }
}

/** A running timer: its name and figures in the timer's green, and Stop. */
@Composable
private fun MiniTimer(modifier: Modifier) {
    Row(
        modifier.height(112.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).padding(start = 28.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MiniLine(72.dp, 16.dp, Ink.Timer)
            MiniLine(140.dp, 40.dp, Ink.Timer)
        }
        MiniPill(88.dp, Ink.Text)
    }
}

/** An alarm today, or the shopping list with its Add. */
@Composable
private fun MiniAgenda(modifier: Modifier, list: Boolean) {
    Row(
        modifier.height(if (list) 72.dp else 64.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).padding(start = 28.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (list) Box(Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(Ink.Text))
        else Box(Modifier.size(28.dp).border(4.dp, Ink.Timer, CircleShape))
        MiniLine(if (list) 160.dp else 200.dp, 18.dp, Ink.Text, Modifier.weight(1f, fill = false))
        if (list) {
            Spacer(Modifier.weight(1f))
            MiniPill(112.dp, Ink.Text)
        }
    }
}

/** A button-shaped block: Stop, Add, Type and the like. */
@Composable
private fun MiniPill(width: Dp, color: Color, height: Dp = Dim.Touch, outline: Boolean = false) {
    val shape = RoundedCornerShape(height / 2)
    Box(Modifier.size(width, height).clip(shape).then(if (outline) Modifier.border(2.dp, color, shape) else Modifier.background(color)))
}

/** The scenes, then the TV and All lights off at the end (on a line of their own where the column is narrow). */
@Composable
private fun MiniScenes(height: Dp, wrap: Boolean = false) {
    @Composable fun RowScope.Scenes() {
        for (w in listOf(180.dp, 130.dp, 120.dp)) MiniScene(w, height)
    }
    @Composable fun RowScope.Actions() {
        MiniScene(104.dp, height)
        MiniScene(190.dp, height)
    }
    if (wrap) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Scenes() }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Actions() }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Scenes()
            Spacer(Modifier.weight(1f))
            Actions()
        }
    }
}

@Composable
private fun MiniScene(width: Dp, height: Dp) {
    Row(
        Modifier.size(width, height).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)).background(Ink.Text))
        MiniLine(width - 84.dp, 18.dp, Ink.Text)
    }
}

/** The quiet connection strip: three outlined chips in secondary ink. */
@Composable
private fun MiniChips() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (w in listOf(176.dp, 128.dp, 148.dp)) {
            val shape = RoundedCornerShape(Dim.ControlRadius)
            Row(
                Modifier.size(w, 48.dp).clip(shape).border(1.dp, Ink.Hairline, shape).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(20.dp).border(3.dp, Ink.TextSecondary, CircleShape))
                MiniLine(w - 76.dp, 16.dp, Ink.TextSecondary)
            }
        }
    }
}

/** A light switch, drawn: on is the lit thumb on the right. */
@Composable
private fun MiniSwitch(on: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier.size(64.dp, 36.dp).clip(shape)
            .then(if (on) Modifier.background(if (Ink.palette.night) Ink.LitControl else Ink.OnLight) else Modifier.border(2.dp, Ink.Outline, shape))
            .padding(4.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(if (on) 28.dp else 20.dp).clip(CircleShape).background(if (on) litAccent else Ink.Outline)) }
}

/** Rooms first's card: a lit room is filled, with brightness − / + along its foot; an off room is the plain card. */
@Composable
private fun MiniRoomCard(on: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(Dim.CardRadius)
    val ink = if (on) Ink.OnLight else Ink.Text
    val control = if (on) Ink.LitControl else Ink.Raised
    val edge = if (on) Ink.LitEdge else null
    Column(
        modifier.clip(shape).background(if (on) Ink.LightOn else Ink.Card)
            .then(if (edge != null) Modifier.border(2.dp, edge, shape) else Modifier)
            .padding(20.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.padding(top = 8.dp).size(40.dp).clip(RoundedCornerShape(8.dp)).background(ink))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MiniLine(170.dp, 28.dp, ink, Modifier.padding(top = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniSwitch(on)
                    MiniLine(96.dp, 20.dp, ink)
                }
            }
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(control))
        }
        Spacer(Modifier.weight(1f))
        if (on) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(control))
                Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(28.dp)).background(control).padding(6.dp)) {
                    Box(Modifier.fillMaxWidth(0.7f).fillMaxHeight().clip(RoundedCornerShape(22.dp)).background(Ink.LightOn))
                }
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(control))
            }
        }
    }
}

/** Clock first's row: a lit room has a thin amber bar at its leading edge and its switch on. */
@Composable
private fun MiniRoomRow(on: Boolean) {
    val accent = litAccent
    Row(
        Modifier.fillMaxWidth().height(HomeGeometry.RoomRowMax).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Card)
            .drawBehind { if (on) drawRect(accent, size = Size(8.dp.toPx(), size.height)) }
            .padding(start = 24.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)).background(Ink.Text))
        MiniLine(150.dp, 24.dp, Ink.Text)
        Spacer(Modifier.weight(1f))
        MiniLine(80.dp, 18.dp, if (on) Ink.Text else Ink.TextSecondary)
        MiniSwitch(on)
    }
}

/** Bands' tile: a lit room has an amber bar along its top. */
@Composable
private fun MiniRoomTile(on: Boolean, modifier: Modifier) {
    val accent = litAccent
    Column(
        modifier.clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card)
            .drawBehind { if (on) drawRect(accent, size = Size(size.width, 8.dp.toPx())) }
            .padding(start = 20.dp, end = 16.dp, top = 24.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)).background(Ink.Text))
        Spacer(Modifier.weight(1f))
        MiniLine(130.dp, 24.dp, Ink.Text)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniSwitch(on)
            MiniLine(72.dp, 18.dp, if (on) Ink.Text else Ink.TextSecondary)
        }
    }
}

/** Rooms first's TV strip: what is on, then play/pause and the volume. */
@Composable
private fun MiniTv() {
    Row(
        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MiniLine(260.dp, 24.dp, Ink.Text)
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(144.dp, 72.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Text))
        repeat(3) { Box(Modifier.size(72.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised)) }
    }
}

/** The rail: Home, Apps and Settings, Home chosen. */
@Composable
private fun MiniRail() {
    Column(
        Modifier.width(96.dp).fillMaxHeight().padding(vertical = Dim.Pad, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        for (i in 0 until 3) {
            Column(
                Modifier.size(80.dp, 88.dp).clip(RoundedCornerShape(Dim.ControlRadius)).background(if (i == 0) Ink.Raised else Ink.Background),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(if (i == 0) Ink.Text else Ink.TextSecondary))
                MiniLine(44.dp, 12.dp, if (i == 0) Ink.Text else Ink.TextSecondary)
            }
        }
    }
}

/** The assistant bar: idle (the wake phrase, the mic state and Type) or listening (blue, with its level meter and Cancel). */
@Composable
private fun MiniAssistantBar(listening: Boolean) {
    val shape = RoundedCornerShape(Dim.CardRadius)
    Row(
        Modifier.fillMaxWidth().height(AssistantBarHeight).clip(shape)
            .background(if (listening) Ink.ListeningFill else Ink.Card)
            .border(if (listening) 3.dp else 1.dp, if (listening) Ink.Assistant else Ink.Hairline, shape)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(if (listening) Ink.Assistant else Ink.Raised), contentAlignment = Alignment.Center) {
            Box(Modifier.size(14.dp, 24.dp).clip(RoundedCornerShape(7.dp)).background(if (listening) Ink.Background else Ink.Text))
        }
        MiniLine(if (listening) 220.dp else 320.dp, 28.dp, Ink.Text)
        Spacer(Modifier.weight(1f))
        if (listening) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (h in listOf(28.dp, 44.dp, 56.dp, 44.dp, 32.dp)) Box(Modifier.size(8.dp, h).clip(RoundedCornerShape(4.dp)).background(Ink.Assistant))
            }
            MiniPill(160.dp, Ink.Outline, outline = true)
        } else {
            Box(Modifier.size(12.dp).clip(CircleShape).background(Ink.Assistant))
            MiniLine(72.dp, 16.dp, Ink.TextSecondary)
            MiniPill(150.dp, Ink.Raised)
        }
    }
}

// ---- Voice feedback ----

/** The moment every style is shown in: listening, to a voice a little above middling (so the edge glow reads at this size). */
private val Listening = VoiceView(VoiceStage.LISTENING, level = 0.6f)

/** A stretch of speech for the Spotlight's waveform, oldest first: a few words with a pause. */
private val SampleVoice = FloatArray(48) { i ->
    if (i in 33..38) 0.02f else (0.3f + 0.25f * sin(i * 0.5f) + 0.2f * sin(i * 1.7f + 1f)).coerceIn(0.05f, 1f)
}

/**
 * How [style] looks while listening, over this home's own [home] layout: the real drawing at the real size,
 * scaled down, and still (the picture never moves, so it is the same with animations off).
 */
@Composable
internal fun VoiceFeedbackPicture(style: VoiceFeedbackStyle, home: HomeLayout) {
    val accent = voiceAccent(Listening)
    MiniScreen {
        when (style) {
            VoiceFeedbackStyle.EDGE -> {
                MiniHome(home, listening = true)
                Box(Modifier.fillMaxSize().edgeScrim())
                Canvas(Modifier.fillMaxSize()) {
                    edgeBand(VoiceStage.LISTENING, false, accent, Listening.level, wake = 1f, peak = 1f, progress = 0f, drift = 0.12f, comet = 0.12f, breath = 0.25f, motion = true)
                }
                MiniWords(Modifier.align(Alignment.Center))
                MiniStop(Ink.Raised, Modifier.align(Alignment.BottomCenter), atFoot = true)
            }
            VoiceFeedbackStyle.WASH -> {
                Box(Modifier.fillMaxSize().background(voiceWash(Listening)))
                Column(
                    Modifier.fillMaxSize().padding(start = 120.dp, end = 120.dp, top = 40.dp, bottom = 160.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                ) {
                    Canvas(Modifier.fillMaxWidth().height(340.dp)) {
                        washOrb(VoiceStage.LISTENING, false, accent, Listening.level, wake = 1f, peak = 1f, progress = 0f, phase = 0f, turn = 0.1f, motion = true)
                    }
                    MiniWords()
                }
                MiniStop(Ink.Background.copy(alpha = 0.55f), Modifier.align(Alignment.BottomCenter), atFoot = true)
            }
            VoiceFeedbackStyle.SPOTLIGHT -> {
                MiniHome(home, listening = true)
                Box(Modifier.fillMaxSize().background(spotlightScrim(voiceAtNight)))
                Column(
                    Modifier.align(Alignment.Center).size(SpotlightCardWidth, SpotlightCardHeight).clip(SpotlightCardShape).background(Ink.Card)
                        .border(2.dp, accent.copy(alpha = if (voiceAtNight) 0.6f else 0.9f), SpotlightCardShape)
                        .padding(horizontal = 64.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
                ) {
                    Canvas(Modifier.fillMaxWidth().height(180.dp)) { waveform(SampleVoice, accent) }
                    MiniWords()
                    MiniStop(Ink.Raised)
                }
            }
            // Only the bar changes.
            VoiceFeedbackStyle.BAR -> MiniHome(home, listening = true)
        }
    }
}

/** "Listening…" in the feedback's large words. */
@Composable
private fun MiniWords(modifier: Modifier = Modifier) = MiniLine(268.dp, 48.dp, Ink.Text, modifier)

/** The feedback's Stop button; [atFoot] places it 56 dp above the foot of the screen, as Edge glow and Full screen do. */
@Composable
private fun MiniStop(container: Color, modifier: Modifier = Modifier, atFoot: Boolean = false) {
    Row(
        modifier.then(if (atFoot) Modifier.padding(bottom = 56.dp) else Modifier).size(200.dp, 72.dp).clip(RoundedCornerShape(36.dp)).background(container),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
    ) {
        Box(Modifier.size(24.dp).background(Ink.Text))
        MiniLine(72.dp, 22.dp, Ink.Text)
    }
}
