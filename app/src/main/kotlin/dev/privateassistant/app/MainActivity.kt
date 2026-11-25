package dev.privateassistant.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.LauncherState
import dev.privateassistant.app.voice.VoiceService

/**
 * The home screen. Declared as a launcher so the tablet boots straight into it.
 *
 * As a singleTask HOME activity it is not started again when Home is pressed while it is in front;
 * Android hands the intent to [onNewIntent] instead, which returns to the dashboard.
 */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as App).graph

    /** Where the launcher is; the Home key and returning from another app act on it. */
    val launcher = LauncherState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Unpack the speech models that ship inside the app (first start after install or update only).
        graph.models.installBundled()
        // Bar icon colours follow the palette once the UI is up (AppRoot); this is the first frame's.
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // While a timer, alarm or reminder rings, show over the lock screen and switch the screen on.
        graph.timeAndLists.attach(this)
        // Permissions are asked for inside the UI, one at a time, next to the feature that needs them.
        setContent { AppRoot(graph, onVoiceSettingChanged = ::syncVoiceService, onScreenBrightness = ::setBrightness, launcher = launcher) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (LauncherState.isHomeIntent(intent)) {
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            launcher.goHome()
        }
    }

    override fun onStart() {
        super.onStart()
        // Back from another app, or the screen back on: the dashboard, not the dim idle clock.
        launcher.returned()
        syncVoiceService()
    }

    /** The only place the window brightness is set. [level] 0–1, or null to hand brightness back to the system. */
    private fun setBrightness(level: Float?) {
        window.attributes = window.attributes.apply {
            screenBrightness = level ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun syncVoiceService() {
        val enabled = graph.settings.value.voiceEnabled && graph.voice.hasMicPermission()
        if (enabled) VoiceService.start(this) else VoiceService.stop(this)
    }
}
