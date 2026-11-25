package dev.privateassistant.core

/**
 * Maps a spoken target ("the kitchen", "all lights", "floor lamp") to devices.
 *
 * Matching is deliberately forgiving because input comes from speech recognition:
 * filler words are dropped and a small edit distance is tolerated.
 */
class EntityResolver(private val config: HomeConfig = HomeConfig()) {

    data class Match(val devices: List<Device>, val label: String)

    fun resolveLights(target: String?, devices: List<Device>): Match? {
        val lights = devices.filter { it.isLight }
        if (lights.isEmpty()) return null
        // A device id: routines fade light by light. Nothing spoken looks like "casambi:unit:12".
        lights.firstOrNull { it.id == target }?.let { return Match(listOf(it), it.name) }
        val phrase = normalize(target.orEmpty())

        if (phrase.isEmpty() || phrase in HERE_WORDS) {
            val room = config.defaultRoom
            if (room != null) roomMatch(normalize(room), lights)?.let { return it }
            return if (phrase.isEmpty()) everything(lights) else null
        }
        if (phrase in ALL_WORDS) return everything(lights)

        best(phrase, lights)?.let { found ->
            groupOutOfStep(found, lights)?.let { return it }
            return Match(listOf(found), found.name)
        }
        roomMatch(phrase, lights)?.let { return it }
        return null
    }

    /**
     * [target] without the lights of [except] (rooms, groups or lights), for "all lights except the
     * bedroom". A name in [except] that matches nothing leaves nothing out. Null when [target] matches nothing.
     */
    fun resolveLights(target: String?, devices: List<Device>, except: List<String>): Match? {
        val match = resolveLights(target, devices) ?: return null
        if (except.isEmpty()) return match
        val lights = devices.filter { it.isLight }
        val named = except.filter { it.isNotBlank() && unitIds(it, lights).isNotEmpty() }
        if (named.isEmpty()) return match
        val left = named.flatMap { unitIds(it, lights) }.toSet()
        val kept = match.devices.filterNot { d ->
            d.id in left || (d.kind == DeviceKind.LIGHT_GROUP && d.memberIds.isNotEmpty() && d.memberIds.all { it in left })
        }
        return Match(kept, "${match.label} except ${named.joinToString(" and ")}")
    }

    /** Every device id [name] stands for: the light itself, a group's members, a room's lights. */
    private fun unitIds(name: String, lights: List<Device>): Set<String> {
        val found = resolveLights(name, lights)?.devices.orEmpty()
        val room = roomMatch(normalize(name), lights)?.devices.orEmpty()
        return (found + room).flatMap { d ->
            if (d.kind == DeviceKind.LIGHT_GROUP) {
                listOf(d.id) + d.memberIds.ifEmpty { lights.filter { it.room != null && it.room == d.room && it.kind == DeviceKind.LIGHT }.map { it.id } }
            } else listOf(d.id)
        }.toSet()
    }

    /**
     * A group shares its name with a room, but the user has moved lights in or out of that room:
     * the room's own lights, not the group, so a light moved elsewhere is not switched with it.
     * Null while the group and the room agree (or the group's members are unknown).
     */
    private fun groupOutOfStep(group: Device, lights: List<Device>): Match? {
        if (group.kind != DeviceKind.LIGHT_GROUP || group.memberIds.isEmpty()) return null
        val room = roomMatch(normalize(group.name), lights)?.takeIf { normalize(it.label) == normalize(group.name) } ?: return null
        val units = room.devices.filter { it.kind == DeviceKind.LIGHT }
        if (units.isEmpty() || units.map { it.id }.toSet() == group.memberIds.toSet()) return null
        return Match(units, room.label)
    }

    fun resolveScene(target: String, devices: List<Device>): Device? {
        val phrase = normalize(target, SCENE_FILLER)
        if (phrase.isEmpty()) return null
        return best(phrase, devices.filter { it.kind == DeviceKind.SCENE }, SCENE_FILLER)
    }

    fun resolveTv(target: String?, devices: List<Device>): Device? {
        val tvs = devices.filter { it.kind == DeviceKind.TV }
        if (tvs.size <= 1 || target.isNullOrBlank()) return tvs.firstOrNull()
        return best(normalize(target), tvs) ?: tvs.first()
    }

    /** True when the phrase refers to a television rather than a light. */
    fun isTvPhrase(target: String): Boolean = normalize(target, emptySet()) in TV_WORDS

    private fun everything(lights: List<Device>): Match {
        // Individual lights cover everything; groups are only used when there are no units.
        val units = lights.filter { it.kind == DeviceKind.LIGHT }
        return Match(units.ifEmpty { lights }, "all lights")
    }

    private fun roomMatch(phrase: String, lights: List<Device>): Match? {
        val rooms = lights.mapNotNull { it.room }.distinct()
        val room = rooms.firstOrNull { normalize(it) == phrase }
            ?: rooms.firstOrNull { similar(normalize(it), phrase) }
            ?: return null
        val inRoom = lights.filter { it.room == room }
        val units = inRoom.filter { it.kind == DeviceKind.LIGHT }
        return Match(units.ifEmpty { inRoom }, room)
    }

    private fun best(phrase: String, candidates: List<Device>, filler: Set<String> = FILLER): Device? {
        // A name made only of filler words ("The Lamp") must still be matchable.
        fun names(d: Device) = (listOf(d.name) + config.aliases[d.id].orEmpty())
            .map { n -> normalize(n, filler).ifEmpty { normalize(n, emptySet()) } }
        // Prefer groups on a tie: "kitchen" should hit the Kitchen group, not "Kitchen island".
        val ordered = candidates.sortedBy { if (it.kind == DeviceKind.LIGHT_GROUP) 0 else 1 }
        ordered.firstOrNull { d -> names(d).any { it == phrase } }?.let { return it }
        ordered.firstOrNull { d -> names(d).any { similar(it, phrase) } }?.let { return it }
        val phraseTokens = phrase.split(' ').toSet()
        val containing = ordered.filter { d ->
            // "island" finds "Kitchen Island". The reverse (extra spoken words around a name) is
            // deliberately not accepted: it would swallow the rest of a longer request.
            names(d).any { n -> n.isNotEmpty() && n.split(' ').toSet().containsAll(phraseTokens) }
        }
        return containing.singleOrNull()
    }

    companion object {
        private val FILLER = setOf("the", "a", "an", "my", "our", "light", "lights", "lamp", "lamps", "please", "in", "of", "room")
        private val SCENE_FILLER = setOf("the", "a", "an", "my", "our", "scene", "mode", "please")
        private val ALL_WORDS = setOf("all", "everything", "every", "everywhere", "whole house", "house", "home", "all the", "entire house")
        private val HERE_WORDS = setOf("here", "this", "this room")
        private val TV_WORDS = setOf("tv", "the tv", "television", "the television", "telly", "the telly", "mi box", "the mi box", "box", "tv box", "the tv box")

        fun normalize(text: String, filler: Set<String> = FILLER): String {
            val cleaned = text.lowercase().replace(Regex("[^a-z0-9 ]"), " ")
            val tokens = cleaned.split(' ').filter { it.isNotBlank() }
            return tokens.filterNot { it in filler }.joinToString(" ")
        }

        /** Tolerates one recognition error in a short name and two in a longer one ("lidding" for "living"). */
        fun similar(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            val longest = maxOf(a.length, b.length)
            if (longest < 4) return false
            return levenshtein(a, b) <= (longest + 2) / 4
        }

        fun levenshtein(a: String, b: String): Int {
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1)
                cur[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                }
                prev = cur
            }
            return prev[b.length]
        }
    }
}
