package dev.privateassistant.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import androidx.compose.ui.test.hasContentDescription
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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** Renders the Apps screen with a handful of installed apps, as chosen favourites, all apps, and the chooser. */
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

    @Test
    fun appsScreen() {
        install()
        app.graph.settings.update { it.copy(onboardingDone = true, theme = "midnight", favouriteApps = emptyList()) }
        compose.setContent { AppRoot(app.graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Apps").performClick()
        // The list was read when the app started: the page is there at once, never "Loading…".
        compose.waitForIdle()
        compose.onNodeWithText("Pick the apps you use").assertExists()
        assertEquals(0, compose.onAllNodesWithText("Loading…").fetchSemanticsNodes().size)
        compose.onNodeWithText("Choose apps").assertExists()
        // No page title under the rail's own "Apps"; TalkBack still finds the page's heading.
        assertEquals(1, compose.onAllNodesWithText("Apps").fetchSemanticsNodes().size)
        compose.onNode(isHeading() and hasContentDescription("Apps")).assertExists()
        shot("22-apps-none-chosen")

        app.graph.settings.update { it.copy(favouriteApps = listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar").map(::key)) }
        shot("22-apps")

        compose.onNodeWithText("Choose apps").performClick()
        shot("22-apps-choose")

        compose.onNodeWithText("Done").performClick()
        compose.onAllNodesWithText("All apps")[0].performClick()
        shot("22-apps-all")
    }

    @Test
    fun anUninstalledAppLeavesThePage() {
        install()
        app.graph.settings.update { it.copy(onboardingDone = true, favouriteApps = listOf("Netflix", "YouTube").map(::key)) }
        compose.setContent { AppRoot(app.graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("YouTube").assertExists()

        Shadows.shadowOf(app.getSystemService(LauncherApps::class.java)).notifyPackageRemoved("com.example.youtube")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("YouTube").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Netflix").assertExists()
    }
}
