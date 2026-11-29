package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppClock
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToInt

/** Night is 22:00–07:00: the idle screen is dimmer and warmer so it does not light a dark room. */
fun isNight(time: LocalDateTime = AppClock.now()): Boolean = time.hour >= 22 || time.hour < 7

/**
 * "On: Living room, TV": Home's rooms with a light on, and the TV if it is on; null when nothing is. The words come from
 * the replies catalogue ([Say.Shown]), so HomeLogicTest can call it as a plain JVM test.
 */
fun onLine(devices: List<Device>, hiddenOnHome: Set<String> = emptySet()): String? {
    val names = roomsOf(devices, hiddenOnHome).filter { it.anyOn && !it.allSilent }.map { it.name } +
        devices.filter { it.kind == DeviceKind.TV && it.state.on == true }.map { Say.Shown.tv() }
    return if (names.isEmpty()) null else Say.Shown.onNow(names.joinToString(", "))
}

/**
 * The screen saver's page ([dev.privateassistant.app.ClockDream]): the idle clock, and over it whatever
 * rings, so an alarm shows even in the moment before the dashboard takes over. [onBrightness] gets the
 * window level for the screen saver ([ScreenBrightness.dream]) now and whenever night begins or ends.
 */
@Composable
fun ScreenSaverContent(graph: AppGraph, nightOverride: Boolean? = null, onBrightness: (Float) -> Unit = {}) {
    val now by minuteClock()
    val night = nightOverride ?: isNight(now)
    val context = LocalContext.current
    LaunchedEffect(night) { onBrightness(ScreenBrightness.dream(night, ScreenBrightness.system(context.contentResolver))) }
    ProvideClockFormat(graph) { Box(Modifier.fillMaxSize()) {
        AmbientScreen(graph, nightOverride = night)
        RingingOverlay(graph, night)
    } }
}

@Composable
private fun minuteClock() = produceState(AppClock.now()) {
    while (true) {
        value = AppClock.now()
        delay(1000L * (60 - value.second).coerceAtLeast(1))
    }
}

/**
 * What the tablet shows when nobody is using it, as its screen saver: time, date, temperature and
 * running timers on black. The block moves a little every minute so nothing is burned into the panel.
 * [onWake] makes it touchable; the screen saver leaves it null, since there a touch ends the dream itself.
 */
@Composable
fun AmbientScreen(graph: AppGraph, nightOverride: Boolean? = null, onWake: (() -> Unit)? = null) {
    val weather by graph.weather.collectAsStateWithLifecycle()
    val weatherFetchedAt by graph.weatherFetchedAt.collectAsStateWithLifecycle()
    val timers by graph.timers.timers.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val alarms by graph.timeAndLists.agenda.alarms.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val now by minuteClock()
    val night = nightOverride ?: isNight(now)
    // The idle screen is black in every theme, so its colours do not follow the theme.
    val ink = if (night) Color(0xFFB8793A) else Color(0xFFE8ECF1)
    // Night text is one dim warm tone throughout (5.8:1 on black); cooler greys would glow in a dark room.
    val soft = if (night) ink else Color(0xFF9AA7B6)
    // A slow 4-step drift: enough to protect the panel, too little to notice.
    val drift = listOf(0 to 0, 14 to 8, 0 to 16, -14 to 8)[now.minute % 4]

    val showDashboard = stringResource(R.string.ambient_show_dashboard)
    Box(
        Modifier.fillMaxSize().background(Color.Black).then(
            if (onWake == null) Modifier
            else Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = showDashboard, onClick = onWake),
        ),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.offset(drift.first.dp, drift.second.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ClockText(now, IdleClockStyle, ink)
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                // i18n 0.5: the date's words and order follow the locale then.
                Text(LocalClockFormat.current.longDate(now), style = MaterialTheme.typography.headlineMedium, color = soft)
                val shown = weather
                if (shown != null) {
                    Text("${shown.now.temperature.roundToInt()}°", style = MaterialTheme.typography.headlineMedium, color = soft)
                    weatherAsOf(weatherFetchedAt, now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), clock = LocalClockFormat.current)
                        ?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = soft) }
                } else {
                    // Quietly, never a warning: Wi-Fi is often not back yet just after a wake.
                    Text(stringResource(R.string.ambient_weather_unavailable), style = MaterialTheme.typography.titleLarge, color = soft)
                }
            }
            // What is still on, so nobody walks over to check before bed. Nothing when nothing is.
            // At heading size: these are what someone checks from the doorway before bed.
            onLine(devices, settings.home.hiddenOnHome)?.let { Text(it, style = MaterialTheme.typography.displaySmall, color = soft, modifier = Modifier.padding(top = 8.dp)) }
            nextAlarmSoon(graph.timeAndLists.agenda, alarms)?.let { Text(it, style = MaterialTheme.typography.displaySmall, color = soft) }
            for (timer in timers) {
                val left by produceState(0L, timer.id) {
                    while (true) {
                        value = ((timer.endsAtMillis - AppClock.millis()) / 1000).coerceAtLeast(0)
                        delay(500)
                    }
                }
                Text(
                    (timer.label?.replaceFirstChar { it.uppercase() }?.plus("  ") ?: "") + formatLeft(left),
                    style = MaterialTheme.typography.displayMedium,
                    color = if (night) ink else Color(0xFF5FCF9A),
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        // A fault is a small amber mark and one word; the details wait on the dashboard. Never red here,
        // and never for lights that merely don't answer: those are for Settings only.
        val problems = outsideSettings(rememberHealth(graph))
        if (problems.isNotEmpty()) {
            val problemWords = stringResource(R.string.ambient_problem, problems.first().name)
            Row(
                Modifier.align(Alignment.TopCenter).padding(24.dp).semantics(mergeDescendants = true) { contentDescription = problemWords },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = if (night) ink else Ink.Caution, modifier = Modifier.size(24.dp))
                Text(problems.first().name, style = MaterialTheme.typography.titleMedium, color = if (night) ink else Ink.Caution)
            }
        }
        if (voice.phase == VoicePhase.IDLE && voice.micActive && settings.wakeWordEnabled) {
            Box(Modifier.align(Alignment.BottomCenter).padding(24.dp)) { MicDot(soft, soft) }
        }
    }
}
