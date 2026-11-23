package dev.privateassistant.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.AppGraph

private val STEPS = listOf("Welcome", "Lights", "TV", "Voice", "Weather", "Home screen", "Ready")

/**
 * First run, one thing per screen. Nothing is asked before it is explained,
 * each permission is requested by the step that needs it, and every step can be
 * left for later — the tablet is useful with any subset set up.
 */
@Composable
fun OnboardingScreen(graph: AppGraph, onVoiceSettingChanged: () -> Unit, startAt: Int = 0, onDone: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(startAt) }
    val last = STEPS.lastIndex

    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 40.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((index, name) in STEPS.withIndex()) {
                Box(Modifier.size(if (index == step) 14.dp else 10.dp).clip(CircleShape).background(if (index <= step) Ink.Text else Ink.Hairline))
                if (index == step) Text(name, style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.weight(1f))
            if (step in 1 until last) Text("Step $step of ${last - 1}", style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
        }
        Spacer(Modifier.height(32.dp))
        Column(Modifier.weight(1f).widthIn(max = 820.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            when (step) {
                0 -> {
                    Text("A private assistant for your home", style = MaterialTheme.typography.displaySmall)
                    Text(PRIVACY_STATEMENT, style = MaterialTheme.typography.bodyLarge)
                    Text("The internet is used only for:", style = MaterialTheme.typography.titleMedium)
                    for (line in listOf(
                        "Weather, for your town",
                        "The news feed you choose",
                        "Casambi, once, to fetch your lights' keys",
                        "Downloads you start yourself, such as the speech models",
                    )) Text("•  $line", style = MaterialTheme.typography.bodyLarge)
                    Note("Setup takes a few minutes. You can skip any step and come back to it in Settings.")
                }
                1 -> {
                    Text("Find your lights", style = MaterialTheme.typography.displaySmall)
                    LightsSetup(graph)
                }
                2 -> {
                    Text("Pair your TV", style = MaterialTheme.typography.displaySmall)
                    TvSetup(graph)
                }
                3 -> {
                    Text("Talk to it, or don't", style = MaterialTheme.typography.displaySmall)
                    VoiceSetup(graph, onVoiceSettingChanged)
                }
                4 -> {
                    Text("Weather", style = MaterialTheme.typography.displaySmall)
                    WeatherSetup(graph)
                }
                5 -> {
                    Text("Home screen", style = MaterialTheme.typography.displaySmall)
                    HomeScreenSetup()
                }
                else -> {
                    Text("Ready", style = MaterialTheme.typography.displaySmall)
                    for (item in rememberHealth(graph)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(if (item.ok) Icons.Default.Check else Icons.Default.RadioButtonUnchecked, contentDescription = if (item.ok) "Done" else "Not done", tint = if (item.ok) Ink.Timer else Ink.TextSecondary, modifier = Modifier.size(28.dp))
                            Column {
                                Text(item.name, style = MaterialTheme.typography.titleMedium)
                                Note(item.detail)
                            }
                        }
                    }
                    Note("Anything left can be finished later in Settings.")
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (step > 0) QuietButton("Back") { step-- }
            Spacer(Modifier.weight(1f))
            if (step in 1 until last) TextButton(onClick = { step++ }) { Text("Later") }
            BigButton(
                when (step) {
                    0 -> "Start"
                    last -> "Go to the dashboard"
                    else -> "Next"
                },
            ) { if (step == last) onDone() else step++ }
        }
    }
}
