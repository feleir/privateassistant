package dev.privateassistant.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.VoiceService

/** The home screen. Declared as a launcher so the tablet boots straight into it. */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as App).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Unpack the speech models that ship inside the app (first start after install or update only).
        graph.models.installBundled()
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // While a timer, alarm or reminder rings, show over the lock screen and switch the screen on.
        graph.timeAndLists.attach(this)
        // Permissions are asked for inside the UI, one at a time, next to the feature that needs them.
        setContent { AppRoot(graph, onVoiceSettingChanged = ::syncVoiceService, onScreenBrightness = ::setBrightness) }
    }

    override fun onStart() {
        super.onStart()
        syncVoiceService()
    }

    /** [level] 0–1, or null to hand brightness back to the system. */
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
