package dev.privateassistant.app

import android.os.Looper
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.PrivacyPage
import dev.privateassistant.assistant.WikipediaSearch
import dev.privateassistant.casambi.CasambiCloud
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceDriver
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.DeviceState
import dev.privateassistant.core.DriverStatus
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /** Takes every command and changes nothing: no light command leaves the test. */
    private class FakeDriver(override val id: String, list: List<Device>) : DeviceDriver {
        override val devices = MutableStateFlow(list)
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val received = mutableListOf<Pair<String, Command>>()
        override suspend fun execute(deviceId: String, command: Command) {
            received += deviceId to command
        }
    }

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
        assertTrue(fake.received.all { (id, _) -> id.startsWith("fake:") })
    }

    @Test
    fun theVetoLogNamesTheToolAndItsArgumentNamesNeverTheirValues() {
        val line = AppGraph.vetoLogLine(ToolCall("control_lights", jsonArgs("target" to "Grandma's room", "action" to "off")))
        assertTrue(line, "control_lights" in line)
        assertTrue(line, "target" in line && "action" in line)
        assertFalse(line, "Grandma" in line)
        assertFalse(line, "off]" in line || "\"off\"" in line)
    }

    /** Once by the failure's type (SettingsStore), once as the fixed sentence (AppGraph at start): never the contents. */
    @Test
    fun aDamagedSettingsFileIsLoggedOnceWithoutItsContents() {
        File(app.filesDir, "settings.json").writeText("{\"home\": {\"locationName\": \"Calle Secreta 12\"")
        ShadowLog.clear()
        val second = AppGraph(app)
        try {
            idle()
            val lines = ShadowLog.getLogsForTag("Settings")
            assertEquals(lines.toString(), 2, lines.size)
            assertTrue(lines.all { it.type == Log.WARN })
            assertEquals(1, lines.count { "kotlinx.serialization" in it.msg })
            assertEquals(1, lines.count { it.msg == second.settings.loadProblem })
            assertFalse(lines.any { "Calle Secreta" in it.msg })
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
