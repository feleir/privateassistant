package dev.privateassistant.androidtv.playback

/**
 * What a media session says it is doing, from Android's `PlaybackState` codes. Fast-forwarding and rewinding count as
 * playing; connecting and skipping as buffering (they settle within a moment); an error or no state as [NONE].
 */
enum class MediaPlayback {
    NONE, STOPPED, PAUSED, PLAYING, BUFFERING;

    companion object {
        /** `PlaybackState.STATE_*` → what it means here. Unknown codes are [NONE]. */
        fun of(code: Int): MediaPlayback = when (code) {
            1 -> STOPPED
            2 -> PAUSED
            3, 4, 5 -> PLAYING
            6, 8, 9, 10, 11 -> BUFFERING
            else -> NONE
        }
    }
}

/** One media session from `dumpsys media_session`. Null fields were not in the dump. */
data class MediaSessionInfo(
    val packageName: String,
    val active: Boolean,
    val playback: MediaPlayback,
    /** The raw `PlaybackState` code; null when the session has no playback state at all (`state=null`). */
    val stateCode: Int?,
    val positionMs: Long? = null,
    val speed: Float? = null,
    /** When the state last changed, on the TV's own clock (`SystemClock.elapsedRealtime`): only for ordering. */
    val updatedAt: Long? = null,
    /** The metadata's title. Some apps put their own name here (Prime Video says "PrimeVideo"). */
    val title: String? = null,
    /** The `actions=` bit set the app advertises (PlaybackState.ACTION_*); null when the dump has none. */
    val actions: Long? = null,
) {
    /** [actions] has PlaybackState.ACTION_STOP (1). */
    val canStop: Boolean? get() = actions?.let { it and 1L != 0L }
}

/** What the TV is doing, from the session that matters ([MediaSessions.nowPlaying]). Never [MediaPlayback.NONE]. */
data class NowPlaying(
    val packageName: String,
    val playback: MediaPlayback,
    val title: String?,
    val positionMs: Long?,
    /** Whether the app offers stop (PlaybackState.ACTION_STOP); null when not known. YouTube and Netflix don't. */
    val canStop: Boolean? = null,
)

/**
 * The parsed output of `dumpsys media_session`, for Android 8 to 14. The format is a debugging dump, not an API, so the
 * parser looks for the lines every version prints in a session record (`ownerPid=`, `package=`, `active=`, `state=`,
 * `metadata:`) and ignores the rest.
 */
data class MediaSessions(
    val sessions: List<MediaSessionInfo>,
    /** The session media keys go to ("Media button session is …"), when the dump names one. */
    val mediaButtonPackage: String? = null,
    /** "Audio playback (lastly played comes first)", Android 10 and later: the packages that last played sound. */
    val recentAudioPackages: List<String> = emptyList(),
) {
    /**
     * The session that matters: the one of [currentApp] (the app the TV shows), preferring an active one with a state;
     * else the most recently updated one that is playing. Null when neither exists, which means "not known".
     *
     * State 0 (none) on the app in front reads as stopped: after Stop, Prime Video stays in front with state 0 (seen on
     * the household's box), and an app that has never played reports the same.
     */
    fun nowPlaying(currentApp: String?): NowPlaying? {
        val own = sessions.filter { it.packageName == currentApp && it.stateCode != null }
            .maxWithOrNull(compareBy<MediaSessionInfo>({ it.active }, { it.playback != MediaPlayback.NONE }, { it.updatedAt ?: Long.MIN_VALUE }))
        if (own != null) {
            val playback = if (own.playback == MediaPlayback.NONE) MediaPlayback.STOPPED else own.playback
            return NowPlaying(own.packageName, playback, own.title, own.positionMs, own.canStop)
        }
        val playing = sessions.filter { it.playback == MediaPlayback.PLAYING }.maxByOrNull { it.updatedAt ?: Long.MIN_VALUE } ?: return null
        return NowPlaying(playing.packageName, playing.playback, playing.title, playing.positionMs, playing.canStop)
    }

    companion object {
        private val STATE_NAMES = listOf(
            "NONE", "STOPPED", "PAUSED", "PLAYING", "FAST_FORWARDING", "REWINDING", "BUFFERING", "ERROR",
            "CONNECTING", "SKIPPING_TO_PREVIOUS", "SKIPPING_TO_NEXT", "SKIPPING_TO_QUEUE_ITEM",
        )

        /** A state name as Android 14 prints it ("PAUSED") → its code. */
        fun stateCode(name: String): Int? = STATE_NAMES.indexOf(name).takeIf { it >= 0 }

        // "state=3", "state=PAUSED(2)" (Android 14) or a bare "state=PLAYING".
        private val STATE = Regex("""\{\s*state=(?:([A-Z_]+)\((-?\d+)\)|(-?\d+)|([A-Z_]+))""")
        // ", position=" and not "buffered position=".
        private val POSITION = Regex("""[{,]\s*position=(-?\d+)""")
        private val SPEED = Regex("""[{,]\s*speed=(-?[\d.]+)""")
        private val ACTIONS = Regex("""[{,]\s*actions=(-?\d+)""")
        private val UPDATED = Regex("""[{,]\s*updated=(-?\d+)""")
        private val MEDIA_BUTTON = Regex("""Media button session is (\S+?)/""")

        fun parse(dump: String): MediaSessions {
            val lines = dump.lines()
            val sessions = ArrayList<MediaSessionInfo>()
            var mediaButton: String? = null
            val recentAudio = ArrayList<String>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("ownerPid=") -> {
                        // A session record: the header is the line before; its fields are indented as deep as this one.
                        val indent = line.indentation()
                        val fields = ArrayList<String>()
                        fields += trimmed
                        var j = i + 1
                        while (j < lines.size && lines[j].isNotBlank() && lines[j].indentation() >= indent) {
                            fields += lines[j].trim()
                            j++
                        }
                        record(fields)?.let { sessions += it }
                        i = j
                        continue
                    }
                    mediaButton == null && trimmed.startsWith("Media button session is ") ->
                        mediaButton = MEDIA_BUTTON.find(trimmed)?.groupValues?.get(1)
                    trimmed.startsWith("Audio playback (") -> {
                        var j = i + 1
                        while (j < lines.size && lines[j].trim().startsWith("uid=")) {
                            val packages = lines[j].substringAfter("packages=", "").split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                            recentAudio += packages
                            j++
                        }
                        i = j
                        continue
                    }
                }
                i++
            }
            return MediaSessions(sessions, mediaButton, recentAudio.distinct())
        }

        private fun record(fields: List<String>): MediaSessionInfo? {
            fun field(name: String): String? = fields.firstOrNull { it.startsWith(name) }?.substring(name.length)
            val pkg = field("package=")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val active = field("active=")?.trim() == "true"
            val state = field("state=")?.trim()
            var code: Int? = null
            var position: Long? = null
            var speed: Float? = null
            var updated: Long? = null
            var actions: Long? = null
            if (state != null && state.startsWith("PlaybackState")) {
                STATE.find(state)?.groupValues?.let { g ->
                    code = g[2].toIntOrNull() ?: g[3].toIntOrNull() ?: stateCode(g[1].ifEmpty { g[4] })
                }
                position = POSITION.find(state)?.groupValues?.get(1)?.toLongOrNull()
                speed = SPEED.find(state)?.groupValues?.get(1)?.toFloatOrNull()
                updated = UPDATED.find(state)?.groupValues?.get(1)?.toLongOrNull()
                actions = ACTIONS.find(state)?.groupValues?.get(1)?.toLongOrNull()
            }
            val title = field("metadata:")?.let(::title)
            return MediaSessionInfo(pkg, active, code?.let(MediaPlayback::of) ?: MediaPlayback.NONE, code, position, speed, updated, title, actions)
        }

        /**
         * The title from "size=7, description=Title, Subtitle, Description" (MediaDescription.toString). A title may
         * hold commas, so the subtitle and description are taken as the last two fields.
         */
        private fun title(metadata: String): String? {
            val description = metadata.substringAfter("description=", "").trim()
            if (description.isEmpty() || description == "null") return null
            val parts = description.split(", ")
            val title = if (parts.size >= 3) parts.dropLast(2).joinToString(", ") else parts.first()
            return title.trim().takeIf { it.isNotEmpty() && it != "null" }
        }

        private fun String.indentation(): Int = indexOfFirst { !it.isWhitespace() }.let { if (it < 0) length else it }
    }
}
