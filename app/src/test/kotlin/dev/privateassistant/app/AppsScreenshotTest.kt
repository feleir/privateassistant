package dev.privateassistant.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.Favourites
import dev.privateassistant.app.ui.LockGate
import dev.privateassistant.app.ui.LockState
import dev.privateassistant.app.ui.TabletSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** Renders the one-page Apps screen with a handful of installed apps: favourites, every app, search, editing, Paper. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class AppsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val names = listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar", "Chrome", "Camera", "Clock", "Files", "Kindle", "Maps", "Play Store")

    /** Installs [names] the way Android reports them to a launcher: LauncherApps' list, then its "package added". */
    private fun install() {
        val pm = Shadows.shadowOf(app.packageManager)
        val launcherApps = app.getSystemService(LauncherApps::class.java)
        val user = Process.myUserHandle()
        val internalClass = Class.forName("android.content.pm.LauncherActivityInfoInternal")
        val internal = internalClass.getConstructor(ActivityInfo::class.java, Class.forName("android.content.pm.IncrementalStatesInfo"), UserHandle::class.java)
        val info = LauncherActivityInfo::class.java.getDeclaredConstructor(Context::class.java, internalClass).apply { isAccessible = true }
        for (name in names) {
            val pkg = "com.example." + name.lowercase().replace(" ", "")
            val activity = ActivityInfo().apply {
                packageName = pkg
                this.name = "$pkg.Main"
                nonLocalizedLabel = name
                applicationInfo = ApplicationInfo().apply { packageName = pkg }
            }
            pm.addActivityIfNotPresent(ComponentName(pkg, "$pkg.Main"))
            Shadows.shadowOf(launcherApps).addActivity(user, info.newInstance(app, internal.newInstance(activity, null, user)) as LauncherActivityInfo)
            Shadows.shadowOf(launcherApps).notifyPackageAdded(pkg)
        }
        // The app list follows in the background, icons and all, before the page is opened.
        compose.waitUntil(10_000) {
            // LauncherApps calls back on the main thread; with no screen shown yet nothing else runs its queue.
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val list = app.graph.launcherApps.apps.value.orEmpty()
            list.size == names.size && list.all { app.graph.appIcons.cached(it.key) != null }
        }
    }

    private fun shot(name: String) {
        // A tapped button's ripple runs on the looper's clock, frame by frame: let it finish first.
        repeat(30) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            compose.waitForIdle()
        }
        compose.onRoot().captureRoboImage("../docs/ux/proposed/$name.png")
    }

    private fun key(name: String): String {
        val pkg = "com.example." + name.lowercase().replace(" ", "")
        return Favourites.key(pkg, "$pkg.Main")
    }

    private fun open(favourites: List<String>, theme: String = "midnight") {
        install()
        app.graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, theme = theme, favouriteApps = favourites.map(::key)) }
        compose.setContent { AppRoot(app.graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
    }

    private fun favourites() = app.graph.settings.value.favouriteApps
    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    /** One page: favourites on top, every app below, no title, no second page and no "Loading…". */
    @Test
    fun favouritesAndEveryAppOnOnePage() {
        open(listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar"))
        // The list was read when the app started: the page is there at once, never "Loading…".
        assertEquals(0, count("Loading…"))
        // No page title under the rail's own "Apps"; TalkBack still finds the page's heading.
        assertEquals(1, count("Apps"))
        compose.onNode(isHeading() and hasContentDescription("Apps")).assertExists()
        // A favourite is both a large tile and in the A-to-Z list below; an app not chosen is only below.
        assertEquals(2, count("Netflix"))
        assertEquals(1, count("Kindle"))
        compose.onNodeWithText("All apps").assertIsDisplayed()
        assertEquals(0, count("Choose apps"))
        shot("86-apps")
    }

    @Test
    fun noneChosenSaysHowToPinAndStillListsEveryApp() {
        open(emptyList())
        compose.onNodeWithText("Pin the apps you use most").assertIsDisplayed()
        compose.onNodeWithText("Calendar").assertIsDisplayed()
        shot("86-apps-none-chosen")
    }

    /** Search narrows to one list as you type; the keyboard comes up only when the field is tapped. */
    @Test
    fun searching() {
        open(listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar"))
        compose.onNode(hasSetTextAction()).performTextInput("ca")
        compose.waitForIdle()
        compose.onNodeWithText("2 apps").assertIsDisplayed()
        compose.onNodeWithText("Calendar").assertIsDisplayed()
        compose.onNodeWithText("Camera").assertIsDisplayed()
        // Favourites step aside while searching; nothing else matches.
        assertEquals(0, count("Netflix"))
        shot("86-apps-searching")
        compose.onNode(hasSetTextAction()).performTextReplacement("zzz")
        compose.waitForIdle()
        compose.onNodeWithText("No app called “zzz”").assertIsDisplayed()
        shot("86-apps-no-match")
        compose.onNodeWithContentDescription("Clear the search").performClick()
        compose.waitForIdle()
        assertEquals(2, count("Netflix"))
    }

    /** Edit marks every app; a tap pins or unpins it, arrows reorder the favourites. */
    @Test
    fun editingInPlace() {
        open(listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar"))
        compose.onNodeWithText("Edit").performClick()
        compose.waitForIdle()
        shot("86-apps-editing")
        // Tap an app below to pin it, a favourite's × to unpin it.
        compose.onAllNodesWithText("Chrome")[0].performClick()
        compose.waitForIdle()
        assertEquals(key("Chrome"), favourites().last())
        compose.onNodeWithContentDescription("Unpin Spotify").performClick()
        compose.waitForIdle()
        assertEquals(false, key("Spotify") in favourites())
        compose.onNodeWithContentDescription("Move YouTube earlier").performClick()
        compose.waitForIdle()
        assertEquals(key("YouTube"), favourites().first())
        // While editing a tap never opens an app.
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        assertEquals(0, count("Done"))
    }

    /** Press and hold pins or unpins without entering Edit. */
    @Test
    fun pressAndHoldPins() {
        open(listOf("Netflix"))
        compose.onNodeWithText("Kindle").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf(key("Netflix"), key("Kindle")), favourites())
        assertEquals(2, count("Kindle"))
        compose.onAllNodesWithText("Kindle")[0].performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf(key("Netflix")), favourites())
    }

    @Test
    fun paper() {
        open(listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar", "Kindle", "Maps"), theme = "paper")
        shot("86-apps-paper")
    }

    // --- Tablet settings: Android's own Settings is not among the launcher's apps on the tablet

    @Test
    fun tabletSettingsOpensAndroidsSettings() {
        open(listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar"))
        shadowOf(app).clearNextStartedActivities()
        compose.onNodeWithText("Tablet settings").assertIsDisplayed().performClick()
        compose.waitForIdle()
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_SETTINGS, started?.action)
        assertTrue(started!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun androidsSettingsComeFirstThenFallbacks() {
        val intents = TabletSettings.intents()
        assertEquals(Settings.ACTION_SETTINGS, intents.first().action)
        // Then Android's Settings app by name, then its network page: each opens the same app.
        assertEquals("com.android.settings", intents[1].component?.packageName)
        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, intents[2].action)
    }

    /** Searching "settings" finds Android's Settings too, rather than "No app called settings". */
    @Test
    fun searchingForSettingsOffersTheTablets() {
        open(listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar"))
        compose.onNode(hasSetTextAction()).performTextInput("settings")
        compose.waitForIdle()
        assertEquals(0, count("No app called “settings”"))
        // The result and the button above, both "Tablet settings".
        assertEquals(2, count("Tablet settings"))
        shot("86-apps-search-settings")
        shadowOf(app).clearNextStartedActivities()
        compose.onNode(hasText("Wi-Fi, Bluetooth", substring = true) and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(Settings.ACTION_SETTINGS, shadowOf(app).nextStartedActivity?.action)
    }

    /** Over the lock screen Android's unlock comes first; cancelled, nothing opens (the lock is never bypassed). */
    @Test
    fun aLockedTabletAsksForAndroidsUnlockFirst() {
        install()
        app.graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, theme = "midnight") }
        var locked = false
        var unlockAsked = 0
        val gate = LockGate(read = { LockState(keyguardLocked = locked, deviceSecure = true) }) { done ->
            unlockAsked++
            done(false)
        }
        compose.setContent { AppRoot(app.graph, onVoiceSettingChanged = {}, nightOverride = false, lockGate = gate) }
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        // The tablet locks with Apps open, then someone taps Tablet settings.
        locked = true
        shadowOf(app).clearNextStartedActivities()
        compose.onNodeWithText("Tablet settings").performClick()
        compose.waitForIdle()
        assertEquals(1, unlockAsked)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun anUninstalledAppLeavesThePage() {
        open(listOf("Netflix", "YouTube"))
        assertEquals(2, count("YouTube"))

        Shadows.shadowOf(app.getSystemService(LauncherApps::class.java)).notifyPackageRemoved("com.example.youtube")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("YouTube").fetchSemanticsNodes().isEmpty() }
        assertEquals(2, count("Netflix"))
    }
}
