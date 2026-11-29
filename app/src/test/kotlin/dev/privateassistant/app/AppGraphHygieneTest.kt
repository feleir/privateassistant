package dev.privateassistant.app

import android.Manifest
import android.os.Looper
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.testing.FakeDriver
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.PrivacyPage
import dev.privateassistant.assistant.WikipediaSearch
import dev.privateassistant.casambi.CasambiCloud
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/** AppGraph's own small rules: the tapped scene, what its log lines leave out, and the privacy page's addresses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppGraphHygieneTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun aTvCommandKeepsTheTappedSceneAndALightCommandClearsIt() {
        val fake = FakeDriver(
            "fake",
            listOf(
                Device("fake:scene:1", "Dinner", DeviceKind.SCENE, setOf(Capability.ACTIVATE)),
                Device("fake:unit:1", "Kitchen Island", DeviceKind.LIGHT, setOf(Capability.ON_OFF, Capability.DIM), DeviceState(online = true, on = true, level = 0.8f), room = "Kitchen"),
                Device("fake:tv", "Living room TV", DeviceKind.TV, setOf(Capability.MEDIA_REMOTE), DeviceState(on = true)),
            ),
        )
        graph.home.addDriver(fake)
        idle()

        graph.act("fake:scene:1", Command.Activate)
        idle()
        assertEquals("fake:scene:1", graph.activeScene.value)

        graph.act("fake:tv", Command.PressKey(TvKey.MUTE))
        idle()
        assertEquals("a TV command is not a change to the lights", "fake:scene:1", graph.activeScene.value)

        graph.sendToLights("fake:unit:1", Command.SetPower(false), setOf("fake:unit:1"), "Kitchen Island")
        idle()
        assertNull("a light changed by hand ends the scene", graph.activeScene.value)
        assertTrue(fake.log.all { (id, _) -> id.startsWith("fake:") })
    }

    @Test
    fun theVetoLogNamesTheToolAndItsArgumentNamesNeverTheirValues() {
        val line = AppGraph.vetoLogLine(ToolCall("control_lights", jsonArgs("target" to "Grandma's room", "action" to "off")))
        assertTrue(line, "control_lights" in line)
        assertTrue(line, "target" in line && "action" in line)
        assertFalse(line, "Grandma" in line)
        assertFalse(line, "off]" in line || "\"off\"" in line)
    }

    /**
     * One line, by the failure's type (SettingsStore), never the contents. The fixed sentence is what Settings shows
     * ([dev.privateassistant.app.data.SettingsStore.loadProblem]); AppGraph does not log it again.
     */
    @Test
    fun aDamagedSettingsFileIsLoggedOnceWithoutItsContents() {
        File(app.filesDir, "settings.json").writeText("{\"home\": {\"locationName\": \"Calle Secreta 12\"")
        ShadowLog.clear()
        val second = AppGraph(app, TestApp.OPTIONS)
        try {
            idle()
            val lines = ShadowLog.getLogsForTag("Settings")
            assertEquals(lines.toString(), 1, lines.size)
            assertTrue(lines.all { it.type == Log.WARN })
            assertEquals(1, lines.count { "kotlinx.serialization" in it.msg })
            assertNotNull(second.settings.loadProblem)
            assertEquals(0, lines.count { it.msg == second.settings.loadProblem })
            assertFalse(lines.any { "Calle Secreta" in it.msg })
        } finally {
            second.scope.cancel()
        }
    }

    /**
     * The JVM tests never reach a real light or TV (TestApp.OPTIONS): a graph built on a tablet with a lights network,
     * a paired TV and a paired Samsung, and Bluetooth allowed, adds the drivers to the home but starts none of them.
     * The addresses are documentation ones (RFC 5737), so even a mistake here reaches nothing.
     */
    @Test
    fun underTheTestsTheDriversAreAddedButNeverStarted() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        graph.settings.update {
            it.copy(
                casambiAddress = "AA:BB:CC:DD:EE:01", casambiName = "Home",
                tvHost = "192.0.2.40", tvName = "Living room TV", tvPaired = true,
                samsungHost = "192.0.2.54", samsungName = "Samsung", samsungPaired = true,
            )
        }
        val second = AppGraph(app, TestApp.OPTIONS)
        try {
            idle()
            assertEquals(DriverStatus.NOT_CONFIGURED, second.casambi.status.value)
            assertFalse("no Bluetooth search either", second.casambi.scanning.value)
            assertEquals(DriverStatus.NOT_CONFIGURED, second.tv.status.value)
            assertTrue(second.tv.devices.value.isEmpty())
            assertSame("added to the home", second.casambi, second.home.driver(second.casambi.id))
            assertSame("added to the home", second.tv, second.home.driver(second.tv.id))
        } finally {
            second.scope.cancel()
        }
    }

    @Test
    fun everyAddressTheAppMayReachIsOnThePrivacyPage() {
        graph.settings.update { it.copy(home = it.home.copy(newsFeeds = listOf("https://feeds.bbci.co.uk/news/rss.xml", "https://example.org/feed.xml"))) }
        compose.setContent { HomeTheme { Column(Modifier.verticalScroll(rememberScrollState())) { PrivacyPage(graph) } } }
        compose.waitForIdle()
        val hosts = graph.allowedHosts + WikipediaSearch.HOST + CasambiCloud.HOST
        assertTrue(hosts.toString(), "example.org" in hosts)
        for (host in hosts) {
            assertTrue("$host is on the page", compose.onAllNodesWithText(host, substring = true).fetchSemanticsNodes().isNotEmpty())
        }
    }
}
