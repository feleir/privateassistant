package dev.privateassistant.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvStatusTool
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
 * The tools the app's command tier is given (AppGraph.commandTierTools): only those its file was trained on. The shipped
 * FunctionGemma v6 was trained on data v6, so `search_tv` and `tv_status` (data v7) are in the app's registry, for the
 * remote panel, but never in what v6 reads or may call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandTierToolsTest {
    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private val newTools = setOf(SearchTvTool.NAME, TvStatusTool.NAME)

    @Test
    fun theShippedCommandTierIsNeverGivenTheToolsOfALaterRound() {
        assertEquals(6, ModelCatalog.COMMAND_TIER.commandData)
        assertEquals(ModelCatalog.COMMAND_TIER, graph.packModels.commandTier)

        val given = ArrayList<List<ToolSpec>>()
        graph.prepareCommandTier = { _, tools -> given += tools }
        graph.models.showReadyForPreview(graph.packModels.commandTier)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AppGraph.COMMAND_PROMPT_SETTLE_MILLIS + 500))

        val names = given.last().map { it.name }.toSet()
        assertTrue("the registry has them, for the remote panel", graph.tools.has(SearchTvTool.NAME) && graph.tools.has(TvStatusTool.NAME))
        assertFalse("v6 was given $names", names.any { it in newTools })
        // Everything else is as before.
        assertEquals(graph.tools.specs.map { it.name }.filterNot { it in newTools }, given.last().map { it.name })
    }
}
