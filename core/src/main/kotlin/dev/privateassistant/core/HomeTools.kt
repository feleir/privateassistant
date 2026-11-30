package dev.privateassistant.core

import dev.privateassistant.core.i18n.Reply0
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The colours and white tones a light can be set to, by key. The words for them are the language pack's (`values.json`
 * `slots.colors` and `slots.whites`, [Words]); [rgbOf] and [kelvinOf] read a spoken word through them.
 */
object Colors {
    /** Colour key → 0xRRGGBB. */
    val rgb: Map<String, Int> = mapOf(
        "red" to 0xFF0000, "green" to 0x00FF00, "blue" to 0x0000FF, "yellow" to 0xFFD000,
        "orange" to 0xFF7000, "purple" to 0x8000FF, "pink" to 0xFF40A0,
        "magenta" to 0xFF00FF, "cyan" to 0x00FFFF, "turquoise" to 0x00D0C0, "teal" to 0x00A0A0,
        "white" to 0xFFFFFF, "amber" to 0xFFA000, "lime" to 0x80FF00, "gold" to 0xFFC000,
    )

    /** White tone key → kelvin. */
    val kelvin: Map<String, Int> = mapOf(
        "candle" to 2200, "warm" to 2700, "soft" to 3000, "neutral" to 4000, "cool" to 5000, "cold" to 5500, "daylight" to 6000,
    )

    private val slots get() = Words.current.values.slots

    /** The colour [spoken] names, a lower-case word ("violet"), as 0xRRGGBB; null if it is no colour. */
    fun rgbOf(spoken: String): Int? = slots.colors[spoken]?.let(rgb::get)

    /** The white tone [spoken] names, a lower-case word ("warm white"), in kelvin; null if it is no white tone. */
    fun kelvinOf(spoken: String): Int? = slots.whites[spoken]?.let(kelvin::get)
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
            ?: return ToolResult(false, args.str("target")?.let { Say.Lights.notFound(it) } ?: Say.Lights.notFoundThat())
        if (match.devices.isEmpty()) return ToolResult(true, Say.Lights.noneLeft(match.label.replaceFirstChar { it.uppercase() }))

        val action = args.str("action")?.lowercase()
        val brightness = args.int("brightness")?.coerceIn(0, 100)
        val change = args.int("brightness_change")?.coerceIn(-100, 100)
        val kelvin = args.int("kelvin") ?: args.str("white")?.lowercase()?.let(Colors::kelvinOf)
        val rgb = args.str("color")?.lowercase()?.let(Colors::rgbOf)
        val colorAsWhite = args.str("color")?.lowercase()?.let(Colors::kelvinOf)
        val effectiveKelvin = kelvin ?: colorAsWhite

        if (action == null && brightness == null && change == null && effectiveKelvin == null && rgb == null) {
            return ToolResult(false, Say.Lights.unsure(match.label))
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
            return ToolResult(false, lastError ?: Say.Lights.cant(match.label))
        }
        if (already) return ToolResult(true, alreadySo(match, action!!))
        return ToolResult(true, describe(match.label, action, brightness, change, args, effectiveKelvin, rgb))
    }

    /** "Lamp is already off.", "The Bedroom lights are already off.", "All lights are already on." */
    private fun alreadySo(match: EntityResolver.Match, action: String): String {
        val label = match.label
        // The label is EntityResolver's: a name, "all lights", or "Kitchen except Hall" (Match.except).
        val plural = Words.current.values.names.pluralEndings.any { label.endsWith(it, ignoreCase = true) }
        return when {
            match.devices.size == 1 && label == match.devices.single().name -> Say.Lights.alreadyOne(action, label)
            match.except -> Say.Lights.alreadyThose(action)
            plural -> Say.Lights.alreadyPlural(action, label.replaceFirstChar { it.uppercase() })
            else -> Say.Lights.alreadyNamed(action, label)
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
            action == "off" || brightness == 0 -> Say.Lights.off(name)
            brightness != null -> Say.Lights.level(name, brightness)
            change != null -> if (change < 0) Say.Lights.dimmed(name) else Say.Lights.brighter(name)
            rgb != null -> Say.Lights.setTo(name, args.str("color").toString())
            kelvin != null -> (args.str("white") ?: args.str("color"))?.let { Say.Lights.setTo(name, it) } ?: Say.Lights.setToKelvin(name, kelvin)
            action == "toggle" -> Say.Lights.toggled(name)
            else -> Say.Lights.on(name)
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
        val name = args.str("scene") ?: return ToolResult(false, Say.Scene.which())
        val scene = EntityResolver(home.config.value).resolveScene(name, home.devices.value)
            ?: return ToolResult(false, Say.Scene.notFound(name))
        home.execute(scene.id, Command.Activate)
        return ToolResult(true, Say.Scene.on(scene.name))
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
            ?: return ToolResult(false, Say.Tv.none(), notApplicable = true)
        val action = args.str("action")?.lowercase()?.replace(' ', '_') ?: return ToolResult(false, Say.Tv.what())
        val amount = args.int("amount")
        when (action) {
            "on", "off" -> {
                val wantOn = action == "on"
                if (tv.state.on == wantOn) return ToolResult(true, Say.Tv.already(action))
                home.execute(tv.id, Command.SetPower(wantOn))
                return ToolResult(true, Say.Tv.power(action))
            }
            "set_volume" -> {
                val pct = amount?.coerceIn(0, 100) ?: return ToolResult(false, Say.Tv.whatVolume())
                home.execute(tv.id, Command.SetVolume(pct / 100f))
                return ToolResult(true, Say.Tv.volume(pct))
            }
            // The mute key only flips the sound; the TV reports whether it is muted, so the key is sent only when it
            // changes the sound the way asked. Before the TV has reported it, the key is sent and the reply says only that.
            "mute", "unmute" -> {
                val mute = action == "mute"
                val muted = tv.state.muted
                if (muted == mute) return ToolResult(true, if (mute) Say.Tv.alreadyMuted() else Say.Tv.notMuted())
                home.execute(tv.id, Command.PressKey(TvKey.MUTE))
                return ToolResult(true, if (muted == null) Say.Tv.pressedMute() else if (mute) Say.Tv.muted() else Say.Tv.unmuted())
            }
            "volume_up", "volume_down" -> {
                val steps = (amount ?: 3).coerceIn(1, 20) * if (action == "volume_up") 1 else -1
                home.execute(tv.id, Command.AdjustVolume(steps))
                return ToolResult(true, if (steps > 0) Say.Tv.volumeUp() else Say.Tv.volumeDown())
            }
            "play", "pause", "stop", "play_pause" -> tv.state.playback?.let { return playback(tv, action, it) }
        }
        val (key, reply) = ACTIONS[action] ?: return ToolResult(false, Say.Tv.cant(action))
        home.execute(tv.id, Command.PressKey(key))
        return ToolResult(true, reply())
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
            want == Playback.PLAYING && now.isPlaying -> return ToolResult(true, Say.Tv.alreadyPlaying())
            want == Playback.PAUSED && now == Playback.PAUSED -> return ToolResult(true, Say.Tv.alreadyPaused())
            want != Playback.PLAYING && now == Playback.STOPPED -> return ToolResult(true, Say.Tv.nothingPlaying())
        }
        val (key, word, done) = when (want) {
            Playback.PLAYING -> Triple(TvKey.PLAY, "play", Say.Tv.playing())
            Playback.PAUSED -> Triple(
                TvKey.PAUSE, "pause",
                if (!pauseForStop) Say.Tv.paused() else tv.state.mediaApp?.let { Say.Tv.pausedCantStop(it) } ?: Say.Tv.pausedCantStopThisApp(),
            )
            else -> Triple(TvKey.STOP, "stop", Say.Tv.stopped())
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
        return ToolResult(false, Say.Tv.still(word, still))
    }

    companion object {
        const val NAME = "control_tv"

        /** How long a play, pause or stop waits for the TV to report it: it took a second or two on the household's box. */
        const val CONFIRM_MILLIS = 3_000L
        /** Each remote action's key, and what is said once it is pressed. */
        val ACTIONS: Map<String, Pair<TvKey, Reply0>> = linkedMapOf(
            "power" to (TvKey.POWER to Say.Common.okay),
            "play" to (TvKey.PLAY to Say.Tv.playing),
            "pause" to (TvKey.PAUSE to Say.Tv.paused),
            "play_pause" to (TvKey.PLAY_PAUSE to Say.Common.okay),
            "stop" to (TvKey.STOP to Say.Tv.stopped),
            "next" to (TvKey.NEXT to Say.Tv.next),
            "previous" to (TvKey.PREVIOUS to Say.Tv.previous),
            "rewind" to (TvKey.REWIND to Say.Tv.rewinding),
            "fast_forward" to (TvKey.FAST_FORWARD to Say.Tv.fastForwarding),
            "volume_up" to (TvKey.VOLUME_UP to Say.Tv.volumeUp),
            "volume_down" to (TvKey.VOLUME_DOWN to Say.Tv.volumeDown),
            "home" to (TvKey.HOME to Say.Common.okay),
            "back" to (TvKey.BACK to Say.Common.okay),
            "up" to (TvKey.UP to Say.Common.okay),
            "down" to (TvKey.DOWN to Say.Common.okay),
            "left" to (TvKey.LEFT to Say.Common.okay),
            "right" to (TvKey.RIGHT to Say.Common.okay),
            "select" to (TvKey.OK to Say.Common.okay),
            "menu" to (TvKey.MENU to Say.Common.okay),
            "settings" to (TvKey.SETTINGS to Say.Common.okay),
            "channel_up" to (TvKey.CHANNEL_UP to Say.Common.okay),
            "channel_down" to (TvKey.CHANNEL_DOWN to Say.Common.okay),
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
            ?: return ToolResult(false, Say.Tv.none(), notApplicable = true)
        val said = args.str("app")?.trim()?.takeIf { it.isNotEmpty() } ?: return ToolResult(false, Say.TvApp.which())
        // Only an app the household has, or one the catalog knows by that exact name: never a guess.
        val app = TvApps.resolve(said, home.config.value.tvApps)
            ?: return ToolResult(false, Say.TvApp.notFound(said))
        home.execute(tv.id, Command.LaunchApp(app.packageName))
        return ToolResult(true, Say.TvApp.opening(app.name))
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
        if (target != null && resolver.isTvPhrase(target)) return ToolResult(true, firstTvLine(devices) ?: Say.Status.noTv())
        val lights = if (target == null) devices.filter { it.kind == DeviceKind.LIGHT }
        else resolver.resolveLights(target, devices)?.devices ?: return ToolResult(false, Say.Status.notFound(target))
        val on = lights.filter { it.state.on == true }
        val lightLine = when {
            lights.isEmpty() -> Say.Status.noLights()
            on.isEmpty() -> if (target == null) Say.Status.allOff() else Say.Status.off(target.replaceFirstChar { it.uppercase() })
            on.size > 6 -> Say.Status.manyOn(on.size)
            else -> Say.Status.on(
                on.size,
                on.joinToString(", ") { d -> d.state.level?.let { Say.Status.lightLevel(d.name, Math.round(it * 100)) } ?: d.name },
            )
        }
        val tv = if (target == null) firstTvLine(devices) else null
        return ToolResult(true, listOfNotNull(lightLine, tv).joinToString(" "))
    }

    private fun firstTvLine(devices: List<Device>): String? = devices.firstOrNull { it.kind == DeviceKind.TV }?.let { tvLine(it) }

    companion object {
        const val NAME = "home_status"

        /**
         * What [tv] is doing, as `home_status` and `tv_status` say it: off, on (showing an app), and with the playback link
         * (docs/TV.md, "What's playing") what plays and whether it is muted.
         */
        fun tvLine(tv: Device): String {
            val s = tv.state
            val showing = s.currentApp?.let { Say.Status.tvOnShowing(it) } ?: Say.Status.tvOn()
            return when (s.on) {
                true -> {
                    val playing = s.playback?.let { playbackLine(it, s.mediaApp ?: s.currentApp, s.mediaTitle) }
                    listOfNotNull(
                        if (s.playback == Playback.STOPPED) "$showing ${Say.Status.nothingPlaying()}" else playing ?: showing,
                        Say.Status.muted().takeIf { s.playback != null && s.muted == true },
                    ).joinToString(" ")
                }
                false -> Say.Status.tvOff()
                null -> Say.Status.tvUnreachable()
            }
        }

        /** "Netflix is paused on the TV.", "The TV is playing The Crown on Netflix." Null for [Playback.STOPPED]. */
        private fun playbackLine(playback: Playback, app: String?, title: String?): String? {
            val state = when (playback) {
                Playback.PLAYING -> "playing"
                Playback.PAUSED -> "paused"
                Playback.BUFFERING -> "loading"
                Playback.STOPPED -> return null
            }
            return when {
                title != null && app != null && playback == Playback.PLAYING -> Say.Status.tvPlaying(title, app)
                title != null && app != null -> Say.Status.titleOnApp(title, state, app)
                title != null -> Say.Status.titleOnTv(title, state)
                app != null -> Say.Status.appOnTv(app, state)
                else -> Say.Status.tvState(state)
            }
        }
    }
}

/**
 * "Search the TV for The Bear", "search YouTube for cat videos" (docs/TV.md, "Search on the TV"):
 * - **YouTube** (when `app` names YouTube, or when What to watch is off and no other app is named): YouTube's results
 *   link goes to the box once, as an app link, and the launch is trusted, so the answer comes at once.
 * - **What to watch** (when [catalogue] is active — "Find what to watch online" is on — and `app` is not YouTube):
 *   delegates to [catalogue], which searches Watchmode on the tablet, shows numbered cards and speaks a short summary
 *   so the household can pick by voice or touch.
 * - When [catalogue] is null or returns null (What to watch is off): any non-YouTube app sends nothing and says that
 *   only YouTube can be searched.
 *
 * Its spec is what FunctionGemma v7 was trained on ([FIRST_COMMAND_DATA]), byte for byte, and stays so.
 */
class SearchTvTool(
    private val home: Home,
    private val catalogue: (suspend (query: String, app: String?) -> ToolResult?)? = null,
) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Search on the TV for a film, series, person or topic, in one TV app or across the whole TV.",
        schema {
            string("query", "What to search for, in the user's words: a title, a name or a topic.", required = true)
            string("app", "A TV app to search in, as in the list of TV apps. Leave it out to search the whole TV.")
        },
        firstCommandData = FIRST_COMMAND_DATA,
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val tv = EntityResolver(home.config.value).resolveTv(null, home.devices.value)
            ?: return ToolResult(false, Say.Tv.none(), notApplicable = true)
        val query = TvSearch.clean(args.str("query")) ?: return ToolResult(false, Say.TvSearch.what())
        val app = args.str("app")?.trim()?.takeIf { it.isNotEmpty() }
        if (isExplicitYouTube(app)) return launchYouTube(tv, query)
        val wantedApp = app?.takeUnless { EntityResolver(home.config.value).isTvPhrase(it) }
        catalogue?.invoke(query, wantedApp)?.let { return it }
        if (wantedApp != null) return ToolResult(false, Say.TvSearch.youtubeOnly(query))
        return launchYouTube(tv, query)
    }

    private suspend fun launchYouTube(tv: Device, query: String): ToolResult {
        if (tv.state.on == false) return ToolResult(false, Say.TvSearch.off())
        if (!tv.can(Capability.APP_LAUNCH)) return ToolResult(false, Say.Driver.tvCant())
        // Sent once and trusted: no wait for the app to come to the front, no SEARCH key, no typing.
        home.execute(tv.id, Command.LaunchApp(TvSearch.youtubeLink(query)))
        return ToolResult(true, Say.TvSearch.youtube(query))
    }

    /** True only when [said] explicitly names YouTube (the household's names or the catalog's), not empty or "the TV". */
    private fun isExplicitYouTube(said: String?): Boolean {
        if (said.isNullOrBlank()) return false
        val config = home.config.value
        return TvApps.resolve(said, config.tvApps)?.packageName == TvSearch.YOUTUBE_PACKAGE ||
            TvAppCatalog.byName(said)?.packageName == TvSearch.YOUTUBE_PACKAGE
    }

    companion object {
        const val NAME = "search_tv"

        /** The FunctionGemma training data that first teaches it and [TvStatusTool] ([ToolSpec.firstCommandData]). */
        const val FIRST_COMMAND_DATA = 7
    }
}

/**
 * "What's on the TV?": whether it is on, the app in front (the remote protocol's current app) and, when the "What's
 * playing" link is set up and reads a session, the title and whether it plays or is paused. It only reads the TV's
 * state and never sends a key. The sentences are `home_status`'s ([StatusTool.tvLine]).
 *
 * A title is whatever an app put in its media session, text from outside the home, so the answer is spoken and never
 * handed back to the language model ([ToolSpec.untrustedOutput]). First taught to FunctionGemma in data v7.
 */
class TvStatusTool(private val home: Home) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Say what the TV is doing: whether it is on, which app is showing and what is playing. Only when the user asks, never before acting.",
        schema {},
        untrustedOutput = true,
        firstCommandData = SearchTvTool.FIRST_COMMAND_DATA,
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val tv = EntityResolver(home.config.value).resolveTv(null, home.devices.value)
            ?: return ToolResult(false, Say.Status.noTv(), notApplicable = true)
        return ToolResult(true, StatusTool.tvLine(tv))
    }

    companion object {
        const val NAME = "tv_status"
    }
}

/**
 * "What's new on Netflix?", "What's popular to watch?", "Recommend something to watch" (docs/TV.md, "What to watch"):
 * opens Watchmode's popular titles or recent streaming releases as numbered cards on the tablet so the household can
 * pick one by voice or touch. First taught to FunctionGemma in data v8 ([FIRST_COMMAND_DATA]); older files never see it.
 */
class WhatToWatchTool(
    private val home: Home,
    private val browse: (suspend (show: String?, app: String?) -> ToolResult)? = null,
) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Show popular films and series or new streaming releases on the tablet so the user can pick something to watch on the TV.",
        schema {
            string("show", "What to show: \"popular\" for popular titles, \"new\" for new streaming releases, or \"both\".", enum = listOf("popular", "new", "both"))
            string("app", "Optional streaming service or TV app name to focus on, e.g. Netflix or Disney+.")
        },
        firstCommandData = FIRST_COMMAND_DATA,
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        EntityResolver(home.config.value).resolveTv(null, home.devices.value)
            ?: return ToolResult(false, Say.Tv.none(), notApplicable = true)
        val show = args.str("show")?.lowercase()?.takeIf { it in setOf("popular", "new", "both") }
        val app = args.str("app")?.trim()?.takeIf { it.isNotEmpty() }
            ?.takeUnless { EntityResolver(home.config.value).isTvPhrase(it) }
        val handler = browse ?: return ToolResult(false, Say.Watch.off())
        return handler(show, app)
    }

    companion object {
        const val NAME = "what_to_watch"

        /** The FunctionGemma training data that first teaches it ([ToolSpec.firstCommandData]). */
        const val FIRST_COMMAND_DATA = 8
    }
}
