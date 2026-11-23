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
            check("a lit room against the page", p.lightOn, p.background, 1.5)
        }
    }

    @Test
    fun automaticThemeIsLightByDayAndDarkInTheEvening() {
        assertEquals(Palettes.Paper, Palettes.resolve(Palettes.AUTO, 12))
        assertEquals(Palettes.Midnight, Palettes.resolve(Palettes.AUTO, 22))
        assertEquals(Palettes.Midnight, Palettes.resolve(Palettes.AUTO, 6))
        assertEquals(Palettes.Dusk, Palettes.resolve("dusk", 12))
        assertEquals(Palettes.Midnight, Palettes.resolve("no-such-theme", 12))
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
        assertEquals("office", RoomIcons.forRoom("Kitchen", mapOf("Kitchen" to "office")).key)
        assertNotEquals(SceneIcons.forScene("Movie Night"), SceneIcons.forScene("Dinner"))
        assertEquals(SceneIcons.forScene("Relax"), SceneIcons.forScene("Cosy evening"))
    }
}
