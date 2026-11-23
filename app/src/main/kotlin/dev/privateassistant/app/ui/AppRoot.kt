package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.AppGraph

private val Palette = darkColorScheme(
    primary = Color(0xFFF2B950),
    onPrimary = Color(0xFF2A1E00),
    primaryContainer = Color(0xFF5A4310),
    onPrimaryContainer = Color(0xFFFFE2A6),
    secondary = Color(0xFF8FB8DE),
    background = Color(0xFF0C1016),
    surface = Color(0xFF0C1016),
    surfaceVariant = Color(0xFF1B2430),
    surfaceContainer = Color(0xFF151C26),
    surfaceContainerHigh = Color(0xFF1B2430),
    surfaceContainerHighest = Color(0xFF243040),
    onSurface = Color(0xFFE8ECF1),
    onSurfaceVariant = Color(0xFF9AA7B6),
    outline = Color(0xFF3A4757),
)

private enum class Screen(val label: String) { HOME("Home"), APPS("Apps"), SETTINGS("Settings") }

@Composable
fun AppRoot(graph: AppGraph, onRequestPermissions: () -> Unit, onVoiceSettingChanged: () -> Unit) {
    MaterialTheme(colorScheme = Palette) {
        var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(Unit) { graph.messages.collect { snackbar.showSnackbar(it) } }
        // As the launcher there is nowhere to go "back" to; back returns to the dashboard.
        BackHandler(enabled = true) { screen = Screen.HOME }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(containerColor = Color.Transparent) {
                        Spacer(Modifier.weight(1f))
                        for (s in Screen.entries) {
                            NavigationRailItem(
                                selected = screen == s,
                                onClick = { screen = s },
                                icon = {
                                    Icon(
                                        when (s) {
                                            Screen.HOME -> Icons.Default.Home
                                            Screen.APPS -> Icons.Default.Apps
                                            Screen.SETTINGS -> Icons.Default.Settings
                                        },
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(s.label) },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    }
                    Box(Modifier.weight(1f).padding(end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                        when (screen) {
                            Screen.HOME -> DashboardScreen(graph, onOpenSettings = { screen = Screen.SETTINGS })
                            Screen.APPS -> AppsScreen()
                            Screen.SETTINGS -> SettingsScreen(graph, onRequestPermissions, onVoiceSettingChanged)
                        }
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}
