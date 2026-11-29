package dev.privateassistant.assistant

import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The command model loaded on first use: a failed load is kept, so the app can say why in its log. */
class LazyUnderstandingTest {
    @Test
    fun aFailedLoadIsExposed() {
        val lazy = LazyUnderstanding { throw FileNotFoundException("nlu/en/model.onnx") }
        assertNull(lazy.failure, "nothing has been tried yet")
        assertFalse(lazy.preload())
        assertIs<FileNotFoundException>(lazy.failure)
        // Every sentence goes to the language model.
        assertNull(lazy.read("turn on the kitchen lights"))
    }

    @Test
    fun aLoadedModelHasNoFailure() {
        val lazy = LazyUnderstanding { FakeUnderstanding(emptyMap()) }
        assertTrue(lazy.preload())
        assertNull(lazy.failure)
    }

    @Test
    fun readingTheFailureNeverStartsALoad() {
        var loads = 0
        val lazy = LazyUnderstanding { loads++; FakeUnderstanding(emptyMap()) }
        assertNull(lazy.failure)
        assertTrue(loads == 0, "the load stays on the background thread that preloads it")
    }
}
