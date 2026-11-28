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
import dev.privateassistant.app.R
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
    /**
     * The state in a word or two, for Settings' at-a-glance tiles and rows: "8 lights", "Connected", "Off".
     * Null: the state's own word ([glanceText]).
     */
    val glance: String? = null,
) {
    /** WAITING covers "connecting" and "TV is off": normal, so never shown as a warning. */
    enum class State { WORKING, WAITING, NOT_SET_UP, PROBLEM }

    val ok: Boolean get() = state == State.WORKING
    val notSetUp: Boolean get() = state == State.NOT_SET_UP
    val isProblem: Boolean get() = state == State.PROBLEM

    /** [glance], or the state's own word ("On", "Waiting", "Not set up", "Not working"). */
    fun glanceText(context: Context): String = glance ?: context.getString(
        when (state) {
            State.WORKING -> R.string.health_glance_on
            State.WAITING -> R.string.health_glance_waiting
            State.NOT_SET_UP -> R.string.health_glance_not_set_up
            State.PROBLEM -> R.string.health_glance_not_working
        },
    )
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

    fun str(id: Int, vararg args: Any): String = context.getString(id, *args)
    val tvName = str(R.string.health_tv)
    val voiceName = str(R.string.health_voice)
    val homeName = str(R.string.health_home_screen)
    val open = str(R.string.health_action_open)
    val fix = str(R.string.health_action_fix)

    val lightsItem = lightsHealth(
        context, lights, devices.filter { it.kind == DeviceKind.LIGHT },
        hasPermission = graph.casambi.hasPermission(), bluetoothOn = context.isBluetoothOn(), error = lightsError,
    )
    val tvItem = when (tv) {
        DriverStatus.NOT_CONFIGURED -> HealthItem(tvName, NONE, str(R.string.health_tv_not_paired_detail), SettingsSection.TV, str(R.string.health_action_pair), glance = str(R.string.health_tv_not_paired))
        DriverStatus.CONNECTED -> HealthItem(tvName, W, str(R.string.health_tv_connected_detail), SettingsSection.TV, open, glance = str(R.string.health_tv_connected))
        DriverStatus.ERROR -> HealthItem(tvName, BAD, str(R.string.health_tv_refused_detail), SettingsSection.TV, fix, glance = str(R.string.health_tv_refused))
        // A TV box in standby often leaves the network, so silence is normal rather than a fault.
        else -> HealthItem(tvName, WAIT, str(R.string.health_tv_silent_detail), SettingsSection.TV, open, glance = str(R.string.health_tv_silent))
    }
    val speechModels = listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT).map { models[it.id] }
    val voiceItem = when {
        !settings.voiceEnabled -> HealthItem(voiceName, NONE, str(R.string.health_voice_off_detail), SettingsSection.VOICE, str(R.string.health_action_turn_on), glance = str(R.string.health_voice_off))
        !graph.voice.hasMicPermission() -> HealthItem(voiceName, BAD, str(R.string.health_voice_no_mic_detail), SettingsSection.VOICE, fix, glance = str(R.string.health_voice_no_mic))
        speechModels.any { it is ModelState.Downloading } -> HealthItem(voiceName, WAIT, str(R.string.health_voice_downloading_detail), SettingsSection.VOICE, open, glance = str(R.string.health_voice_downloading))
        speechModels.any { it != ModelState.Ready } -> HealthItem(voiceName, BAD, str(R.string.health_voice_not_installed_detail), SettingsSection.VOICE, fix, glance = str(R.string.health_voice_not_installed))
        // The problem's words come from the voice pipeline (not a resource here).
        voice.problem != null -> HealthItem(voiceName, BAD, voice.problem!!, SettingsSection.VOICE, fix, glance = str(R.string.health_glance_not_working))
        // Another app (usually Alexa) has taken the microphone; Android gives this app silence without an error.
        voice.micSilenced -> HealthItem(voiceName, BAD, str(R.string.health_voice_mic_busy_detail), SettingsSection.VOICE, fix, glance = str(R.string.health_voice_mic_busy))
        else -> HealthItem(
            voiceName, W,
            if (settings.wakeWordEnabled) str(R.string.health_voice_listening_for, settings.wakePhrase) else str(R.string.health_voice_tap_detail),
            SettingsSection.VOICE, open,
            glance = if (settings.wakeWordEnabled) str(R.string.shared_b_quoted, settings.wakePhrase.replaceFirstChar { it.uppercase() }) else str(R.string.health_voice_tap),
        )
    }
    val weatherItem = weatherHealth(
        context,
        hasLocation = settings.home.latitude != null && settings.home.longitude != null,
        placeName = settings.home.locationName,
        forecast = weather?.let { report -> weatherFetchedAt?.let { Forecast(report, it) } },
        failed = weatherFailed,
        nowMillis = dev.privateassistant.app.AppClock.millis(),
    )
    val homeItem = if (context.isDefaultHome()) HealthItem(homeName, W, str(R.string.health_home_this_app_detail), SettingsSection.TABLET, open, glance = str(R.string.health_home_this_app))
    else HealthItem(homeName, BAD, str(R.string.health_home_other_app_detail), SettingsSection.TABLET, str(R.string.health_action_change), glance = str(R.string.health_home_other_app))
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
fun lightsHealth(context: Context, status: DriverStatus, units: List<Device>, hasPermission: Boolean, bluetoothOn: Boolean, error: String?): HealthItem {
    val bad = HealthItem.State.PROBLEM
    val l = SettingsSection.LIGHTS
    val silent = units.filter { !it.state.online }
    fun str(id: Int, vararg args: Any): String = context.getString(id, *args)
    fun plural(id: Int, n: Int, vararg args: Any): String = context.resources.getQuantityString(id, n, *args)
    val name = str(R.string.health_lights)
    val open = str(R.string.health_action_open)
    val fix = str(R.string.health_action_fix)
    val details = str(R.string.health_action_details)
    return when {
        status == DriverStatus.NOT_CONFIGURED && units.isEmpty() -> HealthItem(name, HealthItem.State.NOT_SET_UP, str(R.string.health_lights_not_set_up_detail), l, str(R.string.health_action_set_up), glance = str(R.string.health_glance_not_set_up))
        status == DriverStatus.CONNECTED && silent.isEmpty() -> HealthItem(name, HealthItem.State.WORKING, plural(R.plurals.health_lights_connected_detail, units.size, units.size), l, open, glance = plural(R.plurals.health_lights_count, units.size, units.size))
        status == DriverStatus.CONNECTED && silent.size == units.size ->
            HealthItem(name, bad, str(R.string.health_lights_none_answering_detail), l, details, showOnHome = false, glance = str(R.string.health_lights_not_answering))
        status == DriverStatus.CONNECTED -> {
            // The household's own light names, as a list.
            val first = silent.take(3).joinToString { it.name }
            val names = if (silent.size > 3) plural(R.plurals.health_lights_names_and_more, silent.size - 3, first, silent.size - 3) else first
            HealthItem(name, bad, str(R.string.health_lights_no_signal_detail, names), l, details, showOnHome = false, glance = str(R.string.health_lights_some_answering, units.size - silent.size, units.size))
        }
        !hasPermission -> HealthItem(name, bad, str(R.string.health_lights_no_bluetooth_detail), l, fix, glance = str(R.string.health_lights_no_bluetooth))
        !bluetoothOn -> HealthItem(name, bad, str(R.string.health_lights_bluetooth_off_detail), l, fix, glance = str(R.string.health_lights_bluetooth_off))
        status == DriverStatus.CONNECTING -> HealthItem(name, HealthItem.State.WAITING, str(R.string.health_lights_connecting_detail), l, open, glance = str(R.string.health_lights_connecting))
        // [error] is the lights driver's own words (not a resource here).
        status == DriverStatus.ERROR -> HealthItem(name, bad, error ?: str(R.string.health_lights_damaged_detail), l, fix, glance = str(R.string.health_lights_damaged))
        else -> HealthItem(name, bad, error ?: str(R.string.health_lights_not_responding_detail), l, details, showOnHome = false, glance = str(R.string.health_lights_not_answering))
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
fun homeFault(context: Context, health: List<HealthItem>, lightsUnreachable: Boolean): HomeFault? {
    val problems = outsideSettings(health)
    val first = problems.firstOrNull() ?: return null
    val more = problems.size - 1
    fun plural(id: Int) = context.resources.getQuantityString(id, more, first.detail, more)
    return if (first.section == SettingsSection.LIGHTS && lightsUnreachable) {
        val text = if (more > 0) plural(R.plurals.health_fault_lights_unreachable_more) else context.getString(R.string.health_fault_lights_unreachable, first.detail)
        HomeFault(text, context.getString(R.string.health_action_fix), first.section)
    } else {
        val text = if (more > 0) plural(R.plurals.health_fault_and_more) else first.detail
        HomeFault(text, context.getString(R.string.health_action_details), if (problems.size > 1) SettingsSection.STATUS else first.section)
    }
}

/** [homeFault] in the words of the screen's own context. */
@Composable
fun homeFault(health: List<HealthItem>, lightsUnreachable: Boolean): HomeFault? = homeFault(LocalContext.current, health, lightsUnreachable)

/**
 * The weather service in words, for Settings → Overview only ([HealthItem.showOnHome] false in every state):
 * Wi-Fi that is not back yet after a restart or a wake is normal, and Home and the screen saver say
 * "Weather unavailable" or show the last forecast with its time instead of a warning.
 */
fun weatherHealth(context: Context, hasLocation: Boolean, placeName: String?, forecast: Forecast?, failed: Boolean, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): HealthItem {
    val section = SettingsSection.WEATHER
    fun str(id: Int, vararg args: Any): String = context.getString(id, *args)
    fun item(state: HealthItem.State, detail: String, glance: String, action: String = str(R.string.health_action_open)) =
        HealthItem(str(R.string.health_weather), state, detail, section, action, showOnHome = false, glance = glance)
    val last = forecast?.let { str(R.string.health_weather_last_forecast, forecastTime(it.fetchedAtMillis, nowMillis, zone)) }
    return when {
        !hasLocation -> item(HealthItem.State.NOT_SET_UP, str(R.string.health_weather_no_location_detail), str(R.string.health_weather_no_location), str(R.string.health_action_set_up))
        forecast != null && !failed -> item(HealthItem.State.WORKING, str(R.string.health_weather_showing_detail, placeName ?: str(R.string.health_weather_your_location_lower), last.orEmpty()), placeName ?: str(R.string.health_weather_your_location))
        forecast != null -> item(HealthItem.State.WAITING, str(R.string.health_weather_retrying_detail, last.orEmpty()), str(R.string.health_weather_kept))
        failed -> item(HealthItem.State.PROBLEM, str(R.string.health_weather_failed_detail), str(R.string.health_weather_failed))
        else -> item(HealthItem.State.WAITING, str(R.string.health_weather_getting_detail), str(R.string.health_weather_getting))
    }
}
