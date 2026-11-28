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
    /**
     * The late-evening dashboard (22:00–07:00): no bright amber fills. A lit room is then a dark warm
     * card with a warm edge and warm text ([lightOn] is that fill, [onLight] its text), so it still
     * reads as "on" by edge, glyph and words without lighting up a dark room.
     */
    val night: Boolean = false,
)

object Palettes {
    // i18n 0.3: TODO(0.3-B) the themes' names and descriptions stay literal until SettingsScreen.kt (batch B) is merged:
    // it reads them from these plain values, and PaletteTest and the night logic use them outside composition.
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

    /**
     * Used by Home between 22:00 and 07:00 whatever theme was chosen: dimmer text, a near-black page and
     * lit rooms as muted warm cards rather than amber slabs. Not offered in Settings.
     */
    val Night = Palette(
        "night", "Night", "Dim and warm, for late evening.", false,
        background = 0xFF050709, card = 0xFF0E1218, raised = 0xFF19202A, outline = 0xFF6F7A88, hairline = 0xFF222A35,
        text = 0xFFC9CFD6, textSecondary = 0xFF8F9AA7,
        // A lit room: warm text on a dark warm fill, edged in the idle clock's night amber.
        lightOn = 0xFF33240F, onLight = 0xFFF0C98A,
        assistant = 0xFF6A9CC8, listeningFill = 0xFF0E2236, timer = 0xFF58B88A, alert = 0xFFE58872,
        night = true,
    )

    /** The warm edge of a lit room at night (5:1 on the night page). */
    const val NIGHT_LIT_EDGE = 0xFFB8793AL

    /** The Stop button while something rings at night: warm, not white, with dark text (7:1). */
    const val NIGHT_STOP = 0xFFD49A55L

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

    /** The dark inset behind a brightness bar at night: darker than a lit night card, so the warm fill reads as the level. */
    const val NIGHT_LEVEL_TRACK = 0xFF1A1208L

    /**
     * The brightness bar's colours. One rule in every theme and on every surface (room cards by day and at
     * night, the room panel): the level is the luminous fill on a dark inset track, and the handle is drawn
     * in the fill colour (UX-CRITIQUE-M3 #1). [onFill] and [onTrack] are for the percentage written on it.
     */
    class LevelBarColors(val track: Long, val fill: Long, val onFill: Long, val onTrack: Long)

    fun levelBar(p: Palette): LevelBarColors =
        if (p.night) LevelBarColors(track = NIGHT_LEVEL_TRACK, fill = NIGHT_LIT_EDGE, onFill = 0xFF000000, onTrack = p.onLight)
        else LevelBarColors(track = p.onLight, fill = p.lightOn, onFill = p.onLight, onTrack = p.lightOn)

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
