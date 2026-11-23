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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoicePhase
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Night is 22:00–07:00: the idle screen is dimmer and warmer so it does not light a dark room. */
fun isNight(time: LocalDateTime = LocalDateTime.now()): Boolean = time.hour >= 22 || time.hour < 7

/**
 * What the tablet shows when nobody is using it: time, date, temperature and
 * running timers on black. The block moves a little every minute so nothing is
 * burned into the panel, and any touch brings the dashboard back.
 */
@Composable
fun AmbientScreen(graph: AppGraph, nightOverride: Boolean? = null, onWake: () -> Unit) {
    val weather by graph.weather.collectAsStateWithLifecycle()
    val timers by graph.timers.timers.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L * (60 - value.second).coerceAtLeast(1))
        }
    }
    val night = nightOverride ?: isNight(now)
    // The idle screen is black in every theme, so its colours do not follow the theme.
    val ink = if (night) Color(0xFFB8793A) else Color(0xFFE8ECF1)
    // Night text is one dim warm tone throughout (5.8:1 on black); cooler greys would glow in a dark room.
    val soft = if (night) ink else Color(0xFF9AA7B6)
    // A slow 4-step drift: enough to protect the panel, too little to notice.
    val drift = listOf(0 to 0, 14 to 8, 0 to 16, -14 to 8)[now.minute % 4]

    Box(
        Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Show the dashboard", onClick = onWake),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.offset(drift.first.dp, drift.second.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), style = MaterialTheme.typography.displayLarge.copy(fontSize = MaterialTheme.typography.displayLarge.fontSize * 1.6f, lineHeight = MaterialTheme.typography.displayLarge.lineHeight * 1.6f), color = ink)
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(now.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)), style = MaterialTheme.typography.headlineMedium, color = soft)
                weather?.let { Text("${it.now.temperature.roundToInt()}°", style = MaterialTheme.typography.headlineMedium, color = soft) }
            }
            for (timer in timers) {
                val left by produceState(0L, timer.id) {
                    while (true) {
                        value = ((timer.endsAtMillis - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                        delay(500)
                    }
                }
                Text(
                    (timer.label?.replaceFirstChar { it.uppercase() }?.plus("  ") ?: "") + "%d:%02d".format(left / 60, left % 60),
                    style = MaterialTheme.typography.displayMedium,
                    color = if (night) ink else Color(0xFF5FCF9A),
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        val problems = rememberHealth(graph).filter { it.isProblem }
        if (problems.isNotEmpty()) {
            Text(problems.first().detail, style = MaterialTheme.typography.titleMedium, color = if (night) ink else Color(0xFFFF8A75), modifier = Modifier.align(Alignment.TopCenter).padding(24.dp))
        }
        if (voice.phase == VoicePhase.IDLE && voice.micActive && settings.wakeWordEnabled) {
            Box(Modifier.align(Alignment.BottomCenter).padding(24.dp)) { MicDot(soft, soft) }
        }
    }
}
