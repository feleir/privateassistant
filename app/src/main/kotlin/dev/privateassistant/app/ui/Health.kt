package dev.privateassistant.app.ui

import android.app.role.RoleManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus

/** One thing the tablet depends on, with a plain-language state and the action that fixes it. */
data class HealthItem(
    val name: String,
    val state: State,
    val detail: String,
    val section: SettingsSection,
    /** What tapping the row does, e.g. "Set up" or "Fix". */
    val action: String,
    /**
     * False for problems that belong in Settings only. A few lights not reporting (a wall switch off,
     * a lamp out of range) leaves Home working, so Home doesn't mention it; Status and Lights do.
     */
    val showOnHome: Boolean = true,
) {
    /** WAITING covers "connecting" and "TV is off": normal, so never shown as a warning. */
    enum class State { WORKING, WAITING, NOT_SET_UP, PROBLEM }

    val ok: Boolean get() = state == State.WORKING
    val notSetUp: Boolean get() = state == State.NOT_SET_UP
    val isProblem: Boolean get() = state == State.PROBLEM
}

fun Context.isBluetoothOn(): Boolean = runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

/** Asks Android's role service where it can; some tablet builds leave the home role out, so the intent check remains as a fallback. */
fun Context.isDefaultHome(): Boolean {
    val roles = runCatching { getSystemService(RoleManager::class.java) }.getOrNull()
    if (roles != null && runCatching { roles.isRoleAvailable(RoleManager.ROLE_HOME) }.getOrDefault(false)) {
        return runCatching { roles.isRoleHeld(RoleManager.ROLE_HOME) }.getOrDefault(false)
    }
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    return packageManager.resolveActivity(home, 0)?.activityInfo?.packageName == packageName
}

/** The single source for "is everything working?", used by the dashboard warning and the Status page. */
@Composable
fun rememberHealth(graph: AppGraph): List<HealthItem> {
    val context = LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val lights by (graph.home.driver("casambi") ?: graph.casambi).status.collectAsStateWithLifecycle()
    val tv by (graph.home.driver("androidtv") ?: graph.tv).status.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val weather by graph.weather.collectAsStateWithLifecycle()

    val lightsError by graph.casambi.error.collectAsStateWithLifecycle()
    val weatherFailed by graph.weatherFailed.collectAsStateWithLifecycle()
    val models by graph.models.states.collectAsStateWithLifecycle()
    val W = HealthItem.State.WORKING
    val WAIT = HealthItem.State.WAITING
    val NONE = HealthItem.State.NOT_SET_UP
    val BAD = HealthItem.State.PROBLEM
    val L = SettingsSection.LIGHTS

    val units = devices.filter { it.kind == DeviceKind.LIGHT }
    val silent = units.filter { !it.state.online }
    val lightsItem = when {
        lights == DriverStatus.NOT_CONFIGURED && units.isEmpty() -> HealthItem("Lights", NONE, "Not set up yet.", L, "Set up")
        lights == DriverStatus.CONNECTED && silent.isEmpty() -> HealthItem("Lights", W, "${units.size} lights connected.", L, "Open")
        // Not one light answering is an outage (often a Bluetooth link that keeps dropping), so Home shows it.
        lights == DriverStatus.CONNECTED && silent.size == units.size ->
            HealthItem("Lights", BAD, "None of the lights is answering. The tablet may be too far from the nearest light.", L, "Fix")
        lights == DriverStatus.CONNECTED -> {
            val names = silent.take(3).joinToString { it.name } + if (silent.size > 3) " and ${silent.size - 3} more" else ""
            HealthItem("Lights", BAD, "No signal from $names. Check the wall switch.", L, "Details", showOnHome = false)
        }
        !graph.casambi.hasPermission() -> HealthItem("Lights", BAD, "This app is no longer allowed to use Bluetooth.", L, "Fix")
        !context.isBluetoothOn() -> HealthItem("Lights", BAD, "Bluetooth is turned off on this tablet.", L, "Fix")
        lights == DriverStatus.CONNECTING -> HealthItem("Lights", WAIT, "Connecting to the lights…", L, "Open")
        lights == DriverStatus.ERROR -> HealthItem("Lights", BAD, lightsError ?: "The saved lights setup is damaged. Remove it and add it again.", L, "Fix")
        else -> HealthItem("Lights", BAD, lightsError ?: "Lights are not responding. The tablet may be too far from the nearest light.", L, "Fix")
    }
    val tvItem = when (tv) {
        DriverStatus.NOT_CONFIGURED -> HealthItem("TV", NONE, "Not paired yet.", SettingsSection.TV, "Pair")
        DriverStatus.CONNECTED -> HealthItem("TV", W, "Connected.", SettingsSection.TV, "Open")
        DriverStatus.ERROR -> HealthItem("TV", BAD, "The TV no longer accepts this tablet. Pair it again.", SettingsSection.TV, "Fix")
        // A TV box in standby often leaves the network, so silence is normal rather than a fault.
        else -> HealthItem("TV", WAIT, "Not answering right now. It may be switched off.", SettingsSection.TV, "Open")
    }
    val speechModels = listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT).map { models[it.id] }
    val voiceItem = when {
        !settings.voiceEnabled -> HealthItem("Voice", NONE, "Off. Touch and typing still work.", SettingsSection.VOICE, "Turn on")
        !graph.voice.hasMicPermission() -> HealthItem("Voice", BAD, "This app is not allowed to use the microphone.", SettingsSection.VOICE, "Fix")
        speechModels.any { it is ModelState.Downloading } -> HealthItem("Voice", WAIT, "Speech models are downloading.", SettingsSection.VOICE, "Open")
        speechModels.any { it != ModelState.Ready } -> HealthItem("Voice", BAD, "Speech models are not installed.", SettingsSection.VOICE, "Fix")
        voice.problem != null -> HealthItem("Voice", BAD, voice.problem!!, SettingsSection.VOICE, "Fix")
        // Another app (usually Alexa) has taken the microphone; Android gives this app silence without an error.
        voice.micSilenced -> HealthItem("Voice", BAD, "Another app is using the microphone, so this app hears only silence. Turn off Alexa hands-free in the tablet's settings.", SettingsSection.VOICE, "Fix")
        else -> HealthItem("Voice", W, if (settings.wakeWordEnabled) "Listening for “${settings.wakePhrase}”." else "Tap the microphone to talk.", SettingsSection.VOICE, "Open")
    }
    val weatherItem = when {
        settings.home.latitude == null -> HealthItem("Weather", NONE, "No location yet.", SettingsSection.TABLET, "Set up")
        weather != null && !weatherFailed -> HealthItem("Weather", W, "Showing ${settings.home.locationName ?: "your location"}.", SettingsSection.TABLET, "Open")
        weather != null -> HealthItem("Weather", WAIT, "Showing the last forecast received. Retrying.", SettingsSection.TABLET, "Open")
        weatherFailed -> HealthItem("Weather", BAD, "Can't reach the weather service. Check the internet connection.", SettingsSection.TABLET, "Open")
        else -> HealthItem("Weather", WAIT, "Getting the forecast…", SettingsSection.TABLET, "Open")
    }
    val homeItem = if (context.isDefaultHome()) HealthItem("Home screen", W, "This app is the tablet's home screen.", SettingsSection.TABLET, "Open")
    else HealthItem("Home screen", BAD, "Another app is the tablet's home screen. Voice cannot start after a restart unless this is the home screen.", SettingsSection.TABLET, "Change")
    return listOf(lightsItem, tvItem, voiceItem, weatherItem, homeItem)
}

/**
 * The one line Home shows when something is wrong: what is wrong and what to do, in words, and where
 * its button goes. Home shows faults here and nowhere else, so a fault is never repeated across the
 * screen; problems marked [HealthItem.showOnHome] false (a few silent lights) appear only in Settings.
 */
data class HomeFault(val text: String, val action: String, val section: SettingsSection)

/**
 * @param lightsUnreachable the tablet has lost the lights as a whole (Bluetooth, out of range), so every
 * room is out for one shared reason: that is "Lights unreachable" and a Fix button, not a warning per room.
 */
fun homeFault(health: List<HealthItem>, lightsUnreachable: Boolean): HomeFault? {
    val problems = health.filter { it.isProblem && it.showOnHome }
    val first = problems.firstOrNull() ?: return null
    val more = if (problems.size > 1) " And ${problems.size - 1} more." else ""
    return if (first.name == "Lights" && lightsUnreachable) {
        HomeFault("Lights unreachable. ${first.detail}$more", "Fix", first.section)
    } else {
        HomeFault(first.detail + more, "Details", if (problems.size > 1) SettingsSection.STATUS else first.section)
    }
}
