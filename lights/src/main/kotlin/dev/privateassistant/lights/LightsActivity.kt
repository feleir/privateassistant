package dev.privateassistant.lights

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.qs.QuickTilesUpdater
import dev.privateassistant.lights.ui.LightsApp
import dev.privateassistant.lights.ui.LightsTheme

class LightsActivity : ComponentActivity() {
    private val manager: PhoneCasambiManager
        get() = (application as LightsApplication).manager

    private var hasBluetoothPermission by mutableStateOf(false)
    private var activeHold: PhoneCasambiManager.Hold? = null
    private var quickTileSlotToConfig by mutableStateOf<Int?>(null)

    private val requestPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissionAndHold()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hasBluetoothPermission = manager.hasPermission()
        handleIntent(intent)
        setContent {
            LightsTheme {
                LightsApp(
                    manager = manager,
                    hasBluetoothPermission = hasBluetoothPermission,
                    onRequestPermission = {
                        requestPermissions.launch(
                            arrayOf(
                                Manifest.permission.BLUETOOTH_SCAN,
                                Manifest.permission.BLUETOOTH_CONNECT,
                            ),
                        )
                    },
                    onOpenAppSettings = {
                        runCatching {
                            startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null),
                                ),
                            )
                        }
                    },
                    onConfigured = { refreshPermissionAndHold() },
                    quickTileSlot = quickTileSlotToConfig,
                    onClearQuickTileSlot = { quickTileSlotToConfig = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.hasExtra(QuickTilesUpdater.EXTRA_CONFIG_QS_SLOT)) {
            val slot = intent.getIntExtra(QuickTilesUpdater.EXTRA_CONFIG_QS_SLOT, -1)
            if (slot in 0 until PhoneCasambiManager.QUICK_TILE_SLOTS) {
                quickTileSlotToConfig = slot
                return
            }
        }
        if (intent.action == TileService.ACTION_QS_TILE_PREFERENCES) {
            val component: ComponentName? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME)
            }
            QuickTilesUpdater.slotIndexForComponent(component)?.let { slot ->
                quickTileSlotToConfig = slot
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshPermissionAndHold()
    }

    override fun onStop() {
        activeHold?.release()
        activeHold = null
        manager.stopScan()
        super.onStop()
    }

    private fun refreshPermissionAndHold() {
        val granted = manager.hasPermission()
        hasBluetoothPermission = granted
        if (granted) {
            if (manager.snapshot.value.isConfigured && activeHold == null) {
                activeHold = manager.acquireHold()
            } else if (!manager.snapshot.value.isConfigured) {
                manager.startScan()
            }
        }
    }
}
