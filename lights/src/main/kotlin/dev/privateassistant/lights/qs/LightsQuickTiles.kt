package dev.privateassistant.lights.qs

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.privateassistant.lights.LightsActivity
import dev.privateassistant.lights.LightsApplication
import dev.privateassistant.lights.R
import kotlinx.coroutines.launch

/**
 * Quick Settings tile ("Lights") that appears directly in Android's swipe-down Quick Settings edit tray.
 * Shows live lit count from the cached snapshot and opens [LightsActivity] on tap.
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
