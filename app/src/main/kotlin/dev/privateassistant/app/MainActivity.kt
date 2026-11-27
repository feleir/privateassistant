package dev.privateassistant.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.privateassistant.app.assist.AssistEntry
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.LauncherState
import dev.privateassistant.app.ui.LockGate
import dev.privateassistant.app.voice.VoiceService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The home screen. Declared as a launcher so the tablet boots straight into it.
 *
 * As a singleTask HOME activity it is not started again when Home is pressed while it is in front;
 * Android hands the intent to [onNewIntent] instead, which returns to the dashboard.
 *
 * It shows over Android's lock screen, so the dashboard, voice and alarms work without unlocking;
 * Settings, Apps and other apps ask for the unlock first ([LockGate]). Idling is Android's: the screen
 * timeout, then the app's screen saver ([ClockDream]) while charging.
 */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as App).graph

    /** Where the launcher is; the Home key and returning from another app act on it. */
    val launcher = LauncherState()

    /** Android's lock screen as the UI sees it; read again each time the activity comes back. */
    val lockGate by lazy { LockGate.android(this, this) }

    /** Started to show the assistant or an alarm with the screen off: switch it on as the activity comes forward. */
    private var wakeRequested = false
    private var busy = false

    /** Opened by the assist gesture or the lock screen's assist button ([AssistEntry]): listen once in front. */
    private var listenRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Unpack the speech models that ship inside the app (first start after install or update only).
        graph.models.installBundled()
        // Bar icon colours follow the palette once the UI is up (AppRoot); this is the first frame's.
        enableEdgeToEdge()
        // The dashboard over the lock screen, like an alarm clock or a smart display.
        setShowWhenLocked(true)
        wakeRequested = intent.wantsScreenOn()
        listenRequested = AssistEntry.wantsListening(intent) && savedInstanceState == null
        // While something rings or the assistant is busy, coming forward also switches the screen on.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                combine(graph.timeAndLists.agenda.ringing, graph.voice.state) { ringing, voice -> ScreenWake.turnOn(ringing.isNotEmpty(), voice) }
                    .distinctUntilChanged()
                    .collect { on ->
                        busy = on
                        applyTurnScreenOn()
                    }
            }
        }
        applyTurnScreenOn()
        // Permissions are asked for inside the UI, one at a time, next to the feature that needs them.
        setContent {
            AppRoot(
                graph,
                onVoiceSettingChanged = ::syncVoiceService,
                onScreenBrightness = ::setBrightness,
                onKeepScreenOn = ::keepScreenOn,
                launcher = launcher,
                lockGate = lockGate,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.wantsScreenOn()) {
            wakeRequested = true
            applyTurnScreenOn()
        }
        if (AssistEntry.wantsListening(intent)) listenRequested = true
        if (LauncherState.isHomeIntent(intent)) {
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            launcher.goHome()
        }
    }

    override fun onStart() {
        super.onStart()
        // Back from the screen saver, the lock screen or another app: the dashboard (LauncherState.returned).
        lockGate.refresh()
        launcher.returned()
        syncVoiceService()
        // The TV controls may be on screen: what's playing is read every few seconds (TvController, docs/TV.md).
        graph.tv.setForeground(true)
    }

    override fun onResume() {
        super.onResume()
        lockGate.refresh()
        // In front now (onStart has started voice): the assist gesture's request is heard as a tap on the microphone.
        // With voice switched off the dashboard just shows, and its assistant bar says so.
        if (listenRequested) {
            listenRequested = false
            if (graph.settings.value.voiceEnabled) graph.voice.listenNow()
        }
    }

    override fun onStop() {
        super.onStop()
        wakeRequested = false
        applyTurnScreenOn()
        graph.tv.setForeground(false)
    }

    /**
     * Every start from the app's own screens comes through here. One of Android's settings screens,
     * a share sheet or the home-app question come back to the page they were opened from; another
     * app is left as a launcher leaves it, and coming back lands on the dashboard.
     */
    @Deprecated("Deprecated in ComponentActivity; still the path every startActivity takes")
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        launcher.leaving(keep = !LauncherState.isAppLaunch(intent))
        super.startActivityForResult(intent, requestCode, options)
    }

    private fun Intent?.wantsScreenOn() = this?.getBooleanExtra(ScreenWake.EXTRA_TURN_SCREEN_ON, false) == true

    private fun applyTurnScreenOn() = setTurnScreenOn(busy || wakeRequested)

    /** The only place the window brightness is set. [level] 0–1, or null to hand brightness back to the system. */
    private fun setBrightness(level: Float?) {
        window.attributes = window.attributes.apply {
            screenBrightness = level ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /** Only while talking or ringing: otherwise Android's screen timeout and screen saver apply. */
    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun syncVoiceService() {
        val enabled = graph.settings.value.voiceEnabled && graph.voice.hasMicPermission()
        if (enabled) VoiceService.start(this) else VoiceService.stop(this)
    }
}
