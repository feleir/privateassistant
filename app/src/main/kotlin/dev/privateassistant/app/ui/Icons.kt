package dev.privateassistant.app.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bathtub
import androidx.compose.material.icons.filled.Bed
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Countertops
import androidx.compose.material.icons.filled.Deck
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.LocalLaundryService
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.Stairs
import androidx.compose.material.icons.filled.Weekend
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.Yard
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Dehaze
import androidx.compose.material.icons.outlined.Grain
import androidx.compose.material.icons.outlined.Thunderstorm
import androidx.compose.material.icons.outlined.Umbrella
import androidx.compose.material.icons.outlined.WbCloudy
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.R
import dev.privateassistant.core.Text

/**
 * An icon a room can have, with the words in a room's name that suggest it. The hints are English words matched against
 * the room's own name (i18n 0.6: a language's room words go with its value words).
 */
class RoomIcon(val key: String, @StringRes val labelRes: Int, val image: ImageVector, vararg val hints: String) {
    /** Its name in the room's icon chooser. */
    val label: String
        @Composable get() = stringResource(labelRes)
}

/**
 * Icons make rooms recognisable before their names are read. Each room gets
 * one guessed from its name ("Master bedroom" → bed); the guess can be changed
 * in the room's panel.
 */
object RoomIcons {
    // Order matters: the first entry with a matching word wins, so "Master bathroom" must meet
    // bath before bed, and words that describe whose room it is ("master", "guest", "family") are not hints.
    val all = listOf(
        RoomIcon("light", R.string.icons_light, Icons.Default.Lightbulb),
        RoomIcon("kitchen", R.string.icons_kitchen, Icons.Default.Countertops, "kitchen", "cook", "pantry"),
        RoomIcon("bath", R.string.icons_bathroom, Icons.Default.Bathtub, "bath", "shower", "toilet", "wc", "ensuite", "washroom", "cloak"),
        RoomIcon("laundry", R.string.icons_laundry, Icons.Default.LocalLaundryService, "laundry", "utility", "washing"),
        RoomIcon("sofa", R.string.icons_living_room, Icons.Default.Weekend, "living", "lounge", "sitting", "sofa", "tv", "den", "snug"),
        RoomIcon("dining", R.string.icons_dining, Icons.Default.Restaurant, "dining", "dinner", "breakfast"),
        RoomIcon("child", R.string.icons_children, Icons.Default.ChildCare, "kid", "child", "nursery", "baby", "play"),
        RoomIcon("bed", R.string.icons_bedroom, Icons.Default.Bed, "bed", "sleep"),
        RoomIcon("stairs", R.string.icons_stairs, Icons.Default.Stairs, "stair", "upstairs", "downstairs", "landing"),
        RoomIcon("hall", R.string.icons_hall, Icons.Default.DoorFront, "hall", "entrance", "entry", "corridor", "porch", "lobby", "door"),
        RoomIcon("office", R.string.icons_office, Icons.Default.Computer, "office", "study", "desk"),
        RoomIcon("garage", R.string.icons_garage, Icons.Default.Garage, "garage", "workshop", "basement", "cellar", "store"),
        RoomIcon("terrace", R.string.icons_terrace, Icons.Default.Deck, "terrace", "patio", "deck", "balcony", "veranda"),
        RoomIcon("garden", R.string.icons_garden, Icons.Default.Yard, "garden", "yard", "outdoor", "outside", "lawn"),
    )

    fun byKey(key: String?): RoomIcon? = all.firstOrNull { it.key == key }

    /** The icon the user chose for this room, else one suggested by the room's name. */
    fun forRoom(name: String, chosen: Map<String, String>): RoomIcon {
        byKey(chosen[name])?.let { return it }
        // Hints match the start of a word, not any run of letters: "Garden" must not match "den".
        val words = Text.fold(name).split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        return all.firstOrNull { icon -> icon.hints.any { hint -> words.any { it.startsWith(hint) } } } ?: all.first()
    }
}

/** Scenes are named for what they are for, so their icon comes from the name alone. */
object SceneIcons {
    private val byHint = listOf(
        listOf("movie", "film", "cinema", "tv", "netflix") to Icons.Default.Movie,
        listOf("dinner", "dining", "eat", "lunch", "breakfast", "cook") to Icons.Default.Restaurant,
        listOf("relax", "chill", "cosy", "cozy", "calm") to Icons.Default.Spa,
        listOf("night", "sleep", "bed", "evening") to Icons.Default.Bedtime,
        listOf("morning", "wake", "bright", "focus") to Icons.Default.WbSunny,
        listOf("party", "fun") to Icons.Default.Celebration,
        listOf("read", "book", "study") to Icons.Default.MenuBook,
        listOf("clean", "tidy") to Icons.Default.CleaningServices,
    )

    fun forScene(name: String): ImageVector {
        val words = Text.fold(name).split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        return byHint.firstOrNull { (hints, _) -> hints.any { hint -> words.any { it.startsWith(hint) } } }?.second ?: Icons.Default.AutoAwesome
    }
}

/**
 * A glyph for each kind of weather (WMO codes, as [dev.privateassistant.core.WeatherProvider.describe]
 * names them), read from across the room before the words are. The words stay beside it.
 */
object WeatherIcons {
    fun forCode(code: Int): ImageVector = when (code) {
        0, 1 -> Icons.Outlined.WbSunny
        2 -> Icons.Outlined.WbCloudy
        3 -> Icons.Outlined.Cloud
        45, 48 -> Icons.Outlined.Dehaze
        in 51..67, in 80..82 -> Icons.Outlined.Grain
        in 71..77, 85, 86 -> Icons.Outlined.AcUnit
        in 95..99 -> Icons.Outlined.Thunderstorm
        else -> Icons.Outlined.Cloud
    }

    /** Beside the chance of rain. */
    val Rain: ImageVector get() = Icons.Outlined.Umbrella
}
