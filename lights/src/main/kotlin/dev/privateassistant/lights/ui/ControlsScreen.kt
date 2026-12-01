package dev.privateassistant.lights.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.privateassistant.lights.R
import dev.privateassistant.lights.casambi.CachedGroup
import dev.privateassistant.lights.casambi.CachedScene
import dev.privateassistant.lights.casambi.CachedUnit
import dev.privateassistant.lights.casambi.ConnectionPhase
import dev.privateassistant.lights.casambi.LightsSnapshot
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.qs.QuickTileIcons
import dev.privateassistant.lights.widget.WidgetItemSelector
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private sealed interface DimmerTarget {
    data class Group(val groupId: Int) : DimmerTarget
    data class Unit(val unitId: Int) : DimmerTarget
}

/**
 * Google Home–inspired Material You lighting grid:
 * - Clean 2-column grid of rounded square tiles for Rooms/Groups and individual Lights.
 * - Tap any tile to toggle ON / OFF immediately.
 * - Long-press any tile (or tap its corner dimmer icon) to open the brightness & warmth bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlsScreen(
    manager: PhoneCasambiManager,
    initialQuickTileSlot: Int? = null,
    onClearQuickTileSlot: () -> Unit = {},
) {
    val snapshot by manager.snapshot.collectAsStateWithLifecycle()
    val phase by manager.phase.collectAsStateWithLifecycle()
    val error by manager.error.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var showMenu by remember { mutableStateOf(false) }
    var showWidgetSheet by remember { mutableStateOf(false) }
    var quickTileSheetSlot by remember { mutableStateOf<Int?>(null) }
    var showSyncDialog by remember { mutableStateOf(false) }
    var showLicencesDialog by remember { mutableStateOf(false) }
    var showForgetDialog by remember { mutableStateOf(false) }
    var dimmerTarget by remember { mutableStateOf<DimmerTarget?>(null) }

    val activeQuickTileSlot = quickTileSheetSlot ?: initialQuickTileSlot

    fun runAction(block: suspend () -> Unit) {
        scope.launch { runCatching { block() } }
    }

    val unitsById = remember(snapshot.units) { snapshot.units.associateBy { it.id } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = phase != ConnectionPhase.CONNECTING) { manager.reconnect() }
                            .padding(vertical = 2.dp, horizontal = 2.dp),
                    ) {
                        Text(
                            text = snapshot.networkName?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        InlineConnectionStatus(phase = phase)
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            runAction { manager.setAllOff() }
                        },
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_power),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.all_off),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    IconButton(onClick = { showWidgetSheet = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_widgets),
                            contentDescription = stringResource(R.string.action_widget_favourites),
                        )
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_more_vert),
                                contentDescription = stringResource(R.string.cd_more_options),
                            )
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_reconnect)) },
                                leadingIcon = {
                                    Icon(painter = painterResource(R.drawable.ic_refresh), contentDescription = null)
                                },
                                onClick = {
                                    showMenu = false
                                    manager.reconnect()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_widget_favourites)) },
                                leadingIcon = {
                                    Icon(painter = painterResource(R.drawable.ic_widgets), contentDescription = null)
                                },
                                onClick = {
                                    showMenu = false
                                    showWidgetSheet = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_quick_tiles)) },
                                leadingIcon = {
                                    Icon(painter = painterResource(R.drawable.ic_lightbulb), contentDescription = null)
                                },
                                onClick = {
                                    showMenu = false
                                    quickTileSheetSlot = 0
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_sync_network)) },
                                leadingIcon = {
                                    Icon(painter = painterResource(R.drawable.ic_refresh), contentDescription = null)
                                },
                                onClick = {
                                    showMenu = false
                                    showSyncDialog = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_licences)) },
                                onClick = {
                                    showMenu = false
                                    showLicencesDialog = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_forget_network)) },
                                onClick = {
                                    showMenu = false
                                    showForgetDialog = true
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (error != null) {
                item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { manager.reconnect() },
                    ) {
                        Text(
                            text = stringResource(R.string.error_tap_retry, error.orEmpty()),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }

            if (snapshot.scenes.isNotEmpty()) {
                item(key = "scenes_header", span = { GridItemSpan(maxLineSpan) }) {
                    SectionLabel(stringResource(R.string.section_scenes))
                }
                item(key = "scenes_row", span = { GridItemSpan(maxLineSpan) }) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(snapshot.scenes, key = { it.id }) { scene ->
                            SceneChipCard(
                                scene = scene,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    runAction { manager.activateScene(scene.id) }
                                },
                            )
                        }
                    }
                }
            }

            if (snapshot.groups.isNotEmpty()) {
                item(key = "rooms_header", span = { GridItemSpan(maxLineSpan) }) {
                    SectionLabel(
                        title = stringResource(R.string.section_rooms),
                        hint = stringResource(R.string.tile_hint_press_dim),
                    )
                }
                items(snapshot.groups, key = { "group:${it.id}" }) { group ->
                    LightSquareTile(
                        name = group.name,
                        isOn = group.isOn,
                        level = group.level,
                        supportsDimmer = group.supportsDimmer,
                        canOpenSheet = group.supportsDimmer || group.unitIds.isNotEmpty(),
                        onToggle = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            runAction { manager.setGroupOn(group.id, !group.isOn) }
                        },
                        onOpenDimmer = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            dimmerTarget = DimmerTarget.Group(group.id)
                        },
                    )
                }
            }

            if (snapshot.units.isNotEmpty()) {
                item(key = "lights_header", span = { GridItemSpan(maxLineSpan) }) {
                    SectionLabel(
                        title = stringResource(R.string.section_lights),
                        hint = if (snapshot.groups.isEmpty()) stringResource(R.string.tile_hint_press_dim) else null,
                    )
                }
                items(snapshot.units, key = { "unit:${it.id}" }) { unit ->
                    LightSquareTile(
                        name = unit.name,
                        isOn = unit.isOn,
                        level = unit.level,
                        supportsDimmer = unit.supportsDimmer || unit.supportsColorTemp,
                        online = unit.online,
                        onToggle = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            runAction { manager.setUnitOn(unit.id, !unit.isOn) }
                        },
                        onOpenDimmer = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            dimmerTarget = DimmerTarget.Unit(unit.id)
                        },
                    )
                }
            }

            if (snapshot.groups.isEmpty() && snapshot.units.isEmpty() && snapshot.scenes.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.empty_lights),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            }

            item(key = "bottom_spacer", span = { GridItemSpan(maxLineSpan) }) {
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    when (val target = dimmerTarget) {
        is DimmerTarget.Group -> {
            val group = snapshot.groups.firstOrNull { it.id == target.groupId }
            if (group != null) {
                val members = group.unitIds.mapNotNull { unitsById[it] }
                GroupDimmerSheet(
                    group = group,
                    members = members,
                    onToggle = { on -> runAction { manager.setGroupOn(group.id, on) } },
                    onLevel = { lvl -> runAction { manager.setGroupLevel(group.id, lvl) } },
                    onPickUnit = { uid -> dimmerTarget = DimmerTarget.Unit(uid) },
                    onToggleUnit = { uid, on -> runAction { manager.setUnitOn(uid, on) } },
                    onDismiss = { dimmerTarget = null },
                )
            } else {
                dimmerTarget = null
            }
        }
        is DimmerTarget.Unit -> {
            val unit = unitsById[target.unitId]
            if (unit != null) {
                UnitDimmerSheet(
                    unit = unit,
                    onToggle = { on -> runAction { manager.setUnitOn(unit.id, on) } },
                    onLevel = { lvl -> runAction { manager.setUnitLevel(unit.id, lvl) } },
                    onColorTemp = { kelvin -> runAction { manager.setUnitColorTemp(unit.id, kelvin) } },
                    onDismiss = { dimmerTarget = null },
                )
            } else {
                dimmerTarget = null
            }
        }
        null -> Unit
    }

    if (showWidgetSheet) {
        WidgetFavouritesSheet(
            snapshot = snapshot,
            onTogglePin = { manager.togglePinned(it) },
            onReset = { manager.setPinnedIds(emptyList()) },
            onDismiss = { showWidgetSheet = false },
        )
    }

    if (activeQuickTileSlot != null) {
        QuickTilePickerSheet(
            snapshot = snapshot,
            selectedSlot = activeQuickTileSlot,
            onSelectSlot = { quickTileSheetSlot = it },
            onAssign = { slot, itemId -> manager.setQuickTile(slot, itemId) },
            onSelectIcon = { slot, iconKey -> manager.setQuickTileIcon(slot, iconKey) },
            onDismiss = {
                quickTileSheetSlot = null
                onClearQuickTileSlot()
            },
        )
    }

    if (showSyncDialog) {
        var password by remember { mutableStateOf("") }
        var syncError by remember { mutableStateOf<String?>(null) }
        var syncing by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!syncing) showSyncDialog = false },
            title = { Text(stringResource(R.string.sync_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.sync_dialog_body), style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; syncError = null },
                        label = { Text(stringResource(R.string.setup_password_label)) },
                        singleLine = true,
                        enabled = !syncing,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    syncError?.let { msg ->
                        Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = password.isNotBlank() && !syncing,
                    onClick = {
                        syncing = true
                        syncError = null
                        scope.launch {
                            val err = manager.resync(password)
                            syncing = false
                            if (err == null) showSyncDialog = false else syncError = err
                        }
                    },
                ) {
                    Text(stringResource(R.string.sync_dialog_action))
                }
            },
            dismissButton = {
                TextButton(enabled = !syncing, onClick = { showSyncDialog = false }) {
                    Text(stringResource(R.string.setup_cancel))
                }
            },
        )
    }

    if (showLicencesDialog) {
        val context = LocalContext.current
        val notices = remember {
            listOf("licenses/NOTICE", "licenses/casambi-NOTICE", "licenses/LICENSE")
                .mapNotNull { path ->
                    runCatching { context.assets.open(path).bufferedReader().use { it.readText().trim() } }.getOrNull()
                }
                .joinToString("\n\n---\n\n")
        }
        AlertDialog(
            onDismissRequest = { showLicencesDialog = false },
            title = { Text(stringResource(R.string.licences_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(notices, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicencesDialog = false }) {
                    Text(stringResource(R.string.licences_close))
                }
            },
        )
    }

    if (showForgetDialog) {
        AlertDialog(
            onDismissRequest = { showForgetDialog = false },
            title = { Text(stringResource(R.string.forget_confirm_title)) },
            text = { Text(stringResource(R.string.forget_confirm_body)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showForgetDialog = false
                        scope.launch { manager.forget() }
                    },
                ) {
                    Text(stringResource(R.string.forget_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showForgetDialog = false }) {
                    Text(stringResource(R.string.setup_cancel))
                }
            },
        )
    }
}

@Composable
private fun InlineConnectionStatus(phase: ConnectionPhase) {
    val label = when (phase) {
        ConnectionPhase.CONNECTED -> stringResource(R.string.status_connected)
        ConnectionPhase.CONNECTING -> stringResource(R.string.status_connecting)
        ConnectionPhase.IDLE -> stringResource(R.string.status_idle)
        ConnectionPhase.ERROR -> stringResource(R.string.status_error)
        ConnectionPhase.NOT_CONFIGURED -> ""
    }
    val dotColor = when (phase) {
        ConnectionPhase.CONNECTED -> LightsColors.ConnectedGreen
        ConnectionPhase.CONNECTING -> LightsColors.ConnectingAmber
        ConnectionPhase.ERROR -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (phase == ConnectionPhase.CONNECTING) {
            CircularProgressIndicator(
                modifier = Modifier.size(10.dp),
                strokeWidth = 1.6.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (phase == ConnectionPhase.ERROR) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionLabel(title: String, hint: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, start = 4.dp, end = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
    }
}

@Composable
private fun SceneChipCard(
    scene: CachedScene,
    onClick: () -> Unit,
) {
    val iconRes = remember(scene.name) {
        val lower = scene.name.lowercase()
        when {
            "sun" in lower || "day" in lower || "morning" in lower || "bright" in lower -> R.drawable.ic_wb_sunny
            "night" in lower || "sleep" in lower || "bed" in lower || "evening" in lower || "cozy" in lower -> R.drawable.ic_bedtime
            "movie" in lower || "cinema" in lower || "tv" in lower -> R.drawable.ic_movie
            else -> R.drawable.ic_scene
        }
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        tonalElevation = 1.dp,
        modifier = Modifier.heightIn(min = 44.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = scene.name,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Square Material You lighting tile:
 * - Tap anywhere on the square to toggle ON / OFF.
 * - Long-press anywhere (or tap the corner dimmer icon) to adjust brightness / warmth.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LightSquareTile(
    name: String,
    isOn: Boolean,
    level: Int,
    supportsDimmer: Boolean,
    canOpenSheet: Boolean = supportsDimmer,
    online: Boolean = true,
    onToggle: () -> Unit,
    onOpenDimmer: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (isOn && online) LightsColors.litContainer() else MaterialTheme.colorScheme.surfaceContainerLow,
        label = "tileBg",
    )
    val contentColor = if (isOn && online) LightsColors.onLitContainer() else MaterialTheme.colorScheme.onSurface
    val levelFraction by animateFloatAsState(
        targetValue = if (isOn && online) (level / 255f).coerceIn(0.05f, 1f) else 0f,
        label = "tileLevel",
    )
    val pct = ((level / 255f) * 100f).roundToInt().coerceIn(0, 100)
    val statusText = when {
        !online -> stringResource(R.string.status_offline)
        !isOn -> stringResource(R.string.widget_state_off)
        supportsDimmer -> stringResource(R.string.widget_state_percent, pct)
        else -> stringResource(R.string.widget_state_on)
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = containerColor,
        contentColor = contentColor,
        border = if (isOn && online) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = if (isOn && online) 2.dp else 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(78.dp)
            .clip(RoundedCornerShape(22.dp))
            .combinedClickable(
                role = Role.Button,
                onClick = onToggle,
                onLongClick = if (canOpenSheet) onOpenDimmer else null,
            ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Subtle bottom fill indicator when lit, like Google Home tiles
            if (isOn && supportsDimmer) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(levelFraction)
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isOn) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(
                                if (isOn) R.drawable.ic_lightbulb else R.drawable.ic_lightbulb_outline,
                            ),
                            contentDescription = null,
                            tint = if (isOn) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isOn) FontWeight.Bold else FontWeight.Normal,
                        color = if (isOn) contentColor.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                if (canOpenSheet) {
                    IconButton(
                        onClick = onOpenDimmer,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_tune),
                            contentDescription = stringResource(R.string.cd_adjust_brightness, name),
                            tint = contentColor.copy(alpha = 0.72f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupDimmerSheet(
    group: CachedGroup,
    members: List<CachedUnit>,
    onToggle: (Boolean) -> Unit,
    onLevel: (Int) -> Unit,
    onPickUnit: (Int) -> Unit,
    onToggleUnit: (Int, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sliderValue by remember(group.level, group.isOn) {
        mutableFloatStateOf(if (group.isOn) group.level / 255f else 0f)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            DimmerSheetHeader(
                name = group.name,
                isOn = group.isOn,
                pct = (sliderValue * 100f).roundToInt(),
                supportsDimmer = group.supportsDimmer,
                onToggle = { onToggle(!group.isOn) },
            )

            if (group.supportsDimmer) {
                Spacer(Modifier.height(20.dp))
                BrightnessSliderBlock(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onCommit = { onLevel((it * 255f).roundToInt()) },
                )
            }

            if (members.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.section_lights_in_room),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                members.forEach { unit ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onToggleUnit(unit.id, !unit.isOn) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        Icon(
                            painter = painterResource(
                                if (unit.isOn) R.drawable.ic_lightbulb else R.drawable.ic_lightbulb_outline,
                            ),
                            contentDescription = null,
                            tint = if (unit.isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = unit.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val pct = ((unit.level / 255f) * 100f).roundToInt()
                            Text(
                                text = if (unit.isOn) {
                                    if (unit.supportsDimmer) stringResource(R.string.widget_state_percent, pct)
                                    else stringResource(R.string.widget_state_on)
                                } else {
                                    stringResource(R.string.widget_state_off)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (unit.supportsDimmer || unit.supportsColorTemp) {
                            IconButton(onClick = { onPickUnit(unit.id) }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_tune),
                                    contentDescription = stringResource(R.string.cd_adjust_brightness, unit.name),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnitDimmerSheet(
    unit: CachedUnit,
    onToggle: (Boolean) -> Unit,
    onLevel: (Int) -> Unit,
    onColorTemp: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var levelValue by remember(unit.level, unit.isOn) {
        mutableFloatStateOf(if (unit.isOn) unit.level / 255f else 0f)
    }
    val minK = unit.minColorTempK ?: 2700
    val maxK = unit.maxColorTempK ?: 6500
    val hasValidTempRange = unit.supportsColorTemp && maxK > minK
    var tempValue by remember(unit.colorTempK, minK, maxK) {
        mutableFloatStateOf((unit.colorTempK ?: ((minK + maxK) / 2)).coerceIn(minK, maxK).toFloat())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            DimmerSheetHeader(
                name = unit.name,
                isOn = unit.isOn,
                pct = (levelValue * 100f).roundToInt(),
                supportsDimmer = unit.supportsDimmer,
                onToggle = { onToggle(!unit.isOn) },
            )

            if (unit.supportsDimmer) {
                Spacer(Modifier.height(20.dp))
                BrightnessSliderBlock(
                    value = levelValue,
                    onValueChange = { levelValue = it },
                    onCommit = { onLevel((it * 255f).roundToInt()) },
                )
            }

            if (hasValidTempRange) {
                Spacer(Modifier.height(22.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.label_warm),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.label_kelvin, tempValue.roundToInt()),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.label_cool),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    LightsColors.WarmKelvin,
                                    LightsColors.NeutralKelvin,
                                    LightsColors.CoolKelvin,
                                ),
                            ),
                        ),
                )
                Slider(
                    value = tempValue,
                    onValueChange = { tempValue = it },
                    valueRange = minK.toFloat()..maxK.toFloat(),
                    onValueChangeFinished = { onColorTemp(tempValue.roundToInt()) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun DimmerSheetHeader(
    name: String,
    isOn: Boolean,
    pct: Int,
    supportsDimmer: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val status = when {
                !isOn -> stringResource(R.string.widget_state_off)
                supportsDimmer -> stringResource(R.string.widget_state_percent, pct)
                else -> stringResource(R.string.widget_state_on)
            }
            Text(
                text = status,
                style = MaterialTheme.typography.titleMedium,
                color = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.width(12.dp))
        FilledTonalButton(
            onClick = onToggle,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = if (isOn) LightsColors.litContainer() else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (isOn) LightsColors.onLitContainer() else MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_power),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (isOn) stringResource(R.string.action_turn_off) else stringResource(R.string.action_turn_on),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun BrightnessSliderBlock(
    value: Float,
    onValueChange: (Float) -> Unit,
    onCommit: (Float) -> Unit,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = { onCommit(value) },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(0.25f, 0.50f, 0.75f, 1.0f).forEach { preset ->
            val pct = (preset * 100).roundToInt()
            val selected = kotlin.math.abs(value - preset) < 0.06f
            Surface(
                onClick = {
                    onValueChange(preset)
                    onCommit(preset)
                },
                shape = RoundedCornerShape(999.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetFavouritesSheet(
    snapshot: LightsSnapshot,
    onTogglePin: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val pinned = snapshot.pinnedIds.toSet()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.widget_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = stringResource(
                            R.string.widget_sheet_count,
                            pinned.size,
                            PhoneCasambiManager.MAX_WIDGET_TILES,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.widget_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (snapshot.groups.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.section_rooms),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    snapshot.groups.forEach { group ->
                        val id = WidgetItemSelector.groupId(group.id)
                        val checked = id in pinned
                        val canCheck = checked || pinned.size < PhoneCasambiManager.MAX_WIDGET_TILES
                        WidgetPinRow(
                            label = group.name,
                            checked = checked,
                            enabled = canCheck,
                            onToggle = { onTogglePin(id) },
                        )
                    }
                }

                if (snapshot.units.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.section_lights),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    snapshot.units.forEach { unit ->
                        val id = WidgetItemSelector.unitId(unit.id)
                        val checked = id in pinned
                        val canCheck = checked || pinned.size < PhoneCasambiManager.MAX_WIDGET_TILES
                        WidgetPinRow(
                            label = unit.name,
                            checked = checked,
                            enabled = canCheck,
                            onToggle = { onTogglePin(id) },
                        )
                    }
                }

                if (snapshot.scenes.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.section_scenes),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    snapshot.scenes.forEach { scene ->
                        val id = WidgetItemSelector.sceneId(scene.id)
                        val checked = id in pinned
                        val canCheck = checked || pinned.size < PhoneCasambiManager.MAX_WIDGET_TILES
                        WidgetPinRow(
                            label = scene.name,
                            checked = checked,
                            enabled = canCheck,
                            onToggle = { onTogglePin(id) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pinned.isNotEmpty()) {
                    TextButton(onClick = onReset) {
                        Text(stringResource(R.string.widget_sheet_reset))
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.widget_sheet_done))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun WidgetPinRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(horizontal = 4.dp),
    ) {
        Checkbox(
            checked = checked,
            enabled = enabled,
            onCheckedChange = { onToggle() },
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickTilePickerSheet(
    snapshot: LightsSnapshot,
    selectedSlot: Int,
    onSelectSlot: (Int) -> Unit,
    onAssign: (Int, String?) -> Unit,
    onSelectIcon: (Int, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val currentAssigned = snapshot.quickTileIds[selectedSlot]
    val resolvedAssigned = currentAssigned?.let { WidgetItemSelector.resolveItem(snapshot, it) }
    val activeIconKey = snapshot.quickTileIcons[selectedSlot]
        ?: resolvedAssigned?.let { QuickTileIcons.autoKey(it.label, it.kind) }
        ?: "bulb"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = stringResource(R.string.qs_sheet_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.qs_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            // 8 Quick Settings tile slot pills in two tidy rows of 4 (showing assigned name or "Tile N")
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (rowStart in 0 until PhoneCasambiManager.QUICK_TILE_SLOTS step 4) {
                    val rowEnd = minOf(rowStart + 4, PhoneCasambiManager.QUICK_TILE_SLOTS)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (slot in rowStart until rowEnd) {
                            val assignedName = snapshot.quickTileIds[slot]
                                ?.let { WidgetItemSelector.resolveItem(snapshot, it)?.label }
                            val isSelected = slot == selectedSlot
                            Surface(
                                onClick = { onSelectSlot(slot) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.qs_sheet_slot_chip, slot + 1),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = assignedName ?: "—",
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Icon chooser row for the selected Quick Settings tile
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(QuickTileIcons.ALL, key = { it.key }) { opt ->
                    val chosen = opt.key == activeIconKey
                    Surface(
                        onClick = { onSelectIcon(selectedSlot, opt.key) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (chosen) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (chosen) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(opt.onRes),
                                contentDescription = opt.label,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (snapshot.groups.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.section_rooms),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    snapshot.groups.forEach { group ->
                        val id = WidgetItemSelector.groupId(group.id)
                        WidgetPinRow(
                            label = group.name,
                            checked = currentAssigned == id,
                            enabled = true,
                            onToggle = { onAssign(selectedSlot, if (currentAssigned == id) null else id) },
                        )
                    }
                }

                if (snapshot.units.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.section_lights),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    snapshot.units.forEach { unit ->
                        val id = WidgetItemSelector.unitId(unit.id)
                        WidgetPinRow(
                            label = unit.name,
                            checked = currentAssigned == id,
                            enabled = true,
                            onToggle = { onAssign(selectedSlot, if (currentAssigned == id) null else id) },
                        )
                    }
                }

                if (snapshot.scenes.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.section_scenes),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    snapshot.scenes.forEach { scene ->
                        val id = WidgetItemSelector.sceneId(scene.id)
                        WidgetPinRow(
                            label = scene.name,
                            checked = currentAssigned == id,
                            enabled = true,
                            onToggle = { onAssign(selectedSlot, if (currentAssigned == id) null else id) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (currentAssigned != null) {
                    TextButton(onClick = { onAssign(selectedSlot, null) }) {
                        Text(stringResource(R.string.qs_sheet_clear))
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.widget_sheet_done))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
