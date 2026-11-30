package dev.privateassistant.lights.controls

import android.app.PendingIntent
import android.content.Intent
import android.service.controls.Control
import android.service.controls.ControlsProviderService
import android.service.controls.actions.ControlAction
import android.util.Log
import dev.privateassistant.lights.LightsActivity
import dev.privateassistant.lights.LightsApplication
import dev.privateassistant.lights.casambi.PhoneCasambiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.Flow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * Android Device Controls provider (Quick Settings & lock-screen smart home tiles).
 *
 * Acquires a BLE hold ONLY while SystemUI actively subscribes via [createPublisherFor] and
 * releases it immediately on `cancel()`, so the phone disconnects automatically after the idle
 * grace period once the user closes Device Controls.
 */
class CasambiControlsService : ControlsProviderService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val manager: PhoneCasambiManager
        get() = (applicationContext as LightsApplication).manager

    private fun openAppPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        300,
        Intent(this, LightsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun createPublisherForAllAvailable(): Flow.Publisher<Control> {
        val controls = ControlsMapper.buildStatelessControls(
            snapshot = manager.snapshot.value,
            pendingIntent = openAppPendingIntent(),
            labels = ControlLabels.from(this),
        )
        return Flow.Publisher { subscriber ->
            val cancelled = AtomicBoolean(false)
            val sent = AtomicBoolean(false)
            subscriber.onSubscribe(object : Flow.Subscription {
                override fun request(n: Long) {
                    if (n <= 0 || cancelled.get() || !sent.compareAndSet(false, true)) return
                    for (control in controls) {
                        if (cancelled.get()) return
                        subscriber.onNext(control)
                    }
                    if (!cancelled.get()) subscriber.onComplete()
                }

                override fun cancel() {
                    cancelled.set(true)
                }
            })
        }
    }

    override fun createPublisherFor(controlIds: MutableList<String>): Flow.Publisher<Control> {
        val ids = controlIds.toList()
        val pendingIntent = openAppPendingIntent()
        val labels = ControlLabels.from(this)
        val mgr = manager

        return Flow.Publisher { subscriber ->
            val started = AtomicBoolean(false)
            val cancelled = AtomicBoolean(false)
            var hold: PhoneCasambiManager.Hold? = null
            var collectorJob: Job? = null

            subscriber.onSubscribe(object : Flow.Subscription {
                override fun request(n: Long) {
                    if (n <= 0 || cancelled.get() || !started.compareAndSet(false, true)) return
                    hold = mgr.acquireHold()
                    collectorJob = serviceScope.launch {
                        try {
                            combine(mgr.snapshot, mgr.phase) { snap, phase -> snap to phase }
                                .collect { (snap, phase) ->
                                    if (cancelled.get()) return@collect
                                    for (id in ids) {
                                        if (cancelled.get()) return@collect
                                        subscriber.onNext(
                                            ControlsMapper.buildStatefulControl(
                                                controlId = id,
                                                snapshot = snap,
                                                phase = phase,
                                                pendingIntent = pendingIntent,
                                                labels = labels,
                                            ),
                                        )
                                    }
                                }
                        } finally {
                            hold?.release()
                            hold = null
                        }
                    }
                }

                override fun cancel() {
                    if (cancelled.compareAndSet(false, true)) {
                        collectorJob?.cancel()
                        collectorJob = null
                        hold?.release()
                        hold = null
                    }
                }
            })
        }
    }

    override fun performControlAction(
        controlId: String,
        action: ControlAction,
        consumer: Consumer<Int>,
    ) {
        val executor = ManagerControlExecutor(manager)
        serviceScope.launch {
            val result = try {
                if (ControlsMapper.dispatchAction(controlId, action, executor)) {
                    ControlAction.RESPONSE_OK
                } else {
                    ControlAction.RESPONSE_FAIL
                }
            } catch (e: Exception) {
                Log.w(TAG, "Control action failed (${e.javaClass.simpleName})")
                ControlAction.RESPONSE_FAIL
            }
            consumer.accept(result)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LightsControls"
    }
}
