package dev.privateassistant.app.llm

import dev.privateassistant.assistant.LlmEngine
import kotlinx.coroutines.flow.StateFlow

/**
 * A language model whose weights can be loaded ahead of a request and released on demand, so the app can keep
 * one model resident and swap another in (AssistantLanguageModel). [LiteRtLlmEngine] on the tablet; fakes in tests.
 */
interface ManagedEngine : LlmEngine {
    /** True while the model is being loaded into memory. */
    val loading: StateFlow<Boolean>

    /** Loads the model now if it is not loaded. Waits for any open session first. */
    suspend fun load()

    /** Releases the model's memory once no session is open; the next session loads it again. */
    suspend fun unload()

    /**
     * Brings a loaded model's memory back from swap without answering anything, ahead of a request that is about to
     * come (AssistantLanguageModel.warm). Does nothing when the model is not loaded. Stops promptly when cancelled.
     */
    suspend fun touch() {}

    /** Turns the engine's own speed measurements on or off, for evaluation runs. */
    fun setBenchmark(enabled: Boolean) {}
}
