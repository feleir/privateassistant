package dev.privateassistant.lights

import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.privateassistant.casambi.CasambiGroup
import dev.privateassistant.casambi.CasambiNetworkInfo
import dev.privateassistant.casambi.CasambiScene
import dev.privateassistant.lights.casambi.CachedGroup
import dev.privateassistant.lights.casambi.CachedScene
import dev.privateassistant.lights.casambi.CachedUnit
import dev.privateassistant.lights.casambi.LightsSnapshot
import dev.privateassistant.lights.casambi.LightsStore
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.widget.CasambiLightsWidget
import dev.privateassistant.lights.widget.WidgetItemKind
import dev.privateassistant.lights.widget.WidgetItemSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetStateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun richSnapshot(pinnedIds: List<String> = emptyList()): LightsSnapshot = LightsSnapshot(
        networkAddress = "AA:BB:CC:DD:EE:FF",
        networkName = "Home",
        groups = listOf(
            CachedGroup(1, "Living Room", listOf(10), isOn = true, level = 191, supportsDimmer = true),
            CachedGroup(2, "Kitchen", listOf(11), isOn = false, level = 0, supportsDimmer = true),
            CachedGroup(3, "Bedroom", listOf(12), isOn = false, level = 0, supportsDimmer = true),
            CachedGroup(4, "Office", listOf(13), isOn = true, level = 255, supportsDimmer = true),
            CachedGroup(5, "Hallway", listOf(14), isOn = false, level = 0, supportsDimmer = false),
        ),
        units = listOf(
            CachedUnit(10, "Floor Lamp", groupId = 1, isOn = true, level = 191, supportsDimmer = true),
        ),
        scenes = listOf(
            CachedScene(1, "Evening"),
            CachedScene(2, "Reading"),
            CachedScene(3, "Night"),
        ),
        pinnedIds = pinnedIds,
    )

    @Test
    fun autoSelectionIncludesGroupsAndScenesUpToSix() {
        val tiles = WidgetItemSelector.select(richSnapshot())
        assertEquals(6, tiles.size)
        // 4 groups + 2 scenes by default
        assertEquals(
            listOf("group:1", "group:2", "group:3", "group:4", "scene:1", "scene:2"),
            tiles.map { it.id },
        )
        assertEquals(75, tiles.first().levelPercent)
        assertEquals(WidgetItemKind.SCENE, tiles[4].kind)
    }

    @Test
    fun pinnedSelectionOverridesDefaultsAndPreservesOrder() {
        val snap = richSnapshot(pinnedIds = listOf("scene:2", "unit:10", "group:5", "missing:99"))
        val tiles = WidgetItemSelector.select(snap)
        assertEquals(listOf("scene:2", "unit:10", "group:5"), tiles.map { it.id })
    }

    @Test
    fun unconfiguredSnapshotYieldsEmptyTilesAndEmptyWidgetView() {
        val empty = LightsSnapshot()
        assertTrue(WidgetItemSelector.select(empty).isEmpty())

        val ctx = RuntimeEnvironment.getApplication()
        val remoteViews = CasambiLightsWidget.buildRemoteViews(ctx, empty)
        val inflated = remoteViews.apply(ctx, FrameLayout(ctx))

        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_empty_state).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_content).visibility)
    }

    @Test
    fun configuredWidgetRendersTitleTilesAndHandlesBroadcast() {
        val ctx = RuntimeEnvironment.getApplication() as LightsApplication
        val snap = richSnapshot(pinnedIds = listOf("group:1", "scene:1"))
        val remoteViews = CasambiLightsWidget.buildRemoteViews(ctx, snap)
        val inflated = remoteViews.apply(ctx, FrameLayout(ctx))

        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_empty_state).visibility)
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_content).visibility)
        assertEquals("Home", inflated.findViewById<TextView>(R.id.widget_title).text.toString())
        assertEquals("Living Room", inflated.findViewById<TextView>(R.id.tile_0_title).text.toString())
        assertEquals("75%", inflated.findViewById<TextView>(R.id.tile_0_subtitle).text.toString())
        assertEquals("Evening", inflated.findViewById<TextView>(R.id.tile_1_title).text.toString())
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_row_1).visibility)

        // Verify widget broadcast dispatches cleanly without crashing.
        val store = LightsStore(tempFolder.newFolder()).apply { saveSnapshot(snap) }
        val session = FakeCasambiSession(
            CasambiNetworkInfo("aabbccddeeff", "net-1", "Home", 1, 11, 1, listOf(CasambiGroup(1, "Living Room", listOf(10))), listOf(CasambiScene(1, "Evening"))),
            emptyList(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val testManager = PhoneCasambiManager(session, store, FakeBleScanner(), scope)
            ctx.replaceManagerForTest(testManager)

            val widget = CasambiLightsWidget()
            widget.onReceive(ctx, Intent(ctx, CasambiLightsWidget::class.java).setAction(CasambiLightsWidget.ACTION_ALL_OFF))
            // Wait briefly for the appScope coroutine to process
            val deadline = System.currentTimeMillis() + 3_000L
            while (session.commands.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            assertEquals(listOf("turnOff:Network"), session.commands)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun widgetAdaptsBetweenOneRowThreeTilesAndTwoRowsSixTiles() {
        val ctx = RuntimeEnvironment.getApplication()
        val snap = richSnapshot()

        // 1 launcher row (~60dp): 3 tiles, compact (no header, row 1 hidden)
        val oneRowOpts = android.os.Bundle().apply {
            putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60)
        }
        val oneRow = CasambiLightsWidget.buildRemoteViews(ctx, snap, oneRowOpts).apply(ctx, FrameLayout(ctx))
        assertEquals(View.GONE, oneRow.findViewById<View>(R.id.widget_header).visibility)
        assertEquals(View.VISIBLE, oneRow.findViewById<View>(R.id.widget_row_0).visibility)
        assertEquals(View.GONE, oneRow.findViewById<View>(R.id.widget_row_1).visibility)

        // 2 launcher rows (~130dp): 6 tiles in 2 rows of 3, no header
        val twoRowOpts = android.os.Bundle().apply {
            putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130)
        }
        val twoRow = CasambiLightsWidget.buildRemoteViews(ctx, snap, twoRowOpts).apply(ctx, FrameLayout(ctx))
        assertEquals(View.GONE, twoRow.findViewById<View>(R.id.widget_header).visibility)
        assertEquals(View.VISIBLE, twoRow.findViewById<View>(R.id.widget_row_0).visibility)
        assertEquals(View.VISIBLE, twoRow.findViewById<View>(R.id.widget_row_1).visibility)

        // 3+ launcher rows (~200dp): header + 6 tiles
        val tallOpts = android.os.Bundle().apply {
            putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 200)
        }
        val tall = CasambiLightsWidget.buildRemoteViews(ctx, snap, tallOpts).apply(ctx, FrameLayout(ctx))
        assertEquals(View.VISIBLE, tall.findViewById<View>(R.id.widget_header).visibility)
        assertEquals(View.VISIBLE, tall.findViewById<View>(R.id.widget_row_1).visibility)
    }

    @Test
    fun optimisticPreviewTogglesGroupAndUnitAndAllOff() {
        val snap = richSnapshot()
        val toggledOff = CasambiLightsWidget.previewToggle(snap, "group:1")
        assertEquals(false, toggledOff.groups.first { it.id == 1 }.isOn)
        val toggledOn = CasambiLightsWidget.previewToggle(snap, "group:2")
        assertEquals(true, toggledOn.groups.first { it.id == 2 }.isOn)
        assertEquals(255, toggledOn.groups.first { it.id == 2 }.level)
        val allOff = CasambiLightsWidget.previewAllOff(snap)
        assertTrue(allOff.groups.none { it.isOn })
        assertTrue(allOff.units.none { it.isOn })
    }
}
