package dev.privateassistant.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.HealthItem
import dev.privateassistant.app.ui.NeedsYou
import dev.privateassistant.app.ui.SettingsGroup
import dev.privateassistant.app.ui.SettingsSection
import dev.privateassistant.app.ui.glanceTiles
import dev.privateassistant.app.ui.lightsHealth
import dev.privateassistant.app.ui.needsYou
import dev.privateassistant.app.ui.overviewHeading
import dev.privateassistant.app.ui.routinesGlance
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Settings structure: five groups, where every old page now lives, Back, and what Overview puts first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsNavTest {
    /** The app's own string resources (docs/I18N-PLAN.md, step 0.3), so the words below are the screen's. */
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun fiveGroupsInTheOrderTheNavShowsThem() {
        assertEquals(listOf("Overview", "Your home", "Voice", "Display", "Tablet & privacy"), SettingsGroup.entries.map { context.getString(it.titleRes) })
        // Each group opens on its own page, and that page is the one section that names the group.
        for (g in SettingsGroup.entries) {
            assertEquals(g, g.page.group)
            assertTrue(g.page.isGroupPage)
            assertEquals(1, SettingsSection.entries.count { it.group == g && it.isGroupPage })
        }
        assertEquals(SettingsSection.STATUS, SettingsGroup.OVERVIEW.page)
    }

    /** Other code opens Settings at these (Home's cards, the assistant bar, health rows): each still lands on its page. */
    @Test
    fun everyOldSectionHasAPlaceInTheNewGroups() {
        val expected = mapOf(
            SettingsSection.STATUS to SettingsGroup.OVERVIEW,
            SettingsSection.ROUTINES to SettingsGroup.HOME,
            SettingsSection.LIGHTS to SettingsGroup.HOME,
            SettingsSection.ROOMS to SettingsGroup.HOME,
            SettingsSection.TV to SettingsGroup.HOME,
            SettingsSection.VOICE to SettingsGroup.VOICE,
            SettingsSection.TABLET to SettingsGroup.TABLET,
            SettingsSection.PRIVACY to SettingsGroup.TABLET,
            SettingsSection.ADVANCED to SettingsGroup.TABLET,
        )
        for ((section, group) in expected) assertEquals(section.name, group, section.group)
        // Household pages and the installer's pages are no longer neighbours.
        assertTrue(SettingsSection.TV_APPS.group == SettingsGroup.HOME)
        assertEquals(SettingsGroup.DISPLAY, SettingsSection.HOME_LAYOUT.group)
        assertEquals(SettingsGroup.DISPLAY, SettingsSection.VOICE_FEEDBACK.group)
        assertEquals(SettingsGroup.DISPLAY, SettingsSection.SCREEN_SAVER.group)
        assertEquals(SettingsGroup.DISPLAY, SettingsSection.WEATHER.group)
        assertEquals(SettingsGroup.TABLET, SettingsSection.DOWNLOADS.group)
        assertEquals(SettingsGroup.VOICE, SettingsSection.WAKE_PHRASE.group)
    }

    @Test
    fun backGoesFromAPageToItsGroupThenToOverviewThenOut() {
        assertEquals(SettingsSection.HOME, SettingsSection.LIGHTS.back)
        assertEquals(SettingsSection.TABLET, SettingsSection.ADVANCED.back)
        assertEquals(SettingsSection.VOICE, SettingsSection.WAKE_PHRASE.back)
        assertEquals(SettingsSection.STATUS, SettingsSection.HOME.back)
        assertEquals(SettingsSection.STATUS, SettingsSection.TABLET.back)
        assertNull(SettingsSection.STATUS.back)
        // The speech test is opened from Advanced, and goes back there.
        assertEquals(SettingsSection.ADVANCED, SettingsSection.SPEECH_TEST.back)
        assertEquals(SettingsGroup.TABLET, SettingsSection.SPEECH_TEST.group)
        // The open-source licences are opened from Privacy, and go back there.
        assertEquals(SettingsSection.PRIVACY, SettingsSection.LICENCES.back)
        assertEquals(SettingsGroup.TABLET, SettingsSection.LICENCES.group)
    }

    @Test
    fun pageTitlesAreUniqueSoEachRowNamesOnePage() {
        val titles = SettingsSection.entries.map { context.getString(it.titleRes) }
        assertEquals(titles.size, titles.toSet().size)
    }

    private fun light(n: Int, online: Boolean) =
        Device("casambi:unit:$n", "Light $n", DeviceKind.LIGHT, setOf(Capability.ON_OFF), DeviceState(online = online), room = "Room")

    private val wardrobe = HealthItem("Lights", HealthItem.State.PROBLEM, "No signal from Wardrobe. Check the wall switch.", SettingsSection.LIGHTS, "Details", showOnHome = false)
    private val mic = HealthItem("Voice", HealthItem.State.PROBLEM, "This app is not allowed to use the microphone.", SettingsSection.VOICE, "Fix")
    private val tv = HealthItem("TV", HealthItem.State.WORKING, "Connected.", SettingsSection.TV, "Open", glance = "Connected")

    @Test
    fun overviewPutsRealFaultsThenPermissionRequestsFirst() {
        val needs = needsYou(context, listOf(wardrobe, mic, tv), doNotDisturbFor = "Goodnight")
        assertEquals(2, needs.size)
        assertEquals("Voice", needs[0].title)
        assertEquals(NeedsYou.Kind.FAULT, needs[0].kind)
        assertEquals(SettingsSection.VOICE, needs[0].section)
        assertEquals("Fix", needs[0].action)
        assertEquals("Allow Do Not Disturb access", needs[1].title)
        assertEquals(NeedsYou.Kind.PERMISSION, needs[1].kind)
        assertTrue(needs[1].detail, "Goodnight" in needs[1].detail)
        assertEquals("Allow", needs[1].action)
        assertNull(needs[1].section)
    }

    /** Lights that don't answer are a Settings-only matter, and even there informational: never an action card. */
    @Test
    fun silentLightsAreNeverAnActionCard() {
        assertTrue(needsYou(context, listOf(wardrobe, tv), doNotDisturbFor = null).isEmpty())
        val silent = lightsHealth(context, DriverStatus.CONNECTED, listOf(light(1, true), light(2, false)), hasPermission = true, bluetoothOn = true, error = null)
        assertTrue(needsYou(context, listOf(silent), null).isEmpty())
        // The glance tile still says so, in neutral words.
        val tile = glanceTiles(context, listOf(silent)).single()
        assertEquals("1 of 2 answering", tile.value)
        assertEquals(silent.detail, tile.detail)
        assertFalse(tile.attention)
    }

    @Test
    fun glanceTilesShowAValueAndOnlyExplainWhatIsNotWorking() {
        val tiles = glanceTiles(context, listOf(tv, mic, wardrobe))
        assertEquals("Connected", tiles[0].value)
        assertNull("a working row needs no sentence", tiles[0].detail)
        assertEquals(SettingsSection.TV, tiles[0].section)
        // A fault is on an action card above, in full; its tile only marks it, never repeats the sentence.
        assertNull(tiles[1].detail)
        assertEquals("Not working", tiles[1].value)
        assertTrue(tiles[1].attention)
        assertFalse(tiles[2].attention)
        // Not set up: the value says so, with no sentence repeating it.
        val weather = HealthItem("Weather", HealthItem.State.NOT_SET_UP, "No location yet.", SettingsSection.WEATHER, "Set up", glance = "No location")
        assertNull(glanceTiles(context, listOf(weather)).single().detail)
        // No "Open ›" or "Working" labels repeated per row: the value is the state.
        assertTrue(tiles.none { it.value.contains("›") || it.value == "Working" })
    }

    @Test
    fun theOverviewHeadingSaysHowThingsAre() {
        assertEquals("Everything is working", overviewHeading(context, emptyList()))
        val one = needsYou(context, listOf(mic), null)
        assertEquals("1 thing needs you", overviewHeading(context, one))
        assertEquals("2 things need you", overviewHeading(context, needsYou(context, listOf(mic), "Goodnight")))
    }

    @Test
    fun routinesInAWord() {
        assertEquals("None yet", routinesGlance(context, on = 0, total = 0))
        assertEquals("2 of 3 on", routinesGlance(context, on = 2, total = 3))
        assertEquals("All 3 on", routinesGlance(context, on = 3, total = 3))
        assertEquals("All off", routinesGlance(context, on = 0, total = 3))
    }
}
