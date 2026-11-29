package dev.privateassistant.app.testing

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.App
import dev.privateassistant.app.AppGraph
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelSpec
import org.robolectric.Shadows

/** What a set-up tablet has granted: the microphone, Bluetooth (the lights) and notifications (alarms and timers). */
val TABLET_PERMISSIONS = listOf(
    Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
)

/** The models voice needs: the wake word, voice detection and the recogniser. */
val VOICE_MODELS: List<ModelSpec> = listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)

/**
 * The test tablet as a household has it after the first-run steps, in this order: [permissions] granted, [models]
 * shown as installed (with no file), then the settings updated once, onboarding done and the lookups question
 * answered, with [settings] applied on top (a test's theme, layout, voice switch). A test that needs another order
 * (a model shown ready after voice is on) does those steps itself.
 */
fun readyTablet(
    graph: AppGraph,
    permissions: List<String> = TABLET_PERMISSIONS,
    models: List<ModelSpec> = VOICE_MODELS,
    settings: (AppSettings) -> AppSettings = { it },
) {
    Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(*permissions.toTypedArray())
    for (spec in models) graph.models.showReadyForPreview(spec)
    graph.settings.update { settings(it.copy(onboardingDone = true, lookupChoiceMade = true)) }
}
