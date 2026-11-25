package dev.privateassistant.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Motion that explains, nothing that decorates (UX-SKILL-REVIEW S-10): a panel slides in from the side it
 * belongs to, the assistant bar grows rather than jumps, a card's fill fades between off and on, and a
 * card a voice command changed pulses once. Short, eased, no bounce, nothing looping, with one exception: the
 * full-screen voice feedback moves for as long as the assistant listens or works, because that movement is
 * the proof that it is listening (docs/ux/VOICE-FEEDBACK.md).
 *
 * All of it is off when Android's animator duration scale is 0, which is what "Remove animations" in the
 * accessibility settings sets (WCAG 2.3.3): then every change happens at once, as it did before.
 */
object Motion {
    /** Panels, the bar and card fills. */
    const val SHORT_MILLIS = 200

    /** The one-off outline on a card a voice command changed. */
    const val PULSE_MILLIS = 600

    /** The voice feedback's bloom when the wake phrase is heard (it is on screen from the first frame). */
    const val WAKE_MILLIS = 700

    /** The voice feedback's one peak when a request is done. */
    const val PEAK_MILLIS = 900

    /** The voice feedback fading back to the dashboard. */
    const val EXIT_MILLIS = 400

    fun enabled(context: Context): Boolean =
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) > 0f

    /** [SHORT_MILLIS] eased, or no animation at all when motion is off. */
    fun <T> spec(on: Boolean, millis: Int = SHORT_MILLIS): FiniteAnimationSpec<T> = if (on) tween(millis, easing = FastOutSlowInEasing) else snap()
}

/** Whether to animate, read once per screen from the system setting. */
@Composable
fun rememberMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { Motion.enabled(context) }
}
