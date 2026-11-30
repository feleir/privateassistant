package dev.privateassistant.lights.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import dev.privateassistant.lights.widget.WidgetItemSelector
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlsScreen(manager: PhoneCasambiManager) {
    val snapshot by manager.snapshot.collectAsStateWithLifecycle()
    val phase by manager.phase.collectAsStateWithLifecycle()
    val error by manager.error.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var showMenu by remember { mutableStateOf(false) }
    var showWidgetSheet by remember { mutableStateOf(false) }
    var showForgetDialog by remember { mutableStateOf(false) }
    val expandedGroups = remember { mutableStateMapOf<Int, Boolean>() }

    fun runAction(block: suspend () -> Unit) {
        scope.launch { runCatching { block() } }
    }

    val groupedUnitIds = remember(snapshot.groups) {
        snapshot.groups.flatMap { it.unitIds }.toSet()
    }
    val ungroupedUnits = remember(snapshot.units, groupedUnitIds) {
        snapshot.units.filter { it.id !in groupedUnitIds }
    }
    val unitsById = remember(snapshot.units) {
        snapshot.units.associateBy { it.id }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = snapshot.networkName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.app_name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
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
                                    Icon(
                                        painter = painterResource(R.drawable.ic_refresh),
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    manager.reconnect()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_widget_favourites)) },
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_widgets),
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    showWidgetSheet = true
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
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hero_bar") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConnectionStatusPill(
                        phase = phase,
                        onReconnect = { manager.reconnect() },
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = { runAction { manager.setAllOff() } },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_power),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.all_off),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            if (error != null) {
                item(key = "error") {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error.orEmpty(),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }

            if (snapshot.scenes.isNotEmpty()) {
                item(key = "scenes_header") {
                    SectionLabel(stringResource(R.string.section_scenes))
                }
                item(key = "scenes_row") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(snapshot.scenes, key = { it.id }) { scene ->
                            SceneChipCard(
                                scene = scene,
                                onClick = { runAction { manager.activateScene(scene.id) } },
                            )
                        }
                    }
                }
            }

            if (snapshot.groups.isNotEmpty()) {
                item(key = "rooms_header") {
                    SectionLabel(stringResource(R.string.section_rooms))
                }
                items(snapshot.groups, key = { "group:${it.id}" }) { group ->
                    val members = group.unitIds.mapNotNull { unitsById[it] }
                    val expanded = expandedGroups[group.id] == true
                    GroupCard(
                        group = group,
                        members = members,
                        expanded = expanded,
                        onToggleExpand = { expandedGroups[group.id] = !expanded },
                        onToggleGroup = { on -> runAction { manager.setGroupOn(group.id, on) } },
                        onGroupLevel = { level -> runAction { manager.setGroupLevel(group.id, level) } },
                        onToggleUnit = { uid, on -> runAction { manager.setUnitOn(uid, on) } },
                        onUnitLevel = { uid, level -> runAction { manager.setUnitLevel(uid, level) } },
                        onUnitColorTemp = { uid, kelvin -> runAction { manager.setUnitColorTemp(uid, kelvin) } },
                    )
                }
            }

            if (ungroupedUnits.isNotEmpty()) {
                item(key = "other_header") {
                    SectionLabel(stringResource(R.string.section_other_lights))
                }
                items(ungroupedUnits, key = { "unit:${it.id}" }) { unit ->
                    val containerColor by animateColorAsState(
                        targetValue = if (unit.isOn) LightsColors.litContainer() else MaterialTheme.colorScheme.surfaceContainerLow,
                        label = "unitCardBg",
                    )
                    val contentColor = if (unit.isOn) LightsColors.onLitContainer() else MaterialTheme.colorScheme.onSurface
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = containerColor,
                            contentColor = contentColor,
                        ),
                        border = if (unit.isOn) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        UnitControlRow(
                            unit = unit,
                            showBulbBadge = true,
                            onToggle = { on -> runAction { manager.setUnitOn(unit.id, on) } },
                            onLevel = { level -> runAction { manager.setUnitLevel(unit.id, level) } },
                            onColorTemp = { kelvin -> runAction { manager.setUnitColorTemp(unit.id, kelvin) } },
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            if (snapshot.groups.isEmpty() && snapshot.units.isEmpty() && snapshot.scenes.isEmpty()) {
                item(key = "empty") {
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

            item(key = "bottom_spacer") {
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showWidgetSheet) {
        WidgetFavouritesSheet(
            snapshot = snapshot,
            onTogglePin = { manager.togglePinned(it) },
            onReset = { manager.setPinnedIds(emptyList()) },
            onDismiss = { showWidgetSheet = false },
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
private fun SectionLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
}

@Composable
private fun ConnectionStatusPill(
    phase: ConnectionPhase,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(enabled = phase != ConnectionPhase.CONNECTING) { onReconnect() },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (phase == ConnectionPhase.CONNECTING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (phase == ConnectionPhase.ERROR) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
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

@Composable
private fun GroupCard(
    group: CachedGroup,
    members: List<CachedUnit>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleGroup: (Boolean) -> Unit,
    onGroupLevel: (Int) -> Unit,
    onToggleUnit: (Int, Boolean) -> Unit,
    onUnitLevel: (Int, Int) -> Unit,
    onUnitColorTemp: (Int, Int) -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (group.isOn) LightsColors.litContainer() else MaterialTheme.colorScheme.surfaceContainerLow,
        label = "groupCardBg",
    )
    val contentColor = if (group.isOn) LightsColors.onLitContainer() else MaterialTheme.colorScheme.onSurface
    val secondaryTextColor = if (group.isOn) {
        contentColor.copy(alpha = 0.85f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    var sliderValue by remember(group.level, group.isOn) {
        mutableFloatStateOf(if (group.isOn) group.level / 255f else 0f)
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        border = if (group.isOn) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = if (group.isOn) 2.dp else 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (group.isOn) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(
                                if (group.isOn) R.drawable.ic_lightbulb else R.drawable.ic_lightbulb_outline,
                            ),
                            contentDescription = null,
                            tint = if (group.isOn) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable(enabled = members.isNotEmpty()) { onToggleExpand() },
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val pct = (sliderValue * 100f).roundToInt()
                    val status = when {
                        !group.isOn -> stringResource(R.string.widget_state_off)
                        group.supportsDimmer -> stringResource(R.string.widget_state_percent, pct)
                        else -> stringResource(R.string.widget_state_on)
                    }
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (group.isOn) FontWeight.Bold else FontWeight.Normal,
                        color = secondaryTextColor,
                    )
                }
                if (members.isNotEmpty()) {
                    IconButton(onClick = onToggleExpand) {
                        Icon(
                            painter = painterResource(
                                if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more,
                            ),
                            contentDescription = stringResource(
                                if (expanded) R.string.cd_collapse_room else R.string.cd_expand_room,
                                group.name,
                            ),
                        )
                    }
                }
                Switch(
                    checked = group.isOn,
                    onCheckedChange = onToggleGroup,
                )
            }

            if (group.supportsDimmer) {
                Spacer(Modifier.height(4.dp))
                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onValueChangeFinished = { onGroupLevel((sliderValue * 255f).roundToInt()) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            AnimatedVisibility(visible = expanded && members.isNotEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    HorizontalDivider(color = contentColor.copy(alpha = 0.16f))
                    members.forEach { unit ->
                        UnitControlRow(
                            unit = unit,
                            showBulbBadge = false,
                            onToggle = { on -> onToggleUnit(unit.id, on) },
                            onLevel = { lvl -> onUnitLevel(unit.id, lvl) },
                            onColorTemp = { k -> onUnitColorTemp(unit.id, k) },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitControlRow(
    unit: CachedUnit,
    showBulbBadge: Boolean,
    onToggle: (Boolean) -> Unit,
    onLevel: (Int) -> Unit,
    onColorTemp: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var levelValue by remember(unit.level, unit.isOn) {
        mutableFloatStateOf(if (unit.isOn) unit.level / 255f else 0f)
    }
    val minK = unit.minColorTempK ?: 2700
    val maxK = unit.maxColorTempK ?: 6500
    val hasValidTempRange = unit.supportsColorTemp && maxK > minK
    var tempValue by remember(unit.colorTempK, minK, maxK) {
        mutableFloatStateOf((unit.colorTempK ?: ((minK + maxK) / 2)).coerceIn(minK, maxK).toFloat())
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            if (showBulbBadge) {
                Surface(
                    shape = CircleShape,
                    color = if (unit.isOn) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(
                                if (unit.isOn) R.drawable.ic_lightbulb else R.drawable.ic_lightbulb_outline,
                            ),
                            contentDescription = null,
                            tint = if (unit.isOn) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = unit.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusText = when {
                    !unit.isOn -> stringResource(R.string.widget_state_off)
                    unit.supportsDimmer -> stringResource(R.string.widget_state_percent, (levelValue * 100f).roundToInt())
                    else -> stringResource(R.string.widget_state_on)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (unit.isOn) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            Switch(checked = unit.isOn, onCheckedChange = onToggle)
        }

        if (unit.supportsDimmer) {
            Slider(
                value = levelValue,
                onValueChange = { levelValue = it },
                onValueChangeFinished = { onLevel((levelValue * 255f).roundToInt()) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (hasValidTempRange) {
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.label_warm),
                    style = MaterialTheme.typography.labelSmall,
                )
                Text(
                    text = stringResource(R.string.label_kelvin, tempValue.roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.label_cool),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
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
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (snapshot.groups.isNotEmpty()) {
                    item(key = "hdr_rooms") {
                        SectionLabel(stringResource(R.string.section_rooms))
                    }
                    items(snapshot.groups, key = { "pin_group:${it.id}" }) { group ->
                        val id = WidgetItemSelector.groupId(group.id)
                        PinRow(
                            label = group.name,
                            subtitle = stringResource(R.string.controls_group_subtitle),
                            checked = id in pinned,
                            enabled = id in pinned || pinned.size < PhoneCasambiManager.MAX_WIDGET_TILES,
                            onToggle = { onTogglePin(id) },
                        )
                    }
                }
                if (snapshot.scenes.isNotEmpty()) {
                    item(key = "hdr_scenes") {
                        SectionLabel(stringResource(R.string.section_scenes))
                    }
                    items(snapshot.scenes, key = { "pin_scene:${it.id}" }) { scene ->
                        val id = WidgetItemSelector.sceneId(scene.id)
                        PinRow(
                            label = scene.name,
                            subtitle = stringResource(R.string.controls_scene_subtitle),
                            checked = id in pinned,
                            enabled = id in pinned || pinned.size < PhoneCasambiManager.MAX_WIDGET_TILES,
                            onToggle = { onTogglePin(id) },
                        )
                    }
                }
                if (snapshot.units.isNotEmpty()) {
                    item(key = "hdr_units") {
                        SectionLabel(stringResource(R.string.widget_sheet_section_lights))
                    }
                    items(snapshot.units, key = { "pin_unit:${it.id}" }) { unit ->
                        val id = WidgetItemSelector.unitId(unit.id)
                        PinRow(
                            label = unit.name,
                            subtitle = stringResource(R.string.controls_light_subtitle),
                            checked = id in pinned,
                            enabled = id in pinned || pinned.size < PhoneCasambiManager.MAX_WIDGET_TILES,
                            onToggle = { onTogglePin(id) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                TextButton(
                    onClick = onReset,
                    enabled = pinned.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.widget_sheet_reset))
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.widget_sheet_done))
                }
            }
        }
    }
}

@Composable
private fun PinRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onToggle() }
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
