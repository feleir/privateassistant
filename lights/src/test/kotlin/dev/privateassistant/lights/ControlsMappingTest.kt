package dev.privateassistant.lights

import android.app.PendingIntent
import android.content.Intent
import android.service.controls.Control
import android.service.controls.DeviceTypes
import android.service.controls.actions.BooleanAction
import android.service.controls.actions.CommandAction
import android.service.controls.actions.FloatAction
import android.service.controls.templates.StatelessTemplate
import android.service.controls.templates.ToggleRangeTemplate
import android.service.controls.templates.ToggleTemplate
import dev.privateassistant.lights.casambi.CachedGroup
import dev.privateassistant.lights.casambi.CachedScene
import dev.privateassistant.lights.casambi.CachedUnit
import dev.privateassistant.lights.casambi.ConnectionPhase
import dev.privateassistant.lights.casambi.LightsSnapshot
import dev.privateassistant.lights.controls.ControlCommandExecutor
import dev.privateassistant.lights.controls.ControlTarget
import dev.privateassistant.lights.controls.ControlsMapper
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ControlsMappingTest {

    private fun pendingIntent(): PendingIntent {
        val ctx = RuntimeEnvironment.getApplication()
        return PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, LightsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun snapshot(): LightsSnapshot = LightsSnapshot(
        networkAddress = "AA:BB:CC:DD:EE:FF",
        networkName = "Apartment",
        groups = listOf(
            CachedGroup(id = 1, name = "Living Room", unitIds = listOf(10, 11), isOn = true, level = 153, supportsDimmer = true),
            CachedGroup(id = 2, name = "Hallway", unitIds = listOf(12), isOn = false, level = 0, supportsDimmer = false),
        ),
        units = listOf(
            CachedUnit(id = 10, name = "Pendant", groupId = 1, isOn = true, level = 153, supportsDimmer = true),
            CachedUnit(id = 12, name = "Hall Relay", groupId = 2, isOn = false, level = 0, supportsDimmer = false),
        ),
        scenes = listOf(
            CachedScene(id = 7, name = "Movie Night"),
        ),
    )

    @Test
    fun formatAndParseControlIds() {
        assertEquals("group:1", ControlsMapper.formatId(ControlTarget.Group(1)))
        assertEquals("unit:42", ControlsMapper.formatId(ControlTarget.Unit(42)))
        assertEquals("scene:7", ControlsMapper.formatId(ControlTarget.Scene(7)))
        assertEquals("all:off", ControlsMapper.formatId(ControlTarget.AllOff))

        assertEquals(ControlTarget.Group(1), ControlsMapper.parseId("group:1"))
        assertEquals(ControlTarget.Unit(42), ControlsMapper.parseId("unit:42"))
        assertEquals(ControlTarget.Scene(7), ControlsMapper.parseId("scene:7"))
        assertEquals(ControlTarget.AllOff, ControlsMapper.parseId("all:off"))

        assertNull(ControlsMapper.parseId("invalid"))
        assertNull(ControlsMapper.parseId("group:abc"))
        assertNull(ControlsMapper.parseId("other:1"))
    }

    @Test
    fun buildStatelessControlsIncludesAllOffGroupsUnitsAndScenes() {
        val controls = ControlsMapper.buildStatelessControls(snapshot(), pendingIntent())
        val ids = controls.map { it.controlId }
        assertEquals(listOf("all:off", "group:1", "group:2", "unit:10", "unit:12", "scene:7"), ids)

        val scene = controls.first { it.controlId == "scene:7" }
        assertEquals(DeviceTypes.TYPE_ROUTINE, scene.deviceType)
        assertEquals("Apartment", scene.structure)

        val unit = controls.first { it.controlId == "unit:10" }
        assertEquals("Living Room", unit.zone)
        assertEquals(DeviceTypes.TYPE_LIGHT, unit.deviceType)
    }

    @Test
    fun buildStatefulControlsCreatesExpectedTemplates() {
        val snap = snapshot()
        val pi = pendingIntent()

        // Dimmable group -> ToggleRangeTemplate
        val dimGroup = ControlsMapper.buildStatefulControl("group:1", snap, ConnectionPhase.IDLE, pi)
        assertEquals(Control.STATUS_OK, dimGroup.status)
        val rangeTemplate = assertIs<ToggleRangeTemplate>(dimGroup.controlTemplate)
        assertTrue(rangeTemplate.isChecked)
        assertEquals(60f, rangeTemplate.range.currentValue)

        // On/off-only unit -> ToggleTemplate
        val switchUnit = ControlsMapper.buildStatefulControl("unit:12", snap, ConnectionPhase.CONNECTED, pi)
        assertEquals(Control.STATUS_OK, switchUnit.status)
        val toggleTemplate = assertIs<ToggleTemplate>(switchUnit.controlTemplate)
        assertFalse(toggleTemplate.isChecked)

        // Scene -> StatelessTemplate
        val scene = ControlsMapper.buildStatefulControl("scene:7", snap, ConnectionPhase.IDLE, pi)
        assertEquals(Control.STATUS_OK, scene.status)
        assertIs<StatelessTemplate>(scene.controlTemplate)

        // All off -> StatelessTemplate
        val allOff = ControlsMapper.buildStatefulControl("all:off", snap, ConnectionPhase.IDLE, pi)
        assertEquals(Control.STATUS_OK, allOff.status)
        assertIs<StatelessTemplate>(allOff.controlTemplate)

        // Unknown control -> STATUS_NOT_FOUND
        val missing = ControlsMapper.buildStatefulControl("unit:999", snap, ConnectionPhase.IDLE, pi)
        assertEquals(Control.STATUS_NOT_FOUND, missing.status)
    }

    @Test
    fun dispatchActionHandlesBooleanFloatAndCommandActions() = runTest {
        val calls = mutableListOf<String>()
        val executor = object : ControlCommandExecutor {
            override suspend fun setAllOff() { calls += "allOff" }
            override suspend fun setGroupOn(groupId: Int, on: Boolean) { calls += "groupOn:$groupId:$on" }
            override suspend fun setGroupLevel(groupId: Int, level: Int) { calls += "groupLevel:$groupId:$level" }
            override suspend fun setUnitOn(unitId: Int, on: Boolean) { calls += "unitOn:$unitId:$on" }
            override suspend fun setUnitLevel(unitId: Int, level: Int) { calls += "unitLevel:$unitId:$level" }
            override suspend fun activateScene(sceneId: Int) { calls += "scene:$sceneId" }
        }

        assertTrue(ControlsMapper.dispatchAction("group:1", BooleanAction("group:1", true), executor))
        assertTrue(ControlsMapper.dispatchAction("group:1", FloatAction("group:1:range", 50f), executor))
        assertTrue(ControlsMapper.dispatchAction("unit:10", BooleanAction("unit:10", false), executor))
        assertTrue(ControlsMapper.dispatchAction("unit:10", FloatAction("unit:10:range", 100f), executor))
        assertTrue(ControlsMapper.dispatchAction("scene:7", CommandAction("scene:7"), executor))
        assertTrue(ControlsMapper.dispatchAction("all:off", CommandAction("all:off"), executor))

        // Unsupported action type returns false
        assertFalse(ControlsMapper.dispatchAction("scene:7", BooleanAction("scene:7", true), executor))
        assertFalse(ControlsMapper.dispatchAction("bad:id", CommandAction("bad:id"), executor))

        assertEquals(
            listOf(
                "groupOn:1:true",
                "groupLevel:1:128",
                "unitOn:10:false",
                "unitLevel:10:255",
                "scene:7",
                "allOff",
            ),
            calls,
        )
    }
}
