package dev.privateassistant.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Direction A, "Edge glow": the dashboard stays where it is, dimmed, and a band of light runs round the whole
 * edge of the screen, thickening with the voice. Big words in the middle say what is happening. Seen out of the
 * corner of an eye from anywhere in the kitchen, and the room a command changed is still there to see.
 *
 * - Wake: the band blooms in from the edge in the first frame and settles (700 ms).
 * - Listening: the band breathes and grows with the voice level; a brighter patch drifts round it.
 * - Heard / working: a thinner band with a bright comet running round it.
 * - Getting ready: the band fills round the screen like a progress bar, with the seconds.
 * - Done: the band turns the result's colour (amber for a light on), swells once and settles.
 * - Answer: a thin, still blue edge; the text is the thing.
 * - Mishear / problem: a thin grey edge, no movement.
 */
@Composable
fun EdgeGlowFeedback(v: VoiceView, actions: VoiceActions) {
    val motion = actions.motion
    val level = rememberVoiceLevel(v.level, motion)
    val wake = rememberWake(v.stage == VoiceStage.LISTENING, motion)
    val peak = rememberPeak(v.reply, v.stage == VoiceStage.DONE, motion)
    val (progress, seconds) = rememberPreparing(v.stage == VoiceStage.PREPARING, motion)
    val accent by animateColorAsState(voiceAccent(v), if (motion) tween(Motion.SHORT_MILLIS) else snap(), label = "edge colour")

    // The page dims at once behind the band (the band itself is there from the first frame).
    val dim = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { dim.animateTo(1f, if (motion) tween(120) else snap()) }

    val spin = if (motion) {
        val t = rememberInfiniteTransition(label = "edge")
        val slow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(5_000, easing = LinearEasing)), label = "drift")
        val fast by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1_600, easing = LinearEasing)), label = "comet")
        val breath by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2_400, easing = LinearEasing), RepeatMode.Restart), label = "breath")
        Triple(slow, fast, breath)
    } else Triple(0.12f, 0.12f, 0.25f)
    val (drift, comet, breath) = spin

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = dim.value }.edgeScrim())
        Canvas(Modifier.fillMaxSize()) { edgeBand(v.stage, v.followUp, accent, level, wake, peak, progress, drift, comet, breath, motion) }
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 160.dp).widthIn(max = 1040.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            if (v.stage == VoiceStage.DONE && v.done != null) {
                DoneMark(v.done, actions, 200.dp, Modifier.graphicsLayer { val s = peakScale(peak); scaleX = s; scaleY = s })
            }
            if (!motion && v.stage == VoiceStage.LISTENING) SteppedLevel(level, accent)
            if (v.stage == VoiceStage.MISSED || v.stage == VoiceStage.PROBLEM) {
                androidx.compose.material3.Icon(noticeIcon(v.stage), contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(96.dp))
            }
            VoiceTexts(v, actions, maxHeight = if (v.stage == VoiceStage.DONE) 300.dp else 480.dp)
            if (v.stage == VoiceStage.PREPARING) PreparingBar(progress, seconds, accent, Ink.Raised, Modifier.width(640.dp))
        }
        VoiceButtons(v, actions, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 56.dp))
    }
}

/** Dims the dashboard enough that it is a backdrop, not something to read: a little more in the middle, where the words are. */
internal fun Modifier.edgeScrim(): Modifier = drawBehind {
    val page = Ink.Background
    drawRect(page.copy(alpha = if (voiceAtNight) 0.9f else 0.88f))
    drawRect(Brush.radialGradient(listOf(page.copy(alpha = 0.85f), page.copy(alpha = 0f)), center, size.width * 0.42f))
}

/**
 * The band round the screen's edge for one frame: the drawing of [EdgeGlowFeedback], also used at small scale by
 * the Voice feedback choice in Settings ([VoiceFeedbackPicture]).
 */
internal fun DrawScope.edgeBand(
    stage: VoiceStage,
    followUp: Boolean,
    accent: Color,
    level: Float,
    wake: Float,
    peak: Float,
    progress: Float,
    drift: Float,
    comet: Float,
    breath: Float,
    motion: Boolean,
) {
    // At night the band is dimmer and thinner, never a flash: still plain to see in a dark kitchen.
    val glow = if (voiceAtNight) 0.7f else 1f
    val u = 1.dp.toPx()
    // Listening for a follow-up: the still band answers the voice a little.
    val follow = if (followUp) level * (if (voiceAtNight) 24f else 40f) else 0f
    when (stage) {
        VoiceStage.LISTENING -> {
            val breathing = 6f * sin(breath * 2 * PI).toFloat()
            val bloom = (1f - wake)
            val depth = (18f + breathing + level * 100f + bloom * 180f) * u * (if (voiceAtNight) 0.75f else 1f)
            edgeGlow(accent, depth, glow * (0.85f + 0.15f * level + 0.3f * bloom).coerceAtMost(1f), drift, sharpness = 1f)
        }
        VoiceStage.HEARD, VoiceStage.WORKING -> edgeGlow(accent, 48f * u, glow, comet, sharpness = 3f, floor = 0.3f)
        VoiceStage.PREPARING -> edgeProgress(accent, 28f * u, glow, progress)
        VoiceStage.DONE -> {
            val swell = if (motion) sin(PI * peak.toDouble()).toFloat().coerceAtLeast(0f) else 0.4f
            edgeGlow(accent, (22f + swell * (if (voiceAtNight) 40f else 110f) + follow) * u, glow, 0.12f, sharpness = 0f)
        }
        VoiceStage.ANSWER -> edgeGlow(accent, (14f + follow) * u, glow * 0.8f, 0.12f, sharpness = 0f)
        VoiceStage.MISSED, VoiceStage.PROBLEM -> edgeGlow(accent, 12f * u, glow * 0.7f, 0.12f, sharpness = 0f)
    }
}

private fun DrawScope.screenEdge(inset: Float): Path = Path().apply {
    val r = (32.dp.toPx() - inset).coerceAtLeast(0f)
    addRoundRect(RoundRect(inset, inset, size.width - inset, size.height - inset, CornerRadius(r, r)))
}

/**
 * A soft band [depth] deep inside the screen edge: layered strokes that fade inwards (cheaper and steadier than
 * a blur). [sharpness] 0 is an even band; higher values gather the light into a patch centred at [turn]
 * (0–1 of a turn round the centre), which the caller moves.
 */
private fun DrawScope.edgeGlow(color: Color, depth: Float, alpha: Float, turn: Float, sharpness: Float, floor: Float = 0.55f) {
    // Enough thin layers that each differs from the next by about 3 % (no visible steps).
    val layers = 36
    val step = depth / layers
    val stops = 32
    val center = Offset(size.width / 2, size.height / 2)
    // On a pale page a whiter patch would vanish; there the patch is simply more opaque.
    val bright = if (Ink.palette.isLight) color else lerp(color, Color.White, if (voiceAtNight) 0.1f else 0.35f)
    val colors = List(stops + 1) { k ->
        val f = k / stops.toFloat()
        val c = ((cos(2 * PI * (f - turn)) + 1) / 2).toFloat()
        val i = if (sharpness == 0f) 1f else floor + (1 - floor) * c.pow(sharpness)
        lerp(color, bright, (i - floor).coerceAtLeast(0f)).copy(alpha = i)
    }
    val brush = Brush.sweepGradient(colors, center)
    for (l in 0 until layers) {
        val inset = l * step + step / 2
        val a = alpha * (1f - l / layers.toFloat()).pow(2.2f)
        drawPath(screenEdge(inset), brush, alpha = a, style = Stroke(width = step * 1.05f))
    }
}

/** The band filling clockwise from the top left, over a faint full band: progress with no numbers needed. */
private fun DrawScope.edgeProgress(color: Color, depth: Float, alpha: Float, progress: Float) {
    edgeGlow(color, depth * 0.5f, alpha * 0.35f, 0f, sharpness = 0f)
    val layers = 24
    val step = depth / layers
    val measure = PathMeasure()
    for (l in 0 until layers) {
        val inset = l * step + step / 2
        measure.setPath(screenEdge(inset), false)
        val part = Path()
        measure.getSegment(0f, measure.length * progress, part, true)
        val a = alpha * (1f - l / layers.toFloat()).pow(2f)
        drawPath(part, color, alpha = a, style = Stroke(width = step * 1.05f, cap = StrokeCap.Round))
    }
    // The leading end is brightest, so the movement is easy to see.
    measure.setPath(screenEdge(step), false)
    val tip = measure.getPosition(measure.length * progress)
    drawCircle(lerp(color, Color.White, if (voiceAtNight) 0.1f else 0.4f), radius = max(step * 2.5f, 8.dp.toPx()), center = tip, alpha = alpha)
}
