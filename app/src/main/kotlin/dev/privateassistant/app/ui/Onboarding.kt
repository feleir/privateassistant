package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    // System Back is the "Back" button: one step at a time.
    BackHandler(enabled = step > 0) { step-- }
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Whether the current step has achieved its purpose decides the button: "Next" only when it has.
    val done = when (step) {
        1 -> settings.casambiAddress != null
        2 -> settings.tvPaired
        3 -> settings.voiceEnabled
        4 -> settings.home.latitude != null
        5 -> context.isDefaultHome()
        else -> true
    }
    // The first network request the app ever makes, and only once the user has chosen to start.
    LaunchedEffect(step) { if (step == 4) graph.detectLocation() }

    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 40.dp)) {
        Text(
            if (step in 1 until last) "Step $step of ${last - 1} · ${STEPS[step]}" else STEPS[step],
            style = MaterialTheme.typography.titleSmall,
            color = Ink.TextSecondary,
        )
        Spacer(Modifier.height(32.dp))
        val scroll = key(step) { rememberScrollState() }
        Box(Modifier.weight(1f).widthIn(max = 820.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            when (step) {
                0 -> {
                    StepTitle("A private assistant for your home")
                    Text(PRIVACY_STATEMENT, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
                    Text("The internet is used only for:", style = MaterialTheme.typography.titleMedium)
                    for (line in listOf(
                        "Weather, for your town, and for any place you ask about (“weather in Paris” sends “Paris” to Open-Meteo)",
                        "News headlines when you ask for them (BBC unless you change it)",
                        "Casambi, once, to fetch your lights' keys",
                        "General questions, looked up on Wikipedia, only if you switch that on in Settings",
                        "Downloads you start yourself, such as a more accurate speech model",
                        "Checking for updates, only when you press that button (GitHub)",
                    )) Text("•  $line", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
                    Note("Setup takes a few minutes. You can skip any step and come back to it in Settings.")
                }
                1 -> {
                    StepTitle("Find your lights")
                    LightsSetup(graph)
                }
                2 -> {
                    StepTitle("Pair your TV")
                    TvSetup(graph)
                }
                3 -> {
                    StepTitle("Talk to it, or don't")
                    VoiceSetup(graph, onVoiceSettingChanged)
                }
                4 -> {
                    StepTitle("Weather")
                    WeatherSetup(graph)
                }
                5 -> {
                    StepTitle("Home screen")
                    HomeScreenSetup()
                }
                else -> {
                    StepTitle("Ready")
                    for (item in rememberHealth(graph)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(if (item.ok) Icons.Default.Check else Icons.Default.RadioButtonUnchecked, contentDescription = if (item.ok) "Done" else "Not done", tint = if (item.ok) Ink.Timer else if (item.isProblem) Ink.Alert else Ink.TextSecondary, modifier = Modifier.size(28.dp))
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
        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (step > 0) QuietButton("Back") { step-- }
            Spacer(Modifier.weight(1f))
            when {
                step == 0 -> BigButton("Start") { step++ }
                step == last -> BigButton("Go to the dashboard", onClick = onDone)
                // An unfinished step offers only a quiet skip, so it never competes with the step's own button.
                done -> BigButton("Next") { step++ }
                else -> QuietButton("Skip for now") { step++ }
            }
        }
    }
}

/** A setup step's title: a heading to TalkBack. */
@Composable
private fun StepTitle(text: String) = Text(text, style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
