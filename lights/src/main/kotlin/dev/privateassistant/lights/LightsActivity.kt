package dev.privateassistant.lights

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.ui.LightsApp
import dev.privateassistant.lights.ui.LightsTheme

class LightsActivity : ComponentActivity() {
    private val manager: PhoneCasambiManager
        get() = (application as LightsApplication).manager

    private var hasBluetoothPermission by mutableStateOf(false)
    private var activeHold: PhoneCasambiManager.Hold? = null

    private val requestPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissionAndHold()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hasBluetoothPermission = manager.hasPermission()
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
                )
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
