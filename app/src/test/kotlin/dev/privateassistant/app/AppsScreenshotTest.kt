package dev.privateassistant.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.Favourites
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the Apps screen with a handful of installed apps, as chosen favourites, all apps, and the chooser. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class AppsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val names = listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar", "Chrome", "Camera", "Clock", "Files", "Kindle", "Maps", "Play Store")

    private fun install() {
        val pm = Shadows.shadowOf(app.packageManager)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (name in names) {
            val pkg = "com.example." + name.lowercase().replace(" ", "")
            val info = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = pkg
                    this.name = "$pkg.Main"
                    nonLocalizedLabel = name
                    applicationInfo = ApplicationInfo().apply { packageName = pkg }
                }
                nonLocalizedLabel = name
            }
            pm.addResolveInfoForIntent(launcher, info)
            pm.addActivityIfNotPresent(ComponentName(pkg, "$pkg.Main"))
        }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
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
        // The list loads off the main thread: wait for the real empty state, not "Loading…".
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Pick the apps you use").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Choose apps").assertExists()
        shot("22-apps-none-chosen")

        app.graph.settings.update { it.copy(favouriteApps = listOf("Netflix", "YouTube", "Spotify", "Photos", "Calendar").map(::key)) }
        shot("22-apps")

        compose.onNodeWithText("Choose apps").performClick()
        shot("22-apps-choose")

        compose.onNodeWithText("Done").performClick()
        compose.onAllNodesWithText("All apps")[0].performClick()
        shot("22-apps-all")
    }
}
