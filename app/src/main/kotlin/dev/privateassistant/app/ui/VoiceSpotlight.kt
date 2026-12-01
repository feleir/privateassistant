package dev.privateassistant.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** Where the assistant bar's microphone button sits on the 1280×800 dp dashboard, as fractions of the screen. */
private const val MIC_X = 150f / 1280f
private const val MIC_Y = 748f / 800f

/** The card's size and shape, and the dimmed room round it; also drawn small by the Voice feedback choice in Settings. */
internal val SpotlightCardWidth = 1040.dp
internal val SpotlightCardHeight = 600.dp
internal val SpotlightCardShape = RoundedCornerShape(40.dp)
internal fun spotlightScrim(night: Boolean): Color = Color(0xFF05070A).copy(alpha = if (night) 0.84f else 0.78f)

/**
 * Direction C, "Spotlight": the room's screen goes dark around one large card that grows out of the microphone
 * button, so it is clear where it came from and where it will go back to. Inside: a waveform drawn from the
 * last two and a half seconds of the voice, then what was heard, then the answer.
 *
 * - Wake: the card grows from the mic button (280 ms) as the page darkens.
 * - Listening: the waveform scrolls from right to left with the voice.
 * - Heard / working: the waveform settles into a travelling ripple of dots.
 * - Getting ready: a progress bar with the seconds.
 * - Done: the card takes the result's colour at its edge, the room's mark pops once with a ring.
 * - Answer: the card grows taller to give the words room.
 * - Mishear / problem: a quiet card with Try again.
 */
@Composable
fun SpotlightFeedback(v: VoiceView, actions: VoiceActions) {
    val motion = actions.motion
    val night = voiceAtNight
    val level = rememberVoiceLevel(v.level, motion)
    val history = rememberLevelHistory(level, motion && v.stage == VoiceStage.LISTENING)
    val peak = rememberPeak(v.reply, v.stage == VoiceStage.DONE, motion)
    val (progress, seconds) = rememberPreparing(v.stage == VoiceStage.PREPARING, motion)
    val spec = if (motion) tween<Color>(Motion.SHORT_MILLIS * 2) else snap()
    val accent by animateColorAsState(voiceAccent(v), spec, label = "spotlight")
    val grow = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { if (motion) grow.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
    val wave = if (motion) {
        val t = rememberInfiniteTransition(label = "spotlight")
        val w by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1_200, easing = LinearEasing)), label = "ripple")
        w
    } else 0f

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenW = maxWidth
        val screenH = maxHeight
        // The dark is a dimmed room, not a blackout: a little of the dashboard shows through.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (grow.value * 2f).coerceAtMost(1f) }.background(spotlightScrim(night)))
        val cardW = minOf(SpotlightCardWidth, (screenW - 32.dp).coerceAtLeast(320.dp))
        val cardTall = v.stage == VoiceStage.ANSWER
        val cardH = minOf(if (cardTall) 700.dp else SpotlightCardHeight, (screenH - 32.dp).coerceAtLeast(320.dp))
        val left = (screenW - cardW) / 2
        val top = (screenH - cardH) / 2
        val shape = SpotlightCardShape
        Column(
            Modifier
                .align(Alignment.Center)
                .width(cardW)
                .then(if (motion) Modifier.animateContentSize(tween(Motion.SHORT_MILLIS * 2)) else Modifier)
                .heightIn(min = cardH)
                .graphicsLayer {
                    val g = grow.value
                    val s = 0.05f + 0.95f * g
                    scaleX = s
                    scaleY = s
                    alpha = (g * 3f).coerceAtMost(1f)
                    transformOrigin = TransformOrigin(
                        ((screenW * MIC_X - left) / cardW),
                        ((screenH * MIC_Y - top) / cardH),
                    )
                }
                .clip(shape)
                .background(Ink.Card)
                .border(if (v.stage == VoiceStage.DONE) 4.dp else 2.dp, accent.copy(alpha = if (night) 0.6f else 0.9f), shape)
                .padding(horizontal = 64.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
        ) {
            when (v.stage) {
                VoiceStage.LISTENING -> if (motion) Waveform(history, accent, Modifier.fillMaxWidth().height(180.dp)) else SteppedLevel(level, accent, height = 180.dp)
                VoiceStage.HEARD, VoiceStage.WORKING -> Ripple(wave, accent, Modifier.fillMaxWidth().height(60.dp))
                VoiceStage.PREPARING -> PreparingBar(progress, seconds, accent, Ink.Raised, Modifier.fillMaxWidth())
                VoiceStage.DONE -> v.done?.let { done ->
                    Box(contentAlignment = Alignment.Center) {
                        if (motion && peak < 1f) {
                            Canvas(Modifier.width(200.dp).height(200.dp)) {
                                drawCircle(accent, size.minDimension / 2 * (1f + peak * 0.9f), alpha = (1f - peak) * (if (night) 0.4f else 0.8f), style = androidx.compose.ui.graphics.drawscope.Stroke(8.dp.toPx()))
                            }
                        }
                        DoneMark(done, actions, 180.dp, Modifier.graphicsLayer { val s = peakScale(peak); scaleX = s; scaleY = s })
                    }
                }
                VoiceStage.MISSED, VoiceStage.PROBLEM -> androidx.compose.material3.Icon(noticeIcon(v.stage), contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(96.dp))
                else -> {}
            }
            VoiceTexts(v, actions, maxHeight = when (v.stage) { VoiceStage.ANSWER -> 470.dp; VoiceStage.DONE -> 220.dp; else -> 300.dp })
            VoiceButtons(v, actions, Modifier.padding(top = 8.dp))
        }
    }
}

/** Bars from the voice level history, mirrored about the middle line, newest on the right. */
@Composable
private fun Waveform(history: FloatArray, color: Color, modifier: Modifier) {
    Canvas(modifier) { waveform(history, color) }
}

/** The waveform's bars for one frame; also drawn small by the Voice feedback choice in Settings. */
internal fun DrawScope.waveform(history: FloatArray, color: Color) {
    val n = history.size
    val gap = size.width / n
    val bar = gap * 0.55f
    val mid = size.height / 2
    for (i in 0 until n) {
        // Older samples fade and shrink a little towards the left edge.
        val age = i / (n - 1f)
        val h = (size.height * 0.04f + size.height * 0.96f * history[i].coerceIn(0f, 1f).pow(0.8f)) * (0.55f + 0.45f * age)
        val x = gap * i + gap / 2
        drawLine(lerp(color.copy(alpha = 0.35f), color, age), Offset(x, mid - h / 2), Offset(x, mid + h / 2), strokeWidth = bar, cap = StrokeCap.Round)
    }
}

/** Dots on a travelling wave: busy, not listening. */
@Composable
private fun Ripple(phase: Float, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val n = 28
        val gap = size.width / n
        for (i in 0 until n) {
            val y = size.height / 2 + sin(2 * PI * (i / 10.0 - phase)).toFloat() * size.height * 0.3f
            drawCircle(color, radius = gap * 0.16f, center = Offset(gap * i + gap / 2, y), alpha = 0.5f + 0.5f * ((sin(2 * PI * (i / 10.0 - phase)) + 1) / 2).toFloat())
        }
    }
}
