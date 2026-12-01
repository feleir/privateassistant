package dev.privateassistant.lights.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import dev.privateassistant.lights.LightsActivity
import dev.privateassistant.lights.LightsApplication
import dev.privateassistant.lights.R
import dev.privateassistant.lights.casambi.LightsSnapshot
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Home-screen widget for one-tap Casambi rooms/groups, scenes, and All Off.
 *
 * Renders immediately from the persisted [LightsSnapshot] without waking BLE. Tapping a tile
 * executes the command through [dev.privateassistant.lights.casambi.PhoneCasambiManager] using
 * on-demand BLE connection and automatic idle disconnect.
 */
class CasambiLightsWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val snapshot = readSnapshot(context)
        for (widgetId in appWidgetIds) {
            val options = appWidgetManager.getAppWidgetOptions(widgetId)
            appWidgetManager.updateAppWidget(widgetId, buildRemoteViews(context, snapshot, options))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val snapshot = readSnapshot(context)
        appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, snapshot, newOptions))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action != ACTION_ALL_OFF && action != ACTION_TRIGGER_ITEM) return

        val app = context.applicationContext as? LightsApplication ?: return
        val pendingResult = goAsync()
        app.appScope.launch {
            try {
                val snap = app.manager.snapshot.value
                if (!snap.isConfigured) {
                    showToast(context, context.getString(R.string.widget_toast_not_configured))
                    return@launch
                }
                when (action) {
                    ACTION_ALL_OFF -> {
                        updateAllWidgets(context, previewAllOff(snap))
                        withTimeout(WIDGET_COMMAND_TIMEOUT_MS) { app.manager.setAllOff() }
                    }
                    ACTION_TRIGGER_ITEM -> {
                        val itemId = intent.getStringExtra(EXTRA_ITEM_ID) ?: return@launch
                        updateAllWidgets(context, previewToggle(snap, itemId), busyItemId = itemId.takeIf { it.startsWith("scene:") })
                        withTimeout(WIDGET_COMMAND_TIMEOUT_MS) { executeItem(app, itemId) }
                    }
                }
            } catch (e: Exception) {
                val detail = app.manager.describeError(e)
                showToast(context, context.getString(R.string.widget_toast_failed, detail))
            } finally {
                requestUpdate(context)
                pendingResult.finish()
            }
        }
    }

    private suspend fun executeItem(app: LightsApplication, itemId: String) {
        val parts = itemId.split(':')
        if (parts.size != 2) return
        val id = parts[1].toIntOrNull() ?: return
        when (parts[0]) {
            "group" -> app.manager.toggleGroup(id)
            "unit" -> app.manager.toggleUnit(id)
            "scene" -> app.manager.activateScene(id)
        }
    }

    private fun showToast(context: Context, message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun readSnapshot(context: Context): LightsSnapshot {
        val app = context.applicationContext as? LightsApplication
        return app?.manager?.snapshot?.value ?: LightsSnapshot()
    }

    companion object {
        const val ACTION_ALL_OFF = "dev.privateassistant.lights.widget.ALL_OFF"
        const val ACTION_TRIGGER_ITEM = "dev.privateassistant.lights.widget.TRIGGER_ITEM"
        const val EXTRA_ITEM_ID = "item_id"
        private const val WIDGET_COMMAND_TIMEOUT_MS = 8_500L
        private const val TWO_ROW_MIN_DP = 110
        private const val HEADER_MIN_DP = 175

        private data class TileSlot(
            val containerId: Int,
            val iconId: Int,
            val titleId: Int,
            val subtitleId: Int,
        )

        private val SLOTS = listOf(
            TileSlot(R.id.tile_0, R.id.tile_0_icon, R.id.tile_0_title, R.id.tile_0_subtitle),
            TileSlot(R.id.tile_1, R.id.tile_1_icon, R.id.tile_1_title, R.id.tile_1_subtitle),
            TileSlot(R.id.tile_2, R.id.tile_2_icon, R.id.tile_2_title, R.id.tile_2_subtitle),
            TileSlot(R.id.tile_3, R.id.tile_3_icon, R.id.tile_3_title, R.id.tile_3_subtitle),
            TileSlot(R.id.tile_4, R.id.tile_4_icon, R.id.tile_4_title, R.id.tile_4_subtitle),
            TileSlot(R.id.tile_5, R.id.tile_5_icon, R.id.tile_5_title, R.id.tile_5_subtitle),
        )

        fun requestUpdate(context: Context) {
            val app = context.applicationContext as? LightsApplication
            val snapshot = app?.manager?.snapshot?.value ?: LightsSnapshot()
            updateAllWidgets(context, snapshot)
        }

        private fun updateAllWidgets(context: Context, snapshot: LightsSnapshot, busyItemId: String? = null) {
            val appWidgetManager = AppWidgetManager.getInstance(context) ?: return
            val component = ComponentName(context, CasambiLightsWidget::class.java)
            val ids = appWidgetManager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            for (id in ids) {
                val options = appWidgetManager.getAppWidgetOptions(id)
                appWidgetManager.updateAppWidget(id, buildRemoteViews(context, snapshot, options, busyItemId))
            }
        }

        internal fun previewAllOff(snapshot: LightsSnapshot): LightsSnapshot = snapshot.copy(
            units = snapshot.units.map { it.copy(isOn = false, level = 0) },
            groups = snapshot.groups.map { it.copy(isOn = false, level = 0) },
        )

        internal fun previewToggle(snapshot: LightsSnapshot, itemId: String): LightsSnapshot {
            val parts = itemId.split(':')
            if (parts.size != 2) return snapshot
            val id = parts[1].toIntOrNull() ?: return snapshot
            return when (parts[0]) {
                "group" -> snapshot.copy(
                    groups = snapshot.groups.map { g ->
                        if (g.id == id) {
                            val nextOn = !g.isOn
                            g.copy(isOn = nextOn, level = if (nextOn) g.level.takeIf { it > 0 } ?: 255 else 0)
                        } else {
                            g
                        }
                    },
                )
                "unit" -> snapshot.copy(
                    units = snapshot.units.map { u ->
                        if (u.id == id) {
                            val nextOn = !u.isOn
                            u.copy(isOn = nextOn, level = if (nextOn) u.level.takeIf { it > 0 } ?: 255 else 0)
                        } else {
                            u
                        }
                    },
                )
                else -> snapshot
            }
        }

        /**
         * Builds the widget layout adapted to its launcher height:
         * - 1 launcher row (`minHeightDp` in 1..109): 3 tiles in a single row (no header) so tiles stay crisp and unstretched.
         * - 2 launcher rows (`minHeightDp` in 110..174): 6 tiles in 2 rows of 3 (no header).
         * - 3+ rows (or unspecified height): header with network name + All Off, plus up to 6 tiles in 2 rows.
         */
        fun buildRemoteViews(
            context: Context,
            snapshot: LightsSnapshot,
            options: Bundle? = null,
            busyItemId: String? = null,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_lights)
            val openAppIntent = PendingIntent.getActivity(
                context,
                100,
                Intent(context, LightsActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            if (!snapshot.isConfigured) {
                views.setViewVisibility(R.id.widget_empty_state, View.VISIBLE)
                views.setViewVisibility(R.id.widget_content, View.GONE)
                views.setOnClickPendingIntent(R.id.widget_empty_state, openAppIntent)
                return views
            }

            val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
            val singleRow = minHeightDp in 1 until TWO_ROW_MIN_DP
            val showHeader = minHeightDp == 0 || minHeightDp >= HEADER_MIN_DP
            val maxTiles = if (singleRow) 3 else SLOTS.size

            views.setViewVisibility(R.id.widget_empty_state, View.GONE)
            views.setViewVisibility(R.id.widget_content, View.VISIBLE)
            views.setViewVisibility(R.id.widget_header, if (showHeader) View.VISIBLE else View.GONE)
            views.setTextViewText(
                R.id.widget_title,
                snapshot.networkName?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name),
            )
            views.setOnClickPendingIntent(R.id.widget_title, openAppIntent)

            val allOffIntent = PendingIntent.getBroadcast(
                context,
                101,
                Intent(context, CasambiLightsWidget::class.java).setAction(ACTION_ALL_OFF),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_all_off, allOffIntent)

            val tiles = WidgetItemSelector.select(snapshot, maxTiles)
            views.setViewVisibility(R.id.widget_row_0, if (tiles.isNotEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_row_1, if (!singleRow && tiles.size > 3) View.VISIBLE else View.GONE)

            val primaryColor = context.getColor(R.color.widget_text_primary)
            val secondaryColor = context.getColor(R.color.widget_text_secondary)
            val litColor = context.getColor(R.color.widget_text_on_lit)
            val sceneColor = context.getColor(R.color.widget_text_on_scene)

            for (index in SLOTS.indices) {
                val slot = SLOTS[index]
                val tile = tiles.getOrNull(index)
                if (tile == null) {
                    views.setViewVisibility(slot.containerId, View.INVISIBLE)
                    continue
                }
                views.setViewVisibility(slot.containerId, View.VISIBLE)
                views.setTextViewText(slot.titleId, tile.label)

                when {
                    tile.kind == WidgetItemKind.SCENE -> {
                        views.setInt(slot.containerId, "setBackgroundResource", R.drawable.widget_tile_scene)
                        views.setImageViewResource(slot.iconId, R.drawable.ic_widget_scene)
                        views.setTextColor(slot.titleId, sceneColor)
                        views.setTextColor(slot.subtitleId, sceneColor)
                        views.setTextViewText(
                            slot.subtitleId,
                            context.getString(
                                if (tile.id == busyItemId) R.string.status_connecting else R.string.widget_scene_subtitle,
                            ),
                        )
                    }
                    tile.isOn -> {
                        views.setInt(slot.containerId, "setBackgroundResource", R.drawable.widget_tile_on)
                        views.setImageViewResource(slot.iconId, R.drawable.ic_widget_lamp_on)
                        views.setTextColor(slot.titleId, litColor)
                        views.setTextColor(slot.subtitleId, litColor)
                        val subtitle = tile.levelPercent?.let {
                            context.getString(R.string.widget_state_percent, it)
                        } ?: context.getString(R.string.widget_state_on)
                        views.setTextViewText(slot.subtitleId, subtitle)
                    }
                    else -> {
                        views.setInt(slot.containerId, "setBackgroundResource", R.drawable.widget_tile_off)
                        views.setImageViewResource(slot.iconId, R.drawable.ic_widget_lamp_off)
                        views.setTextColor(slot.titleId, primaryColor)
                        views.setTextColor(slot.subtitleId, secondaryColor)
                        views.setTextViewText(slot.subtitleId, context.getString(R.string.widget_state_off))
                    }
                }

                val clickIntent = PendingIntent.getBroadcast(
                    context,
                    200 + index,
                    Intent(context, CasambiLightsWidget::class.java)
                        .setAction(ACTION_TRIGGER_ITEM)
                        .putExtra(EXTRA_ITEM_ID, tile.id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                views.setOnClickPendingIntent(slot.containerId, clickIntent)
            }
            return views
        }
    }
}
