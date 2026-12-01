package dev.privateassistant.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import dev.privateassistant.app.R
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlin.math.abs

// The small pieces every settings page and setup step is written with.

@Composable
fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary, modifier = Modifier.widthIn(max = Dim.Measure))

/** A problem in words, announced by TalkBack as it appears (WCAG 4.1.3), without moving focus. */
@Composable
fun Problem(text: String?) {
    if (!text.isNullOrBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.Alert, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** A section's title inside a page: a heading to TalkBack, so it can jump from one to the next. */
@Composable
fun SubHeading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })

@Composable
fun BigButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = Dim.Touch).focusRing(Dim.Touch / 2)) { Text(label) }
}

@Composable
fun QuietButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = Dim.Touch).focusRing(Dim.Touch / 2)) { Text(label) }
}

/** A labelled switch that is one focus stop for a screen reader and announces its state. */
@Composable
fun ToggleRow(label: String, checked: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dim.Touch).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Note(detail)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** How long a level the user set is shown while waiting for the lights to report it back. */
const val HOLD_MILLIS = 2_500L

/**
 * A brightness the user has just set, shown at once and held until the lights report it (or
 * [HOLD_MILLIS] pass), so a bar never jumps back during the Bluetooth round trip. Shared by a bar and
 * the − / + beside it, so quick steps go on from what is shown rather than resend the old level.
 */
@Stable
class HeldLevel internal constructor(private val reported: State<Float>) {
    private var held by mutableStateOf<Float?>(null)
    internal var token by mutableIntStateOf(0)
        private set

    /** What to show and to step from: the level just set, else what the lights last reported. */
    val value: Float get() = held ?: reported.value
    internal val isHeld: Boolean get() = held != null

    fun hold(level: Float) {
        held = level
        token++
    }

    /** One step of [by] from what is shown (as − and + do), held at once and passed to [send]. */
    fun step(by: Float, send: (Float) -> Unit) {
        val next = (value + by).coerceIn(MIN_LEVEL, 1f)
        hold(next)
        send(next)
    }

    internal fun release() {
        held = null
    }

    internal fun onReported(level: Float) {
        val h = held ?: return
        if (abs(h - level) < 0.02f) held = null
    }
}

@Composable
fun rememberHeldLevel(reported: Float): HeldLevel {
    val latest = rememberUpdatedState(reported)
    val held = remember { HeldLevel(latest) }
    LaunchedEffect(reported) { held.onReported(reported) }
    LaunchedEffect(held.token) {
        if (held.isHeld) {
            delay(HOLD_MILLIS)
            held.release()
        }
    }
    return held
}

/**
 * A brightness bar, drawn the same way everywhere: the level is the luminous fill on a dark inset track
 * ([Palettes.levelBar]), with a handle at the edge of the fill and a dot marking 100%.
 *
 * A stock slider jumps to wherever it is touched, which on a kitchen tablet means wet thumbs and
 * children setting lights to 3%. Here a drag moves the level by how far the finger travels, starting
 * from the current level ([levelAfterDrag]), never to where the finger happens to land, and is sent
 * when the finger lifts. A tap is acknowledged by stepping 10% towards it ([levelAfterTap]), the same
 * step as the − and + beside it, which stay the precise, tremor-friendly way to change it.
 */
@Composable
fun LevelBar(
    value: Float,
    onCommit: (Float) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = Dim.Touch,
    held: HeldLevel = rememberHeldLevel(value),
    // i18n 0.3: left literal, a number and a percent sign; the locale's own percent format is step 0.5.
    valueText: (Float) -> String = { "${(it * 100).roundToInt()}%" },
    /** False when the same value is already written beside the bar (e.g. a room's "On 80%"); it still shows while dragging. */
    showValue: Boolean = true,
) {
    val colors = Palettes.levelBar(Ink.palette)
    val track = Color(colors.track)
    val fill = Color(colors.fill)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(value) }
    var width by remember { mutableFloatStateOf(1f) }
    val shown = (if (dragging) dragValue else held.value).coerceIn(0f, 1f)
    val commit = rememberUpdatedState { level: Float ->
        held.hold(level)
        onCommit(level)
    }
    val density = LocalDensity.current
    Box(
        modifier
            .height(height)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(track)
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            // Its own node for TalkBack ("Kitchen brightness, 40%"), not folded into a room card around it.
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = valueText(shown)
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                if (enabled) setProgress { target -> commit.value(target.coerceIn(0f, 1f)); true }
            }
            .then(
                if (!enabled) Modifier else Modifier
                    // Keyed on nothing that changes with the level, so a report arriving mid-drag never cancels the drag.
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragging = true
                                dragValue = held.value.coerceIn(0f, 1f)
                            },
                            onDragEnd = {
                                dragging = false
                                commit.value(dragValue)
                            },
                            onDragCancel = { dragging = false },
                        ) { _, amount -> dragValue = levelAfterDrag(dragValue, amount, width) }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { at ->
                            val from = held.value
                            // A tap within a finger's width of the handle is a touch on the handle, not a request to move.
                            val next = levelAfterTap(from, at.x / width, deadZone = with(density) { 24.dp.toPx() } / width)
                            if (next != from) commit.value(next)
                        }
                    },
            )
            .drawBehind {
                // The dark track shows as a ring around the fill, so the bar is a dark inset pill on any
                // surface, an amber card included, and the level is always the luminous part inside it.
                val ring = 4.dp.toPx()
                val innerRadius = CornerRadius((Dim.ControlRadius - 4.dp).toPx())
                val handleWidth = (if (dragging) 10.dp else 6.dp).toPx()
                val gap = 4.dp.toPx()
                // The handle stays clear of the rounded ends, so it is whole at 0% and at 100%.
                val edgeRoom = 14.dp.toPx()
                val x = (ring + shown * (size.width - 2 * ring)).coerceIn(edgeRoom, size.width - edgeRoom)
                val fillEnd = x - handleWidth / 2 - gap
                if (fillEnd > ring) drawRoundRect(fill, topLeft = Offset(ring, ring), size = Size(fillEnd - ring, size.height - 2 * ring), cornerRadius = innerRadius)
                if (shown < 0.97f) {
                    // The stop dot: where 100% is, as on a Material slider.
                    drawCircle(fill, radius = 3.dp.toPx(), center = Offset(size.width - 12.dp.toPx(), size.height / 2))
                }
                drawRoundRect(
                    fill,
                    topLeft = Offset(x - handleWidth / 2, ring),
                    size = Size(handleWidth, size.height - ring * 2),
                    cornerRadius = CornerRadius(handleWidth / 2),
                )
            },
    ) {
        // The label never straddles the edge of the fill: it sits wholly on the fill when that is
        // the larger part, otherwise wholly on the empty track, so its contrast is always known.
        val onFill = shown >= 0.5f
        if (showValue || dragging) Text(
            valueText(shown),
            style = (if (dragging) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium).copy(fontFeatureSettings = "tnum"),
            color = Color(if (onFill) colors.onFill else colors.onTrack),
            modifier = Modifier.align(if (onFill) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(start = 14.dp, end = 26.dp),
        )
    }
}

/** The level after a sideways drag of [deltaPx] on a bar [widthPx] wide: relative to where it was, kept within 0–1. */
fun levelAfterDrag(current: Float, deltaPx: Float, widthPx: Float): Float =
    (current + deltaPx / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)

/**
 * The level after a tap at [tapFraction] of the bar's width: one 10% step towards the tap, never a jump
 * to it, and kept between [MIN_LEVEL] and 100%. A tap within [deadZone] of the current level is on the
 * handle and changes nothing.
 */
fun levelAfterTap(current: Float, tapFraction: Float, deadZone: Float = 0.03f): Float = when {
    abs(tapFraction - current) <= deadZone -> current
    tapFraction > current -> (current + 0.1f).coerceAtMost(1f)
    else -> (current - 0.1f).coerceAtLeast(MIN_LEVEL)
}

/** A square control with its meaning written under the icon, so nothing depends on recognising a glyph. */
@Composable
fun LabeledButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Ink.Text,
    container: Color = Ink.Raised,
    enabled: Boolean = true,
) {
    Column(
        modifier
            .widthIn(min = 72.dp)
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(container)
            .focusRing()
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) tint else Ink.TextSecondary, modifier = Modifier.size(28.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (enabled) Ink.Text else Ink.TextSecondary, maxLines = 1, softWrap = false)
    }
}

/** A plain round-cornered step button (− / +). */
@Composable
fun StepButton(symbol: String, description: String, onClick: () -> Unit, enabled: Boolean = true, container: Color = Ink.Raised, content: Color = Ink.Text) {
    Box(
        Modifier
            .size(Dim.Touch)
            .clip(RoundedCornerShape(Dim.ControlRadius))
            .background(container)
            .focusRing()
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(symbol, style = MaterialTheme.typography.headlineMedium, color = if (enabled) content else Ink.TextSecondary) }
}

/**
 * A side panel that slides over the right of the screen; the dashboard stays visible behind it. It slides
 * in from the right and back out when closed ([Motion]), so it is clear where it came from and went.
 */
@Composable
fun SidePanel(
    title: String,
    onClose: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    /** How wide it may grow: 600 dp for a list of controls; wider for a panel of cards (What to watch). */
    maxWidth: Dp = 600.dp,
    content: @Composable () -> Unit,
) {
    val motion = rememberMotion()
    val shown = remember { MutableTransitionState(!motion).apply { targetState = true } }
    val latestClose by rememberUpdatedState(onClose)
    val close: () -> Unit = { if (motion) shown.targetState = false else latestClose() }
    // Gone once it has slid out.
    LaunchedEffect(shown.isIdle, shown.currentState) { if (shown.isIdle && !shown.currentState && !shown.targetState) latestClose() }
    // System Back closes the panel, one level at a time, as "Done" does (docs/UX.md).
    BackHandler(onBack = close)
    // A lighter veil over a light theme: the same black would turn the page behind it muddy.
    val veil = if (Ink.palette.isLight) Color(0x59000000) else Color(0x99000000)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(shown, enter = fadeIn(Motion.spec(motion)), exit = fadeOut(Motion.spec(motion))) {
            Box(Modifier.fillMaxSize().background(veil).clickable(onClickLabel = stringResource(R.string.components_close), onClick = close))
        }
        AnimatedVisibility(
            shown,
            Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally(Motion.spec(motion)) { it } + fadeIn(Motion.spec(motion)),
            exit = slideOutHorizontally(Motion.spec(motion)) { it } + fadeOut(Motion.spec(motion)),
        ) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .background(Ink.Card)
                // Swallow taps so touching the panel itself does not close it. A pointer handler, not a disabled
                // clickable: that would merge every text in the panel, headings included, into one TalkBack node.
                .pointerInput(Unit) { detectTapGestures { } }
                // A pane to TalkBack: its title is announced as it opens, and it is read as one group.
                .semantics { paneTitle = title; isTraversalGroup = true }
                .padding(Dim.Pad),
            verticalArrangement = Arrangement.spacedBy(Dim.Gap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                leading?.invoke()
                Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f).semantics { heading() })
                OutlinedButton(onClick = close, modifier = Modifier.height(Dim.Touch)) { Text(stringResource(R.string.components_done)) }
            }
            content()
        }
        }
    }
}

/**
 * A button that asks before doing something that cannot be undone. [quiet] for a routine clear-out
 * (a download that can be fetched again): an ordinary outlined button, not red.
 */
@Composable
fun ConfirmButton(label: String, question: String, confirmLabel: String, quiet: Boolean = false, onConfirm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    if (quiet) QuietButton(label) { asking = true } else TextButton(onClick = { asking = true }) { Text(label, color = Ink.Alert) }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(question) },
            confirmButton = { Button(onClick = { asking = false; onConfirm() }) { Text(confirmLabel) } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.components_cancel)) } },
        )
    }
}

fun Context.hasPermission(permission: String): Boolean = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun Context.openBluetoothSettings() {
    runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

fun Context.openAppSettings() {
    runCatching {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * Asks for exactly the permissions one feature needs, at the moment the user
 * chooses that feature. If Android will not show the prompt again (it was
 * denied before), [PermissionRequest.blocked] becomes true so the UI can offer
 * the system settings page instead of a button that does nothing.
 */
class PermissionRequest(val granted: Boolean, val blocked: Boolean, val ask: () -> Unit)

@Composable
fun rememberPermissionRequest(vararg permissions: String, onGranted: () -> Unit = {}): PermissionRequest {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var granted by remember { mutableStateOf(permissions.all { context.hasPermission(it) }) }
    var blocked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = permissions.all { result[it] == true || context.hasPermission(it) }
        // After a refusal Android either offers to ask again (rationale) or has stopped asking for good.
        blocked = !granted && permissions.none { activity?.shouldShowRequestPermissionRationale(it) == true }
        if (granted) onGranted()
    }
    // The user may grant it in system settings and come back: notice that instead of staying "blocked".
    LifecycleResumeEffect(Unit) {
        val now = permissions.all { context.hasPermission(it) }
        if (now && !granted) {
            granted = true
            blocked = false
            onGranted()
        } else if (!now) granted = false
        onPauseOrDispose {}
    }
    return PermissionRequest(granted, blocked) { launcher.launch(arrayOf(*permissions)) }
}

/** Outline used for anything that is off: visible by shape, not by a slightly different fill. */
fun Modifier.offOutline(radius: Dp = Dim.CardRadius): Modifier = border(2.dp, Ink.Outline, RoundedCornerShape(radius))

/**
 * The one way anything is shown as chosen, in every theme: the chip is filled
 * with the text colour, its label takes the page colour, and a tick is added.
 * An unchosen chip is an outline. So "selected" never depends on a subtle fill.
 */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    height: Dp = Dim.Touch,
    /** False for a tonal chip (filled, no outline), as in Home's scene row; the tick still marks the chosen one. */
    outlined: Boolean = true,
) {
    val shape = RoundedCornerShape(Dim.ControlRadius)
    val ink = if (selected) Ink.Background else Ink.Text
    Row(
        modifier
            .heightIn(min = height)
            .clip(shape)
            .background(if (selected) Ink.Text else if (outlined) Ink.Card else Ink.Raised)
            .then(if (outlined) Modifier.border(1.dp, Ink.Outline, shape) else Modifier)
            .focusRing()
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
    }
}

/**
 * Shown at the bottom of a scrolling area while more lies below: a fade and the words "More below",
 * so clipped content is never mistaken for the end.
 */
@Composable
fun ScrollCue(state: androidx.compose.foundation.ScrollState, modifier: Modifier = Modifier, surface: Color = Ink.Background) {
    if (!state.canScrollForward) return
    Row(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(Brush.verticalGradient(listOf(surface.copy(alpha = 0f), surface, surface))),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.Bottom,
    ) {
        Icon(androidx.compose.material.icons.Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Ink.TextSecondary, modifier = Modifier.size(24.dp))
        Text(stringResource(R.string.components_more_below), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
    }
}

/** The sideways version of [ScrollCue]: a fade and an arrow at the right edge while more lies that way. */
@Composable
fun SideScrollCue(state: androidx.compose.foundation.ScrollState, modifier: Modifier = Modifier) {
    if (!state.canScrollForward) return
    Box(
        modifier
            .fillMaxHeight()
            .width(56.dp)
            .background(Brush.horizontalGradient(listOf(Ink.Background.copy(alpha = 0f), Ink.Background))),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Icon(
            androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = stringResource(R.string.components_more_scenes),
            tint = Ink.TextSecondary,
            modifier = Modifier.size(28.dp),
        )
    }
}

/**
 * The one visible focus indicator (WCAG 2.4.7), for anything reached with a keyboard or switch access:
 * a 3 dp ring in the text colour with a 2 dp ring in the page colour inside it, so it shows on any
 * surface, an amber card included. Put it before the clickable it marks. Touch never shows it.
 */
fun Modifier.focusRing(radius: Dp = Dim.ControlRadius): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val outer = Ink.Text
    val inner = Ink.Background
    onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (focused) {
                val o = 3.dp.toPx()
                val i = 2.dp.toPx()
                val r = radius.toPx()
                drawRoundRect(outer, topLeft = Offset(o / 2, o / 2), size = Size(size.width - o, size.height - o), cornerRadius = CornerRadius(r - o / 2), style = Stroke(o))
                drawRoundRect(inner, topLeft = Offset(o + i / 2, o + i / 2), size = Size(size.width - 2 * o - i, size.height - 2 * o - i), cornerRadius = CornerRadius((r - o - i / 2).coerceAtLeast(0f)), style = Stroke(i))
            }
        }
}

/**
 * [millis], or longer if the household has asked Android for more time to read and act on things
 * (Accessibility → Time to take action). Used for every message that goes away by itself and every undo.
 */
@Composable
fun recommendedTimeout(millis: Long): Long =
    LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(millis, containsIcons = true, containsText = true, containsControls = true) ?: millis

/** On a light page a white card has no edge of its own, so cards get a hairline there. */
fun Modifier.cardEdge(radius: Dp = Dim.CardRadius): Modifier =
    if (Ink.palette.isLight) border(1.dp, Ink.Hairline, RoundedCornerShape(radius)) else this
