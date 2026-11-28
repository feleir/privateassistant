package dev.privateassistant.app.ui

import android.app.role.RoleManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.assist.AssistantFacts
import dev.privateassistant.app.assist.assistantHealth
import dev.privateassistant.app.assist.readAssistantFacts
import kotlinx.coroutines.delay
import dev.privateassistant.app.data.Forecast
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus
import java.time.ZoneId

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
    /** The state in a word or two, for Settings' at-a-glance tiles and rows: "8 lights", "Connected", "Off". */
    val glance: String = when (state) {
        State.WORKING -> "On"
        State.WAITING -> "Waiting"
        State.NOT_SET_UP -> "Not set up"
        State.PROBLEM -> "Not working"
    },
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

/** The single source for "is everything working?", used by the dashboard warning and Settings → Overview. */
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
    val weatherFetchedAt by graph.weatherFetchedAt.collectAsStateWithLifecycle()
    val models by graph.models.states.collectAsStateWithLifecycle()
    val W = HealthItem.State.WORKING
    val WAIT = HealthItem.State.WAITING
    val NONE = HealthItem.State.NOT_SET_UP
    val BAD = HealthItem.State.PROBLEM

    val lightsItem = lightsHealth(
        lights, devices.filter { it.kind == DeviceKind.LIGHT },
        hasPermission = graph.casambi.hasPermission(), bluetoothOn = context.isBluetoothOn(), error = lightsError,
    )
    val tvItem = when (tv) {
        DriverStatus.NOT_CONFIGURED -> HealthItem("TV", NONE, "Not paired yet.", SettingsSection.TV, "Pair", glance = "Not paired")
        DriverStatus.CONNECTED -> HealthItem("TV", W, "Connected.", SettingsSection.TV, "Open", glance = "Connected")
        DriverStatus.ERROR -> HealthItem("TV", BAD, "The TV no longer accepts this tablet. Pair it again.", SettingsSection.TV, "Fix", glance = "Not paired any more")
        // A TV box in standby often leaves the network, so silence is normal rather than a fault.
        else -> HealthItem("TV", WAIT, "Not answering right now. It may be switched off.", SettingsSection.TV, "Open", glance = "Off or asleep")
    }
    val speechModels = listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT).map { models[it.id] }
    val voiceItem = when {
        !settings.voiceEnabled -> HealthItem("Voice", NONE, "Off. Touch and typing still work.", SettingsSection.VOICE, "Turn on", glance = "Off")
        !graph.voice.hasMicPermission() -> HealthItem("Voice", BAD, "This app is not allowed to use the microphone.", SettingsSection.VOICE, "Fix", glance = "No microphone")
        speechModels.any { it is ModelState.Downloading } -> HealthItem("Voice", WAIT, "Speech models are downloading.", SettingsSection.VOICE, "Open", glance = "Downloading")
        speechModels.any { it != ModelState.Ready } -> HealthItem("Voice", BAD, "Speech models are not installed.", SettingsSection.VOICE, "Fix", glance = "Not installed")
        voice.problem != null -> HealthItem("Voice", BAD, voice.problem!!, SettingsSection.VOICE, "Fix", glance = "Not working")
        // Another app (usually Alexa) has taken the microphone; Android gives this app silence without an error.
        voice.micSilenced -> HealthItem("Voice", BAD, "Another app is using the microphone, so this app hears only silence. Turn off Alexa hands-free in the tablet's settings.", SettingsSection.VOICE, "Fix", glance = "Microphone busy")
        else -> HealthItem("Voice", W, if (settings.wakeWordEnabled) "Listening for “${settings.wakePhrase}”." else "Tap the microphone to talk.", SettingsSection.VOICE, "Open", glance = if (settings.wakeWordEnabled) "“${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”" else "Tap to talk")
    }
    val weatherItem = weatherHealth(
        hasLocation = settings.home.latitude != null && settings.home.longitude != null,
        placeName = settings.home.locationName,
        forecast = weather?.let { report -> weatherFetchedAt?.let { Forecast(report, it) } },
        failed = weatherFailed,
        nowMillis = dev.privateassistant.app.AppClock.millis(),
    )
    val homeItem = if (context.isDefaultHome()) HealthItem("Home screen", W, "This app is the tablet's home screen.", SettingsSection.TABLET, "Open", glance = "This app")
    else HealthItem("Home screen", BAD, "Another app is the tablet's home screen. Voice cannot start after a restart unless this is the home screen.", SettingsSection.TABLET, "Change", glance = "Another app")
    // Null where the tablet has no assistant role to offer.
    val assistantItem = assistantHealth(rememberAssistantFacts())
    return listOfNotNull(lightsItem, tvItem, voiceItem, weatherItem, homeItem, assistantItem)
}

/** The assistant role and the microphone's other listeners, read again every few seconds while shown (e.g. after Android's settings). */
@Composable
fun rememberAssistantFacts(): AssistantFacts {
    val context = LocalContext.current
    val facts by produceState(context.readAssistantFacts()) {
        while (true) {
            delay(3_000)
            value = context.readAssistantFacts()
        }
    }
    return facts
}

/**
 * The lights' state in words. Lights that don't answer (one, several, all of them, or the link to them)
 * can be normal, e.g. wall switches turned off, so the owner sees them in Settings only ([HealthItem.showOnHome]
 * false). What only the household can fix on the tablet itself (Bluetooth off, permission removed, a
 * damaged setup) is shown on Home as well.
 */
fun lightsHealth(status: DriverStatus, units: List<Device>, hasPermission: Boolean, bluetoothOn: Boolean, error: String?): HealthItem {
    val bad = HealthItem.State.PROBLEM
    val l = SettingsSection.LIGHTS
    val silent = units.filter { !it.state.online }
    return when {
        status == DriverStatus.NOT_CONFIGURED && units.isEmpty() -> HealthItem("Lights", HealthItem.State.NOT_SET_UP, "Not set up yet.", l, "Set up", glance = "Not set up")
        status == DriverStatus.CONNECTED && silent.isEmpty() -> HealthItem("Lights", HealthItem.State.WORKING, "${units.size} lights connected.", l, "Open", glance = if (units.size == 1) "1 light" else "${units.size} lights")
        status == DriverStatus.CONNECTED && silent.size == units.size ->
            HealthItem("Lights", bad, "None of the lights is answering. The tablet may be too far from the nearest light.", l, "Details", showOnHome = false, glance = "Not answering")
        status == DriverStatus.CONNECTED -> {
            val names = silent.take(3).joinToString { it.name } + if (silent.size > 3) " and ${silent.size - 3} more" else ""
            HealthItem("Lights", bad, "No signal from $names. Check the wall switch.", l, "Details", showOnHome = false, glance = "${units.size - silent.size} of ${units.size} answering")
        }
        !hasPermission -> HealthItem("Lights", bad, "This app is no longer allowed to use Bluetooth.", l, "Fix", glance = "No Bluetooth")
        !bluetoothOn -> HealthItem("Lights", bad, "Bluetooth is turned off on this tablet.", l, "Fix", glance = "Bluetooth off")
        status == DriverStatus.CONNECTING -> HealthItem("Lights", HealthItem.State.WAITING, "Connecting to the lights…", l, "Open", glance = "Connecting")
        status == DriverStatus.ERROR -> HealthItem("Lights", bad, error ?: "The saved lights setup is damaged. Remove it and add it again.", l, "Fix", glance = "Setup damaged")
        else -> HealthItem("Lights", bad, error ?: "Lights are not responding. The tablet may be too far from the nearest light.", l, "Details", showOnHome = false, glance = "Not answering")
    }
}

/** Problems shown outside Settings (Home's fault line, the idle clock's mark): never lights that merely don't answer. */
fun outsideSettings(health: List<HealthItem>): List<HealthItem> = health.filter { it.isProblem && it.showOnHome }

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
    val problems = outsideSettings(health)
    val first = problems.firstOrNull() ?: return null
    val more = if (problems.size > 1) " And ${problems.size - 1} more." else ""
    return if (first.name == "Lights" && lightsUnreachable) {
        HomeFault("Lights unreachable. ${first.detail}$more", "Fix", first.section)
    } else {
        HomeFault(first.detail + more, "Details", if (problems.size > 1) SettingsSection.STATUS else first.section)
    }
}

/**
 * The weather service in words, for Settings → Overview only ([HealthItem.showOnHome] false in every state):
 * Wi-Fi that is not back yet after a restart or a wake is normal, and Home and the screen saver say
 * "Weather unavailable" or show the last forecast with its time instead of a warning.
 */
fun weatherHealth(hasLocation: Boolean, placeName: String?, forecast: Forecast?, failed: Boolean, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): HealthItem {
    val section = SettingsSection.WEATHER
    fun item(state: HealthItem.State, detail: String, glance: String, action: String = "Open") = HealthItem("Weather", state, detail, section, action, showOnHome = false, glance = glance)
    val last = forecast?.let { "Last forecast at ${forecastTime(it.fetchedAtMillis, nowMillis, zone)}." }
    return when {
        !hasLocation -> item(HealthItem.State.NOT_SET_UP, "No location yet.", "No location", "Set up")
        forecast != null && !failed -> item(HealthItem.State.WORKING, "Showing ${placeName ?: "your location"}. $last", placeName ?: "Your location")
        forecast != null -> item(HealthItem.State.WAITING, "Can't reach the weather service right now; retrying. $last", "Last forecast kept")
        failed -> item(HealthItem.State.PROBLEM, "Can't reach the weather service. Check the internet connection.", "Can't connect")
        else -> item(HealthItem.State.WAITING, "Getting the forecast…", "Getting forecast")
    }
}
