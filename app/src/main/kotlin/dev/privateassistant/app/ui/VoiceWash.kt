package dev.privateassistant.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Direction B, "Full screen": the whole screen becomes the assistant, a calm field in the state's colour with a
 * large orb that changes shape with the voice. The strongest signal from across the room, and the plainest:
 * one colour, one shape, one line of words.
 *
 * - Wake: the field arrives in the first frame and a ring leaves the orb (700 ms).
 * - Listening: the orb's outline ripples and the orb swells with the voice level; rings echo it.
 * - Heard / working: a still orb with an arc circling it.
 * - Getting ready: the arc becomes a progress ring that fills, with the seconds.
 * - Done: the field takes the result's colour (warm for a light on), the orb becomes the room's mark, pops
 *   once and sends out one ring.
 * - Answer: the orb shrinks to the top so the words can be as large as possible.
 * - Mishear / problem: a neutral field, a small grey orb, no movement.
 */
@Composable
fun WashFeedback(v: VoiceView, actions: VoiceActions) {
    val motion = actions.motion
    val night = voiceAtNight
    val level = rememberVoiceLevel(v.level, motion)
    val wake = rememberWake(v.stage == VoiceStage.LISTENING, motion)
    val peak = rememberPeak(v.reply, v.stage == VoiceStage.DONE, motion)
    val (progress, seconds) = rememberPreparing(v.stage == VoiceStage.PREPARING, motion)
    val spec = if (motion) tween<Color>(Motion.SHORT_MILLIS * 2) else snap()
    val field by animateColorAsState(voiceWash(v), spec, label = "wash")
    val accent by animateColorAsState(voiceAccent(v), spec, label = "orb")
    val slot by animateDpAsState(
        when (v.stage) { VoiceStage.ANSWER -> 150.dp; VoiceStage.MISSED, VoiceStage.PROBLEM -> 220.dp; else -> 340.dp },
        if (motion) tween(Motion.SHORT_MILLIS * 2) else snap(), label = "orb slot",
    )
    val (phase, turn) = if (motion) {
        val t = rememberInfiniteTransition(label = "orb")
        val wave by t.animateFloat(0f, 1f, infiniteRepeatable(tween(3_000, easing = LinearEasing)), label = "wave")
        val spin by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "spin")
        wave to spin
    } else 0f to 0.1f

    Box(Modifier.fillMaxSize().background(field)) {
        Column(
            Modifier.fillMaxSize().padding(start = 120.dp, end = 120.dp, top = 40.dp, bottom = 160.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        ) {
            Box(Modifier.fillMaxWidth().height(slot), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val u = 1.dp.toPx()
                    val glow = if (night) 0.45f else 1f
                    val c = Offset(size.width / 2, size.height / 2)
                    val base = when (v.stage) {
                        VoiceStage.ANSWER -> 44f
                        VoiceStage.MISSED, VoiceStage.PROBLEM -> 64f
                        VoiceStage.DONE -> 110f
                        else -> 96f
                    } * u
                    val listening = v.stage == VoiceStage.LISTENING
                    val r = base + if (listening) level * 52f * u + 4f * u * sin(phase * 2 * PI).toFloat() else 0f
                    // A soft halo: the one gradient, because light from a source does fall off like this.
                    if (v.stage != VoiceStage.MISSED && v.stage != VoiceStage.PROBLEM) {
                        drawCircle(
                            Brush.radialGradient(listOf(accent.copy(alpha = 0.34f * glow), accent.copy(alpha = 0f)), c, r * 2.4f),
                            radius = r * 2.4f, center = c,
                        )
                    }
                    when (v.stage) {
                        VoiceStage.LISTENING -> {
                            // Echo rings follow the voice; the wake ring leaves once.
                            for (k in 1..2) drawCircle(accent, r * (1f + 0.22f * k + level * 0.18f * k), c, alpha = glow * level * 0.45f / k, style = Stroke(3f * u))
                            if (wake < 1f) drawCircle(accent, r + wake * 420f * u, c, alpha = glow * (1f - wake) * 0.8f, style = Stroke(10f * u * (1f - wake) + 2f * u))
                            orb(c, r, accent, amplitude = 0.02f + level * 0.11f, phase = phase)
                        }
                        VoiceStage.HEARD, VoiceStage.WORKING -> {
                            orb(c, r, accent, amplitude = 0.012f, phase = phase)
                            drawArc(accent, turn * 360f, 80f, false, topLeft = c - Offset(r + 32 * u, r + 32 * u), size = Size((r + 32 * u) * 2, (r + 32 * u) * 2), alpha = glow.coerceAtLeast(0.7f), style = Stroke(10f * u, cap = StrokeCap.Round))
                        }
                        VoiceStage.PREPARING -> {
                            orb(c, r * 0.92f, accent, amplitude = 0.01f, phase = phase)
                            val rr = r + 32 * u
                            drawCircle(accent, rr, c, alpha = 0.2f, style = Stroke(10f * u))
                            drawArc(accent, -90f, progress * 360f, false, topLeft = c - Offset(rr, rr), size = Size(rr * 2, rr * 2), style = Stroke(10f * u, cap = StrokeCap.Round))
                        }
                        VoiceStage.DONE -> if (motion && peak < 1f) {
                            drawCircle(accent, r + peak * 300f * u, c, alpha = (1f - peak) * 0.7f * glow, style = Stroke(8f * u))
                        }
                        // Listening for a follow-up: the small orb answers the voice, gently.
                        VoiceStage.ANSWER -> if (v.followUp) orb(c, r + level * 16f * u, accent, amplitude = 0.01f + level * 0.05f, phase = phase) else orb(c, r, accent, amplitude = 0.01f, phase = phase)
                        VoiceStage.MISSED, VoiceStage.PROBLEM -> drawCircle(accent, r, c, alpha = 0.5f)
                    }
                }
                if (v.stage == VoiceStage.DONE && v.done != null) {
                    DoneMark(v.done, actions, 220.dp, Modifier.graphicsLayer { val s = peakScale(peak); scaleX = s; scaleY = s })
                }
                if (!motion && v.stage == VoiceStage.LISTENING) SteppedLevel(level, Ink.Background)
                if (v.stage == VoiceStage.MISSED || v.stage == VoiceStage.PROBLEM) {
                    androidx.compose.material3.Icon(noticeIcon(v.stage), contentDescription = null, tint = Ink.Card, modifier = Modifier.size(72.dp))
                }
            }
            VoiceTexts(v, actions, maxHeight = when (v.stage) { VoiceStage.ANSWER -> 520.dp; VoiceStage.DONE -> 260.dp; else -> 360.dp })
            if (v.stage == VoiceStage.PREPARING) PreparingBar(progress, seconds, accent, Ink.Background.copy(alpha = 0.5f), Modifier.width(640.dp))
        }
        VoiceButtons(v, actions, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 56.dp), container = Ink.Background.copy(alpha = 0.55f))
    }
}

/** A disc whose outline ripples by [amplitude] of its radius: two slow waves going opposite ways. */
private fun DrawScope.orb(c: Offset, r: Float, color: Color, amplitude: Float, phase: Float) {
    val path = Path()
    val n = 120
    for (i in 0..n) {
        val a = 2 * PI * i / n
        val wobble = 0.6 * sin(3 * a + phase * 2 * PI) + 0.4 * sin(5 * a - phase * 2 * PI * 2)
        val rr = r * (1 + amplitude * wobble).toFloat()
        val x = c.x + rr * cos(a).toFloat()
        val y = c.y + rr * sin(a).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    val light = lerp(color, Color.White, if (voiceAtNight) 0.08f else 0.3f)
    drawPath(path, Brush.radialGradient(listOf(light, color), c - Offset(r * 0.3f, r * 0.35f), r * 1.4f))
}
