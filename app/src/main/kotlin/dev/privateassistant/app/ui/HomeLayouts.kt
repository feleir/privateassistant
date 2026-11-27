package dev.privateassistant.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.LightActivity
import dev.privateassistant.app.LightRequestState
import dev.privateassistant.core.Command
import dev.privateassistant.core.CountdownTimer
import dev.privateassistant.core.Device
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.WeatherReport
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * How Home is arranged, chosen in Settings → Display → Home layout. Every layout reads the same
 * state and uses the same panels (room, remote, forecast, alarms and lists) and the same fault line;
 * only what is large and where it sits differs.
 */
enum class HomeLayout(val key: String, val label: String, val description: String) {
    CLASSIC("classic", "Rooms first", "Large room cards with brightness on each, the clock in a column beside them."),
    CLOCK_FIRST("clock_first", "Clock first", "A large clock with what is happening now under it; the lights as a short list beside it, brightness one tap away."),
    BANDS("bands", "Bands", "The clock across the top, today's timers and lists under it, the rooms as one row of small tiles at the bottom."),
    ;

    companion object {
        // What the owner chose from the three; the others stay one choice away in Settings.
        val DEFAULT = CLOCK_FIRST
        fun fromKey(key: String?): HomeLayout = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * The measures that decide where each layout puts things. Home and its miniatures in Settings → Display →
 * Home layout ([HomeLayoutPicture]) both read them, so a change here shows in the picture too.
 */
internal object HomeGeometry {
    /** Rooms first: the clock's column beside the room cards. */
    val ClassicClockColumn = 352.dp
    /** Clock first: the reading side (clock and what is happening) and the acting side (strip, scenes, rooms). */
    const val ClockFirstReading = 0.55f
    const val ClockFirstActing = 0.45f
    val ClockFirstGap = Dim.Pad + Dim.Gap
    /** Clock first: the tallest a room row grows. */
    val RoomRowMax = 96.dp
    /** Bands: the row of room tiles at the foot. */
    val BandsTiles = 152.dp
}

/**
 * One entry of Home's quiet connection strip: the normal state of something the tablet depends on, in
 * words ("Lights · 3 on", "TV · off", "Listening"). There is deliberately no warning state: real faults
 * are the fault line's job ([homeFault]), and lights that don't answer are never a problem on Home.
 */
data class StatusChip(val kind: Kind, val text: String) {
    enum class Kind { LIGHTS, TV, VOICE }
}

/**
 * The strip's words, as a pure function of what Home already knows. Lights count only lights that
 * answer ([Room.lit]); with none answering the chip just says "Lights", never "not answering".
 */
fun connectionChips(
    lightsStatus: DriverStatus,
    rooms: List<Room>,
    tv: Device?,
    tvStatus: DriverStatus,
    voiceEnabled: Boolean,
    wakeWord: Boolean,
    micActive: Boolean,
): List<StatusChip> {
    val lit = rooms.sumOf { it.lit.size }
    val lights = when {
        rooms.isEmpty() && lightsStatus == DriverStatus.NOT_CONFIGURED -> "Lights · not set up"
        lightsStatus == DriverStatus.CONNECTING && lit == 0 -> "Lights · connecting…"
        rooms.isNotEmpty() && lightsDown(rooms) -> "Lights"
        lit > 0 -> "Lights · $lit on"
        else -> "Lights · off"
    }
    val tvText = when {
        tv == null || tvStatus == DriverStatus.NOT_CONFIGURED -> "TV · not paired"
        tvStatus == DriverStatus.ERROR -> "TV · pair again"
        tvStatus == DriverStatus.CONNECTING -> "TV · connecting…"
        // "TV · Netflix · paused · muted": playback only when the TV's debugging link reads it.
        tvStatus == DriverStatus.CONNECTED && tv.state.on == true ->
            listOfNotNull("TV", tv.state.currentApp ?: "on", playbackWord(tv.state.playback), "muted".takeIf { tv.state.muted == true }).joinToString(" · ")
        tvStatus == DriverStatus.CONNECTED && tv.state.on == null -> "TV · checking…"
        // A box in standby often leaves the network: that is simply "off".
        else -> "TV · off"
    }
    val voice = when {
        !voiceEnabled -> "Voice · off"
        micActive && wakeWord -> "Listening"
        micActive -> "Mic on"
        else -> "Mic off"
    }
    return listOf(
        StatusChip(StatusChip.Kind.LIGHTS, lights),
        StatusChip(StatusChip.Kind.TV, tvText),
        StatusChip(StatusChip.Kind.VOICE, voice),
    )
}

/**
 * The weather line under the date when there is no forecast to show. The weather lives there only,
 * not in the strip, so with no place set this line is also the way to set one.
 */
fun weatherMissingText(hasLocation: Boolean): String = if (hasLocation) "Weather unavailable" else "Weather · not set up"

/**
 * A room's state for a compact row or tile: "On 80%", "2 of 3 on", "Off", "Turning on…", or
 * "Unavailable" / "Connecting…" when it can't be switched. Never "No signal": that is for Settings.
 */
fun roomRowState(room: Room, activity: LightActivity, linkDown: Boolean, connecting: Boolean): String = when {
    linkDown -> if (connecting) "Connecting…" else "Unavailable"
    room.allSilent -> "Unavailable"
    else -> lightStatus(room.summary, activity)
}

/** Everything the alternative layouts draw from, gathered once by [HomeScreen]. */
internal class HomeModel(
    val graph: AppGraph,
    val rooms: List<Room>,
    val requests: LightRequestState,
    val scenes: List<Device>,
    val activeScene: String?,
    val tv: Device?,
    val tvStatus: DriverStatus,
    val showTvStrip: Boolean,
    val tvButton: (() -> Unit)?,
    val lightsStatus: DriverStatus,
    val linkDown: Boolean,
    val allHidden: Boolean,
    val foundNetworks: List<String>,
    val weather: WeatherReport?,
    val weatherFetchedAt: Long?,
    val timers: List<CountdownTimer>,
    val undoAvailable: Boolean,
    val fault: HomeFault?,
    val voiceTurn: Boolean,
    val voiceEnabled: Boolean,
    val wakeWord: Boolean,
    val micActive: Boolean,
    val hasLocation: Boolean,
    val roomIcons: Map<String, String>,
    val onOpenSettings: (SettingsSection) -> Unit,
    val onOpenRoom: (Room) -> Unit,
    val onRemote: () -> Unit,
    val onAgenda: () -> Unit,
    val onForecast: () -> Unit,
    val onAllOff: () -> Unit,
) {
    val connecting: Boolean get() = lightsStatus == DriverStatus.CONNECTING
    val lightsOn: Boolean get() = rooms.any { it.anyOn } && !linkDown

    fun chips(): List<StatusChip> = connectionChips(lightsStatus, rooms, tv, tvStatus, voiceEnabled, wakeWord, micActive)

    /** What TalkBack says a tap on a chip does, matching [open]. */
    fun openLabel(kind: StatusChip.Kind): String = when (kind) {
        StatusChip.Kind.LIGHTS -> "Open lights settings"
        StatusChip.Kind.TV -> when {
            showTvStrip -> "Open the remote"
            tvButton != null -> "Turn the TV on"
            else -> "Open TV settings"
        }
        StatusChip.Kind.VOICE -> "Open voice settings"
    }

    /** What tapping a chip does: the place that explains it, or for the TV the obvious action. */
    fun open(kind: StatusChip.Kind) = when (kind) {
        StatusChip.Kind.LIGHTS -> onOpenSettings(SettingsSection.LIGHTS)
        StatusChip.Kind.TV -> when {
            showTvStrip -> onRemote()
            tvButton != null -> tvButton.invoke()
            else -> onOpenSettings(SettingsSection.TV)
        }
        StatusChip.Kind.VOICE -> onOpenSettings(SettingsSection.VOICE)
    }
}

/** The time, re-read at the start of each minute. */
@Composable
private fun rememberMinute(): LocalDateTime {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    return now
}

private fun LocalDateTime.millis(): Long = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** The accent of a lit room: amber by day, the warm night edge after 22:00. Used as a thin bar only. */
internal val litAccent: Color get() = if (Ink.palette.night) Color(Palettes.NIGHT_LIT_EDGE) else Ink.LightOn

/** A − B layout: Clock first. */
@Composable
internal fun ClockFirstHome(m: HomeModel) {
    val now = rememberMinute()
    val today = rememberTodayCount(m.graph)
    val hasNow = m.timers.isNotEmpty() || m.showTvStrip || today > 0
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth < maxHeight) ClockFirstUpright(m, now, hasNow) else ClockFirstWide(m, now, hasNow)
    }
}

/** Landscape: the clock and what is happening on the reading side, the strip, scenes and rooms beside it. */
@Composable
private fun ClockFirstWide(m: HomeModel, now: LocalDateTime, hasNow: Boolean) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        m.fault?.let { fault -> FaultLine(fault) { m.onOpenSettings(fault.section) } }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(HomeGeometry.ClockFirstGap)) {
            // Reading side: the clock is the largest thing on the screen; under it only what is happening.
            Column(
                Modifier.weight(HomeGeometry.ClockFirstReading).fillMaxHeight(),
                verticalArrangement = if (hasNow) Arrangement.spacedBy(Dim.Pad) else Arrangement.spacedBy(Dim.Pad, Alignment.CenterVertically),
            ) {
                ClockFace(now, m, large = true)
                if (hasNow) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) { HappeningNow(m) }
                        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter))
                    }
                } else {
                    // Nothing is happening: the clock simply has the column; alarms and lists stay one quiet link away.
                    TimeAndListsPane(m.graph, onOpen = m.onAgenda)
                }
            }
            // Acting side: how things are, the scenes, then the rooms as a short list.
            Column(Modifier.weight(HomeGeometry.ClockFirstActing).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                ConnectionStrip(m.chips(), m::open, m::openLabel)
                ScenesAndRooms(m)
            }
        }
    }
}

/**
 * Upright (the tablet on its stand in portrait): two columns would cut the clock and the room names
 * short, so everything takes the full width, top to bottom: the clock, how things are, what is
 * happening, the scenes, then the rooms in whatever height is left.
 */
@Composable
private fun ClockFirstUpright(m: HomeModel, now: LocalDateTime, hasNow: Boolean) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        m.fault?.let { fault -> FaultLine(fault) { m.onOpenSettings(fault.section) } }
        ClockFace(now, m, large = true)
        ConnectionStrip(m.chips(), m::open, m::openLabel)
        if (hasNow) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { HappeningNow(m) }
        else TimeAndListsPane(m.graph, onOpen = m.onAgenda)
        ScenesAndRooms(m)
    }
}

/** Timers, the TV while it plays, then today's alarms and lists. */
@Composable
private fun HappeningNow(m: HomeModel) {
    for (timer in m.timers) TimerCard(timer) { m.graph.timers.cancel(timer.id) }
    if (m.showTvStrip && m.tv != null) TvStrip(m.tv, m.tvStatus, m.graph, onRemote = m.onRemote)
    TimeAndListsPane(m.graph, onOpen = m.onAgenda)
}

/** The scenes, then the rooms as a short list in the height left; or the way to set lights up. */
@Composable
private fun ColumnScope.ScenesAndRooms(m: HomeModel) {
    if (m.rooms.isEmpty()) {
        LightsSetupPrompt(m.allHidden, m.foundNetworks, m.onOpenSettings, Modifier.weight(1f))
    } else {
        SceneChips(m)
        RoomRows(m, Modifier.weight(1f))
    }
}

/** B: Bands, top to bottom: the time, today, how things are, scenes, rooms. */
@Composable
internal fun BandsHome(m: HomeModel) {
    val now = rememberMinute()
    val today = rememberTodayCount(m.graph)
    val hasToday = m.timers.isNotEmpty() || m.showTvStrip || today > 0
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
        m.fault?.let { fault -> FaultLine(fault) { m.onOpenSettings(fault.section) } }
        // The top band takes whatever height is left, so with nothing on today the clock simply has more room.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            val large = maxHeight >= 200.dp
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dim.Pad * 2)) {
                Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), style = if (large) IdleClockStyle else MaterialTheme.typography.displayLarge, color = Ink.Text, maxLines = 1)
                Column(Modifier.weight(1f, fill = false).widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(now.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)), style = MaterialTheme.typography.headlineMedium, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    WeatherBlock(m, now)
                }
            }
        }
        if (hasToday) {
            // Only what exists, side by side; a TV playing gets the room its controls need.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dim.Gap), verticalAlignment = Alignment.CenterVertically) {
                for (timer in m.timers) TimerCard(timer, Modifier.weight(1f)) { m.graph.timers.cancel(timer.id) }
                if (m.showTvStrip && m.tv != null) TvStrip(m.tv, m.tvStatus, m.graph, Modifier.weight(2f), onRemote = m.onRemote)
                if (today > 0) TimeAndListsPane(m.graph, Modifier.weight(today.toFloat()), horizontal = true, onOpen = m.onAgenda)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            ConnectionStrip(m.chips(), m::open, m::openLabel, Modifier.weight(1f))
            // With nothing on today, alarms and lists stay one quiet link away.
            if (today == 0) Box(Modifier.widthIn(max = 280.dp)) { TimeAndListsPane(m.graph, onOpen = m.onAgenda) }
        }
        if (m.rooms.isEmpty()) {
            LightsSetupPrompt(m.allHidden, m.foundNetworks, m.onOpenSettings, Modifier.height(200.dp))
        } else {
            SceneRow(
                m.scenes, m.activeScene, lightsOn = m.lightsOn, undoAvailable = m.undoAvailable, tvButton = m.tvButton,
                onScene = { m.graph.act(it.id, Command.Activate) }, height = Dim.Touch, onAllOff = m.onAllOff,
            )
            RoomTiles(m)
        }
    }
}

/** The clock, the date and the weather, read from across the kitchen. */
@Composable
private fun ClockFace(now: LocalDateTime, m: HomeModel, large: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), style = if (large) IdleClockStyle else MaterialTheme.typography.displayLarge, color = Ink.Text, maxLines = 1)
        Text(now.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)), style = MaterialTheme.typography.headlineMedium, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.dp))
        WeatherBlock(m, now)
    }
}

/**
 * The weather now with today's range and chance of rain. The forecast has no hourly values, so there
 * is no next-hours strip; the forecast panel (a tap) has the coming days.
 */
@Composable
private fun WeatherBlock(m: HomeModel, now: LocalDateTime) {
    val weather = m.weather
    when {
        weather != null -> WeatherNowRow(weather, weatherAsOf(m.weatherFetchedAt, now.millis()), m.onForecast)
        m.hasLocation -> WeatherUnavailable()
        else -> Box(
            Modifier.fillMaxWidth().heightIn(min = Dim.Touch).clip(RoundedCornerShape(Dim.ControlRadius)).focusRing()
                .clickable(role = Role.Button, onClickLabel = "Open weather settings") { m.onOpenSettings(SettingsSection.WEATHER) },
            contentAlignment = Alignment.CenterStart,
        ) { Text(weatherMissingText(hasLocation = false), style = MaterialTheme.typography.titleLarge, color = Ink.TextSecondary) }
    }
}

/** The connection strip: neutral ink, a hairline edge, the normal state in words. Never a warning colour. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionStrip(chips: List<StatusChip>, onOpen: (StatusChip.Kind) -> Unit, clickLabel: (StatusChip.Kind) -> String, modifier: Modifier = Modifier) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (chip in chips) {
            val icon: ImageVector = when (chip.kind) {
                StatusChip.Kind.LIGHTS -> Icons.Outlined.Lightbulb
                StatusChip.Kind.TV -> Icons.Default.Tv
                StatusChip.Kind.VOICE -> if (chip.text == "Listening" || chip.text == "Mic on") Icons.Default.Mic else Icons.Default.MicOff
            }
            val shape = RoundedCornerShape(Dim.ControlRadius)
            Row(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .border(1.dp, Ink.Hairline, shape)
                    .focusRing()
                    .clickable(role = Role.Button, onClickLabel = clickLabel(chip.kind)) { onOpen(chip.kind) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(24.dp))
                Text(chip.text, style = MaterialTheme.typography.bodyLarge, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Scenes, then "All lights off" while something is on, wrapping rather than scrolling in a narrow column. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneChips(m: HomeModel) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (scene in m.scenes) {
            ChoiceChip(scene.name, scene.id == m.activeScene, { m.graph.act(scene.id, Command.Activate) }, icon = SceneIcons.forScene(scene.name), height = Dim.Touch, outlined = false)
        }
        // With the TV known to be off, the one touch path to switching it on (as in Classic's scene row).
        m.tvButton?.let { TonalButton(Icons.Default.Tv, "TV", "Turn the TV on", it, Dim.Touch) }
        if (m.lightsOn || m.undoAvailable) {
            TonalButton(
                if (m.undoAvailable) Icons.AutoMirrored.Filled.Undo else Icons.Default.PowerSettingsNew,
                if (m.undoAvailable) "Turn lights back on" else "All lights off",
                null,
                m.onAllOff,
                Dim.Touch,
            )
        }
    }
}

/**
 * The rooms as rows. They share the height (at most 96 dp each); when one column would make them
 * shorter than 72 dp they go two across (name over state, so neither is squeezed), and only past
 * that does the list scroll, with its cue.
 */
@Composable
private fun RoomRows(m: HomeModel, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val gap = 8.dp
        val n = m.rooms.size
        fun share(rows: Int): Dp = (maxHeight - gap * (rows - 1)) / rows
        val twoAcross = share(n) < 72.dp && maxWidth >= 480.dp && n > 1
        val columns = if (twoAcross) 2 else 1
        val rows = m.rooms.chunked(columns)
        val fits = share(rows.size) >= 72.dp
        val height = if (fits) min(share(rows.size), HomeGeometry.RoomRowMax) else 88.dp
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxSize().then(if (fits) Modifier else Modifier.verticalScroll(scroll)), verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (room in row) RoomRow(room, m.requests.activity(room.lightIds), m, height, stacked = twoAcross, modifier = Modifier.weight(1f))
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        // Only a list that scrolls has a "More below" (an unattached scroll state reports more to come).
        if (!fits) ScrollCue(scroll, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * One room as a row: its picture, name and state in words, and a switch. The row opens the room
 * (each light, brightness, white tone); only the switch switches. A lit room has a thin amber bar
 * at its leading edge, the switch drawn on and its state in full ink; amber is used for nothing else.
 */
@Composable
private fun RoomRow(room: Room, activity: LightActivity, m: HomeModel, height: Dp, stacked: Boolean, modifier: Modifier) {
    val switchable = !m.linkDown && !room.allSilent
    val on = room.anyOn && switchable
    val failed = (activity as? LightActivity.Failed)?.takeIf { switchable }
    val state = roomRowState(room, activity, m.linkDown, m.connecting)
    val accent = litAccent
    val pulse = rememberVoicePulse(on to (room.level * 100).roundToInt(), m.voiceTurn && rememberMotion())
    val shape = RoundedCornerShape(Dim.ControlRadius)
    Row(
        modifier
            .height(height)
            .clip(shape)
            .background(Ink.Card)
            .cardEdge(Dim.ControlRadius)
            .drawBehind { if (on) drawRect(accent, size = Size(8.dp.toPx(), size.height)) }
            .voicePulse(pulse, Dim.ControlRadius)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = "Open ${room.name}") { m.onOpenRoom(room) }
            .padding(start = if (stacked) 20.dp else 24.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (stacked) 8.dp else 16.dp),
    ) {
        val ink = if (switchable) Ink.Text else Ink.TextSecondary
        val words = if (failed != null) "Didn't respond" else state
        val stateInk = if (on || failed != null) Ink.Text else Ink.TextSecondary
        if (stacked) {
            // Two across: the name over its state, the picture left out so the name keeps its width.
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(words, style = MaterialTheme.typography.bodyLarge, color = stateInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Icon(RoomIcons.forRoom(room.name, m.roomIcons).image, contentDescription = null, tint = ink, modifier = Modifier.size(32.dp))
            Text(room.name, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(words, style = MaterialTheme.typography.bodyLarge, color = stateInk, maxLines = 1)
        }
        when {
            failed != null -> RetryButton(room.name) { m.graph.lightRequests.retry(failed.failures) }
            switchable -> Box(
                Modifier
                    .size(width = if (stacked) 72.dp else 88.dp, height = Dim.Touch)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .focusRing()
                    .toggleable(value = on, role = Role.Switch) { room.send(m.graph, Command.SetPower(it)) }
                    .semantics { contentDescription = room.name; stateDescription = state },
                contentAlignment = Alignment.Center,
            ) { LightSwitch(on) }
            else -> Spacer(Modifier.width(12.dp))
        }
    }
}

/** The rooms as one row of small tiles at the foot of the screen; more than six scroll sideways. */
@Composable
private fun RoomTiles(m: HomeModel) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(HomeGeometry.BandsTiles)) {
        val gap = 12.dp
        val n = m.rooms.size
        val share = (maxWidth - gap * (n - 1)) / n
        val fits = share >= 168.dp
        val scroll = rememberScrollState()
        Row(Modifier.fillMaxSize().then(if (fits) Modifier else Modifier.horizontalScroll(scroll)), horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (room in m.rooms) {
                RoomTile(room, m.requests.activity(room.lightIds), m, if (fits) Modifier.weight(1f) else Modifier.width(184.dp))
            }
        }
        if (!fits) SideScrollCue(scroll, Modifier.align(Alignment.CenterEnd))
    }
}

/**
 * One room as a small tile: the tile is the switch (as Classic's cards are), "›" opens the room.
 * A command that didn't take turns the tile into its Retry.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomTile(room: Room, activity: LightActivity, m: HomeModel, modifier: Modifier) {
    val switchable = !m.linkDown && !room.allSilent
    val on = room.anyOn && switchable
    val failed = (activity as? LightActivity.Failed)?.takeIf { switchable }
    val state = roomRowState(room, activity, m.linkDown, m.connecting)
    val accent = litAccent
    val pulse = rememberVoicePulse(on to (room.level * 100).roundToInt(), m.voiceTurn && rememberMotion())
    val shape = RoundedCornerShape(Dim.CardRadius)
    val ink = if (switchable) Ink.Text else Ink.TextSecondary
    Column(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(Ink.Card)
            .cardEdge()
            .drawBehind { if (on) drawRect(accent, size = Size(size.width, 8.dp.toPx())) }
            .voicePulse(pulse, Dim.CardRadius)
            .focusRing(Dim.CardRadius)
            .combinedClickable(
                enabled = switchable,
                role = if (failed != null) Role.Button else Role.Switch,
                onClickLabel = when {
                    failed != null -> "Send it again"
                    on -> "Turn off"
                    else -> "Turn on"
                },
                onLongClickLabel = "Open ${room.name}",
                onLongClick = { m.onOpenRoom(room) },
            ) {
                if (failed != null) m.graph.lightRequests.retry(failed.failures) else room.send(m.graph, Command.SetPower(!on))
            }
            .semantics {
                stateDescription = lightStateDescription(state, failed != null)
                if (switchable && failed == null) toggleableState = ToggleableState(on)
                if (failed != null) liveRegion = LiveRegionMode.Polite
            }
            .padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(RoomIcons.forRoom(room.name, m.roomIcons).image, contentDescription = null, tint = ink, modifier = Modifier.size(32.dp))
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .size(Dim.Touch)
                    .clip(RoundedCornerShape(Dim.ControlRadius))
                    .focusRing()
                    .clickable(role = Role.Button, onClickLabel = "Open ${room.name}") { m.onOpenRoom(room) }
                    .semantics { contentDescription = "Open ${room.name}" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(32.dp)) }
        }
        Spacer(Modifier.weight(1f))
        Text(room.name, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp, end = 12.dp)) {
            if (switchable && failed == null) LightSwitch(on)
            Text(
                if (failed != null) "Didn't respond · Retry" else state,
                style = MaterialTheme.typography.bodyLarge,
                color = if (on || failed != null) Ink.Text else Ink.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A light's switch, drawn only (the row or tile around it handles the touch), with a bulb in its thumb. */
@Composable
private fun LightSwitch(on: Boolean) {
    Switch(
        checked = on,
        onCheckedChange = null,
        thumbContent = { Icon(if (on) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) },
        colors = lightSwitchColors(onLitCard = false),
    )
}

@Composable
private fun RetryButton(name: String, onRetry: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = Dim.Touch)
            .widthIn(min = 88.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = "Send it again", onClick = onRetry)
            .semantics { contentDescription = "Retry $name" }
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) { Text("Retry", style = MaterialTheme.typography.titleMedium, color = Ink.Text) }
}

/** The assistant's blue, once, round the row or tile it just changed (as Classic's cards do). */
private fun Modifier.voicePulse(pulse: Animatable<Float, AnimationVector1D>, radius: Dp): Modifier = drawWithContent {
    drawContent()
    val alpha = pulse.value
    if (alpha > 0f) {
        val w = 6.dp.toPx()
        drawRoundRect(
            Ink.Assistant.copy(alpha = alpha), topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w),
            cornerRadius = CornerRadius(radius.toPx() - w / 2), style = Stroke(w),
        )
    }
}
