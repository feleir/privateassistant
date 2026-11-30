package dev.privateassistant.lights

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.privateassistant.casambi.CasambiGroup
import dev.privateassistant.casambi.CasambiNetworkInfo
import dev.privateassistant.casambi.CasambiScene
import dev.privateassistant.lights.casambi.CachedGroup
import dev.privateassistant.lights.casambi.CachedScene
import dev.privateassistant.lights.casambi.CachedUnit
import dev.privateassistant.lights.casambi.LightsSnapshot
import dev.privateassistant.lights.casambi.LightsStore
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.ui.LightsApp
import dev.privateassistant.lights.ui.LightsTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class LightsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun configuredManager(scope: CoroutineScope): PhoneCasambiManager {
        val store = LightsStore(tempFolder.newFolder())
        store.saveSnapshot(
            LightsSnapshot(
                networkAddress = "AA:BB:CC:DD:EE:FF",
                networkName = "Home Lights",
                groups = listOf(
                    CachedGroup(1, "Living Room", listOf(10), isOn = true, level = 191, supportsDimmer = true),
                    CachedGroup(2, "Kitchen", listOf(11), isOn = false, level = 0, supportsDimmer = true),
                ),
                units = listOf(
                    CachedUnit(
                        id = 10,
                        name = "Floor Lamp",
                        groupId = 1,
                        isOn = true,
                        level = 191,
                        colorTempK = 3200,
                        minColorTempK = 2700,
                        maxColorTempK = 6500,
                        supportsDimmer = true,
                        supportsColorTemp = true,
                    ),
                    CachedUnit(
                        id = 11,
                        name = "Counter Strip",
                        groupId = 2,
                        isOn = false,
                        level = 0,
                        supportsDimmer = true,
                    ),
                ),
                scenes = listOf(
                    CachedScene(1, "Evening"),
                    CachedScene(2, "Morning"),
                ),
            ),
        )
        val info = CasambiNetworkInfo(
            uuid = "aabbccddeeff",
            id = "net-1",
            name = "Home Lights",
            revision = 1,
            protocolVersion = 11,
            grade = 1,
            groups = listOf(CasambiGroup(1, "Living Room", listOf(10)), CasambiGroup(2, "Kitchen", listOf(11))),
            scenes = listOf(CasambiScene(1, "Evening"), CasambiScene(2, "Morning")),
        )
        return PhoneCasambiManager(FakeCasambiSession(info, emptyList()), store, FakeBleScanner(), scope)
    }

    @Test
    fun permissionScreenRendersAndRequestsPermission() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val manager = configuredManager(scope)
            var requested = false
            composeRule.setContent {
                LightsTheme(useDynamicColor = false) {
                    LightsApp(
                        manager = manager,
                        hasBluetoothPermission = false,
                        onRequestPermission = { requested = true },
                    )
                }
            }
            composeRule.onNodeWithText("Bluetooth access needed").assertIsDisplayed()
            composeRule.onNodeWithText("Allow Bluetooth").performClick()
            assertTrue(requested)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun setupScreenRendersWhenUnconfigured() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = LightsStore(tempFolder.newFolder())
            val info = CasambiNetworkInfo("aabbccddeeff", "net-1", "Home", 1, 11, 1, emptyList(), emptyList())
            val manager = PhoneCasambiManager(FakeCasambiSession(info, emptyList()), store, FakeBleScanner(), scope)
            composeRule.setContent {
                LightsTheme(useDynamicColor = false) {
                    LightsApp(
                        manager = manager,
                        hasBluetoothPermission = true,
                        onRequestPermission = {},
                    )
                }
            }
            composeRule.onNodeWithText("Connect your lights").assertIsDisplayed()
            composeRule.onNodeWithText("Scanning nearby…").assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun controlsScreenRendersRoomsScenesExpandableLightAndWidgetSheet() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val manager = configuredManager(scope)
            composeRule.setContent {
                LightsTheme(useDynamicColor = false) {
                    LightsApp(
                        manager = manager,
                        hasBluetoothPermission = true,
                        onRequestPermission = {},
                    )
                }
            }

            composeRule.onNodeWithText("Home Lights").assertIsDisplayed()
            composeRule.onNodeWithText("All off").assertIsDisplayed()
            composeRule.onNodeWithText("Evening").assertIsDisplayed()
            composeRule.onNodeWithText("Living Room").assertIsDisplayed()
            composeRule.onNodeWithText("75%").assertIsDisplayed()
            composeRule.onNodeWithText("Kitchen").assertIsDisplayed()

            // Expand Living Room to reveal Floor Lamp and its Kelvin warmth readout
            composeRule.onNodeWithContentDescription("Show lights in Living Room").performClick()
            composeRule.onNodeWithText("Floor Lamp").assertIsDisplayed()
            composeRule.onNodeWithText("3200 K").assertIsDisplayed()

            // Open Widget favourites bottom sheet
            composeRule.onNodeWithContentDescription("Widget favourites").performClick()
            composeRule.onNodeWithText("Widget favourites").assertIsDisplayed()
            composeRule.onNodeWithText("0 / 6 pinned").assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }
}
