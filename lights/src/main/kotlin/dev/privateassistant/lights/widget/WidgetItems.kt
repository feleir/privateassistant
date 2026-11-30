package dev.privateassistant.lights.widget

import dev.privateassistant.lights.casambi.LightsSnapshot
import kotlin.math.roundToInt

enum class WidgetItemKind { GROUP, SCENE, UNIT }

data class WidgetTile(
    val id: String,
    val kind: WidgetItemKind,
    val targetId: Int,
    val label: String,
    val isOn: Boolean,
    /** Brightness percentage 0..100 when dimmable and on, or null otherwise. */
    val levelPercent: Int?,
)

/**
 * Selects up to [maxItems] quick-action tiles for the home-screen widget.
 *
 * When the user has pinned favourites (`snapshot.pinnedIds`), those are resolved in pinned order.
 * Otherwise, rooms/groups and scenes are auto-selected so the widget is immediately useful.
 */
object WidgetItemSelector {
    const val MAX_TILES = 6

    fun groupId(id: Int): String = "group:$id"
    fun sceneId(id: Int): String = "scene:$id"
    fun unitId(id: Int): String = "unit:$id"

    /** Resolves one item ID (`group:<id>`, `unit:<id>`, `scene:<id>`) against [snapshot]. */
    fun resolveItem(snapshot: LightsSnapshot, itemId: String): WidgetTile? {
        if (!snapshot.isConfigured) return null
        val parts = itemId.split(':')
        if (parts.size != 2) return null
        val num = parts[1].toIntOrNull() ?: return null
        return when (parts[0]) {
            "group" -> snapshot.groups.firstOrNull { it.id == num }?.let { g ->
                WidgetTile(
                    id = groupId(g.id),
                    kind = WidgetItemKind.GROUP,
                    targetId = g.id,
                    label = g.name,
                    isOn = g.isOn,
                    levelPercent = if (g.isOn && g.supportsDimmer) levelToPercent(g.level) else null,
                )
            }
            "scene" -> snapshot.scenes.firstOrNull { it.id == num }?.let { s ->
                WidgetTile(
                    id = sceneId(s.id),
                    kind = WidgetItemKind.SCENE,
                    targetId = s.id,
                    label = s.name,
                    isOn = false,
                    levelPercent = null,
                )
            }
            "unit" -> snapshot.units.firstOrNull { it.id == num }?.let { u ->
                WidgetTile(
                    id = unitId(u.id),
                    kind = WidgetItemKind.UNIT,
                    targetId = u.id,
                    label = u.name,
                    isOn = u.isOn,
                    levelPercent = if (u.isOn && u.supportsDimmer) levelToPercent(u.level) else null,
                )
            }
            else -> null
        }
    }

    fun select(snapshot: LightsSnapshot, maxItems: Int = MAX_TILES): List<WidgetTile> {
        if (!snapshot.isConfigured || maxItems <= 0) return emptyList()

        val groupsById = snapshot.groups.associateBy { it.id }
        val scenesById = snapshot.scenes.associateBy { it.id }
        val unitsById = snapshot.units.associateBy { it.id }

        fun resolve(itemId: String): WidgetTile? {
            val parts = itemId.split(':')
            if (parts.size != 2) return null
            val num = parts[1].toIntOrNull() ?: return null
            return when (parts[0]) {
                "group" -> groupsById[num]?.let { g ->
                    WidgetTile(
                        id = groupId(g.id),
                        kind = WidgetItemKind.GROUP,
                        targetId = g.id,
                        label = g.name,
                        isOn = g.isOn,
                        levelPercent = if (g.isOn && g.supportsDimmer) levelToPercent(g.level) else null,
                    )
                }
                "scene" -> scenesById[num]?.let { s ->
                    WidgetTile(
                        id = sceneId(s.id),
                        kind = WidgetItemKind.SCENE,
                        targetId = s.id,
                        label = s.name,
                        isOn = false,
                        levelPercent = null,
                    )
                }
                "unit" -> unitsById[num]?.let { u ->
                    WidgetTile(
                        id = unitId(u.id),
                        kind = WidgetItemKind.UNIT,
                        targetId = u.id,
                        label = u.name,
                        isOn = u.isOn,
                        levelPercent = if (u.isOn && u.supportsDimmer) levelToPercent(u.level) else null,
                    )
                }
                else -> null
            }
        }

        if (snapshot.pinnedIds.isNotEmpty()) {
            val pinned = snapshot.pinnedIds.distinct().mapNotNull(::resolve).take(maxItems)
            if (pinned.isNotEmpty()) return pinned
        }

        val result = ArrayList<WidgetTile>(maxItems)
        // Reserve up to 2 slots for scenes when both groups and scenes exist, so both appear by default.
        val reservedForScenes = if (snapshot.scenes.isNotEmpty()) minOf(2, snapshot.scenes.size, maxItems) else 0
        val groupLimit = (maxItems - reservedForScenes).coerceAtLeast(0)

        for (g in snapshot.groups.take(groupLimit)) {
            result += resolve(groupId(g.id)) ?: continue
        }
        for (s in snapshot.scenes) {
            if (result.size >= maxItems) break
            result += resolve(sceneId(s.id)) ?: continue
        }
        // Fill remaining slots with extra groups first, then individual units.
        for (g in snapshot.groups.drop(groupLimit)) {
            if (result.size >= maxItems) break
            result += resolve(groupId(g.id)) ?: continue
        }
        if (result.size < maxItems) {
            for (u in snapshot.units) {
                if (result.size >= maxItems) break
                result += resolve(unitId(u.id)) ?: continue
            }
        }
        return result
    }

    fun levelToPercent(level: Int): Int = ((level.coerceIn(0, 255) / 255f) * 100f).roundToInt()
}
