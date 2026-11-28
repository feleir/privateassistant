package dev.privateassistant.app.ui

/**
 * Settings in five groups, by who opens them and how often: [OVERVIEW] for "is everything all right?",
 * [HOME] and [DISPLAY] for the household, [VOICE] for both, and [TABLET] for whoever set the tablet up
 * (its technical pages sit behind Advanced there).
 */
enum class SettingsGroup(val title: String, /** What the group holds, under its name in the list. */ val holds: String) {
    OVERVIEW("Overview", "What needs you"),
    HOME("Your home", "Rooms, lights, TV, routines"),
    VOICE("Voice", "Wake phrase, speech"),
    DISPLAY("Display", "Theme, screen saver, weather"),
    TABLET("Tablet & privacy", "Home screen, PIN, downloads"),
    ;

    /** The page the group opens on. */
    val page: SettingsSection get() = SettingsSection.entries.first { it.group == this && it.isGroupPage }
}

/**
 * Every page of Settings, so the launcher can open any of them (Home's cards open [ROOMS], [LIGHTS] and
 * [TV]; the assistant bar opens [VOICE]; a health row opens its own page). Each is either a group's own
 * page or a page inside a group, reached from a row there; [back] steps out one level.
 */
enum class SettingsSection(val title: String, val group: SettingsGroup, val isGroupPage: Boolean = false) {
    STATUS("Overview", SettingsGroup.OVERVIEW, isGroupPage = true),

    HOME("Your home", SettingsGroup.HOME, isGroupPage = true),
    ROOMS("Rooms", SettingsGroup.HOME),
    LIGHTS("Lights", SettingsGroup.HOME),
    TV("TV", SettingsGroup.HOME),
    TV_APPS("TV apps", SettingsGroup.HOME),
    ROUTINES("Routines", SettingsGroup.HOME),
    TABLET_ROOM("This tablet's room", SettingsGroup.HOME),
    UNITS("Units and clock", SettingsGroup.HOME),

    VOICE("Voice", SettingsGroup.VOICE, isGroupPage = true),
    WAKE_PHRASE("Wake phrase", SettingsGroup.VOICE),
    TEACH_WAKE("Teach it your voice", SettingsGroup.VOICE),
    SPEECH("Speech", SettingsGroup.VOICE),
    HEARD("What I heard", SettingsGroup.VOICE),

    DISPLAY("Display", SettingsGroup.DISPLAY, isGroupPage = true),
    HOME_LAYOUT("Home layout", SettingsGroup.DISPLAY),
    VOICE_FEEDBACK("Voice feedback", SettingsGroup.DISPLAY),
    SCREEN_SAVER("Screen saver", SettingsGroup.DISPLAY),
    WEATHER("Weather", SettingsGroup.DISPLAY),

    TABLET("Tablet & privacy", SettingsGroup.TABLET, isGroupPage = true),
    PIN("PIN for Settings", SettingsGroup.TABLET),
    PRIVACY("Privacy", SettingsGroup.TABLET),
    DOWNLOADS("Downloads", SettingsGroup.TABLET),
    ADVANCED("Advanced", SettingsGroup.TABLET),
    ;

    /** Where Back goes: a page to its group, a group to Overview, Overview out of Settings (null). */
    val back: SettingsSection?
        get() = when {
            this == STATUS -> null
            isGroupPage -> STATUS
            else -> group.page
        }
}

/** One thing Overview asks of the household before anything else: a fault to fix or a permission to give. */
data class NeedsYou(val title: String, val detail: String, val action: String, val kind: Kind, /** Null: the action is Android's own setting. */ val section: SettingsSection?) {
    enum class Kind { FAULT, PERMISSION }
}

/**
 * What goes at the top of Overview: real faults (the problems Home also reports, [outsideSettings]), then
 * permission requests. Lights that don't answer are not here: they are often normal (a wall switch off),
 * so they stay on their tile in neutral words. [doNotDisturbFor] names the routine that needs Do Not
 * Disturb access while Android has not given it, else null.
 */
fun needsYou(health: List<HealthItem>, doNotDisturbFor: String?): List<NeedsYou> {
    val faults = outsideSettings(health).map { NeedsYou(it.name, it.detail, it.action, NeedsYou.Kind.FAULT, it.section) }
    val dnd = doNotDisturbFor?.let {
        NeedsYou("Allow Do Not Disturb access", "$it silences the tablet overnight; Android needs your permission once.", "Allow", NeedsYou.Kind.PERMISSION, null)
    }
    return faults + listOfNotNull(dnd)
}

/** Overview's heading: the state in words rather than the page's name. */
fun overviewHeading(needs: List<NeedsYou>): String = when (needs.size) {
    0 -> "Everything is working"
    1 -> "1 thing needs you"
    else -> "${needs.size} things need you"
}

/**
 * One tile of Overview's at-a-glance grid: the value is the state ("8 lights", "Connected"); [detail] is a
 * sentence only when something is not simply working. [attention] marks a fault already on an action card,
 * which says it in full, so the tile does not say it again.
 */
data class GlanceTile(val name: String, val value: String, val detail: String?, val section: SettingsSection, val attention: Boolean)

fun glanceTiles(health: List<HealthItem>): List<GlanceTile> = health.map {
    val attention = it.isProblem && it.showOnHome
    // "Not set up" says it all; only waiting and problems need their sentence.
    val explain = it.state == HealthItem.State.WAITING || (it.isProblem && !attention)
    GlanceTile(it.name, it.glance, it.detail.takeIf { _ -> explain }, it.section, attention)
}

/** The routines in a word, for Overview and Your home. */
fun routinesGlance(on: Int, total: Int): String = when {
    total == 0 -> "None yet"
    on == total -> "All $total on"
    on == 0 -> "All off"
    else -> "$on of $total on"
}
