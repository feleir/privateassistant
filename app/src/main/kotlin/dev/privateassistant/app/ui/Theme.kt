package dev.privateassistant.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Colour has one meaning each, so the screen can be read at a glance:
 * amber is a light that is on and nothing else, blue is the assistant,
 * green is a timer, red is something that needs attention.
 */
object Ink {
    val Background = Color(0xFF0B0F14)
    val Card = Color(0xFF151C26)
    val Raised = Color(0xFF1F2A37)
    /** 4.7:1 on Card, so an "off" outline is visible without relying on fill. */
    val Outline = Color(0xFF7F8FA3)
    val Hairline = Color(0xFF2E3A4A)
    val Text = Color(0xFFE8ECF1)
    val TextSecondary = Color(0xFF9AA7B6)
    val LightOn = Color(0xFFF2B950)
    val OnLight = Color(0xFF2A1E00)
    val Assistant = Color(0xFF6FB1E8)
    val Timer = Color(0xFF5FCF9A)
    val Alert = Color(0xFFFF8A75)
}

/** Spacing and shape come from one 8 dp unit; nothing on Home is smaller than 56 dp to touch. */
object Dim {
    val Gap = 16.dp
    val Pad = 24.dp
    val Touch = 56.dp
    val CardRadius = 28.dp
    val ControlRadius = 20.dp
}

private val Palette = darkColorScheme(
    // Buttons are neutral so that amber keeps its single meaning.
    primary = Ink.Text,
    onPrimary = Ink.Background,
    primaryContainer = Ink.Raised,
    onPrimaryContainer = Ink.Text,
    secondary = Ink.Assistant,
    onSecondary = Ink.Background,
    secondaryContainer = Color(0xFF1D3447),
    onSecondaryContainer = Ink.Text,
    tertiary = Ink.Timer,
    background = Ink.Background,
    surface = Ink.Background,
    surfaceVariant = Ink.Raised,
    surfaceContainerLowest = Ink.Background,
    surfaceContainerLow = Ink.Card,
    surfaceContainer = Ink.Card,
    surfaceContainerHigh = Ink.Raised,
    surfaceContainerHighest = Ink.Raised,
    onSurface = Ink.Text,
    onSurfaceVariant = Ink.TextSecondary,
    outline = Ink.Outline,
    outlineVariant = Ink.Hairline,
    error = Ink.Alert,
    onError = Ink.Background,
)

/** Sized for a screen read from across a kitchen: nothing below 16 sp. */
private val Type = Typography().let { base ->
    base.copy(
        displayLarge = TextStyle(fontSize = 112.sp, lineHeight = 116.sp, fontWeight = FontWeight.Light),
        displayMedium = TextStyle(fontSize = 56.sp, lineHeight = 60.sp, fontWeight = FontWeight.Light),
        displaySmall = TextStyle(fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.Normal),
        headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium),
        headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Normal),
        headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium),
        titleMedium = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
        titleSmall = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp),
        bodyMedium = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),
        bodySmall = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
        labelLarge = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 16.sp, lineHeight = 20.sp),
    )
}

@Composable
fun HomeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Palette, typography = Type, content = content)
}
