package dev.privateassistant.lights

import android.app.Application
import android.util.Log
import dev.privateassistant.casambi.CasambiClient
import dev.privateassistant.casambi.CasambiConfig
import dev.privateassistant.lights.casambi.AndroidBleScanner
import dev.privateassistant.lights.casambi.LightsStore
import dev.privateassistant.lights.casambi.PhoneBleTransport
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import dev.privateassistant.lights.casambi.RealCasambiSession
import dev.privateassistant.lights.qs.QuickTilesUpdater
import dev.privateassistant.lights.widget.CasambiLightsWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class LightsApplication : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var store: LightsStore
        private set

    lateinit var manager: PhoneCasambiManager
        private set

    override fun onCreate() {
        super.onCreate()
        val dataDir = File(filesDir, "lights_private")
        store = LightsStore(dataDir)
        val transport = PhoneBleTransport(this)
        val client = CasambiClient(
            transport = transport,
            store = store,
            config = CasambiConfig(
                deviceName = "Lights Companion",
                logger = { /* Intentionally silent in release/logcat to avoid leaking BLE/network details. */ },
            ),
            scope = appScope,
        )
        val scanner = AndroidBleScanner(this, transport, appScope)
        manager = PhoneCasambiManager(
            session = RealCasambiSession(client),
            store = store,
            scanner = scanner,
            scope = appScope,
            errorMessages = PhoneCasambiManager.AndroidErrorMessages(this),
            onStateChanged = {
                runCatching { CasambiLightsWidget.requestUpdate(this) }
                    .onFailure { Log.w(TAG, "Widget refresh failed (${it.javaClass.simpleName})") }
                QuickTilesUpdater.requestAllUpdates(this)
            },
        )
    }

    /** Hook for instrumentation / Robolectric tests to swap the manager cleanly. */
    internal fun replaceManagerForTest(replacement: PhoneCasambiManager) {
        manager = replacement
    }

    companion object {
        private const val TAG = "LightsApp"
    }
}
