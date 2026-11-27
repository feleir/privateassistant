package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.diag.DiagnosticsReport
import dev.privateassistant.app.routines.AndroidDnd
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.MeasurementSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Settings: five groups in the list on the left ([SettingsGroup]), the open page on the right. A group's
 * page is a short list of rows that each show their value; a row opens its page, with the way back above
 * its title. Pages fit the screen where they can, with one line of help per control at most.
 */
@Composable
fun SettingsScreen(graph: AppGraph, section: SettingsSection, onSection: (SettingsSection) -> Unit, onVoiceSettingChanged: () -> Unit, onRunSetup: () -> Unit) {
    val health = rememberHealth(graph)
    val needs = needsYou(health, rememberDndRequest(graph))
    // Back from a page returns to its group, from a group to Overview, and from Overview to Home.
    val back = section.back
    BackHandler(enabled = back != null) { if (back != null) onSection(back) }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dim.Pad)) {
        Column(Modifier.width(300.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp).semantics { heading() })
            for (g in SettingsGroup.entries) {
                GroupTab(g, selected = section.group == g, count = if (g == SettingsGroup.OVERVIEW) needs.size else 0) { onSection(g.page) }
            }
        }
        // Each page starts at its top; a cue at the foot says when more lies below (S-06).
        val scroll = key(section) { rememberScrollState() }
        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(Dim.CardRadius)).background(Ink.Card)) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(Dim.Pad)) {
                if (back != null && !section.isGroupPage) BackLink(section.group.title) { onSection(back) }
                Text(
                    if (section == SettingsSection.STATUS) overviewHeading(needs) else section.title,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(24.dp))
                Column(Modifier.widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
                    SettingsPage(graph, section, health, needs, onSection, onVoiceSettingChanged, onRunSetup)
                }
            }
            ScrollCue(scroll, Modifier.align(Alignment.BottomCenter), surface = Ink.Card)
        }
    }
}

@Composable
private fun SettingsPage(
    graph: AppGraph,
    section: SettingsSection,
    health: List<HealthItem>,
    needs: List<NeedsYou>,
    onSection: (SettingsSection) -> Unit,
    onVoiceSettingChanged: () -> Unit,
    onRunSetup: () -> Unit,
) {
    when (section) {
        SettingsSection.STATUS -> OverviewPage(graph, health, needs, onSection)

        SettingsSection.HOME -> YourHomePage(graph, health, onSection)
        SettingsSection.ROOMS -> RoomsPage(graph)
        SettingsSection.LIGHTS -> {
            LightsSetup(graph)
            SwitchPressesSection(graph)
        }
        SettingsSection.TV -> TvSetup(graph, withApps = false)
        SettingsSection.TV_APPS -> TvAppsSection(graph, standalone = true)
        SettingsSection.ROUTINES -> RoutinesPage(graph)
        SettingsSection.TABLET_ROOM -> TabletRoomPage(graph)

        SettingsSection.VOICE -> VoicePage(graph, onVoiceSettingChanged, onSection)
        SettingsSection.WAKE_PHRASE -> WakePhraseOptions(graph)
        SettingsSection.TEACH_WAKE -> TeachWakePage(graph)
        SettingsSection.SPEECH -> SpeechOptions(graph)
        SettingsSection.HEARD -> HeardPage(graph, health)

        SettingsSection.DISPLAY -> DisplayPage(graph, onSection)
        SettingsSection.HOME_LAYOUT -> HomeLayoutOptions(graph)
        SettingsSection.VOICE_FEEDBACK -> VoiceFeedbackOptions(graph)
        SettingsSection.SCREEN_SAVER -> ScreenSaverSetup()
        SettingsSection.WEATHER -> {
            WeatherSetup(graph, compact = true)
            // The weather's degrees are the one Units choice, also on its own page under Display.
            SubHeading("Units")
            UnitsOptions(graph)
        }
        SettingsSection.UNITS -> UnitsOptions(graph)

        SettingsSection.TABLET -> TabletPage(graph, health, onSection, onRunSetup)
        SettingsSection.PIN -> PinSettings(graph)
        SettingsSection.PRIVACY -> PrivacyPage(graph)
        SettingsSection.DOWNLOADS -> DownloadsPage(graph)
        SettingsSection.ADVANCED -> AdvancedPage(graph)
    }
}

/** A group in the list: its name, what it holds underneath, and on Overview how many things need you. */
@Composable
private fun GroupTab(group: SettingsGroup, selected: Boolean, count: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(if (selected) Ink.Raised else Ink.Background)
            .focusRing()
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A bar as well as a fill: the fill alone differs from the page by about 1.3:1.
        Box(Modifier.width(4.dp).height(40.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) Ink.Text else Color.Transparent))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(group.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(group.holds, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (count > 0) CountBadge(count)
    }
}

/**
 * Overview: first what needs you (a fault to fix, a permission to give), each with its one action;
 * then everything at a glance, as tiles that say the state in plain words and open their page.
 */
@Composable
private fun OverviewPage(graph: AppGraph, health: List<HealthItem>, needs: List<NeedsYou>, onSection: (SettingsSection) -> Unit) {
    val context = LocalContext.current
    if (needs.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (n in needs) {
                NeedsYouCard(n) { if (n.section != null) onSection(n.section) else AndroidDnd.openAccessSettings(context) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    Text("At a glance", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, modifier = Modifier.semantics { heading() })
    val routines by graph.routines.store.routines.collectAsStateWithLifecycle()
    val next by graph.routines.nextRun.collectAsStateWithLifecycle()
    val routinesTile = GlanceTile(
        "Routines",
        routinesGlance(routines.count { it.enabled }, routines.size),
        next?.let { "Next: " + DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH).format(it.atZone(ZoneId.systemDefault())) },
        SettingsSection.ROUTINES,
        attention = false,
    )
    val tiles = glanceTiles(health) + routinesTile
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (row in tiles.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (tile in row) GlanceTileView(tile, Modifier.weight(1f)) { onSection(tile.section) }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun NeedsYouCard(need: NeedsYou, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.ControlRadius)).background(Ink.Raised).padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Red marks a real fault, and only that; a permission to give is not alarming.
        Box(Modifier.width(4.dp).height(48.dp).clip(RoundedCornerShape(2.dp)).background(if (need.kind == NeedsYou.Kind.FAULT) Ink.Alert else Ink.Outline))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(need.title, style = MaterialTheme.typography.titleMedium)
            Text(need.detail, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        BigButton(need.action, onClick = onAction)
    }
}

/** A tile: what (small), its state (large), and a sentence only when something is not simply working. */
@Composable
private fun GlanceTileView(tile: GlanceTile, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .heightIn(min = 128.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .focusRing()
            .clickable(role = Role.Button, onClickLabel = "Open ${tile.name}", onClick = onClick)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tile.attention) Box(Modifier.size(8.dp).clip(CircleShape).background(Ink.Alert))
            Text(tile.name, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1)
        }
        Text(tile.value, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (tile.detail != null) Text(tile.detail, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Your home: the household's rooms, lights, TV and routines, each with its state in a few words, and its units. */
@Composable
private fun YourHomePage(graph: AppGraph, health: List<HealthItem>, onSection: (SettingsSection) -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val routines by graph.routines.store.routines.collectAsStateWithLifecycle()
    val lights = health.firstOrNull { it.name == "Lights" }
    val tv = health.firstOrNull { it.name == "TV" }
    val rooms = roomsOf(devices, settings.home.hiddenOnHome).size
    val tvApps = settings.home.tvApps.count { !it.hidden }
    RowGroup {
        NavRow("Rooms", when (rooms) { 0 -> "No lights yet"; 1 -> "1 room"; else -> "$rooms rooms" }) { onSection(SettingsSection.ROOMS) }
        RowGap()
        // Lights that don't answer: said here in neutral words, as on Overview, never as a warning.
        NavRow("Lights", lights?.glance, hint = lights?.detail?.takeUnless { lights.ok || lights.notSetUp }) { onSection(SettingsSection.LIGHTS) }
        RowGap()
        NavRow("TV", listOfNotNull(settings.tvName.takeIf { settings.tvPaired }, tv?.glance).joinToString(" · ")) { onSection(SettingsSection.TV) }
        RowGap()
        NavRow("TV apps", when (tvApps) { 0 -> "None yet"; 1 -> "1 app"; else -> "$tvApps apps" }) { onSection(SettingsSection.TV_APPS) }
        RowGap()
        NavRow("Routines", routinesGlance(routines.count { it.enabled }, routines.size)) { onSection(SettingsSection.ROUTINES) }
        RowGap()
        NavRow("This tablet's room", settings.home.defaultRoom ?: "Whole home", hint = "Used when you don't name a room") { onSection(SettingsSection.TABLET_ROOM) }
        RowGap()
        // The household's measures: the kitchen answers and the weather's degrees (also on the Weather page).
        NavRow("Units", settings.home.measurement.word, hint = "Cups, oven temperatures, weights, weather") { onSection(SettingsSection.UNITS) }
    }
}

/** Where "turn on the lights" with no room named goes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TabletRoomPage(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val rooms = devices.filter { it.kind == DeviceKind.LIGHT }.mapNotNull { it.room }.distinct()
    Note("“Turn on the lights” with no room named means this room.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (room in listOf<String?>(null) + rooms) {
            ChoiceChip(room ?: "Whole home", settings.home.defaultRoom == room, { graph.settings.update { it.copy(home = it.home.copy(defaultRoom = room)) } })
        }
    }
}

/** Settings → Voice → "Listen for a follow-up": what it does, in one line. */
const val FOLLOW_UP_HINT = "After an answer, keeps listening a few seconds so you can ask more without the wake phrase."

/** Voice: the switch with its state, then the wake phrase and speech, each a row that opens its page. */
@Composable
private fun VoicePage(graph: AppGraph, onVoiceSettingChanged: () -> Unit, onSection: (SettingsSection) -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    VoiceSetup(graph, onVoiceSettingChanged, compact = true)
    if (!settings.voiceEnabled || !graph.voice.hasMicPermission()) return
    RowGroup {
        SwitchRow("Listen for the wake phrase", settings.wakeWordEnabled, "Off: the microphone is used only after you tap it.") { on ->
            graph.settings.update { it.copy(wakeWordEnabled = on) }
        }
        RowGap()
        SwitchRow("Listen for a follow-up", settings.followUpEnabled, FOLLOW_UP_HINT) { on ->
            graph.settings.update { it.copy(followUpEnabled = on) }
        }
        RowGap()
        NavRow("Wake phrase", "“${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”", hint = "And how easily it wakes") { onSection(SettingsSection.WAKE_PHRASE) }
        RowGap()
        val taught by graph.wakeTeacher.profile.collectAsStateWithLifecycle()
        NavRow("Teach it your voice", when {
            taught == null -> "Not yet"
            taught?.current == true -> "Taught"
            else -> "Teach it again"
        }, hint = "If it doesn't wake when you say it") { onSection(SettingsSection.TEACH_WAKE) }
        RowGap()
        NavRow("Speech", speechSummary(graph), hint = "Recognition, the answering voice, interrupting it") { onSection(SettingsSection.SPEECH) }
    }
    RowGroup {
        SwitchRow(HEARD_LOG_TITLE, settings.keepHeardLog, HEARD_LOG_HINT) { on ->
            // Off deletes the list (AppGraph).
            graph.settings.update { it.copy(keepHeardLog = on) }
        }
        if (settings.keepHeardLog) {
            val heard by graph.heardLog.entries.collectAsStateWithLifecycle()
            RowGap()
            NavRow("What I heard", heardSummary(heard.size), hint = "What it heard, what it chose and what it did") { onSection(SettingsSection.HEARD) }
        }
    }
}

/** Display: the theme, picked by eye, then how voice, idle and weather look. */
@Composable
private fun DisplayPage(graph: AppGraph, onSection: (SettingsSection) -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    SubHeading("Theme")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val night = Palettes.all.firstOrNull { it.key == settings.nightTheme && !it.isLight } ?: Palettes.Midnight
        ThemeSwatch("Automatic", Palettes.Paper, night, settings.theme == Palettes.AUTO, Modifier.weight(1f)) {
            graph.settings.update { it.copy(theme = Palettes.AUTO) }
        }
        for (palette in Palettes.all) {
            ThemeSwatch(palette.name, palette, null, settings.theme == palette.key, Modifier.weight(1f)) {
                // Automatic uses whichever dark theme the household picked last.
                graph.settings.update { it.copy(theme = palette.key, nightTheme = if (palette.isLight) it.nightTheme else palette.key) }
            }
        }
    }
    Note("Automatic is light in daylight and dark when it gets dark.")
    Spacer(Modifier.height(8.dp))
    val place = settings.home.locationName ?: "No location"
    RowGroup {
        NavRow("Home layout", HomeLayout.fromKey(settings.homeLayout).label, hint = "What Home puts first") { onSection(SettingsSection.HOME_LAYOUT) }
        RowGap()
        NavRow("Voice feedback", VoiceFeedbackStyle.fromKey(settings.voiceFeedback).label, hint = "How the screen shows a request") { onSection(SettingsSection.VOICE_FEEDBACK) }
        RowGap()
        NavRow("Screen saver", rememberScreenSaverStatus().word(), hint = "What the tablet shows when idle") { onSection(SettingsSection.SCREEN_SAVER) }
        RowGap()
        NavRow("Weather", "$place · ${if (settings.home.measurement == MeasurementSystem.US) "°F" else "°C"}") { onSection(SettingsSection.WEATHER) }
    }
}

/** Tablet & privacy: what the owner set up once. The technical pages are behind Advanced. */
@Composable
private fun TabletPage(graph: AppGraph, health: List<HealthItem>, onSection: (SettingsSection) -> Unit, onRunSetup: () -> Unit) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val secure = LocalDeviceSecure.current
    RowGroup {
        HomeScreenRow()
        // With its own divider above, so a tablet without the assistant role shows no empty row.
        AssistantRow()
        RowGap()
        DndAccessValueRow(graph)
        RowGap()
        NavRow("PIN for Settings", if (secure) "Screen lock" else if (settings.pinHash == null) "Off" else "On") { onSection(SettingsSection.PIN) }
        RowGap()
        NavRow("Privacy", "On this tablet", hint = "What uses the internet, and why") { onSection(SettingsSection.PRIVACY) }
        RowGap()
        NavRow("Downloads", downloadsSummary(graph), hint = "Speech models, voice, fast language model") { onSection(SettingsSection.DOWNLOADS) }
    }
    RowGroup {
        NavRow("Advanced", null, hint = "Language model, assistant check, news feed, updates") { onSection(SettingsSection.ADVANCED) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton("Run setup again", onClick = onRunSetup)
        ShareDiagnosticsButton(graph, health)
        QuietButton(TabletSettings.LABEL) { TabletSettings.open(context) }
    }
}

/**
 * Builds a plain-text report of versions, every status row, the devices, models and voice, plus this
 * app's recent log, with quoted text, addresses and keys removed, and hands it to the share sheet.
 */
@Composable
private fun ShareDiagnosticsButton(graph: AppGraph, health: List<HealthItem>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    QuietButton(if (busy) "Preparing…" else "Share diagnostics", enabled = !busy) {
        busy = true
        val rows = health.map { Triple(it.name, it.state.name.lowercase().replace('_', ' '), it.detail) }
        scope.launch {
            val report = withContext(Dispatchers.IO) { DiagnosticsReport.build(DiagnosticsReport.collect(context, graph, rows)) }
            busy = false
            DiagnosticsReport.share(context, report)
        }
    }
}

/** A small picture of a theme: its background, a card, a lit room and its accents, so the choice is made by eye. */
@Composable
private fun ThemeSwatch(name: String, palette: Palette, second: Palette?, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(Ink.Raised)
            .then(if (selected) Modifier.border(3.dp, Ink.Text, RoundedCornerShape(Dim.ControlRadius)) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(12.dp))) {
            for (p in listOfNotNull(palette, second)) {
                Row(Modifier.weight(1f).fillMaxHeight().background(Color(p.background)).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Color(p.lightOn)))
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Color(p.card)).border(2.dp, Color(p.outline), RoundedCornerShape(8.dp)))
                    if (second == null) {
                        Column(Modifier.width(14.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in listOf(p.assistant, p.timer, p.alert)) Box(Modifier.weight(1f).fillMaxWidth().clip(CircleShape).background(Color(c)))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // The tick is decoration for a screen reader: the card already announces "selected".
            if (selected) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
