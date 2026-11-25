package dev.privateassistant.app.llm

import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.LlmEngine
import dev.privateassistant.assistant.LlmExchange
import dev.privateassistant.assistant.LlmSession
import dev.privateassistant.assistant.LlmStats
import dev.privateassistant.core.ToolSpec
import kotlinx.coroutines.flow.StateFlow

/**
 * The language model as the assistant uses it: Gemma with the compact command format
 * ([CompactEngine]) by default, or with native tool declarations when [nativeTools] is set
 * (Settings → Advanced, for diagnosis).
 *
 * Compact replaced native on blind set 2 (docs/MODEL-PLAN.md): 72% right and 16 wrong actions
 * against 67% and 24. On the tablet, same build and 4,096 context: 3.1 s per command instead of
 * 4.5 s, a cold start of 31 s instead of 43 s, and about 0.5 GB less memory. Loading, the idle unload and benchmarking stay with [engine]; each request
 * picks the format when its session opens, so a change applies from the next request.
 */
class AssistantLanguageModel(
    val engine: LiteRtLlmEngine,
    private val nativeTools: () -> Boolean,
    /** Off (the default): a `chat` answer is a fixed reply listing what the assistant can do, not an answer from knowledge. */
    private val answerGeneralQuestions: () -> Boolean = { false },
) : LlmEngine {
    private val compact = CompactEngine(engine)
    private val compactNoChat = CompactEngine(engine, chatEngine = null, noChatReply = CompactEngine.GENERAL_QUESTIONS_OFF_REPLY)

    override val isAvailable: Boolean get() = engine.isAvailable
    override val lastStats: LlmStats? get() = engine.lastStats

    /** True while the model is being loaded, for "Getting ready…". */
    val loading: StateFlow<Boolean> get() = engine.loading

    override suspend fun newSession(systemPrompt: String, tools: List<ToolSpec>, history: List<LlmExchange>): LlmSession =
        (if (nativeTools()) engine else if (answerGeneralQuestions()) compact else compactNoChat).newSession(systemPrompt, tools, history)

    suspend fun unload() = engine.unload()

    fun setBenchmark(enabled: Boolean) = engine.setBenchmark(enabled)
}
