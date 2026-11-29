package dev.privateassistant.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RunRoutineTool
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The command tier keeps this home's instructions read in advance (AppGraph's keepCommandTierLoaded). The household's
 * routine names are part of them (the short prompt's routine line), so a routine added, renamed or removed in the
 * store must reach the next prompt the tier reads, without a restart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandTierRoutinesTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val graph get() = app.graph

    /** The short prompts the command tier was asked to read, in order. No model file is installed in the test. */
    private val prepared = ArrayList<String>()

    private fun settle() =
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AppGraph.COMMAND_PROMPT_SETTLE_MILLIS + 500))

    /** As if FunctionGemma's file were installed: the tier reads its instructions once they have settled. */
    private fun commandTierInstalled() {
        graph.prepareCommandTier = { prompt, tools -> prepared += CompactFormat.shortPrompt(prompt, tools) }
        graph.models.showReadyForPreview(graph.languageModels.command)
        settle()
    }

    /** The routine names in the last prompt the tier read. */
    private fun lastRoutineNames(): List<String> {
        val line = prepared.last().lines().firstOrNull { it.startsWith(RunRoutineTool.ROUTINES_LABEL) } ?: return emptyList()
        return line.removePrefix(RunRoutineTool.ROUTINES_LABEL).split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private val store get() = graph.routines.store

    @Test
    fun aRenamedRoutineReachesTheCommandTiersPrompt() {
        commandTierInstalled()
        assertEquals(store.value.map { it.name }, lastRoutineNames())

        store.update { list -> list.map { if (it.name == "Goodnight") it.copy(name = "Lights out") else it } }
        settle()

        val names = lastRoutineNames()
        assertEquals(store.value.map { it.name }, names)
        assertEquals(true, "Lights out" in names)
        assertEquals(false, "Goodnight" in names)
    }

    @Test
    fun anAddedRoutineReachesTheCommandTiersPrompt() {
        commandTierInstalled()

        store.put(Routine("film-night", "Film night", phrases = listOf("movie time")))
        settle()

        assertEquals(store.value.map { it.name }, lastRoutineNames())
        assertEquals("Film night", lastRoutineNames().last())
    }

    @Test
    fun aRemovedRoutineLeavesTheCommandTiersPrompt() {
        commandTierInstalled()
        val goodnight = store.value.first { it.name == "Goodnight" }

        store.remove(goodnight.id)
        settle()

        assertEquals(store.value.map { it.name }, lastRoutineNames())
        assertEquals(false, "Goodnight" in lastRoutineNames())
    }
}
