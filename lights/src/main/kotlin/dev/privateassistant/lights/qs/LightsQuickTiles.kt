package dev.privateassistant.lights.qs

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.privateassistant.lights.LightsActivity
import dev.privateassistant.lights.LightsApplication
import dev.privateassistant.lights.R
import dev.privateassistant.lights.widget.WidgetItemKind
import dev.privateassistant.lights.widget.WidgetItemSelector
import kotlinx.coroutines.launch

/**
 * Helper to ask Android SystemUI to refresh all registered Quick Settings tiles whenever light
 * state or tile assignments change.
 */
object QuickTilesUpdater {
    const val EXTRA_CONFIG_QS_SLOT = "dev.privateassistant.lights.CONFIG_QS_SLOT"

    private val TILE_CLASSES = listOf(
        LightsQuickTileService::class.java,
        AllOffQuickTileService::class.java,
        QuickSlot1TileService::class.java,
        QuickSlot2TileService::class.java,
        QuickSlot3TileService::class.java,
        QuickSlot4TileService::class.java,
        QuickSlot5TileService::class.java,
        QuickSlot6TileService::class.java,
        QuickSlot7TileService::class.java,
        QuickSlot8TileService::class.java,
    )

    fun slotIndexForComponent(component: ComponentName?): Int? = when (component?.className) {
        QuickSlot1TileService::class.java.name -> 0
        QuickSlot2TileService::class.java.name -> 1
        QuickSlot3TileService::class.java.name -> 2
        QuickSlot4TileService::class.java.name -> 3
        QuickSlot5TileService::class.java.name -> 4
        QuickSlot6TileService::class.java.name -> 5
        QuickSlot7TileService::class.java.name -> 6
        QuickSlot8TileService::class.java.name -> 7
        else -> null
    }

    fun requestAllUpdates(context: Context) {
        val appCtx = context.applicationContext
        for (cls in TILE_CLASSES) {
            runCatching {
                TileService.requestListeningState(appCtx, ComponentName(appCtx, cls))
            }
        }
    }
}

/**
 * Quick Settings tile ("Lights") that shows the lit count and opens [LightsActivity] on tap.
 */
class LightsQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        launchLightsActivity(this, requestCode = 401, configSlot = null)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = applicationContext as? LightsApplication
        val snap = app?.manager?.snapshot?.value
        if (snap == null || !snap.isConfigured) {
            tile.state = Tile.STATE_INACTIVE
            tile.label = getString(R.string.app_name)
            tile.subtitle = getString(R.string.qs_tile_not_set_up)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
        } else {
            val litCount = snap.units.count { it.isOn }
            tile.label = snap.networkName?.takeIf { it.isNotBlank() } ?: getString(R.string.app_name)
            if (litCount > 0) {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(R.string.qs_tile_lit_count, litCount)
                tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb)
            } else {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.qs_tile_all_off)
                tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
            }
        }
        tile.updateTile()
    }
}

/**
 * Quick Settings tile ("All lights off") for one-tap turning off all Casambi lights straight from
 * the swipe-down shade without opening the app.
 */
class AllOffQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? LightsApplication ?: return
        if (!app.manager.snapshot.value.isConfigured) {
            launchLightsActivity(this, requestCode = 402, configSlot = null)
            return
        }
        val tile = qsTile
        tile?.subtitle = getString(R.string.status_connecting)
        tile?.updateTile()
        app.appScope.launch {
            runCatching { app.manager.setAllOff() }.onFailure { e ->
                showQuickTileError(this@AllOffQuickTileService, app.manager.describeError(e))
            }
            refreshTile()
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = applicationContext as? LightsApplication
        val snap = app?.manager?.snapshot?.value
        tile.label = getString(R.string.qs_all_off_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_power)
        if (snap == null || !snap.isConfigured) {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = getString(R.string.qs_tile_not_set_up)
        } else {
            val litCount = snap.units.count { it.isOn }
            tile.state = if (litCount > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.subtitle = if (litCount > 0) {
                getString(R.string.qs_tile_lit_count, litCount)
            } else {
                getString(R.string.qs_tile_all_off)
            }
        }
        tile.updateTile()
    }
}

/**
 * Configurable Quick Settings toggle tile (slots 0..7).
 * - Before assignment: shows "Light N / Tap to choose" and tapping opens the tile picker right to this slot.
 * - After assignment: displays the room/light/scene's real name & live state, toggles directly on tap,
 *   and long-pressing opens the picker via Android's native `QS_TILE_PREFERENCES` action.
 */
abstract class QuickSlotTileService(private val slotIndex: Int) : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? LightsApplication ?: return
        val snap = app.manager.snapshot.value
        if (!snap.isConfigured) {
            launchLightsActivity(this, requestCode = 410 + slotIndex, configSlot = slotIndex)
            return
        }
        val assignedId = snap.quickTileIds[slotIndex]
        val item = assignedId?.let { WidgetItemSelector.resolveItem(snap, it) }
        if (item == null) {
            // Add-then-configure: tapping an unassigned tile opens the picker straight to this slot!
            launchLightsActivity(this, requestCode = 410 + slotIndex, configSlot = slotIndex)
            return
        }

        val tile = qsTile
        if (tile != null) {
            if (item.kind != WidgetItemKind.SCENE) {
                tile.state = if (item.isOn) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            }
            tile.subtitle = getString(R.string.status_connecting)
            tile.updateTile()
        }

        app.appScope.launch {
            runCatching {
                when (item.kind) {
                    WidgetItemKind.GROUP -> app.manager.toggleGroup(item.targetId)
                    WidgetItemKind.UNIT -> app.manager.toggleUnit(item.targetId)
                    WidgetItemKind.SCENE -> app.manager.activateScene(item.targetId)
                }
            }.onFailure { e ->
                showQuickTileError(this@QuickSlotTileService, app.manager.describeError(e))
            }
            refreshTile()
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = applicationContext as? LightsApplication
        val snap = app?.manager?.snapshot?.value
        val fallbackLabel = getString(R.string.qs_slot_label, slotIndex + 1)

        if (snap == null || !snap.isConfigured) {
            tile.state = Tile.STATE_INACTIVE
            tile.label = fallbackLabel
            tile.subtitle = getString(R.string.qs_tile_not_set_up)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
            tile.updateTile()
            return
        }

        val assignedId = snap.quickTileIds[slotIndex]
        val item = assignedId?.let { WidgetItemSelector.resolveItem(snap, it) }
        if (item == null) {
            tile.state = Tile.STATE_INACTIVE
            tile.label = fallbackLabel
            tile.subtitle = getString(R.string.qs_tile_tap_to_choose)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
            tile.updateTile()
            return
        }

        tile.label = item.label
        val iconRes = QuickTileIcons.resolveDrawable(
            overrideKey = snap.quickTileIcons[slotIndex],
            name = item.label,
            kind = item.kind,
            isOn = item.isOn,
        )
        tile.icon = Icon.createWithResource(this, iconRes)
        when {
            item.kind == WidgetItemKind.SCENE -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.widget_scene_subtitle)
            }
            item.isOn -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = item.levelPercent?.let {
                    getString(R.string.widget_state_percent, it)
                } ?: getString(R.string.widget_state_on)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.widget_state_off)
            }
        }
        tile.updateTile()
    }
}

private fun showQuickTileError(context: Context, detail: String) {
    val msg = context.getString(R.string.qs_toast_failed, detail)
    Handler(Looper.getMainLooper()).post {
        Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
    }
}

private fun launchLightsActivity(service: TileService, requestCode: Int, configSlot: Int?) {
    val intent = Intent(service, LightsActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (configSlot != null) putExtra(QuickTilesUpdater.EXTRA_CONFIG_QS_SLOT, configSlot)
    }
    val pi = PendingIntent.getActivity(
        service,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    if (Build.VERSION.SDK_INT >= 34) {
        service.startActivityAndCollapse(pi)
    } else {
        @Suppress("DEPRECATION")
        service.startActivityAndCollapse(intent)
    }
}

class QuickSlot1TileService : QuickSlotTileService(0)
class QuickSlot2TileService : QuickSlotTileService(1)
class QuickSlot3TileService : QuickSlotTileService(2)
class QuickSlot4TileService : QuickSlotTileService(3)
class QuickSlot5TileService : QuickSlotTileService(4)
class QuickSlot6TileService : QuickSlotTileService(5)
class QuickSlot7TileService : QuickSlotTileService(6)
class QuickSlot8TileService : QuickSlotTileService(7)
