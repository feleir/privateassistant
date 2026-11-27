package dev.privateassistant.core

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object Colors {
    /** Spoken colour → 0xRRGGBB. */
    val named: Map<String, Int> = mapOf(
        "red" to 0xFF0000, "green" to 0x00FF00, "blue" to 0x0000FF, "yellow" to 0xFFD000,
        "orange" to 0xFF7000, "purple" to 0x8000FF, "violet" to 0x8000FF, "pink" to 0xFF40A0,
        "magenta" to 0xFF00FF, "cyan" to 0x00FFFF, "turquoise" to 0x00D0C0, "teal" to 0x00A0A0,
        "white" to 0xFFFFFF, "amber" to 0xFFA000, "lime" to 0x80FF00, "gold" to 0xFFC000,
    )

    /** Spoken white tone → kelvin. */
    val whites: Map<String, Int> = mapOf(
        "candle" to 2200, "warm" to 2700, "warm white" to 2700, "soft white" to 3000, "neutral" to 4000,
        "neutral white" to 4000, "cool" to 5000, "cool white" to 5000, "cold" to 5500, "cold white" to 5500,
        "daylight" to 6000,
    )
}

/** Turns lights on/off and sets brightness, white tone and colour for a light, a room or everything. */
class LightsTool(private val home: Home) : Tool {
    override val spec = ToolSpec(
        NAME,
        // Descriptions measured with llmeval (docs/LLM-EVAL.md): the earlier ones led small models to
        // invent actions such as "dim" or "set" and to read "brighter" as full brightness.
        "Control lights: switch them on or off, set or change brightness, set a white tone or colour.",
        schema {
            string("target", "A light, group or room from the lists in the instructions, or \"all\" for every light.", required = true)
            string("action", "Only \"on\" or \"off\" (or \"toggle\" if the user says toggle); give it whenever the lights are switched. Leave it out to dim, brighten or set a level or colour: there is no \"dim\" or \"set\" action.", enum = listOf("on", "off", "toggle"))
            integer("brightness", "Set a level in percent, 0-100, when the user names one: \"40 percent\", \"half\" (50), \"full\" (100).")
            integer("brightness_change", "Dim or brighten from the current level, in percent: \"dim\", \"dimmer\", \"darker\" or \"lower\" is about -25, \"brighter\" or \"brighten\" about 25, \"a little\" about 10.")
            string("white", "White tone.", enum = listOf("warm", "neutral", "cool", "daylight"))
            integer("kelvin", "Colour temperature in kelvin, 2200-6500.")
            string("color", "Colour name, e.g. red, blue, orange.")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val all = home.devices.value
        val resolver = EntityResolver(home.config.value)
        // "except" is for routines ("all lights except the bedroom") and deliberately not in the schema.
        val except = (args["except"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        val match = resolver.resolveLights(args.str("target"), all, except)
            ?: return ToolResult(false, "I couldn't find a light called ${args.str("target") ?: "that"}.")
        if (match.devices.isEmpty()) return ToolResult(true, "${match.label.replaceFirstChar { it.uppercase() }}: no lights left to change.")

        val action = args.str("action")?.lowercase()
        val brightness = args.int("brightness")?.coerceIn(0, 100)
        val change = args.int("brightness_change")?.coerceIn(-100, 100)
        val kelvin = args.int("kelvin") ?: args.str("white")?.lowercase()?.let { Colors.whites[it] }
        val rgb = args.str("color")?.lowercase()?.let { Colors.named[it] }
        val colorAsWhite = args.str("color")?.lowercase()?.let { Colors.whites[it] }
        val effectiveKelvin = kelvin ?: colorAsWhite

        if (action == null && brightness == null && change == null && effectiveKelvin == null && rgb == null) {
            return ToolResult(false, "I'm not sure what to do with ${match.label}.")
        }

        // Plain on or off with every light's state known and already so: the reply says so. The command still goes,
        // so a light whose reported state is stale ends up right anyway.
        val plainPower = (action == "on" || action == "off") && brightness == null && change == null && effectiveKelvin == null && rgb == null
        val already = plainPower && match.devices.all { it.state.on == (action == "on") }

        val commands = buildList {
            when (action) {
                "on" -> if (brightness == null) add(Command.SetPower(true))
                "off" -> add(Command.SetPower(false))
                "toggle" -> add(Command.Toggle)
            }
            if (action != "off") {
                if (brightness != null) add(Command.SetLevel(brightness / 100f))
                if (change != null) add(Command.AdjustLevel(change / 100f))
                if (effectiveKelvin != null) add(Command.SetColorTemp(effectiveKelvin))
                if (rgb != null) add(Command.SetColor(rgb))
            }
        }

        var applied = 0
        var lastError: String? = null
        for (device in match.devices) {
            for (command in commands) {
                if (!supports(device, command)) continue
                try {
                    home.execute(device.id, command)
                    applied++
                } catch (e: CommandException) {
                    lastError = e.message
                }
            }
        }
        if (applied == 0) {
            return ToolResult(false, lastError ?: "${match.label} can't do that.")
        }
        if (already) return ToolResult(true, alreadySo(match, action!!))
        return ToolResult(true, describe(match.label, action, brightness, change, args, effectiveKelvin, rgb))
    }

    /** "Lamp is already off.", "The Bedroom lights are already off.", "All lights are already on." */
    private fun alreadySo(match: EntityResolver.Match, action: String): String {
        val label = match.label
        return when {
            match.devices.size == 1 && label == match.devices.single().name -> "$label is already $action."
            " except " in label -> "Those lights are already $action."
            label.endsWith("lights", ignoreCase = true) -> "${label.replaceFirstChar { it.uppercase() }} are already $action."
            else -> "The $label lights are already $action."
        }
    }

    private fun supports(device: Device, command: Command): Boolean = when (command) {
        is Command.SetPower, Command.Toggle -> device.can(Capability.ON_OFF) || device.can(Capability.DIM)
        is Command.SetLevel, is Command.AdjustLevel -> device.can(Capability.DIM)
        is Command.SetColorTemp -> device.can(Capability.COLOR_TEMP)
        is Command.SetColor -> device.can(Capability.COLOR)
        else -> false
    }

    private fun describe(
        label: String, action: String?, brightness: Int?, change: Int?, args: JsonObject, kelvin: Int?, rgb: Int?,
    ): String {
        val name = label.replaceFirstChar { it.uppercase() }
        return when {
            action == "off" || brightness == 0 -> "$name off."
            brightness != null -> "$name at $brightness percent."
            change != null -> if (change < 0) "$name dimmed." else "$name brighter."
            rgb != null -> "$name set to ${args.str("color")}."
            kelvin != null -> "$name set to ${args.str("white") ?: args.str("color") ?: "$kelvin kelvin"}."
            action == "toggle" -> "$name toggled."
            else -> "$name on."
        }
    }

    companion object {
        const val NAME = "control_lights"
    }
}

class SceneTool(private val home: Home) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Activate a lighting scene by name.",
        schema { string("scene", "Name of the scene.", required = true) },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val name = args.str("scene") ?: return ToolResult(false, "Which scene?")
        val scene = EntityResolver(home.config.value).resolveScene(name, home.devices.value)
            ?: return ToolResult(false, "I couldn't find a scene called $name.")
        home.execute(scene.id, Command.Activate)
        return ToolResult(true, "${scene.name} scene on.")
    }

    companion object {
        const val NAME = "activate_scene"
    }
}

/** Remote-control style actions for the TV box. */
class TvTool(private val home: Home) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Control the TV: power, playback, volume and remote-control navigation.",
        schema {
            string("action", "on/off for power; play, pause, stop, next, previous, rewind, fast_forward for playback; volume_up, volume_down, set_volume, mute or unmute for sound; back, home, up, down, left, right, select, menu for navigation.", required = true, enum = ACTIONS.keys.toList() + listOf("on", "off", "set_volume", "mute", "unmute"))
            integer("amount", "For volume_up/volume_down: number of steps. For set_volume: percent 0-100.")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val tv = EntityResolver(home.config.value).resolveTv(null, home.devices.value)
            ?: return ToolResult(false, "No TV is set up yet.", notApplicable = true)
        val action = args.str("action")?.lowercase()?.replace(' ', '_') ?: return ToolResult(false, "What should the TV do?")
        val amount = args.int("amount")
        when (action) {
            "on", "off" -> {
                val wantOn = action == "on"
                if (tv.state.on == wantOn) return ToolResult(true, "The TV is already $action.")
                home.execute(tv.id, Command.SetPower(wantOn))
                return ToolResult(true, "TV $action.")
            }
            "set_volume" -> {
                val pct = amount?.coerceIn(0, 100) ?: return ToolResult(false, "What volume?")
                home.execute(tv.id, Command.SetVolume(pct / 100f))
                return ToolResult(true, "TV volume $pct percent.")
            }
            // The mute key only flips the sound; the TV reports whether it is muted, so the key is sent only when it
            // changes the sound the way asked. Before the TV has reported it, the key is sent and the reply says only that.
            "mute", "unmute" -> {
                val mute = action == "mute"
                val muted = tv.state.muted
                if (muted == mute) return ToolResult(true, if (mute) "The TV is already muted." else "The TV isn't muted.")
                home.execute(tv.id, Command.PressKey(TvKey.MUTE))
                return ToolResult(true, if (muted == null) "I've pressed mute on the TV." else if (mute) "TV muted." else "TV unmuted.")
            }
            "volume_up", "volume_down" -> {
                val steps = (amount ?: 3).coerceIn(1, 20) * if (action == "volume_up") 1 else -1
                home.execute(tv.id, Command.AdjustVolume(steps))
                return ToolResult(true, if (steps > 0) "Volume up." else "Volume down.")
            }
            "play", "pause", "stop", "play_pause" -> tv.state.playback?.let { return playback(tv, action, it) }
        }
        val (key, reply) = ACTIONS[action] ?: return ToolResult(false, "The TV can't do $action.")
        home.execute(tv.id, Command.PressKey(key))
        return ToolResult(true, reply)
    }

    /**
     * Play, pause and stop on a TV whose playback state is known: nothing is sent when it is already so, the toggle
     * becomes the key that is needed, and the reply claims the result only once the TV reports it ([CONFIRM_MILLIS]).
     */
    private suspend fun playback(tv: Device, action: String, now: Playback): ToolResult {
        // An app that offers no stop ignores the key; pausing is the nearest it has.
        val pauseForStop = action == "stop" && tv.state.mediaCanStop == false
        val want = when (action) {
            "play" -> Playback.PLAYING
            "pause" -> Playback.PAUSED
            "stop" -> if (pauseForStop) Playback.PAUSED else Playback.STOPPED
            else -> if (now.isPlaying) Playback.PAUSED else Playback.PLAYING
        }
        when {
            want == Playback.PLAYING && now.isPlaying -> return ToolResult(true, "It's already playing.")
            want == Playback.PAUSED && now == Playback.PAUSED -> return ToolResult(true, "It's already paused.")
            want != Playback.PLAYING && now == Playback.STOPPED -> return ToolResult(true, "Nothing is playing on the TV.")
        }
        val (key, word, done) = when (want) {
            Playback.PLAYING -> Triple(TvKey.PLAY, "play", "Playing.")
            Playback.PAUSED -> Triple(
                TvKey.PAUSE, "pause",
                if (pauseForStop) "Paused. ${tv.state.mediaApp ?: "This app"} can only pause, not stop." else "Paused.",
            )
            else -> Triple(TvKey.STOP, "stop", "Stopped.")
        }
        home.execute(tv.id, Command.PressKey(key))
        fun reached(p: Playback?) = when (want) {
            Playback.PLAYING -> p?.isPlaying == true
            Playback.PAUSED -> p == Playback.PAUSED
            // Some apps stop to a paused picture.
            else -> p == Playback.STOPPED || p == Playback.PAUSED
        }
        val confirmed = withTimeoutOrNull(CONFIRM_MILLIS) {
            home.devices.first { all -> reached(all.firstOrNull { it.id == tv.id }?.state?.playback) }
        } != null
        if (confirmed) return ToolResult(true, done)
        val still = when (home.device(tv.id)?.state?.playback ?: now) {
            Playback.PAUSED -> "paused"
            Playback.STOPPED -> "stopped"
            else -> "playing"
        }
        return ToolResult(false, "I pressed $word, but the TV is still $still.")
    }

    companion object {
        const val NAME = "control_tv"

        /** How long a play, pause or stop waits for the TV to report it: it took a second or two on the household's box. */
        const val CONFIRM_MILLIS = 3_000L
        val ACTIONS: Map<String, Pair<TvKey, String>> = linkedMapOf(
            "power" to (TvKey.POWER to "Okay."),
            "play" to (TvKey.PLAY to "Playing."),
            "pause" to (TvKey.PAUSE to "Paused."),
            "play_pause" to (TvKey.PLAY_PAUSE to "Okay."),
            "stop" to (TvKey.STOP to "Stopped."),
            "next" to (TvKey.NEXT to "Next."),
            "previous" to (TvKey.PREVIOUS to "Previous."),
            "rewind" to (TvKey.REWIND to "Rewinding."),
            "fast_forward" to (TvKey.FAST_FORWARD to "Fast forwarding."),
            "volume_up" to (TvKey.VOLUME_UP to "Volume up."),
            "volume_down" to (TvKey.VOLUME_DOWN to "Volume down."),
            "home" to (TvKey.HOME to "Okay."),
            "back" to (TvKey.BACK to "Okay."),
            "up" to (TvKey.UP to "Okay."),
            "down" to (TvKey.DOWN to "Okay."),
            "left" to (TvKey.LEFT to "Okay."),
            "right" to (TvKey.RIGHT to "Okay."),
            "select" to (TvKey.OK to "Okay."),
            "menu" to (TvKey.MENU to "Okay."),
            "settings" to (TvKey.SETTINGS to "Okay."),
            "channel_up" to (TvKey.CHANNEL_UP to "Okay."),
            "channel_down" to (TvKey.CHANNEL_DOWN to "Okay."),
        )
    }
}

class TvAppTool(private val home: Home) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Open an app on the TV, e.g. Netflix or YouTube.",
        schema { string("app", "App name, as in the list of TV apps when there is one.", required = true) },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val tv = EntityResolver(home.config.value).resolveTv(null, home.devices.value)
            ?: return ToolResult(false, "No TV is set up yet.", notApplicable = true)
        val said = args.str("app")?.trim()?.takeIf { it.isNotEmpty() } ?: return ToolResult(false, "Which app?")
        // Only an app the household has, or one the catalog knows by that exact name: never a guess.
        val app = TvApps.resolve(said, home.config.value.tvApps)
            ?: return ToolResult(false, "I don't see $said on the TV. Say the app's name as it appears, or add it in Settings under TV.")
        home.execute(tv.id, Command.LaunchApp(app.packageName))
        return ToolResult(true, "Opening ${app.name} on the TV.")
    }

    companion object {
        const val NAME = "open_tv_app"

        /**
         * True when the rule-based path may open [app] without the words "on the TV": an app of the
         * household ([HomeConfig.tvApps]) or of [TvAppCatalog].
         */
        fun knownApp(app: String, config: HomeConfig): Boolean = TvApps.isKnown(app, config.tvApps)
    }
}

/** Reports what is on, for "are the kitchen lights on?" style questions. */
class StatusTool(private val home: Home) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Report whether lights or the TV are on. Only when the user asks about the state, never before acting.",
        schema { string("target", "Optional light, group or room name. Omit for the whole home.") },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val devices = home.devices.value
        val target = args.str("target")
        val resolver = EntityResolver(home.config.value)
        if (target != null && resolver.isTvPhrase(target)) return ToolResult(true, tvLine(devices) ?: "No TV is set up.")
        val lights = if (target == null) devices.filter { it.kind == DeviceKind.LIGHT }
        else resolver.resolveLights(target, devices)?.devices ?: return ToolResult(false, "I couldn't find $target.")
        val on = lights.filter { it.state.on == true }
        val lightLine = when {
            lights.isEmpty() -> "No lights are set up."
            on.isEmpty() -> if (target == null) "All lights are off." else "${target.replaceFirstChar { it.uppercase() }} is off."
            on.size > 6 -> "${on.size} lights are on."
            else -> on.joinToString(", ") { d ->
                d.name + (d.state.level?.let { " at ${Math.round(it * 100)} percent" } ?: "")
            } + if (on.size == 1) " is on." else " are on."
        }
        val tv = if (target == null) tvLine(devices) else null
        return ToolResult(true, listOfNotNull(lightLine, tv).joinToString(" "))
    }

    private fun tvLine(devices: List<Device>): String? {
        val tv = devices.firstOrNull { it.kind == DeviceKind.TV } ?: return null
        val s = tv.state
        val showing = "The TV is on" + (s.currentApp?.let { ", showing $it." } ?: ".")
        return when (s.on) {
            true -> {
                val playing = s.playback?.let { playbackLine(it, s.mediaApp ?: s.currentApp, s.mediaTitle) }
                listOfNotNull(
                    if (s.playback == Playback.STOPPED) "$showing Nothing is playing." else playing ?: showing,
                    "It's muted.".takeIf { s.playback != null && s.muted == true },
                ).joinToString(" ")
            }
            false -> "The TV is off."
            null -> "The TV isn't reachable."
        }
    }

    /** "Netflix is paused on the TV.", "The TV is playing The Crown on Netflix." Null for [Playback.STOPPED]. */
    private fun playbackLine(playback: Playback, app: String?, title: String?): String? {
        val verb = when (playback) {
            Playback.PLAYING -> "playing"
            Playback.PAUSED -> "paused"
            Playback.BUFFERING -> "loading"
            Playback.STOPPED -> return null
        }
        return when {
            title != null && app != null && playback == Playback.PLAYING -> "The TV is playing $title on $app."
            title != null && app != null -> "$title is $verb on $app."
            title != null -> "$title is $verb on the TV."
            app != null -> "$app is $verb on the TV."
            else -> "The TV is $verb."
        }
    }

    companion object {
        const val NAME = "home_status"
    }
}
