package dev.privateassistant.app.drivers

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.coroutines.resume

/** What a look at one DNS-SD service type reports (docs/TV.md, "Finding the box"). */
sealed interface MdnsEvent {
    /** [name] is announced; resolving it follows. */
    data class Found(val name: String) : MdnsEvent

    /** [name] answers at [hosts] (its IPv4 addresses), reported again whenever they change. Empty: no IPv4 address. */
    data class Resolved(val name: String, val hosts: List<String>) : MdnsEvent

    /** [name] is no longer announced. */
    data class Lost(val name: String) : MdnsEvent

    /** Android refused or failed [what] (a browse, a resolve of a name) with NsdManager's error [code]. */
    data class Failed(val what: String, val code: Int) : MdnsEvent
}

/** DNS-SD (mDNS) on the home network: Android's NsdManager in the app ([AndroidMdns]), a fake in the tests. */
interface ServiceBrowser {
    /**
     * Browses [type] while collected: each service as it is found, resolved (those [resolve] wants), resolved again
     * whenever its address changes, and lost. [brief] marks a look of a few seconds, which may hold the Wi-Fi multicast
     * lock meanwhile; a browse kept running never does. Each service followed is one request to Android, which allows
     * an app only a few at once (NsdManager's `FAILURE_MAX_LIMIT`): [resolve] keeps the rest to [MdnsEvent.Found].
     */
    fun browse(type: String, brief: Boolean = false, resolve: (name: String) -> Boolean = { true }): Flow<MdnsEvent>

    /** Resolves the instance [name] of [type] while collected, without a browse: [MdnsEvent.Resolved] as it is reported. */
    fun resolve(type: String, name: String): Flow<MdnsEvent>
}

/**
 * [ServiceBrowser] over Android's NsdManager, the app's one way to use DNS-SD (the box's `_androidtvremote2._tcp`,
 * the Samsung's `_samsungmsf._tcp`). Every call is wrapped: NsdManager throws for a listener in use or a bad type, and
 * none of that may reach the caller as more than an [MdnsEvent.Failed].
 *
 * - **Android 14 and later (API 34+):** each service found is followed with `registerServiceInfoCallback`, which
 *   reports its address again whenever it changes (a new DHCP lease announced by the box) until the service is lost
 *   or the browse ends; [resolve] is the same callback on a name, with no browse.
 * - **Android 13 (API 33, the oldest the app supports):** `resolveService`, which reports once and fails with
 *   `FAILURE_ALREADY_ACTIVE` while another resolve runs, so resolves go one at a time, app-wide.
 *
 * The browse itself is NsdManager's: Android's own mDNS stack queries with a growing gap and listens to the network's
 * announcements, so a browse left running costs little. Only a [brief][ServiceBrowser.browse] look holds a
 * [WifiManager.MulticastLock], for its few seconds.
 */
class AndroidMdns(private val context: Context) : ServiceBrowser {
    private val executor = Dispatchers.Default.asExecutor()

    override fun browse(type: String, brief: Boolean, resolve: (name: String) -> Boolean): Flow<MdnsEvent> = withLockIf(brief, callbackFlow {
        val nsd = nsd()
        if (nsd == null) {
            trySend(MdnsEvent.Failed(BROWSE, NO_NSD))
            close()
            return@callbackFlow
        }
        val followed = HashMap<String, Any>()
        // Android 13: the services found wait here to be resolved one at a time.
        val toResolve = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) launch {
            for (info in toResolve) send(resolveOnce(nsd, info))
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                trySend(MdnsEvent.Failed(BROWSE, errorCode))
                close()
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                val name = service.serviceName ?: return
                trySend(MdnsEvent.Found(name))
                if (!resolve(name)) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    synchronized(followed) {
                        if (name !in followed) follow(nsd, service, channel, reportLost = false)?.let { followed[name] = it }
                    }
                } else {
                    toResolve.trySend(service)
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                val name = service.serviceName ?: return
                val callback = synchronized(followed) { followed.remove(name) }
                if (callback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) unfollow(nsd, callback)
                trySend(MdnsEvent.Lost(name))
            }
        }
        if (runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) {
            trySend(MdnsEvent.Failed(BROWSE, REFUSED))
            close()
            return@callbackFlow
        }
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            val callbacks = synchronized(followed) { followed.values.toList().also { followed.clear() } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) callbacks.forEach { unfollow(nsd, it) }
            toResolve.close()
        }
    })

    override fun resolve(type: String, name: String): Flow<MdnsEvent> {
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = type
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            callbackFlow {
                val nsd = nsd()
                val callback = nsd?.let { follow(it, info, channel, reportLost = true) }
                if (nsd == null) trySend(MdnsEvent.Failed(resolving(name), NO_NSD))
                awaitClose { if (nsd != null && callback != null) unfollow(nsd, callback) }
            }
        } else {
            flow { nsd()?.let { emit(resolveOnce(it, info)) } ?: emit(MdnsEvent.Failed(resolving(name), NO_NSD)) }
        }
    }

    private fun nsd(): NsdManager? = runCatching { context.getSystemService(NsdManager::class.java) }.getOrNull()

    /** Follows [service]'s address (Android 14+). Null, with an [MdnsEvent.Failed] sent, if Android refused. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun follow(nsd: NsdManager, service: NsdServiceInfo, out: SendChannel<MdnsEvent>, reportLost: Boolean): Any? {
        val name = service.serviceName.orEmpty()
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                out.trySend(MdnsEvent.Failed(resolving(name), errorCode))
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                out.trySend(MdnsEvent.Resolved(serviceInfo.serviceName ?: name, ipv4(serviceInfo.hostAddresses)))
            }

            override fun onServiceLost() {
                // A browse reports this itself (onServiceLost above).
                if (reportLost) out.trySend(MdnsEvent.Lost(name))
            }

            override fun onServiceInfoCallbackUnregistered() {}
        }
        return if (runCatching { nsd.registerServiceInfoCallback(service, executor, callback) }.isSuccess) {
            callback
        } else {
            out.trySend(MdnsEvent.Failed(resolving(name), REFUSED))
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unfollow(nsd: NsdManager, callback: Any) {
        runCatching { nsd.unregisterServiceInfoCallback(callback as NsdManager.ServiceInfoCallback) }
    }

    /** One resolve (Android 13), one at a time app-wide; at most [LEGACY_RESOLVE_MILLIS]. */
    private suspend fun resolveOnce(nsd: NsdManager, info: NsdServiceInfo): MdnsEvent {
        val what = resolving(info.serviceName.orEmpty())
        return legacyResolves.withLock {
            withTimeoutOrNull(LEGACY_RESOLVE_MILLIS) {
                suspendCancellableCoroutine<MdnsEvent> { cont ->
                    @Suppress("DEPRECATION")
                    val listener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            if (cont.isActive) cont.resume(MdnsEvent.Failed(what, errorCode))
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val hosts = ipv4(listOfNotNull(serviceInfo.host))
                            if (cont.isActive) cont.resume(MdnsEvent.Resolved(serviceInfo.serviceName ?: info.serviceName.orEmpty(), hosts))
                        }
                    }
                    @Suppress("DEPRECATION")
                    if (runCatching { nsd.resolveService(info, listener) }.isFailure && cont.isActive) cont.resume(MdnsEvent.Failed(what, REFUSED))
                }
            } ?: MdnsEvent.Failed(what, TIMED_OUT)
        }
    }

    /** [flow] under the Wi-Fi multicast lock while it is collected, when [brief]. */
    private fun withLockIf(brief: Boolean, flow: Flow<MdnsEvent>): Flow<MdnsEvent> = if (!brief) flow else flow {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = runCatching { wifi?.createMulticastLock(LOCK_TAG)?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        try {
            emitAll(flow)
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    companion object {
        /** In [MdnsEvent.Failed.what]. */
        const val BROWSE = "browse"
        fun resolving(name: String) = "resolve '$name'"

        /** [MdnsEvent.Failed.code]s of the app's own, beside NsdManager's FAILURE_* (0..6). */
        const val NO_NSD = -1
        const val REFUSED = -2
        const val TIMED_OUT = -3

        private const val LOCK_TAG = "privateassistant:mdns-look"
        private const val LEGACY_RESOLVE_MILLIS = 10_000L
        private val legacyResolves = Mutex()

        /** The IPv4 addresses among [addresses], as text: the box and the TV are reached over IPv4. */
        fun ipv4(addresses: List<InetAddress>): List<String> =
            addresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.distinct()
    }
}
