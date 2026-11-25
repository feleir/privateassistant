package dev.privateassistant.app.voice

import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.TvApps

/**
 * Words the recogniser should expect ([android.speech.RecognizerIntent.EXTRA_BIASING_STRINGS]): this
 * home's rooms, lights, groups, scenes and routines, its TV apps, the lists, and the command words.
 * General speech models are weakest on exactly these: names ("Crunchyroll") and short commands.
 */
object SpeechHints {
    /**
     * Android documents no limit for the biasing list. A long list dilutes the bias and costs time on every
     * request, so it is kept to this many, the home's own names first.
     */
    const val MAX_HINTS = 100

    /** Anything longer is not a name someone says. */
    const val MAX_LENGTH = 40

    val COMMAND_WORDS = listOf(
        "turn on", "turn off", "brighter", "dimmer", "dim", "warmer", "cooler", "lights",
        "timer", "alarm", "remind me", "cancel", "pause", "play", "resume", "stop", "mute", "unmute", "volume up", "volume down",
        "open", "put on", "what time is it", "weather", "good night",
    )

    fun build(devices: List<Device>, home: HomeConfig, routines: List<String>, lists: List<String>): List<String> {
        val visible = home.applyTo(devices)
        val ordered = sequence {
            yieldAll(visible.mapNotNull { it.room })
            yieldAll(visible.filter { it.kind == DeviceKind.LIGHT_GROUP }.map { it.name })
            yieldAll(visible.filter { it.kind == DeviceKind.SCENE }.map { it.name })
            yieldAll(routines)
            yieldAll(home.tvApps.filterNot { it.hidden }.flatMap { TvApps.spokenNames(it) })
            yieldAll(lists)
            yieldAll(visible.filter { it.kind == DeviceKind.LIGHT }.map { it.name })
            yieldAll(visible.flatMap { home.aliases[it.id].orEmpty() })
            yieldAll(COMMAND_WORDS)
            // Apps the TV has not reported yet ("open Netflix" on the first day).
            yieldAll(TvAppCatalog.entries.map { it.name })
        }
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (raw in ordered) {
            val name = raw.trim().replace(Regex("\\s+"), " ")
            if (name.isEmpty() || name.length > MAX_LENGTH) continue
            if (!seen.add(name.lowercase())) continue
            out += name
            if (out.size == MAX_HINTS) break
        }
        return out
    }
}
