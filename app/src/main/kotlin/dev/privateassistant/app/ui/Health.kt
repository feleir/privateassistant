package dev.privateassistant.app.ui

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DriverStatus

/** One thing the tablet depends on, with a plain-language state and at most one way to fix it. */
data class HealthItem(
    val name: String,
    val ok: Boolean,
    /** True when the feature simply has not been set up; shown in Status but never as a warning. */
    val notSetUp: Boolean,
    val detail: String,
    val section: SettingsSection,
)

fun Context.isBluetoothOn(): Boolean = runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

fun Context.isDefaultHome(): Boolean {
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

    val units = devices.filter { it.kind == DeviceKind.LIGHT }
    val silent = units.count { !it.state.online }
    val lightsItem = when {
        lights == DriverStatus.NOT_CONFIGURED && units.isEmpty() -> HealthItem("Lights", false, true, "Not set up yet.", SettingsSection.LIGHTS)
        lights == DriverStatus.CONNECTED && silent == 0 -> HealthItem("Lights", true, false, "${units.size} lights connected.", SettingsSection.LIGHTS)
        lights == DriverStatus.CONNECTED -> HealthItem("Lights", false, false, "$silent of ${units.size} lights have no signal. Check their wall switches.", SettingsSection.LIGHTS)
        !graph.casambi.hasPermission() -> HealthItem("Lights", false, false, "Bluetooth permission was removed.", SettingsSection.LIGHTS)
        !context.isBluetoothOn() -> HealthItem("Lights", false, false, "Bluetooth is turned off on this tablet.", SettingsSection.LIGHTS)
        lights == DriverStatus.CONNECTING -> HealthItem("Lights", false, false, "Connecting to the lights…", SettingsSection.LIGHTS)
        else -> HealthItem("Lights", false, false, "Lights are not responding. The tablet may be out of Bluetooth range.", SettingsSection.LIGHTS)
    }
    val tvItem = when (tv) {
        DriverStatus.NOT_CONFIGURED -> HealthItem("TV", false, true, "Not paired yet.", SettingsSection.TV)
        DriverStatus.CONNECTED -> HealthItem("TV", true, false, "Connected.", SettingsSection.TV)
        DriverStatus.ERROR -> HealthItem("TV", false, false, "The TV no longer accepts this tablet. Pair it again.", SettingsSection.TV)
        else -> HealthItem("TV", false, false, "The TV is not answering. It may be unplugged or off the network.", SettingsSection.TV)
    }
    val voiceItem = when {
        !settings.voiceEnabled -> HealthItem("Voice", false, true, "Off. Touch and typing still work.", SettingsSection.VOICE)
        voice.problem != null -> HealthItem("Voice", false, false, voice.problem!!, SettingsSection.VOICE)
        else -> HealthItem("Voice", true, false, if (settings.wakeWordEnabled) "Listening for “${settings.wakePhrase}”." else "Tap the microphone to talk.", SettingsSection.VOICE)
    }
    val weatherItem = when {
        settings.home.latitude == null -> HealthItem("Weather", false, true, "No location yet.", SettingsSection.TABLET)
        weather == null -> HealthItem("Weather", false, false, "Can't reach the weather service.", SettingsSection.TABLET)
        else -> HealthItem("Weather", true, false, "Showing ${settings.home.locationName ?: "your location"}.", SettingsSection.TABLET)
    }
    val homeItem = if (context.isDefaultHome()) HealthItem("Home screen", true, false, "This app is the tablet's home screen.", SettingsSection.TABLET)
    else HealthItem("Home screen", false, true, "Another app is the tablet's home screen.", SettingsSection.TABLET)
    return listOf(lightsItem, tvItem, voiceItem, weatherItem, homeItem)
}
