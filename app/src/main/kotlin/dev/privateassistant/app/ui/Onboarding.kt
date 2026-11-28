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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.R
import dev.privateassistant.core.NewsFeeds

/** The steps' names, in order. */
private val STEPS = listOf(
    R.string.onboarding_step_welcome,
    R.string.onboarding_step_lights,
    R.string.onboarding_step_tv,
    R.string.onboarding_step_voice,
    R.string.onboarding_step_lookup,
    R.string.onboarding_step_weather,
    R.string.onboarding_step_home_screen,
    R.string.onboarding_step_ready,
)

private val LIGHTS = STEPS.indexOf(R.string.onboarding_step_lights)
private val TV = STEPS.indexOf(R.string.onboarding_step_tv)
private val VOICE = STEPS.indexOf(R.string.onboarding_step_voice)
private val WEATHER = STEPS.indexOf(R.string.onboarding_step_weather)
private val HOME_SCREEN = STEPS.indexOf(R.string.onboarding_step_home_screen)

/** The "Look things up online" step: after voice, so the question it asks follows "Talk to it, or don't". */
val LOOKUP_STEP = STEPS.indexOf(R.string.onboarding_step_lookup)

/**
 * First run, one thing per screen. Nothing is asked before it is explained,
 * each permission is requested by the step that needs it, and every step can be
 * left for later — the tablet is useful with any subset set up.
 *
 * With [only], just the step [startAt] is shown, with "Done" and no way to the others: how a tablet set up
 * before a step existed is asked that one question (AppRoot, for [LOOKUP_STEP]).
 */
@Composable
fun OnboardingScreen(graph: AppGraph, onVoiceSettingChanged: () -> Unit, startAt: Int = 0, only: Boolean = false, onDone: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(startAt) }
    val last = STEPS.lastIndex
    // System Back is the "Back" button: one step at a time.
    BackHandler(enabled = step > 0 && !only) { step-- }
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Whether the current step has achieved its purpose decides the button: "Next" only when it has.
    val done = when (step) {
        LIGHTS -> settings.casambiAddress != null
        TV -> settings.tvPaired
        VOICE -> settings.voiceEnabled
        WEATHER -> settings.home.latitude != null
        HOME_SCREEN -> context.isDefaultHome()
        // The lookup step always shows a choice made (On until the household picks), so it is never skipped.
        else -> true
    }
    // The first network request the app ever makes, and only once the user has chosen to start.
    LaunchedEffect(step) { if (step == WEATHER) graph.detectLocation() }
    // Leaving the lookup step writes what it shows, so the choice is explicit even when On was left as it was.
    fun leave() {
        if (step == LOOKUP_STEP) graph.settings.update { it.withLookupChoice(it.lookupPreselected) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 40.dp)) {
        Text(
            if (step in 1 until last && !only) stringResource(R.string.onboarding_step_of, step, last - 1, stringResource(STEPS[step])) else stringResource(STEPS[step]),
            style = MaterialTheme.typography.titleSmall,
            color = Ink.TextSecondary,
        )
        Spacer(Modifier.height(32.dp))
        val scroll = key(step) { rememberScrollState() }
        Box(Modifier.weight(1f).widthIn(max = 820.dp)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(Dim.Gap)) {
            when (step) {
                0 -> {
                    StepTitle(stringResource(R.string.onboarding_welcome_title))
                    val lookUpTitle = stringResource(R.string.setup_look_up_online_title)
                    Text(stringResource(R.string.setup_privacy_statement, lookUpTitle), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
                    Text(stringResource(R.string.onboarding_internet_used_for), style = MaterialTheme.typography.titleMedium)
                    for (line in listOf(
                        stringResource(R.string.onboarding_internet_weather),
                        stringResource(R.string.onboarding_internet_news, NewsFeeds.DEFAULT.name),
                        stringResource(R.string.onboarding_internet_casambi),
                        stringResource(R.string.onboarding_internet_lookup, lookUpTitle),
                        stringResource(R.string.onboarding_internet_downloads),
                        stringResource(R.string.onboarding_internet_updates),
                    )) Text("•  $line", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
                    Note(stringResource(R.string.onboarding_welcome_note))
                }
                LIGHTS -> {
                    StepTitle(stringResource(R.string.onboarding_lights_title))
                    LightsSetup(graph)
                }
                TV -> {
                    StepTitle(stringResource(R.string.onboarding_tv_title))
                    TvSetup(graph)
                }
                VOICE -> {
                    StepTitle(stringResource(R.string.onboarding_voice_title))
                    VoiceSetup(graph, onVoiceSettingChanged)
                }
                LOOKUP_STEP -> {
                    StepTitle(stringResource(R.string.setup_look_up_online_title))
                    LookupSetup(graph)
                }
                WEATHER -> {
                    StepTitle(stringResource(R.string.onboarding_step_weather))
                    WeatherSetup(graph)
                    SubHeading(stringResource(R.string.onboarding_units))
                    UnitsOptions(graph)
                }
                HOME_SCREEN -> {
                    StepTitle(stringResource(R.string.onboarding_step_home_screen))
                    HomeScreenSetup()
                    AssistantSetup()
                }
                else -> {
                    StepTitle(stringResource(R.string.onboarding_step_ready))
                    for (item in rememberHealth(graph)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(if (item.ok) Icons.Default.Check else Icons.Default.RadioButtonUnchecked, contentDescription = stringResource(if (item.ok) R.string.onboarding_done else R.string.onboarding_not_done), tint = if (item.ok) Ink.Timer else if (item.isProblem) Ink.Alert else Ink.TextSecondary, modifier = Modifier.size(28.dp))
                            Column {
                                Text(item.name, style = MaterialTheme.typography.titleMedium)
                                Note(item.detail)
                            }
                        }
                    }
                    Note(stringResource(R.string.onboarding_ready_note))
                }
            }
        }
        ScrollCue(scroll, Modifier.align(Alignment.BottomCenter))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (step > 0 && !only) QuietButton(stringResource(R.string.onboarding_back)) { step-- }
            Spacer(Modifier.weight(1f))
            when {
                only -> BigButton(stringResource(R.string.onboarding_done)) {
                    leave()
                    onDone()
                }
                step == 0 -> BigButton(stringResource(R.string.onboarding_start)) { step++ }
                step == last -> BigButton(stringResource(R.string.onboarding_go_to_dashboard), onClick = onDone)
                // An unfinished step offers only a quiet skip, so it never competes with the step's own button.
                done -> BigButton(stringResource(R.string.onboarding_next)) {
                    leave()
                    step++
                }
                else -> QuietButton(stringResource(R.string.onboarding_skip)) { step++ }
            }
        }
    }
}

/** A setup step's title: a heading to TalkBack. */
@Composable
private fun StepTitle(text: String) = Text(text, style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
