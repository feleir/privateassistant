package dev.privateassistant.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Whether the tablet can reach the internet, read by the lookups ([validated], for each question), and when a
 * validated network comes (back), read by the weather ([back], to bring a pending retry forward). Android's
 * ConnectivityManager is asked through [context] each time.
 */
class NetworkWatch(private val context: Context) {
    private val _back = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** A validated network has come (back): Wi-Fi after a wake or a restart. Signalled only after [start]. */
    val back: SharedFlow<Unit> = _back.asSharedFlow()

    /** True when the default network has reached the internet (Android's validation), so a lookup can go out. */
    fun validated(): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return runCatching {
            connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }.getOrDefault(false)
    }

    /** Signals [back] each time a network becomes the validated default (not for every later change to it). Call once. */
    fun start() {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                private val default = ValidatedDefault<Network>()

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (default.onCapabilities(network, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))) cameBack()
                }

                override fun onLost(network: Network) {
                    default.onLost(network)
                }
            })
        }.onFailure { Log.w(TAG, "No network callback: ${it.javaClass.simpleName}") }
    }

    /** Signals [back]: from the network callback, and from tests in its place. */
    internal fun cameBack() {
        _back.tryEmit(Unit)
    }

    companion object {
        // The weather's tag: the weather is what reads [back].
        private const val TAG = "Weather"
    }
}

/**
 * The network callback's bookkeeping, pure for tests: which network is the validated default, so a network counts
 * as back once when it is validated, not again for each later change to its capabilities.
 */
internal class ValidatedDefault<N : Any> {
    @Volatile private var validated: N? = null

    /** True when [network] has just become the validated default. */
    fun onCapabilities(network: N, isValidated: Boolean): Boolean {
        if (isValidated && validated != network) {
            validated = network
            return true
        } else if (!isValidated && validated == network) {
            validated = null
        }
        return false
    }

    fun onLost(network: N) {
        if (validated == network) validated = null
    }
}
