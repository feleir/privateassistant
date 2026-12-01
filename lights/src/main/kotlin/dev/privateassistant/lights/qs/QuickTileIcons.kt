package dev.privateassistant.lights.qs

import androidx.annotation.DrawableRes
import dev.privateassistant.lights.R
import dev.privateassistant.lights.widget.WidgetItemKind

/**
 * Distinct monochrome icons for Quick Settings tiles so multiple light/room tiles are instantly
 * recognisable even in compact 1x1 Quick Settings layouts.
 */
data class QuickTileIconOption(
    val key: String,
    val label: String,
    @param:DrawableRes val onRes: Int,
    @param:DrawableRes val offRes: Int = onRes,
)

object QuickTileIcons {
    val ALL: List<QuickTileIconOption> = listOf(
        QuickTileIconOption("bulb", "Bulb", R.drawable.ic_lightbulb, R.drawable.ic_lightbulb_outline),
        QuickTileIconOption("sofa", "Living", R.drawable.ic_qs_sofa),
        QuickTileIconOption("kitchen", "Kitchen", R.drawable.ic_qs_kitchen),
        QuickTileIconOption("bed", "Bedroom", R.drawable.ic_qs_bed),
        QuickTileIconOption("lamp", "Lamp", R.drawable.ic_qs_lamp),
        QuickTileIconOption("tv", "TV", R.drawable.ic_qs_tv),
        QuickTileIconOption("desk", "Office", R.drawable.ic_qs_desk),
        QuickTileIconOption("bath", "Bath", R.drawable.ic_qs_bath),
        QuickTileIconOption("stairs", "Hall", R.drawable.ic_qs_stairs),
        QuickTileIconOption("scene", "Scene", R.drawable.ic_scene),
    )

    private val BY_KEY = ALL.associateBy { it.key }

    fun autoKey(name: String, kind: WidgetItemKind): String {
        if (kind == WidgetItemKind.SCENE) return "scene"
        val lower = name.lowercase()
        return when {
            "tv" in lower || "telly" in lower || "cinema" in lower || "movie" in lower -> "tv"
            "bed" in lower || "beed" in lower || "sleep" in lower || "master" in lower -> "bed"
            "kitchen" in lower || "cook" in lower || "counter" in lower || "island" in lower || "dining" in lower -> "kitchen"
            "living" in lower || "sofa" in lower || "lounge" in lower || "salon" in lower || "couch" in lower -> "sofa"
            "office" in lower || "desk" in lower || "study" in lower || "work" in lower -> "desk"
            "bath" in lower || "shower" in lower || "toilet" in lower || "mirror" in lower -> "bath"
            "hall" in lower || "stair" in lower || "entry" in lower || "corridor" in lower || "porch" in lower -> "stairs"
            "lamp" in lower || "floor" in lower || "table" in lower || "reading" in lower -> "lamp"
            else -> "bulb"
        }
    }

    @DrawableRes
    fun resolveDrawable(overrideKey: String?, name: String, kind: WidgetItemKind, isOn: Boolean): Int {
        val option = (overrideKey?.let { BY_KEY[it] } ?: BY_KEY[autoKey(name, kind)]) ?: ALL.first()
        return if (isOn) option.onRes else option.offRes
    }
}
