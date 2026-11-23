package dev.privateassistant.app.ui

import kotlin.math.pow

/**
 * One colour theme. Colours are plain 0xAARRGGBB numbers so the rules every
 * theme must meet (readable text, a visible "off" outline, …) can be checked
 * by a unit test without any Android code.
 *
 * Whatever the theme, each colour keeps its single meaning: [lightOn] is a
 * light that is on, [assistant] the assistant, [timer] a timer, [alert]
 * something that needs attention.
 */
data class Palette(
    val key: String,
    val name: String,
    val description: String,
    val isLight: Boolean,
    val background: Long,
    val card: Long,
    val raised: Long,
    val outline: Long,
    val hairline: Long,
    val text: Long,
    val textSecondary: Long,
    val lightOn: Long,
    val onLight: Long,
    val assistant: Long,
    val listeningFill: Long,
    val timer: Long,
    val alert: Long,
)

object Palettes {
    val Midnight = Palette(
        "midnight", "Midnight", "Blue-black. Calm in a dim room.", false,
        background = 0xFF0B0F14, card = 0xFF151C26, raised = 0xFF1F2A37, outline = 0xFF7F8FA3, hairline = 0xFF2E3A4A,
        text = 0xFFE8ECF1, textSecondary = 0xFF9AA7B6, lightOn = 0xFFF2B950, onLight = 0xFF2A1E00,
        assistant = 0xFF6FB1E8, listeningFill = 0xFF12304A, timer = 0xFF5FCF9A, alert = 0xFFFF8A75,
    )
    val Dusk = Palette(
        "dusk", "Dusk", "Warm brown. Sits well with wood and warm lighting.", false,
        background = 0xFF1A1310, card = 0xFF2A1F1A, raised = 0xFF3B2D26, outline = 0xFFB09A8C, hairline = 0xFF4D3C33,
        text = 0xFFF2EAE5, textSecondary = 0xFFC2AE9F, lightOn = 0xFFF2B950, onLight = 0xFF2A1E00,
        assistant = 0xFF8FBCE4, listeningFill = 0xFF1C3044, timer = 0xFF7FD3A4, alert = 0xFFFF8F7A,
    )
    val Paper = Palette(
        "paper", "Paper", "Light. Easiest to read in a bright kitchen.", true,
        background = 0xFFF3EFE7, card = 0xFFFFFFFF, raised = 0xFFE6E0D4, outline = 0xFF5B6470, hairline = 0xFFCFC7B8,
        text = 0xFF171B21, textSecondary = 0xFF4A5360,
        // A deeper amber than the dark themes use: it has to stand out from a pale page, and lit rooms
        // also get a dark edge there because no amber can reach 3:1 against cream on its own.
        lightOn = 0xFFE5A52E, onLight = 0xFF2A1E00,
        assistant = 0xFF185F9C, listeningFill = 0xFFD6E8F7, timer = 0xFF116B43, alert = 0xFFB3261E,
    )

    val all = listOf(Midnight, Dusk, Paper)

    /** Setting value for "light by day, dark in the evening". */
    const val AUTO = "auto"

    /**
     * The palette for a saved setting. With [AUTO] the light theme is used in daylight and the
     * household's dark theme ([night]) otherwise.
     */
    fun resolve(setting: String, daylight: Boolean, night: String = Midnight.key): Palette = when (setting) {
        AUTO -> if (daylight) Paper else all.firstOrNull { it.key == night && !it.isLight } ?: Midnight
        else -> all.firstOrNull { it.key == setting } ?: Midnight
    }

    /**
     * Whether it is light enough outside for the light theme: from half an hour after sunrise to
     * half an hour before sunset when the forecast gives them, otherwise 07:00–17:00.
     */
    fun isDaylight(now: java.time.LocalDateTime, sunrise: java.time.LocalDateTime?, sunset: java.time.LocalDateTime?): Boolean {
        if (sunrise != null && sunset != null && sunrise.toLocalDate() == now.toLocalDate()) {
            return now.isAfter(sunrise.plusMinutes(30)) && now.isBefore(sunset.minusMinutes(30))
        }
        return now.hour in 7..16
    }

    /** WCAG contrast ratio between two opaque colours, from 1 (identical) to 21 (black on white). */
    fun contrast(a: Long, b: Long): Double {
        fun luminance(c: Long): Double {
            fun channel(shift: Int): Double {
                val v = ((c shr shift) and 0xFF) / 255.0
                return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }
}
