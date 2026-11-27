package dev.privateassistant.app.drivers

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import dev.privateassistant.samsungtv.Lan
import dev.privateassistant.samsungtv.SamsungNetwork
import dev.privateassistant.samsungtv.SamsungTvConfig
import dev.privateassistant.samsungtv.SamsungTvInfo
import dev.privateassistant.samsungtv.SamsungUnreachableException
import dev.privateassistant.samsungtv.Sighting
import dev.privateassistant.samsungtv.Ssdp
import dev.privateassistant.samsungtv.UdpSsdp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The home network for finding the Samsung TV (docs/TV.md, "Finding the Samsung"): an SSDP search sent from the
 * tablet's Wi-Fi (or Ethernet) address, and mDNS for `_samsungmsf._tcp` alongside, both for the length of one search
 * under a [WifiManager.MulticastLock] that is released right after. Without a home-network address nothing is sent.
 * One search at a time.
 */
class AndroidSamsungNetwork(
    private val context: Context,
    private val config: SamsungTvConfig = SamsungTvConfig(),
) : SamsungNetwork {
    private val oneAtATime = Mutex()

    override suspend fun look(millis: Long): List<Sighting> {
        // Before anything is sent or locked: on Wi-Fi or Ethernet with a home-network address, or no search.
        val local = homeAddress() ?: return emptyList()
        return oneAtATime.withLock {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            val lock = runCatching { wifi?.createMulticastLock(LOCK_TAG)?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
            try {
                coroutineScope {
                    val ssdp = async { UdpSsdp(local).search(Ssdp.SAMSUNG_TARGETS, millis) }
                    val mdns = async { mdns(millis) }
                    val answers = ssdp.await()
                    Log.i(TAG, "Search: ${answers.size} SSDP answer(s) (${answers.mapNotNull { it.st }.distinct().joinToString()}), mDNS ${mdns.await().size}")
                    (Ssdp.sightings(answers) + mdns.await()).distinctBy { it.host }
                }
            } finally {
                runCatching { if (lock?.isHeld == true) lock.release() }
            }
        }
    }

    override suspend fun info(host: String): SamsungTvInfo {
        if (!Lan.isLocal(host)) throw SamsungUnreachableException("Not an address on the home network")
        return SamsungTvInfo.fetch(host, config.copy(connectTimeoutMillis = PROBE_TIMEOUT_MILLIS))
    }

    /** The tablet's IPv4 address on Wi-Fi or Ethernet, if it is a home-network one. */
    private fun homeAddress(): InetAddress? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        cm.allNetworks.asSequence()
            .filter { n ->
                cm.getNetworkCapabilities(n)?.let {
                    it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                } == true
            }
            .mapNotNull { cm.getLinkProperties(it) }
            .flatMap { it.linkAddresses.asSequence() }
            .map { it.address }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && Lan.isLocal(it.hostAddress.orEmpty()) }
    }.getOrNull()

    /** Samsung's multiscreen service over mDNS, as the box is found ([TvController]); best effort. */
    private suspend fun mdns(millis: Long): List<Sighting> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val results = CopyOnWriteArrayList<Sighting>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                runCatching {
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = (info.host as? Inet4Address)?.hostAddress ?: return
                            if (Lan.isLocal(host)) results += Sighting(host, samsung = true)
                        }
                    })
                }
            }
        }
        if (runCatching { nsd.discoverServices(MDNS_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) return emptyList()
        try {
            delay(millis)
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return results.toList()
    }

    private companion object {
        const val TAG = "SamsungSound"
        const val LOCK_TAG = "privateassistant:samsung-search"
        const val MDNS_TYPE = "_samsungmsf._tcp"
        /** Each address that answered is asked `/api/v2/`; a TV answers in well under a second. */
        const val PROBE_TIMEOUT_MILLIS = 1_500
    }
}
