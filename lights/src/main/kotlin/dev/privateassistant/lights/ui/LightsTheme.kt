package dev.privateassistant.lights.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext

/**
 * Refined warm-lighting Material Design 3 fallback palettes used when dynamic color is disabled
 * or unavailable. On Android 13+ phones, [LightsTheme] prefers Material You dynamic color so the
 * app matches the user's wallpaper seamlessly.
 */
private val WarmLightColorScheme = lightColorScheme(
    primary = Color(0xFF7B5800),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDEA0),
    onPrimaryContainer = Color(0xFF261900),
    secondary = Color(0xFF6C5C3F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF6E0BB),
    onSecondaryContainer = Color(0xFF251A04),
    tertiary = Color(0xFF4C6545),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCEEBC2),
    onTertiaryContainer = Color(0xFF0A2007),
    background = Color(0xFFFFF8F2),
    onBackground = Color(0xFF1F1B13),
    surface = Color(0xFFFFF8F2),
    onSurface = Color(0xFF1F1B13),
    surfaceVariant = Color(0xFFEDE1CF),
    onSurfaceVariant = Color(0xFF4D4639),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF2E6),
    surfaceContainer = Color(0xFFF5ECE0),
    surfaceContainerHigh = Color(0xFFEFE6DA),
    surfaceContainerHighest = Color(0xFFE9E0D4),
    outline = Color(0xFF7F7667),
    outlineVariant = Color(0xFFD0C5B4),
)

private val WarmDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF4BF4F),
    onPrimary = Color(0xFF412D00),
    primaryContainer = Color(0xFF5D4200),
    onPrimaryContainer = Color(0xFFFFDEA0),
    secondary = Color(0xFFD9C4A0),
    onSecondary = Color(0xFF3B2E15),
    secondaryContainer = Color(0xFF53452A),
    onSecondaryContainer = Color(0xFFF6E0BB),
    tertiary = Color(0xFFB2CFA7),
    onTertiary = Color(0xFF1F361A),
    tertiaryContainer = Color(0xFF354D2F),
    onTertiaryContainer = Color(0xFFCEEBC2),
    background = Color(0xFF17130C),
    onBackground = Color(0xFFEBE1D4),
    surface = Color(0xFF17130C),
    onSurface = Color(0xFFEBE1D4),
    surfaceVariant = Color(0xFF4D4639),
    onSurfaceVariant = Color(0xFFD0C5B4),
    surfaceContainerLowest = Color(0xFF120E07),
    surfaceContainerLow = Color(0xFF1F1B13),
    surfaceContainer = Color(0xFF241F17),
    surfaceContainerHigh = Color(0xFF2E2921),
    surfaceContainerHighest = Color(0xFF39342B),
    outline = Color(0xFF998F80),
    outlineVariant = Color(0xFF4D4639),
)

object LightsColors {
    val WarmAmberGlowLight = Color(0xFFFFD87D)
    val WarmAmberGlowDark = Color(0xFF5A400D)
    val WarmKelvin = Color(0xFFFFB74D)
    val NeutralKelvin = Color(0xFFFFF1D0)
    val CoolKelvin = Color(0xFFB3E5FC)
    val ConnectedGreen = Color(0xFF4CAF50)
    val ConnectingAmber = Color(0xFFF5A623)

    /**
     * Blends a subtle warm-lighting glow into the Material You `primaryContainer` so lit room cards
     * harmonize with any wallpaper while staying unmistakably "illuminated".
     */
    @Composable
    fun litContainer(darkTheme: Boolean = isSystemInDarkTheme()): Color {
        val base = MaterialTheme.colorScheme.primaryContainer
        val glow = if (darkTheme) WarmAmberGlowDark else WarmAmberGlowLight
        return lerp(base, glow, 0.35f)
    }

    @Composable
    fun onLitContainer(): Color = MaterialTheme.colorScheme.onPrimaryContainer
}

@Composable
fun LightsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    useDynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme: ColorScheme = if (useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }.getOrElse {
            if (darkTheme) WarmDarkColorScheme else WarmLightColorScheme
        }
    } else {
        if (darkTheme) WarmDarkColorScheme else WarmLightColorScheme
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
