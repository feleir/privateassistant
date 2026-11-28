package dev.privateassistant.assistant

import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.Text
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.i18n.Words
import kotlinx.serialization.json.JsonPrimitive

/**
 * A safety veto on the language model's light and scene calls: the call is carried out only if its
 * target was actually said, in this request or the one it follows up.
 *
 * This follows the project rule "models decide what a request means; code may validate, normalise
 * values and veto". The veto never chooses or changes an action, it only blocks one. It stops
 * "turn it off" with nothing before it from switching off every light, and a room that does not
 * exist from being matched to a different one. Measured on the blind set (docs/LLM-EVAL.md): wrong
 * actions 15% to 5%. It is a stopgap until a learned check matches it (docs/MODEL-PLAN.md); it can
 * be switched off, and every block is reported so its cost can be seen.
 */
object ActionVeto {
    /** The language pack's words for the veto (`guards.json` `veto`, through [Words]). */
    private val veto get() = Words.current.guards.veto

    private fun tokens(s: String) = Text.fold(s).split(Regex("[^\\p{L}0-9']+")).filter { it.isNotEmpty() }
    private fun words(s: String): List<String> {
        val filler = veto.filler
        return tokens(s).filter { it.length >= 3 && it !in filler }
    }

    /** True when [call] may run, given what the user [said]. Calls other than lights and scenes always may. */
    fun allows(call: ToolCall, said: String): Boolean {
        val key = when (call.name) {
            LightsTool.NAME -> "target"
            SceneTool.NAME -> "scene"
            else -> return true
        }
        val target = (call.args[key] as? JsonPrimitive)?.content?.let(Text::fold)?.trim() ?: return true
        val veto = veto
        if (target.isEmpty() || target in veto.here) return true
        if (target.split(' ').any { it in veto.all }) return tokens(said).any { it in veto.all }
        val wanted = words(target)
        if (wanted.isEmpty()) return true
        return named(target, said)
    }

    /**
     * [allows] for one round of calls, with one more case: light calls that together are exactly the home's [rooms] the
     * user did not name, while the user named every other room ("everything except the kitchen", "now the other rooms"
     * after "the dining room on"), pass together. The answer is then "every room but what was said" and nothing else; any
     * other set of calls is checked call by call. [rooms] are the home's rooms as the prompt lists them.
     */
    fun allowed(calls: List<ToolCall>, said: String, rooms: List<String>): List<Boolean> {
        val alone = calls.map { allows(it, said) }
        if (alone.all { it }) return alone
        val lightCalls = calls.filter { it.name == LightsTool.NAME }
        val targets = lightCalls.map { (it.args["target"] as? JsonPrimitive)?.content?.trim().orEmpty() }
        val called = rooms.filter { r -> targets.any { it.equals(r, ignoreCase = true) } }
        val nameOf = rooms.filter { r -> named(r.lowercase(), said) }
        val everyRoomBut = lightCalls.isNotEmpty() && called.size == targets.size && targets.distinctBy { it.lowercase() }.size == targets.size &&
            nameOf.isNotEmpty() && called.none { it in nameOf } && (called + nameOf).toSet() == rooms.toSet()
        if (!everyRoomBut) return alone
        return calls.mapIndexed { i, call -> alone[i] || call.name == LightsTool.NAME }
    }

    /** True when the user said a word of [target] (lower case). A word sharing its first four letters counts, so "hall" grounds "Hallway". */
    private fun named(target: String, said: String): Boolean {
        val wanted = words(target)
        if (wanted.isEmpty()) return true
        val heard = words(said)
        fun close(a: String, b: String) = a == b || (a.length >= 4 && b.length >= 4 && a.take(4) == b.take(4))
        return wanted.any { w -> heard.any { close(w, it) } }
    }
}
