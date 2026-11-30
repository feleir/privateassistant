package dev.privateassistant.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvStatusTool
import dev.privateassistant.core.WhatToWatchTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The tools the app's command tier is given (AppGraph.commandTierTools): those its file was trained on. The shipped
 * FunctionGemma v7 was trained on data v7, so it is given every tool, `search_tv` and `tv_status` included.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandTierToolsTest {
    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private val newTools = setOf(SearchTvTool.NAME, TvStatusTool.NAME)

    @Test
    fun theShippedCommandTierIsGivenTheToolsOfItsRound() {
        assertEquals(7, ModelCatalog.COMMAND_TIER.commandData)
        assertEquals(ModelCatalog.COMMAND_TIER, graph.packModels.commandTier)

        val given = ArrayList<List<ToolSpec>>()
        graph.prepareCommandTier = { _, tools -> given += tools }
        graph.models.showReadyForPreview(graph.packModels.commandTier)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AppGraph.COMMAND_PROMPT_SETTLE_MILLIS + 500))

        val names = given.last().map { it.name }.toSet()
        assertTrue("v7 was given $names", names.containsAll(newTools))
        assertFalse("v7 must not see v8's tool", WhatToWatchTool.NAME in names)
        assertEquals(graph.tools.specsFor(7).map { it.name }, given.last().map { it.name })
        assertTrue(WhatToWatchTool.NAME in graph.tools.specsFor(8).map { it.name })
    }
}
