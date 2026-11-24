package dev.privateassistant.app

import dev.privateassistant.app.ui.Palettes
import dev.privateassistant.app.ui.RoomIcons
import dev.privateassistant.app.ui.SceneIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    /**
     * A theme may change the mood, never the legibility. Thresholds follow WCAG:
     * 7:1 for main text, 4.5:1 for other text, 3:1 for shapes that carry meaning.
     */
    @Test
    fun everyThemeKeepsTextAndStatesReadable() {
        for (p in Palettes.all) {
            fun check(what: String, a: Long, b: Long, min: Double) {
                val ratio = Palettes.contrast(a, b)
                assertTrue("${p.name}: $what is %.2f:1, needs $min:1".format(ratio), ratio >= min)
            }
            for ((surface, on) in listOf("background" to p.background, "card" to p.card, "raised" to p.raised)) {
                check("text on $surface", p.text, on, 7.0)
                check("secondary text on $surface", p.textSecondary, on, 4.5)
            }
            check("text on a lit room", p.onLight, p.lightOn, 7.0)
            check("amber marks on dark controls", p.lightOn, p.onLight, 7.0)
            check("the outline of an off room", p.outline, p.card, 3.0)
            check("the outline of an off room against the page", p.outline, p.background, 3.0)
            check("alert text", p.alert, p.card, 4.5)
            check("assistant text", p.assistant, p.card, 4.5)
            check("timer text", p.timer, p.card, 4.5)
            check("selected chip (background colour on text colour)", p.background, p.text, 7.0)
            check("listening text", p.text, p.listeningFill, 7.0)
            for ((name, colour) in listOf("alert" to p.alert, "assistant" to p.assistant, "timer" to p.timer)) {
                check("$name text on the page", colour, p.background, 4.5)
                check("$name text on raised surfaces", colour, p.raised, 4.5)
            }
            // Outlined buttons, including Cancel on the listening bar.
            for ((surface, on) in listOf("card" to p.card, "background" to p.background, "listening bar" to p.listeningFill)) {
                check("button outline on $surface", p.outline, on, 3.0)
            }
            // A lit room must stand out from the page by shape, not hue. Amber alone manages that on a dark
            // page; on a light one it cannot (no amber reaches 3:1 on cream), so lit rooms get a dark edge.
            if (p.isLight) check("the dark edge of a lit room against the page", p.onLight, p.background, 3.0)
            else check("a lit room against the page", p.lightOn, p.background, 3.0)
            check("the label on the fill of an off room's brightness bar", p.background, p.outline, 4.5)
        }
    }

    /**
     * One brightness bar everywhere (UX-CRITIQUE-M3 #1): the level is always the luminous fill on a dark
     * inset track, in every theme and at night. The fill and the handle (drawn in the fill colour) must
     * stand out from the track, and the percentage must be readable on either part.
     */
    @Test
    fun theBrightnessBarFillStandsOutFromItsTrackInEveryTheme() {
        for (p in Palettes.all + Palettes.Night) {
            fun check(what: String, a: Long, b: Long, min: Double) {
                val ratio = Palettes.contrast(a, b)
                assertTrue("${p.name}: $what is %.2f:1, needs $min:1".format(ratio), ratio >= min)
            }
            val bar = Palettes.levelBar(p)
            check("bar fill against its track", bar.fill, bar.track, 3.0)
            check("the level written on the fill", bar.onFill, bar.fill, 4.5)
            check("the level written on the track", bar.onTrack, bar.track, 4.5)
            // The track is the dark part in every theme, so "more fill" always reads as "brighter".
            assertTrue("${p.name}: the fill must be lighter than the track", Palettes.contrast(bar.fill, 0xFF000000) > Palettes.contrast(bar.track, 0xFF000000))
        }
    }

    @Test
    fun automaticThemeFollowsDaylight() {
        val noon = java.time.LocalDateTime.of(2026, 11, 23, 12, 0)
        val rise = noon.withHour(8).withMinute(7)
        val set = noon.withHour(17).withMinute(52)
        assertTrue(Palettes.isDaylight(noon, rise, set))
        // Half an hour either side of sunrise and sunset counts as dark.
        assertTrue(!Palettes.isDaylight(noon.withHour(8).withMinute(30), rise, set))
        assertTrue(!Palettes.isDaylight(noon.withHour(17).withMinute(30), rise, set))
        assertTrue(Palettes.isDaylight(noon.withHour(17).withMinute(15), rise, set))
        // Without a forecast, or with yesterday's, fall back to fixed hours.
        assertTrue(Palettes.isDaylight(noon, null, null))
        assertTrue(!Palettes.isDaylight(noon.withHour(18), null, null))
        assertTrue(!Palettes.isDaylight(noon.withHour(20), rise.minusDays(1), set.minusDays(1)))

        assertEquals(Palettes.Paper, Palettes.resolve(Palettes.AUTO, daylight = true))
        assertEquals(Palettes.Midnight, Palettes.resolve(Palettes.AUTO, daylight = false))
        assertEquals(Palettes.Dusk, Palettes.resolve(Palettes.AUTO, daylight = false, night = "dusk"))
        assertEquals(Palettes.Midnight, Palettes.resolve(Palettes.AUTO, daylight = false, night = "paper"))
        assertEquals(Palettes.Dusk, Palettes.resolve("dusk", daylight = true))
        assertEquals(Palettes.Midnight, Palettes.resolve("no-such-theme", daylight = true))
    }

    @Test
    fun roomsAndScenesGetSensibleIconsFromTheirNames() {
        fun room(name: String) = RoomIcons.forRoom(name, emptyMap()).key
        assertEquals("kitchen", room("Kitchen"))
        assertEquals("sofa", room("Living Room"))
        assertEquals("bed", room("Master bedroom"))
        assertEquals("dining", room("Dining Room"))
        assertEquals("hall", room("Hall"))
        assertEquals("bath", room("Bathroom"))
        assertEquals("garden", room("Garden"))
        assertEquals("light", room("Zone 3"))
        // Whose room it is must not decide the picture.
        assertEquals("bath", room("Master bathroom"))
        assertEquals("bath", room("Guest bathroom"))
        assertEquals("bath", room("Family bathroom"))
        assertEquals("bath", room("Washroom"))
        assertEquals("garage", room("Workshop"))
        assertEquals("bed", room("Guest bedroom"))
        assertEquals("office", RoomIcons.forRoom("Kitchen", mapOf("Kitchen" to "office")).key)
        assertNotEquals(SceneIcons.forScene("Movie Night"), SceneIcons.forScene("Dinner"))
        assertEquals(SceneIcons.forScene("Relax"), SceneIcons.forScene("Cosy evening"))
    }
}
