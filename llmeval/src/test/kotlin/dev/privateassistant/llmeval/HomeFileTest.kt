package dev.privateassistant.llmeval

import dev.privateassistant.core.Capability
import dev.privateassistant.core.DeviceKind
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeFileTest {
    @Test
    fun readsDevicesAndConfig() {
        val (devices, config) = HomeFile.parse(
            """
            {"_format": "ignored", "config": {"defaultRoom": "Snug", "locationName": "Hexham"},
             "devices": [
              {"id": "x:light:1", "name": "Uplighter", "kind": "LIGHT", "capabilities": ["ON_OFF", "DIM", "COLOR_TEMP"], "room": "Snug",
               "state": {"on": true, "level": 0.5, "online": true, "colorTempK": 2700}},
              {"id": "x:group:1", "name": "All", "kind": "LIGHT_GROUP", "capabilities": ["ON_OFF"], "room": null, "state": {"on": false}, "memberIds": ["x:light:1"]},
              {"id": "x:tv:1", "name": "TV", "kind": "TV", "capabilities": ["ON_OFF", "VOLUME"], "state": {"on": true, "volume": 0.25, "muted": false, "currentApp": "Netflix"}}
             ]}
            """.trimIndent(),
        )
        assertEquals("Snug", config.defaultRoom)
        assertEquals(3, devices.size)
        assertEquals(0.5f, devices[0].state.level)
        assertEquals(2200..6000, devices[0].colorTempRangeK)
        assertEquals(listOf("x:light:1"), devices[1].memberIds)
        assertEquals(DeviceKind.TV, devices[2].kind)
        assertTrue(Capability.VOLUME in devices[2].capabilities)
        assertEquals("Netflix", devices[2].state.currentApp)
    }

    /** End to end with a real model, when one is given: -Pllmeval.model=/path/model.litertlm */
    @Test
    fun realModelSmoke() {
        val path = System.getProperty("llmeval.model") ?: return
        val engine = JvmLiteRtLlmEngine(File(path), File(System.getProperty("java.io.tmpdir"), "llmeval-cache"))
        val cases = loadCases("builtin", dev.privateassistant.assistant.eval.SampleHome.devices, 1).filter { it.category == "simple" }.take(2)
        val report = runBlocking {
            dev.privateassistant.assistant.eval.EvalRunner(dev.privateassistant.assistant.eval.SampleHome.devices, llm = engine, skipUnderstanding = true, modelTimeoutMillis = 120_000).run(cases)
        }
        assertTrue(report.outcomes.all { it.route == dev.privateassistant.assistant.AssistantReply.Route.MODEL })
        engine.close()
    }
}
