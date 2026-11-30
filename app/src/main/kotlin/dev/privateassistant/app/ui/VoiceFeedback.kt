package dev.privateassistant.app.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import dev.privateassistant.app.R
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.voice.VoiceDone
import dev.privateassistant.app.voice.VoiceNotice
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import kotlinx.coroutines.delay
import kotlin.math.exp
import dev.privateassistant.core.Text

/**
 * How the screen shows a voice request, chosen in Settings → Display → Voice feedback. All four read the same
 * [VoiceView]; only the drawing differs. The assistant bar is there in every case.
 */
enum class VoiceFeedbackStyle(val key: String, @StringRes val labelRes: Int, @StringRes val descriptionRes: Int) {
    EDGE("edge", R.string.voicefeedback_edge, R.string.voicefeedback_edge_description),
    WASH("wash", R.string.voicefeedback_wash, R.string.voicefeedback_wash_description),
    SPOTLIGHT("spotlight", R.string.voicefeedback_spotlight, R.string.voicefeedback_spotlight_description),
    BAR("bar", R.string.voicefeedback_bar, R.string.voicefeedback_bar_description),
    ;

    val label: String @Composable get() = stringResource(labelRes)
    val description: String @Composable get() = stringResource(descriptionRes)

    companion object {
        // The owner's choice (25 November): the whole screen, visible from across the kitchen.
        val DEFAULT = WASH
        fun fromKey(key: String?): VoiceFeedbackStyle = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * The states a voice request goes through on screen, in order. The wake phrase being heard is the first
 * moment of [LISTENING] (drawn as a bloom, see [rememberWake]); the exit back to the dashboard is the
 * overlay leaving ([VoiceFeedbackOverlay]).
 */
enum class VoiceStage { LISTENING, HEARD, WORKING, PREPARING, DONE, ANSWER, MISSED, PROBLEM }

/** One frame of the voice feedback: everything the three directions draw from. */
data class VoiceView(
    val stage: VoiceStage,
    val heard: String = "",
    val reply: String = "",
    val notice: String? = null,
    val done: VoiceDone? = null,
    val slow: Boolean = false,
    val level: Float = 0f,
    /** The tablet is saying the reply out loud. */
    val speaking: Boolean = false,
    /** The answer has been said and the microphone is open for a follow-up ("Listening for a follow-up…"); [level] is the voice. */
    val followUp: Boolean = false,
) {
    val busy: Boolean get() = stage == VoiceStage.LISTENING || stage == VoiceStage.HEARD || stage == VoiceStage.WORKING || stage == VoiceStage.PREPARING

    /** Identifies a result, so a result that has been put away does not come back until the next request. */
    val resultKey: String get() = "$stage|$reply|$notice|$heard"
}

/** What the voice feedback shows for [s], or null when there is nothing to show (idle, or the result was cleared). */
fun voiceViewOf(s: VoiceUiState): VoiceView? = when {
    // Listening for a follow-up: the answer stays, with a quieter listening cue.
    s.isFollowUpListening ->
        VoiceView(if (s.done != null) VoiceStage.DONE else VoiceStage.ANSWER, heard = s.heard, reply = s.reply, done = s.done, level = s.level, followUp = true)
    // Listening again after a mishear (the retry) keeps the notice as a hint, not as the state.
    s.phase == VoicePhase.LISTENING -> VoiceView(VoiceStage.LISTENING, notice = s.notice?.text, level = s.level)
    s.phase == VoicePhase.THINKING && s.preparing -> VoiceView(VoiceStage.PREPARING, heard = s.heard)
    s.phase == VoicePhase.THINKING && (s.heard.isEmpty() || s.slow) -> VoiceView(VoiceStage.WORKING, heard = s.heard, slow = s.slow)
    s.phase == VoicePhase.THINKING -> VoiceView(VoiceStage.HEARD, heard = s.heard)
    s.reply.isNotEmpty() -> VoiceView(if (s.done != null) VoiceStage.DONE else VoiceStage.ANSWER, heard = s.heard, reply = s.reply, done = s.done, speaking = s.phase == VoicePhase.SPEAKING)
    s.notice != null -> VoiceView(stageOf(s.notice.kind), heard = s.heard, notice = s.notice.text)
    else -> null
}

/** "Didn't catch that", "I didn't hear anything": nothing went wrong, it just needs saying again. Anything else is a problem. */
private fun stageOf(kind: VoiceNotice.Kind): VoiceStage = when (kind) {
    VoiceNotice.Kind.MISHEAR, VoiceNotice.Kind.NO_SPEECH -> VoiceStage.MISSED
    VoiceNotice.Kind.FAILURE -> VoiceStage.PROBLEM
}

/**
 * How long a result stays full screen once the tablet has stopped talking, before the dashboard comes back
 * (the bar keeps it a while longer). A confirmation is a short peak; an answer stays until it is cleared, to be read.
 * While the microphone is open for a [followUp], everything stays; the countdown starts when the window closes.
 */
fun lingerMillis(stage: VoiceStage, spoken: Boolean = true, followUp: Boolean = false): Long? = if (followUp) null else when (stage) {
    // Heard said aloud, a confirmation needs only a moment more; a typed one is only ever read.
    VoiceStage.DONE -> if (spoken) 1_500L else 3_000L
    VoiceStage.MISSED, VoiceStage.PROBLEM -> 5_000L
    else -> null
}

/** The large words for each state: one thing to read first. The reply and the notice are the pipeline's own words. */
fun headline(context: Context, v: VoiceView): String = when (v.stage) {
    VoiceStage.LISTENING -> context.getString(R.string.voicefeedback_listening)
    VoiceStage.HEARD -> context.getString(R.string.shared_b_quoted, v.heard)
    VoiceStage.WORKING -> context.getString(if (v.slow) R.string.voicefeedback_still_working else R.string.voicefeedback_one_moment)
    VoiceStage.PREPARING -> context.getString(R.string.voicefeedback_getting_ready)
    VoiceStage.DONE, VoiceStage.ANSWER -> v.reply
    VoiceStage.MISSED, VoiceStage.PROBLEM -> firstSentence(v.notice ?: "")
}

/** What TalkBack says when the state changes. */
fun announcement(context: Context, v: VoiceView): String = when (v.stage) {
    VoiceStage.LISTENING -> context.getString(R.string.voicefeedback_announce_listening)
    VoiceStage.HEARD -> context.getString(R.string.voicefeedback_announce_heard, v.heard)
    VoiceStage.WORKING -> if (v.heard.isEmpty()) context.getString(R.string.voicefeedback_announce_working) else context.getString(R.string.voicefeedback_announce_still_working, v.heard)
    VoiceStage.PREPARING -> context.getString(R.string.voicefeedback_announce_preparing)
    VoiceStage.DONE, VoiceStage.ANSWER -> v.reply
    VoiceStage.MISSED, VoiceStage.PROBLEM -> v.notice ?: ""
}

private fun firstSentence(text: String): String {
    val end = text.indexOfAny(charArrayOf('.', '!', '?'))
    return if (end in 1 until text.length - 1) text.substring(0, end) else text.trimEnd('.')
}

private fun afterFirstSentence(text: String): String? {
    val end = text.indexOfAny(charArrayOf('.', '!', '?'))
    return if (end in 1 until text.length - 1) text.substring(end + 1).trim().takeIf { it.isNotEmpty() } else null
}

/** The smaller line under the headline: what to do next, or what was heard. */
fun subline(context: Context, v: VoiceView, wakePhrase: String): String? = when (v.stage) {
    VoiceStage.LISTENING -> v.notice?.let { context.getString(R.string.voicefeedback_say_it_again_after, firstSentence(it)) }
    VoiceStage.HEARD -> context.getString(R.string.voicefeedback_working)
    VoiceStage.WORKING -> null
    VoiceStage.PREPARING -> context.getString(R.string.voicefeedback_preparing)
    VoiceStage.DONE, VoiceStage.ANSWER -> v.heard.takeIf { it.isNotEmpty() }?.let { context.getString(R.string.voicefeedback_you_said, it) }
    VoiceStage.MISSED -> context.getString(
        R.string.voicefeedback_missed_example,
        afterFirstSentence(v.notice ?: "") ?: context.getString(R.string.voicefeedback_say_it_again),
    )
    VoiceStage.PROBLEM -> afterFirstSentence(v.notice ?: "") ?: context.getString(R.string.voicefeedback_problem, wakePhrase.replaceFirstChar { it.uppercase() })
}

// The voice feedback's type, all from TypeScale: read from across the kitchen.
/** Status words ("Listening…"): [TypeScale.BigNumber]. */
val VoiceStatusStyle = TextStyle(fontSize = TypeScale.BigNumber, lineHeight = 66.sp, fontWeight = FontWeight.Medium)
/** What was heard, and long answers: [TypeScale.Heading]. */
val VoiceTranscriptStyle = TextStyle(fontSize = TypeScale.Heading, lineHeight = 52.sp, fontWeight = FontWeight.Normal)
/** A short confirmation ("Kitchen off."): the clock's size, the one peak. */
val VoicePeakStyle = TextStyle(fontSize = TypeScale.Clock, lineHeight = 124.sp, fontWeight = FontWeight.Normal)
/** Hints and buttons. */
val VoiceHintStyle = TextStyle(fontSize = TypeScale.State, lineHeight = 32.sp, fontWeight = FontWeight.Normal)

/** True on the late-evening palette: every glow is halved and nothing flashes. */
val voiceAtNight: Boolean get() = Ink.palette.night

/** The colour of the state: blue is the assistant, amber a light that came on, green a timer, grey a mishear. */
fun voiceAccent(v: VoiceView): Color = when (v.stage) {
    VoiceStage.DONE -> doneAccent(v.done)
    VoiceStage.MISSED, VoiceStage.PROBLEM -> Ink.TextSecondary
    else -> Ink.Assistant
}

fun doneAccent(d: VoiceDone?): Color = when {
    d == null -> Ink.Assistant
    // Off is the assistant's own blue: a dark or grey "peak" would read as a failure.
    d.kind == VoiceDone.Kind.LIGHTS || d.kind == VoiceDone.Kind.SCENE -> if (d.on == false) Ink.Assistant else if (voiceAtNight) Color(Palettes.NIGHT_LIT_EDGE) else Ink.LightOn
    d.kind == VoiceDone.Kind.TIMER && d.on != false -> Ink.Timer
    else -> Ink.Assistant
}

/** A full-screen field in the state's colour, dark enough (or, on Paper, light enough) for [Ink.Text] on it. */
fun voiceWash(v: VoiceView): Color {
    val bg = Ink.Background
    return when (v.stage) {
        VoiceStage.DONE -> when {
            v.done?.on == false -> Ink.Card
            else -> lerp(bg, doneAccent(v.done), if (voiceAtNight) 0.16f else if (Ink.palette.isLight) 0.34f else 0.3f)
        }
        VoiceStage.MISSED, VoiceStage.PROBLEM -> Ink.Card
        VoiceStage.ANSWER -> lerp(bg, Ink.ListeningFill, 0.6f)
        else -> Ink.ListeningFill
    }
}

/** An ear for "say it again", a warning outline for a fault: neither is red. */
fun noticeIcon(stage: VoiceStage): ImageVector = if (stage == VoiceStage.MISSED) Icons.Default.Hearing else Icons.Outlined.ErrorOutline

/** The room a light command named, when it is one of the home's rooms. */
fun doneIcon(d: VoiceDone, rooms: List<String>, chosen: Map<String, String>): ImageVector = when (d.kind) {
    VoiceDone.Kind.LIGHTS -> rooms.firstOrNull { d.target != null && Text.fold(it) == Text.fold(d.target) }?.let { RoomIcons.forRoom(it, chosen).image }
        ?: if (d.on == false) Icons.Outlined.Lightbulb else Icons.Default.Lightbulb
    VoiceDone.Kind.SCENE -> SceneIcons.forScene(d.target ?: "")
    VoiceDone.Kind.TIMER -> Icons.Default.Timer
    VoiceDone.Kind.ALARM -> Icons.Default.Alarm
    VoiceDone.Kind.REMINDER -> Icons.Default.NotificationsActive
    VoiceDone.Kind.LIST -> Icons.Default.Checklist
    VoiceDone.Kind.TV -> Icons.Default.Tv
    VoiceDone.Kind.ROUTINE -> Icons.Default.AutoAwesome
}

/** What the buttons and a tap on the screen do. */
@Stable
class VoiceActions(
    val stop: () -> Unit,
    /** While the tablet talks: stop it and listen at once for a new request ("Stop and listen"). */
    val interrupt: () -> Unit = stop,
    /** Settings → Voice → Speech → "Let me interrupt it": a tap while it talks interrupts it rather than only stopping it. */
    val interrupts: Boolean = false,
    val close: () -> Unit,
    val tryAgain: () -> Unit,
    /** Shows the next page of a long answer; false when it is already on the last. */
    val pages: AnswerPages,
    val rooms: List<String>,
    val roomIcons: Map<String, String>,
    val wakePhrase: String,
    val motion: Boolean,
)

/** The page a long answer is on; the pager reports how many there are. */
@Stable
class AnswerPages {
    var page by mutableIntStateOf(0)
    var count by mutableIntStateOf(1)
    fun next(): Boolean = if (page < count - 1) { page++; true } else false
}

/**
 * The voice feedback over the whole app, in the style chosen in Settings. Drawn under a ringing alarm (which
 * covers everything and keeps its Stop), and over the lock screen like the dashboard it covers. It appears in
 * the first frame after the wake phrase (no fade in: the acknowledgement must be instant) and leaves with a
 * short fade to the dashboard.
 */
@Composable
fun VoiceFeedbackOverlay(graph: AppGraph, modifier: Modifier = Modifier) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val voice by graph.voice.state.collectAsStateWithLifecycle()
    val watchSession by graph.watchVoice.session.collectAsStateWithLifecycle()
    val ringing by graph.timeAndLists.agenda.ringing.collectAsStateWithLifecycle()
    val devices by graph.home.devices.collectAsStateWithLifecycle()
    val style = VoiceFeedbackStyle.fromKey(settings.voiceFeedback)
    if (style == VoiceFeedbackStyle.BAR) return
    val motion = rememberMotion()
    val view = voiceViewOf(voice)

    // A confirmation or a mishear gives the screen back to the dashboard soon after the tablet stops talking.
    var putAway by remember { mutableStateOf<String?>(null) }
    var spoke by remember { mutableStateOf(false) }
    val talking = voice.phase == VoicePhase.SPEAKING
    LaunchedEffect(view?.busy) { if (view?.busy == true) { putAway = null; spoke = false } }
    LaunchedEffect(talking) { if (talking) spoke = true }
    val linger = view?.let { lingerMillis(it.stage, spoke, it.followUp) }
    val lingerFor = recommendedTimeout(linger ?: 0L)
    LaunchedEffect(view?.resultKey, talking, linger) {
        if (view != null && !view.busy && !talking && linger != null) {
            delay(lingerFor)
            putAway = view.resultKey
        }
    }
    val shown = view?.takeIf { it.resultKey != putAway && ringing.isEmpty() && watchSession == null }
    // What was last shown, drawn while the overlay fades out.
    val last = remember { mutableStateOf(shown) }
    SideEffect { if (shown != null) last.value = shown }
    val pages = remember { AnswerPages() }
    LaunchedEffect(shown?.reply) { pages.page = 0; pages.count = 1 }

    val actions = remember(devices, settings, motion) { VoiceActions(
        stop = { graph.voice.cancel(); graph.voice.dismiss() },
        interrupt = { graph.voice.interrupt() },
        interrupts = settings.interruptEnabled,
        close = {
            putAway = view?.resultKey
            graph.voice.cancel()
            graph.voice.dismiss()
        },
        tryAgain = { graph.voice.listenNow() },
        pages = pages,
        rooms = devices.mapNotNull { it.room }.distinct(),
        roomIcons = settings.home.roomIcons,
        wakePhrase = settings.wakePhrase,
        motion = motion,
    ) }
    AnimatedVisibility(
        visible = shown != null,
        modifier = modifier,
        enter = EnterTransition.None,
        exit = if (motion) fadeOut(tween(Motion.EXIT_MILLIS, easing = FastOutSlowInEasing)) else ExitTransition.None,
    ) {
        val v = shown ?: last.value ?: return@AnimatedVisibility
        val current by rememberUpdatedState(v)
        val pane = stringResource(R.string.voicefeedback_pane)
        Box(
            Modifier
                .fillMaxSize()
                .semantics { paneTitle = pane }
                // A tap anywhere stops the assistant (and, while it talks with "Let me interrupt it" on, listens at once),
                // turns a long answer's page or puts the result away. It also keeps a tap meant for the assistant from
                // reaching a light switch underneath.
                .pointerInput(Unit) {
                    detectTapGestures {
                        when {
                            current.speaking && actions.interrupts -> actions.interrupt()
                            current.busy -> actions.stop()
                            current.stage == VoiceStage.ANSWER && pages.next() -> {}
                            else -> actions.close()
                        }
                    }
                },
        ) {
            when (style) {
                VoiceFeedbackStyle.EDGE -> EdgeGlowFeedback(v, actions)
                VoiceFeedbackStyle.WASH -> WashFeedback(v, actions)
                VoiceFeedbackStyle.SPOTLIGHT -> SpotlightFeedback(v, actions)
                VoiceFeedbackStyle.BAR -> {}
            }
        }
    }
}

// ---------- Shared motion ----------

/** The voice level, eased so a 10 Hz meter moves smoothly; in steps of a fifth and without easing when motion is off. */
@Composable
fun rememberVoiceLevel(level: Float, motion: Boolean): Float {
    if (!motion) return (level.coerceIn(0f, 1f) * 5f).toInt() / 5f
    val eased by animateFloatAsState(level.coerceIn(0f, 1f), spring(dampingRatio = 0.75f, stiffness = 260f), label = "voice level")
    return eased
}

/**
 * The wake phrase was heard: 0 → 1 over 700 ms from the first frame of listening (a bloom), then 1.
 * With motion off it is 1 at once; the overlay appearing is the acknowledgement.
 */
@Composable
fun rememberWake(listening: Boolean, motion: Boolean): Float {
    val a = remember { Animatable(if (listening && motion) 0f else 1f) }
    LaunchedEffect(listening, motion) {
        if (listening && motion) {
            a.snapTo(0f)
            a.animateTo(1f, tween(Motion.WAKE_MILLIS, easing = LinearOutSlowInEasing))
        } else a.snapTo(1f)
    }
    return a.value
}

/** The done peak: 0 → 1 once over [Motion.PEAK_MILLIS] when a confirmation appears; 1 at once without motion. */
@Composable
fun rememberPeak(key: Any?, active: Boolean, motion: Boolean): Float {
    val a = remember { Animatable(if (active && motion) 0f else 1f) }
    LaunchedEffect(key, active, motion) {
        if (active && motion) {
            a.snapTo(0f)
            a.animateTo(1f, tween(Motion.PEAK_MILLIS, easing = LinearOutSlowInEasing))
        } else a.snapTo(1f)
    }
    return a.value
}

/** A pop for the peak: up 10 % and back over the first part of [peak]. */
fun peakScale(peak: Float): Float {
    val p = (peak / 0.45f).coerceIn(0f, 1f)
    return 0.86f + 0.14f * p + 0.1f * kotlin.math.sin(p * Math.PI).toFloat()
}

/**
 * While the model loads: an estimate that always moves (fast at first, slowing, never quite full) and the
 * seconds so far, so a 7 s or a 40 s load never looks stuck. Without motion the estimate moves once a second.
 */
@Composable
fun rememberPreparing(active: Boolean, motion: Boolean): Pair<Float, Int> {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(active) {
        elapsed = 0L
        if (!active) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (true) {
            if (motion) withFrameMillis { elapsed = it - start } else { delay(1_000); elapsed += 1_000 }
        }
    }
    return preparingProgress(elapsed) to (elapsed / 1000).toInt()
}

/** About 60 % at 7 s and 80 % at 12 s, then a slow crawl that is still moving after two minutes (never past 99 %). */
fun preparingProgress(elapsedMillis: Long): Float {
    val t = elapsedMillis / 1000f
    return (0.9f * (1f - exp(-t / 6.5f)) + t / 1500f).coerceIn(0f, 0.99f)
}

/** A rolling record of the voice level, newest last, sampled 20 times a second while [active]. */
@Composable
fun rememberLevelHistory(level: Float, active: Boolean, size: Int = 48): FloatArray {
    var tick by remember { mutableIntStateOf(0) }
    val history = remember { FloatArray(size) }
    val current = remember { mutableFloatStateOf(0f) }
    current.floatValue = level
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        history.fill(0f)
        var last = withFrameMillis { it }
        while (true) {
            withFrameMillis { now ->
                if (now - last >= 50) {
                    last = now
                    System.arraycopy(history, 1, history, 0, history.size - 1)
                    history[history.size - 1] = current.floatValue
                    tick++
                }
            }
        }
    }
    return remember(tick) { history.copyOf() }
}

// ---------- Shared pieces ----------

/**
 * The headline and the line under it, for every direction. TalkBack hears each new state once (a polite live
 * region over the merged text). Long answers are fitted: the peak size for a short confirmation, then
 * [VoiceStatusStyle], then [VoiceTranscriptStyle], then pages of [VoiceTranscriptStyle] that turn by themselves
 * at reading speed (a tap turns them sooner).
 */
@Composable
fun VoiceTexts(
    v: VoiceView,
    actions: VoiceActions,
    modifier: Modifier = Modifier,
    color: Color = Ink.Text,
    secondary: Color = Ink.TextSecondary,
    align: Alignment.Horizontal = Alignment.CenterHorizontally,
    maxHeight: Dp = 420.dp,
) {
    val textAlign = if (align == Alignment.Start) TextAlign.Start else TextAlign.Center
    val context = LocalContext.current
    val announced = announcement(context, v)
    Column(
        modifier.semantics(mergeDescendants = true) {
            liveRegion = LiveRegionMode.Polite
            contentDescription = announced
        },
        horizontalAlignment = align,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        when (v.stage) {
            VoiceStage.DONE -> FittedText(v.reply, DoneStyles, color, textAlign, maxHeight)
            VoiceStage.ANSWER -> PagedText(v.reply, actions.pages, color, textAlign, maxHeight, actions.motion)
            VoiceStage.HEARD -> FittedText(headline(context, v), HeardStyles, color, textAlign, maxHeight - 60.dp)
            else -> Text(headline(context, v), style = VoiceStatusStyle, color = color, textAlign = textAlign, maxLines = 2)
        }
        // What was heard stays readable from across the room while the assistant works on it.
        if ((v.stage == VoiceStage.WORKING || v.stage == VoiceStage.PREPARING) && v.heard.isNotEmpty()) {
            Text(stringResource(R.string.shared_b_quoted, v.heard), style = VoiceTranscriptStyle, color = color, textAlign = textAlign, maxLines = 2)
        }
        val sub = subline(context, v, actions.wakePhrase)
        if (sub != null) Text(sub, style = VoiceHintStyle, color = secondary, textAlign = textAlign, maxLines = 2, modifier = Modifier.widthIn(max = 900.dp))
        if (v.stage == VoiceStage.ANSWER && actions.pages.count > 1) {
            // While it talks with "Let me interrupt it" on, a tap interrupts it instead; the pages turn by themselves.
            val tapTurns = !(v.speaking && actions.interrupts)
            Text(
                stringResource(if (tapTurns) R.string.voicefeedback_page_tap else R.string.voicefeedback_page, actions.pages.page + 1, actions.pages.count),
                style = VoiceHintStyle, color = secondary,
            )
        }
    }
}

// Each size with the most lines it may take: the peak size only when the confirmation fits on one line.
private val DoneStyles = listOf(VoicePeakStyle to 1, VoiceStatusStyle to 2, VoiceTranscriptStyle to 3)
private val HeardStyles = listOf(VoiceStatusStyle to 2, VoiceTranscriptStyle to 3)

/** [text] at the largest of [styles] that fits [maxHeight] at this width, else the smallest, cut to fit. */
@Composable
private fun FittedText(text: String, styles: List<Pair<TextStyle, Int>>, color: Color, align: TextAlign, maxHeight: Dp) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val w = constraints.maxWidth
        val h = with(density) { maxHeight.roundToPx() }
        val style = remember(text, w, h, styles) { (styles.firstOrNull { (s, lines) -> fits(measurer, text, s, w, h, lines) } ?: styles.last()).first }
        Text(text, style = style, color = color, textAlign = align, modifier = Modifier.fillMaxWidth())
    }
}

private fun fits(measurer: TextMeasurer, text: String, style: TextStyle, width: Int, height: Int, maxLines: Int = Int.MAX_VALUE): Boolean {
    val r = measurer.measure(text, style, constraints = Constraints(maxWidth = width.coerceAtLeast(1)))
    // Never break a word across lines to make it fit.
    return r.size.height <= height && r.lineCount <= maxLines && !r.hasVisualOverflow && (0 until r.lineCount).none { line ->
        val end = r.getLineEnd(line, visibleEnd = true)
        end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
    }
}

/**
 * Splits [text] into pages that each fit [height] at [style]: whole words, ending a page at a sentence where
 * one ends past half way.
 */
fun paginate(text: String, fitsPage: (String) -> Boolean): List<String> {
    val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val pages = mutableListOf<String>()
    var i = 0
    while (i < words.size) {
        var n = 1
        while (i + n < words.size && fitsPage(words.subList(i, i + n + 1).joinToString(" "))) n++
        if (i + n < words.size) {
            val sentenceEnd = (n - 1 downTo n / 2).firstOrNull { words[i + it].last() in ".!?" }
            if (sentenceEnd != null) n = sentenceEnd + 1
        }
        pages += words.subList(i, i + n).joinToString(" ")
        i += n
    }
    return pages.ifEmpty { listOf(text) }
}

private const val ANSWER_PAGE_LINES = 6

/** Reading time for a page at the bar's pace (400 ms a word, at least 3 s). */
fun pageMillis(page: String): Long = maxOf(3_000L, page.split(Regex("\\s+")).count { it.isNotBlank() } * 400L)

@Composable
private fun PagedText(text: String, pages: AnswerPages, color: Color, align: TextAlign, maxHeight: Dp, motion: Boolean) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val w = constraints.maxWidth
        val h = with(density) { maxHeight.roundToPx() } - with(density) { 48.dp.roundToPx() }
        val fitted = remember(text, w, h) {
            // Six lines at 40 sp is as much as reads comfortably from the hob; more turns into pages.
            val one = listOf(VoiceStatusStyle to 3, VoiceTranscriptStyle to ANSWER_PAGE_LINES).firstOrNull { (s, lines) -> fits(measurer, text, s, w, h, lines) }
            if (one != null) one.first to listOf(text)
            else VoiceTranscriptStyle to paginate(text) { fits(measurer, it, VoiceTranscriptStyle, w, h, ANSWER_PAGE_LINES) }
        }
        val (style, list) = fitted
        LaunchedEffect(list.size) { pages.count = list.size }
        val page = pages.page.coerceIn(0, list.size - 1)
        LaunchedEffect(page, list) {
            delay(pageMillis(list[page]))
            pages.next()
        }
        val shown = list[page]
        if (motion) {
            androidx.compose.animation.Crossfade(shown, animationSpec = tween(Motion.SHORT_MILLIS), label = "answer page") {
                Text(it, style = style, color = color, textAlign = align, modifier = Modifier.fillMaxWidth())
            }
        } else Text(shown, style = style, color = color, textAlign = align, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * The confirmation's mark: the room's (or the tool's) icon in a disc that looks like the card it changed:
 * an amber disc for a light that came on (a dark warm one with a warm edge at night), an outline for one
 * turned off, green for a timer, blue otherwise. A small tick says "done" without words.
 */
@Composable
fun DoneMark(d: VoiceDone, actions: VoiceActions, size: Dp, modifier: Modifier = Modifier) {
    val icon = doneIcon(d, actions.rooms, actions.roomIcons)
    val light = d.kind == VoiceDone.Kind.LIGHTS || d.kind == VoiceDone.Kind.SCENE
    val (fill, ink, edge) = when {
        light && d.on == false -> Triple(Color.Transparent, Ink.Text, Ink.Outline)
        light -> if (voiceAtNight) Triple(Ink.LightOn, Ink.OnLight, Color(Palettes.NIGHT_LIT_EDGE)) else Triple(Ink.LightOn, Ink.OnLight, Color.Transparent)
        d.kind == VoiceDone.Kind.TIMER && d.on != false -> Triple(Ink.Timer, Ink.Background, Color.Transparent)
        else -> Triple(Ink.Assistant, Ink.Background, Color.Transparent)
    }
    Box(modifier.size(size)) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).background(fill).border((size.value / 40f).coerceAtLeast(3f).dp, edge, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(size * 0.5f)) }
        Box(
            Modifier.align(Alignment.BottomEnd).size(size * 0.32f).clip(CircleShape).background(Ink.Text).border(3.dp, Ink.Background, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Default.Check, contentDescription = null, tint = Ink.Background, modifier = Modifier.size(size * 0.2f)) }
    }
}

/**
 * The way out, always on screen and large: Stop while it listens, works or talks; Close (and Try again after a
 * mishear) once it has finished. The whole screen is also a Stop/Close target. While it talks with "Let me interrupt
 * it" on, "Stop and listen" comes first: it stops and listens for a new request at once, as a tap anywhere does. While the microphone is open for a
 * follow-up its cue sits beside Close, where it moves nothing the answer has laid out; Close also ends the listening.
 */
@Composable
fun VoiceButtons(v: VoiceView, actions: VoiceActions, modifier: Modifier = Modifier, container: Color = Ink.Raised, content: Color = Ink.Text) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (v.followUp) {
            FollowUpCue(v, actions, Modifier.padding(end = 16.dp))
            VoicePill(stringResource(R.string.voicefeedback_close), Icons.Default.Close, actions.close, container, content)
        } else if (v.stage == VoiceStage.MISSED || v.stage == VoiceStage.PROBLEM) {
            VoicePill(stringResource(R.string.voicefeedback_try_again), Icons.Default.Mic, actions.tryAgain, container, content)
            VoicePill(stringResource(R.string.voicefeedback_close), Icons.Default.Close, actions.close, container, content)
        } else if (v.speaking && actions.interrupts) {
            VoicePill(stringResource(R.string.voicefeedback_stop_and_listen), Icons.Default.Mic, actions.interrupt, container, content)
            VoicePill(stringResource(R.string.voicefeedback_stop), Icons.Default.Stop, actions.stop, container, content)
        } else if (v.busy || v.speaking) {
            VoicePill(stringResource(R.string.voicefeedback_stop), Icons.Default.Stop, actions.stop, container, content)
        } else {
            VoicePill(stringResource(R.string.voicefeedback_close), Icons.Default.Close, actions.close, container, content)
        }
    }
}

@Composable
private fun VoicePill(label: String, icon: ImageVector, onClick: () -> Unit, container: Color, content: Color) {
    Row(
        Modifier
            .heightIn(min = 72.dp)
            .widthIn(min = 200.dp)
            .clip(RoundedCornerShape(36.dp))
            .background(container)
            .focusRing(36.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(32.dp))
        Text(label, style = VoiceHintStyle.copy(fontWeight = FontWeight.Medium), color = content)
    }
}

/**
 * The calm cue under an answer while the microphone is open for a follow-up: a small level meter that moves with
 * the voice (in steps when motion is off) and "Listening for a follow-up…". Quieter than listening after the wake phrase, so
 * the answer stays the thing to read. TalkBack hears it once when it appears; the answer is not read again.
 */
@Composable
fun FollowUpCue(v: VoiceView, actions: VoiceActions, modifier: Modifier = Modifier, color: Color = Ink.Assistant, text: Color = Ink.TextSecondary) {
    if (!v.followUp) return
    val level = rememberVoiceLevel(v.level, actions.motion)
    val described = stringResource(R.string.voicefeedback_follow_up_described)
    Row(
        modifier.semantics(mergeDescendants = true) {
            liveRegion = LiveRegionMode.Polite
            contentDescription = described
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (i in 0 until 5) {
                val weight = listOf(0.5f, 0.8f, 1f, 0.8f, 0.5f)[i]
                Box(Modifier.size(width = 7.dp, height = (7 + 29 * (level * weight).coerceIn(0f, 1f)).dp).clip(RoundedCornerShape(4.dp)).background(color))
            }
        }
        Text(stringResource(R.string.voicefeedback_follow_up_cue), style = VoiceHintStyle, color = text, maxLines = 1)
    }
}

/** Five bars that follow the voice: the reduce-motion stand-in for every moving level display. */
@Composable
fun SteppedLevel(level: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 96.dp) {
    Row(modifier.height(height), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (i in 0 until 5) {
            val weight = listOf(0.5f, 0.8f, 1f, 0.8f, 0.5f)[i]
            val h = height * (0.16f + 0.84f * (level * weight).coerceIn(0f, 1f))
            Box(Modifier.size(width = 16.dp, height = h).clip(RoundedCornerShape(8.dp)).background(color))
        }
    }
}

/** A determinate bar with the seconds so far: the getting-ready state's proof that it is moving. */
@Composable
fun PreparingBar(progress: Float, seconds: Int, color: Color, track: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Box(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(8.dp)).background(track)) {
            Box(Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f)).height(16.dp).clip(RoundedCornerShape(8.dp)).background(color))
        }
        Text(stringResource(R.string.voicefeedback_seconds, seconds), style = VoiceHintStyle.copy(fontFeatureSettings = "tnum"), color = Ink.TextSecondary)
    }
}
