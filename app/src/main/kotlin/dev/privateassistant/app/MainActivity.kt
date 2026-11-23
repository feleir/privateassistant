package dev.privateassistant.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.voice.VoiceService

/** The home screen. Declared as a launcher so the tablet boots straight into it. */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as App).graph

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.BLUETOOTH_CONNECT] == true) graph.casambi.start()
        if (result[Manifest.permission.ACCESS_COARSE_LOCATION] == true) graph.detectLocation()
        syncVoiceService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { AppRoot(graph, onRequestPermissions = ::requestMissingPermissions, onVoiceSettingChanged = ::syncVoiceService) }
        requestMissingPermissions()
    }

    override fun onStart() {
        super.onStart()
        syncVoiceService()
    }

    fun requestMissingPermissions() {
        val wanted = buildList {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
    }

    private fun syncVoiceService() {
        val enabled = graph.settings.value.voiceEnabled && graph.voice.hasMicPermission()
        if (enabled) VoiceService.start(this) else VoiceService.stop(this)
    }
}
