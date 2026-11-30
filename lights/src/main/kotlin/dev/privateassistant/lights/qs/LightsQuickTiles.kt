package dev.privateassistant.lights.qs

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.privateassistant.lights.LightsActivity
import dev.privateassistant.lights.LightsApplication
import dev.privateassistant.lights.R
import dev.privateassistant.lights.widget.WidgetItemKind
import dev.privateassistant.lights.widget.WidgetItemSelector
import kotlinx.coroutines.launch

/**
 * Helper to ask Android SystemUI to refresh all registered Quick Settings tiles whenever light
 * state or pinned favourites change.
 */
object QuickTilesUpdater {
    private val TILE_CLASSES = listOf(
        LightsQuickTileService::class.java,
        AllOffQuickTileService::class.java,
        QuickSlot1TileService::class.java,
        QuickSlot2TileService::class.java,
        QuickSlot3TileService::class.java,
        QuickSlot4TileService::class.java,
    )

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
        val intent = Intent(this, LightsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            401,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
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
        if (!app.manager.snapshot.value.isConfigured) return
        val tile = qsTile
        tile?.subtitle = getString(R.string.status_connecting)
        tile?.updateTile()
        app.appScope.launch {
            runCatching { app.manager.setAllOff() }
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
            tile.state = Tile.STATE_UNAVAILABLE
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
 * Base Quick Settings toggle tile bound to favourite slot [slotIndex] (0..3) from
 * [WidgetItemSelector]. Directly toggles that room/light ON or OFF (or activates that scene)
 * straight from the swipe-down shade without opening the app.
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
        if (!snap.isConfigured) return
        val item = WidgetItemSelector.select(snap, 4).getOrNull(slotIndex) ?: return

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
            tile.state = Tile.STATE_UNAVAILABLE
            tile.label = fallbackLabel
            tile.subtitle = getString(R.string.qs_tile_not_set_up)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
            tile.updateTile()
            return
        }

        val item = WidgetItemSelector.select(snap, 4).getOrNull(slotIndex)
        if (item == null) {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.label = fallbackLabel
            tile.subtitle = getString(R.string.qs_tile_unassigned)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
            tile.updateTile()
            return
        }

        tile.label = item.label
        when {
            item.kind == WidgetItemKind.SCENE -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.widget_scene_subtitle)
                tile.icon = Icon.createWithResource(this, R.drawable.ic_scene)
            }
            item.isOn -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = item.levelPercent?.let {
                    getString(R.string.widget_state_percent, it)
                } ?: getString(R.string.widget_state_on)
                tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.widget_state_off)
                tile.icon = Icon.createWithResource(this, R.drawable.ic_lightbulb_outline)
            }
        }
        tile.updateTile()
    }
}

class QuickSlot1TileService : QuickSlotTileService(0)
class QuickSlot2TileService : QuickSlotTileService(1)
class QuickSlot3TileService : QuickSlotTileService(2)
class QuickSlot4TileService : QuickSlotTileService(3)
