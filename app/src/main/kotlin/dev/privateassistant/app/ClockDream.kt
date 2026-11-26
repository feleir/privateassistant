package dev.privateassistant.app

import android.service.dreams.DreamService
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.privateassistant.app.ui.HomeTheme
import dev.privateassistant.app.ui.ScreenSaverContent
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The tablet's screen saver: the app's idle clock (time, date, temperature, what is on, the next alarm,
 * timers), started by Android after the screen timeout while charging. It is chosen in Android's
 * Settings → Display → Screen saver (Settings → Display → Screen saver links there; docs/TESTING.md has the adb way).
 *
 * Not interactive: a touch ends it and shows whatever was in front, the dashboard as the home app.
 * The wake phrase (the voice service keeps listening) and a ringing alarm end it too and bring the
 * dashboard forward. Dim, and dimmer at night, through its own window's brightness.
 *
 * Compose in a service needs the owners an activity would provide, so the dream is its own lifecycle,
 * saved-state and view-model owner: created with the service, resumed while dreaming.
 */
class ClockDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private var handedOver = false

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    private val graph get() = (application as App).graph

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        // A touch wakes the tablet instead of reaching the clock.
        isInteractive = false
        isFullscreen = true
        // The brightness is the window's own (ScreenBrightness.dream), not Android's generic dim level.
        isScreenBright = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@ClockDream)
            setViewTreeSavedStateRegistryOwner(this@ClockDream)
            setViewTreeViewModelStoreOwner(this@ClockDream)
            setContent { HomeTheme { ScreenSaverContent(graph, onBrightness = ::setBrightness) } }
        }
        setContentView(view)
        // Compose looks the owners up from the root of the window, which is the dream's decor view.
        window?.decorView?.let { root ->
            root.setViewTreeLifecycleOwner(this)
            root.setViewTreeSavedStateRegistryOwner(this)
            root.setViewTreeViewModelStoreOwner(this)
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        registry.currentState = Lifecycle.State.RESUMED
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(graph.voice.state, graph.timeAndLists.agenda.ringing) { voice, ringing -> shouldEnd(voice, ringing.isNotEmpty()) }
                    .first { it }
                handOver()
            }
        }
    }

    override fun onDreamingStopped() {
        if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) registry.currentState = Lifecycle.State.CREATED
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        finishLifecycle()
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        finishLifecycle()
        super.onDestroy()
    }

    private fun finishLifecycle() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        registry.currentState = Lifecycle.State.DESTROYED
        store.clear()
    }

    private fun setBrightness(level: Float) {
        val w = window ?: return
        w.attributes = w.attributes.apply { screenBrightness = level.coerceIn(0f, WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL) }
    }

    /** Switches the screen properly on (so it does not go dark as the dream ends), brings the dashboard forward and ends the dream. */
    private fun handOver() {
        if (handedOver) return
        handedOver = true
        ScreenWake.wake(this, "dream")
        runCatching { wakeUp() }
    }

    companion object {
        /** The wake phrase was heard (or a request is under way), or something rings: the dashboard takes over. */
        fun shouldEnd(voice: VoiceUiState, ringing: Boolean): Boolean =
            ringing || voice.phase == VoicePhase.LISTENING || voice.phase == VoicePhase.THINKING || voice.phase == VoicePhase.SPEAKING
    }
}
