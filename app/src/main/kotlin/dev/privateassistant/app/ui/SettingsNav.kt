package dev.privateassistant.app.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.R

/**
 * Settings in five groups, by who opens them and how often: [OVERVIEW] for "is everything all right?",
 * [HOME] and [DISPLAY] for the household, [VOICE] for both, and [TABLET] for whoever set the tablet up
 * (its technical pages sit behind Advanced there).
 */
enum class SettingsGroup(@StringRes val titleRes: Int, /** What the group holds, under its name in the list. */ @StringRes val holdsRes: Int) {
    OVERVIEW(R.string.settingsnav_overview, R.string.settingsnav_overview_holds),
    HOME(R.string.settingsnav_your_home, R.string.settingsnav_your_home_holds),
    VOICE(R.string.settingsnav_voice, R.string.settingsnav_voice_holds),
    DISPLAY(R.string.settingsnav_display, R.string.settingsnav_display_holds),
    TABLET(R.string.settingsnav_tablet, R.string.settingsnav_tablet_holds),
    ;

    val title: String @Composable get() = stringResource(titleRes)
    val holds: String @Composable get() = stringResource(holdsRes)

    /** The page the group opens on. */
    val page: SettingsSection get() = SettingsSection.entries.first { it.group == this && it.isGroupPage }
}

/**
 * Every page of Settings, so the launcher can open any of them (Home's cards open [ROOMS], [LIGHTS] and
 * [TV]; the assistant bar opens [VOICE]; a health row opens its own page). Each is either a group's own
 * page or a page inside a group, reached from a row there; [back] steps out one level.
 */
enum class SettingsSection(
    @StringRes val titleRes: Int,
    val group: SettingsGroup,
    val isGroupPage: Boolean = false,
    /** The page whose row opens this one, when it is not the group's own page (Advanced's speech test, Privacy's licences). */
    val parentName: String? = null,
) {
    STATUS(R.string.settingsnav_overview, SettingsGroup.OVERVIEW, isGroupPage = true),

    HOME(R.string.settingsnav_your_home, SettingsGroup.HOME, isGroupPage = true),
    ROOMS(R.string.settingsnav_section_rooms, SettingsGroup.HOME),
    LIGHTS(R.string.settingsnav_section_lights, SettingsGroup.HOME),
    TV(R.string.settingsnav_section_tv, SettingsGroup.HOME),
    TV_APPS(R.string.settingsnav_section_tv_apps, SettingsGroup.HOME),

    /** Films and series looked up on Watchmode and opened on the TV (docs/TV.md); a row on the TV page opens it. */
    WATCH(R.string.settingsnav_section_watch, SettingsGroup.HOME, parentName = "TV"),
    ROUTINES(R.string.settingsnav_section_routines, SettingsGroup.HOME),
    TABLET_ROOM(R.string.settingsnav_section_tablet_room, SettingsGroup.HOME),
    UNITS(R.string.settingsnav_section_units, SettingsGroup.HOME),

    VOICE(R.string.settingsnav_voice, SettingsGroup.VOICE, isGroupPage = true),
    WAKE_PHRASE(R.string.settingsnav_section_wake_phrase, SettingsGroup.VOICE),
    TEACH_WAKE(R.string.settingsnav_section_teach_wake, SettingsGroup.VOICE),
    SPEECH(R.string.settingsnav_section_speech, SettingsGroup.VOICE),
    HEARD(R.string.settingsnav_section_heard, SettingsGroup.VOICE),

    DISPLAY(R.string.settingsnav_display, SettingsGroup.DISPLAY, isGroupPage = true),
    HOME_LAYOUT(R.string.settingsnav_section_home_layout, SettingsGroup.DISPLAY),
    VOICE_FEEDBACK(R.string.settingsnav_section_voice_feedback, SettingsGroup.DISPLAY),
    SCREEN_SAVER(R.string.settingsnav_section_screen_saver, SettingsGroup.DISPLAY),
    WEATHER(R.string.settingsnav_section_weather, SettingsGroup.DISPLAY),

    TABLET(R.string.settingsnav_tablet, SettingsGroup.TABLET, isGroupPage = true),
    PIN(R.string.settingsnav_section_pin, SettingsGroup.TABLET),
    PRIVACY(R.string.settingsnav_section_privacy, SettingsGroup.TABLET),
    DOWNLOADS(R.string.settingsnav_section_downloads, SettingsGroup.TABLET),
    ADVANCED(R.string.settingsnav_section_advanced, SettingsGroup.TABLET),
    SPEECH_TEST(R.string.settingsnav_section_speech_test, SettingsGroup.TABLET, parentName = "ADVANCED"),
    LICENCES(R.string.settingsnav_section_licences, SettingsGroup.TABLET, parentName = "PRIVACY"),
    ;

    val title: String @Composable get() = stringResource(titleRes)

    /** The page with the row that opens this one: the group's page, or [parentName]'s. Null for a group's own page. */
    val parent: SettingsSection?
        get() = when {
            isGroupPage -> null
            parentName != null -> valueOf(parentName)
            else -> group.page
        }

    /** Where Back goes: a page to the page that opened it, a group to Overview, Overview out of Settings (null). */
    val back: SettingsSection?
        get() = when {
            this == STATUS -> null
            isGroupPage -> STATUS
            else -> parent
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
fun needsYou(context: Context, health: List<HealthItem>, doNotDisturbFor: String?): List<NeedsYou> {
    val faults = outsideSettings(health).map { NeedsYou(it.name, it.detail, it.action, NeedsYou.Kind.FAULT, it.section) }
    val dnd = doNotDisturbFor?.let {
        NeedsYou(
            context.getString(R.string.settingsnav_dnd_title),
            context.getString(R.string.settingsnav_dnd_detail, it),
            context.getString(R.string.settingsnav_dnd_allow),
            NeedsYou.Kind.PERMISSION,
            null,
        )
    }
    return faults + listOfNotNull(dnd)
}

/** Overview's heading: the state in words rather than the page's name. */
fun overviewHeading(context: Context, needs: List<NeedsYou>): String =
    if (needs.isEmpty()) context.getString(R.string.settingsnav_everything_working)
    else context.resources.getQuantityString(R.plurals.settingsnav_things_need_you, needs.size, needs.size)

/**
 * One tile of Overview's at-a-glance grid: the value is the state ("8 lights", "Connected"); [detail] is a
 * sentence only when something is not simply working. [attention] marks a fault already on an action card,
 * which says it in full, so the tile does not say it again.
 */
data class GlanceTile(val name: String, val value: String, val detail: String?, val section: SettingsSection, val attention: Boolean)

fun glanceTiles(context: Context, health: List<HealthItem>): List<GlanceTile> = health.map {
    val attention = it.isProblem && it.showOnHome
    // "Not set up" says it all; only waiting and problems need their sentence.
    val explain = it.state == HealthItem.State.WAITING || (it.isProblem && !attention)
    GlanceTile(it.name, it.glanceText(context), it.detail.takeIf { _ -> explain }, it.section, attention)
}

/** The routines in a word, for Overview and Your home. */
fun routinesGlance(context: Context, on: Int, total: Int): String = when {
    total == 0 -> context.getString(R.string.settingsnav_routines_none)
    on == total -> context.resources.getQuantityString(R.plurals.settingsnav_routines_all_on, total, total)
    on == 0 -> context.getString(R.string.settingsnav_routines_all_off)
    else -> context.getString(R.string.settingsnav_routines_some_on, on, total)
}
