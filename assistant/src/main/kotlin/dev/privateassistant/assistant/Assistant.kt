package dev.privateassistant.assistant

import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.Home
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class AssistantReply(
    /** Speakable answer. */
    val text: String,
    val route: Route,
    val actions: List<Pair<ToolCall, ToolResult>> = emptyList(),
) {
    enum class Route { FAST_PATH, MODEL, UNAVAILABLE }
}

/**
 * Turns one utterance into actions and an answer.
 *
 * Simple commands are handled by [FastPath] without the model. Everything else
 * goes to the language model, which may only act through [tools].
 */
class Assistant(
    private val home: Home,
    private val tools: ToolRegistry,
    private val llm: LlmEngine?,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
    private val modelTimeoutMillis: Long = 45_000,
) {
    suspend fun handle(utterance: String): AssistantReply {
        val text = utterance.trim()
        if (text.isEmpty()) return AssistantReply("I didn't catch that.", AssistantReply.Route.FAST_PATH)
        val devices = home.devices.value

        FastPath(home.config.value).parse(text, devices)?.let { call ->
            val result = tools.invoke(call)
            return AssistantReply(result.message, AssistantReply.Route.FAST_PATH, listOf(call to result))
        }

        val engine = llm?.takeIf { it.isAvailable }
            ?: return AssistantReply(
                "I can do lights, the TV, timers, the weather and the news. For anything else, the language model needs installing in Settings.",
                AssistantReply.Route.UNAVAILABLE,
            )
        return try {
            withTimeoutOrNull(modelTimeoutMillis) { runModel(engine, text, devices) }
                ?: AssistantReply("Sorry, that took too long.", AssistantReply.Route.MODEL)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AssistantReply("Sorry, something went wrong with the language model.", AssistantReply.Route.MODEL)
        }
    }

    private suspend fun runModel(engine: LlmEngine, text: String, devices: List<Device>): AssistantReply {
        val actions = ArrayList<Pair<ToolCall, ToolResult>>()
        engine.newSession(systemPrompt(devices, now()), tools.specs).use { session ->
            var turn = session.send(text)
            var rounds = 0
            while (turn.toolCalls.isNotEmpty() && rounds < MAX_TOOL_ROUNDS) {
                val results = turn.toolCalls.take(MAX_CALLS_PER_ROUND).map { it to tools.invoke(it) }
                actions += results
                turn = session.sendToolResults(results)
                rounds++
            }
            val answer = turn.text.trim().ifEmpty {
                // The model acted but said nothing: fall back to what the tools reported.
                actions.joinToString(" ") { it.second.message }.ifEmpty { "Sorry, I'm not sure how to help with that." }
            }
            return AssistantReply(tidy(answer), AssistantReply.Route.MODEL, actions)
        }
    }

    companion object {
        private const val MAX_TOOL_ROUNDS = 3
        private const val MAX_CALLS_PER_ROUND = 6

        /** Removes markdown the speech synthesiser would read out. */
        fun tidy(text: String): String =
            text.replace(Regex("[*_#`]+"), "").replace(Regex("\\s+"), " ").trim()

        fun systemPrompt(devices: List<Device>, now: LocalDateTime): String {
            val lights = devices.filter { it.kind == DeviceKind.LIGHT }
            val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP }.map { it.name }
            val rooms = lights.mapNotNull { it.room }.distinct()
            val scenes = devices.filter { it.kind == DeviceKind.SCENE }.map { it.name }
            val hasTv = devices.any { it.kind == DeviceKind.TV }
            fun list(items: List<String>) = items.take(40).joinToString(", ")
            return buildString {
                append("You are a home assistant running privately on a tablet. ")
                append("You are heard through a speaker: answer in one or two short plain sentences, no lists, no markdown. ")
                append("Use the tools to control the home; never claim to have done something without calling a tool. ")
                append("If a tool fails, say so briefly. For general questions answer from your own knowledge and say when you are unsure.\n")
                append("Now: ").append(now.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH))).append('\n')
                if (lights.isNotEmpty()) append("Lights: ").append(list(lights.map { it.name })).append('\n')
                if (groups.isNotEmpty()) append("Light groups: ").append(list(groups)).append('\n')
                if (rooms.isNotEmpty()) append("Rooms: ").append(list(rooms)).append('\n')
                if (scenes.isNotEmpty()) append("Scenes: ").append(list(scenes)).append('\n')
                append(if (hasTv) "There is one TV.\n" else "There is no TV.\n")
            }
        }
    }
}
