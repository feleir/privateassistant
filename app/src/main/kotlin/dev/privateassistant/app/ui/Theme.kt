package dev.privateassistant.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours of the current theme. Colour has one meaning each, in every
 * theme, so the screen can be read at a glance: amber is a light that is on
 * and nothing else, blue is the assistant, green is a timer, red is something
 * that needs attention.
 *
 * Backed by Compose state: switching [palette] repaints everything that reads
 * these, without passing a theme object through every function.
 */
object Ink {
    var palette: Palette by mutableStateOf(Palettes.Midnight)

    val Background get() = Color(palette.background)
    val Card get() = Color(palette.card)
    val Raised get() = Color(palette.raised)
    /** At least 3:1 on Card in every theme, so an "off" outline is visible without relying on fill. */
    val Outline get() = Color(palette.outline)
    val Hairline get() = Color(palette.hairline)
    val Text get() = Color(palette.text)
    val TextSecondary get() = Color(palette.textSecondary)
    val LightOn get() = Color(palette.lightOn)
    val OnLight get() = Color(palette.onLight)
    val Assistant get() = Color(palette.assistant)
    val ListeningFill get() = Color(palette.listeningFill)
    val Timer get() = Color(palette.timer)
    val Alert get() = Color(palette.alert)

    /** Buttons on a lit room: solid dark with amber marks by day, a slightly lighter warm brown at night. */
    val LitControl get() = if (palette.night) Color(0xFF4A361A) else Color(palette.onLight)
    val LitControlInk get() = if (palette.night) Color(palette.onLight) else Color(palette.lightOn)
    /** The edge of a lit room: none on a dark page, dark on a light page, warm at night. */
    val LitEdge: Color? get() = when {
        palette.night -> Color(Palettes.NIGHT_LIT_EDGE)
        palette.isLight -> Color(palette.onLight)
        else -> null
    }
    /** Small warnings that must not alarm: the idle screen and night use amber, never red. */
    val Caution get() = Color(0xFFE0A24A)
}

/** Spacing and shape come from one 8 dp unit; nothing on Home is smaller than 56 dp to touch. */
object Dim {
    val Gap = 16.dp
    val Pad = 24.dp
    val Touch = 56.dp
    val CardRadius = 28.dp
    val ControlRadius = 20.dp
    /** Running text stops here (about 70 characters a line); rows and controls stay full width. */
    val Measure = 600.dp
}

private fun scheme(p: Palette): ColorScheme {
    val base = if (p.isLight) lightColorScheme() else darkColorScheme()
    return base.copy(
        // Buttons are neutral so that amber keeps its single meaning.
        primary = Color(p.text),
        onPrimary = Color(p.background),
        primaryContainer = Color(p.raised),
        onPrimaryContainer = Color(p.text),
        secondary = Color(p.assistant),
        onSecondary = Color(p.background),
        secondaryContainer = Color(p.raised),
        onSecondaryContainer = Color(p.text),
        tertiary = Color(p.timer),
        background = Color(p.background),
        onBackground = Color(p.text),
        surface = Color(p.background),
        surfaceVariant = Color(p.raised),
        surfaceContainerLowest = Color(p.background),
        surfaceContainerLow = Color(p.card),
        surfaceContainer = Color(p.card),
        surfaceContainerHigh = Color(p.raised),
        surfaceContainerHighest = Color(p.raised),
        onSurface = Color(p.text),
        // Material draws outlined buttons with these two; the hairline and secondary text it would
        // otherwise use give such buttons an edge of about 1.5:1.
        onSurfaceVariant = Color(p.text),
        outline = Color(p.outline),
        outlineVariant = Color(p.outline),
        error = Color(p.alert),
        onError = Color(p.background),
    )
}

/**
 * The whole type scale: seven sizes, each with one job, so that from across the kitchen a size means
 * something ("big = name, medium = state, small = hint") rather than being 2 sp from its neighbour.
 * Sizes are in sp, so the system font size still scales every one of them.
 */
object TypeScale {
    /** The idle clock, read from the far side of a dark room. */
    val IdleClock = 180.sp
    /** The time on Home. */
    val Clock = 112.sp
    /** A running timer and other numbers read from the hob. */
    val BigNumber = 56.sp
    /** A setup step's title; the idle screen's lines. */
    val Heading = 40.sp
    /** Names and titles: rooms, panels, pages, the temperature, an answer. */
    val Name = 32.sp
    /** State and primary labels: "On 80%", "Didn't respond", the weather in words. */
    val State = 24.sp
    /** Secondary text, list rows and buttons. */
    val Body = 20.sp
    /** Hints only ("Tap to turn on", "You said: …"). */
    val Hint = 16.sp
}

// Figures of equal width, so a ticking clock or countdown never shuffles sideways.
private const val TABULAR = "tnum"

/**
 * The M3 roles, mapped onto [TypeScale]. Roles that share a size differ by weight or by where they are
 * used, never by 2 sp. Nothing is below 16 sp, and only hints are that small.
 */
internal val AppTypography = Typography().let { base ->
    base.copy(
        displayLarge = TextStyle(fontSize = TypeScale.Clock, lineHeight = 116.sp, fontWeight = FontWeight.Light, fontFeatureSettings = TABULAR),
        displayMedium = TextStyle(fontSize = TypeScale.BigNumber, lineHeight = 60.sp, fontWeight = FontWeight.Light, fontFeatureSettings = TABULAR),
        displaySmall = TextStyle(fontSize = TypeScale.Heading, lineHeight = 46.sp, fontWeight = FontWeight.Normal),
        headlineLarge = TextStyle(fontSize = TypeScale.Name, lineHeight = 38.sp, fontWeight = FontWeight.Medium),
        headlineMedium = TextStyle(fontSize = TypeScale.Name, lineHeight = 38.sp, fontWeight = FontWeight.Normal),
        headlineSmall = TextStyle(fontSize = TypeScale.State, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
        titleLarge = TextStyle(fontSize = TypeScale.State, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
        titleMedium = TextStyle(fontSize = TypeScale.Body, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
        titleSmall = TextStyle(fontSize = TypeScale.Body, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = TypeScale.Body, lineHeight = 28.sp),
        bodyMedium = TextStyle(fontSize = TypeScale.Body, lineHeight = 28.sp),
        bodySmall = TextStyle(fontSize = TypeScale.Hint, lineHeight = 22.sp),
        labelLarge = TextStyle(fontSize = TypeScale.Body, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = TypeScale.Hint, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = TypeScale.Hint, lineHeight = 20.sp),
    )
}

/** The idle clock: the one size above the M3 roles. */
val IdleClockStyle = TextStyle(fontSize = TypeScale.IdleClock, lineHeight = 184.sp, fontWeight = FontWeight.Light, fontFeatureSettings = TABULAR)

@Composable
fun HomeTheme(palette: Palette = Palettes.Midnight, content: @Composable () -> Unit) {
    Ink.palette = palette
    MaterialTheme(colorScheme = scheme(palette), typography = AppTypography, content = content)
}
