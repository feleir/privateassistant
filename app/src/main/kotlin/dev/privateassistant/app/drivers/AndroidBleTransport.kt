package dev.privateassistant.app.drivers

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.privateassistant.app.R
import dev.privateassistant.casambi.BleNotification
import dev.privateassistant.casambi.BleTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Bluetooth LE link to one Casambi node using Android's GATT client.
 *
 * Android allows a single outstanding GATT operation per connection, so every
 * call is serialised and suspends until the matching callback arrives.
 *
 * Casambi nodes very likely use random Bluetooth addresses, and Android connects reliably to
 * such a node only through the [BluetoothDevice] of a recent scan, which knows the address type.
 * The controller hands scan results to [rememberDevice]; [connect] uses them when fresh.
 */
@SuppressLint("MissingPermission") // The controller checks BLUETOOTH_CONNECT before using this class.
class AndroidBleTransport(private val context: Context) : BleTransport {
    private enum class PendingOp { DISCOVER_SERVICES, MTU, READ, WRITE, DESCRIPTOR }
    private class PendingRequest(val op: PendingOp, val deferred: CompletableDeferred<Any>)

    private val operation = Mutex()
    private var gatt: BluetoothGatt? = null
    @Volatile private var pending: PendingRequest? = null
    @Volatile private var connected = false
    @Volatile private var lastStatus = BluetoothGatt.GATT_SUCCESS

    private class Seen(val device: BluetoothDevice, val atMillis: Long)
    private val scanned = ConcurrentHashMap<String, Seen>()

    /** Remembers a device from a scan result so [connect] can use it (with its address type). */
    fun rememberDevice(device: BluetoothDevice) {
        scanned[device.address.uppercase()] = Seen(device, SystemClock.elapsedRealtime())
    }

    private val _notifications = MutableSharedFlow<BleNotification>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _connectionLost = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val notifications: Flow<BleNotification> = _notifications
    override val connectionLost: Flow<Unit> = _connectionLost

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            lastStatus = status
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                if (!g.discoverServices()) fail(context.getString(R.string.ble_discovery_failed))
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasConnected = connected
                connected = false
                fail(context.getString(R.string.ble_connection_lost, status))
                if (wasConnected) _connectionLost.tryEmit(Unit)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = finish(PendingOp.DISCOVER_SERVICES, status, Unit)

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = finish(PendingOp.MTU, status, mtu)

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = finish(PendingOp.READ, status, value)

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = finish(PendingOp.WRITE, status, Unit)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = finish(PendingOp.DESCRIPTOR, status, Unit)

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            _notifications.tryEmit(BleNotification(c.uuid, value))
        }
    }

    private fun finish(op: PendingOp, status: Int, value: Any) {
        val req = pending ?: return
        // Android 14+ may fire an unsolicited onMtuChanged while discoverServices is in flight.
        if (req.op != op) return
        if (status == BluetoothGatt.GATT_SUCCESS) req.deferred.complete(value) else req.deferred.completeExceptionally(IOException(context.getString(R.string.ble_operation_failed, status)))
    }

    private fun fail(message: String) {
        pending?.deferred?.completeExceptionally(IOException(message))
    }

    /** Runs one GATT operation: [start] kicks it off, the callback completes it. */
    private suspend fun <T> op(kind: PendingOp, timeoutMs: Long = 10_000, start: (BluetoothGatt) -> Boolean): T = operation.withLock {
        val g = gatt ?: throw IOException(context.getString(R.string.ble_not_connected))
        val deferred = CompletableDeferred<Any>()
        pending = PendingRequest(kind, deferred)
        try {
            if (!start(g)) throw IOException(context.getString(R.string.ble_refused))
            @Suppress("UNCHECKED_CAST")
            withTimeout(timeoutMs) { deferred.await() } as T
        } finally {
            pending = null
        }
    }

    override suspend fun connect(address: String) {
        disconnect()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException(context.getString(R.string.ble_no_bluetooth))
        if (!adapter.isEnabled) throw IOException(context.getString(R.string.ble_off))
        val key = address.uppercase()
        val fromScan = scanned[key]?.takeIf { SystemClock.elapsedRealtime() - it.atMillis < SCAN_FRESH_MS }?.device
        val device = fromScan ?: try {
            // Without a recent scan: Casambi nodes are expected to use random addresses, and
            // getRemoteDevice() would assume a public one.
            if (Build.VERSION.SDK_INT >= 34) adapter.getRemoteLeDevice(key, BluetoothDevice.ADDRESS_TYPE_RANDOM) else adapter.getRemoteDevice(key)
        } catch (e: IllegalArgumentException) {
            throw IOException("Bad Bluetooth address $address") // i18n 0.3: left literal, a technical detail with the address
        }
        operation.withLock {
            val deferred = CompletableDeferred<Any>()
            pending = PendingRequest(PendingOp.DISCOVER_SERVICES, deferred)
            lastStatus = BluetoothGatt.GATT_SUCCESS
            try {
                gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                    ?: throw IOException(context.getString(R.string.ble_could_not_open))
                // Completes when services have been discovered.
                withTimeout(25_000) { deferred.await() }
            } catch (e: Exception) {
                // 133 (GATT_ERROR) often leaves a stale cache in the Bluetooth stack that makes every retry fail too.
                if (lastStatus == GATT_ERROR) refreshCache()
                closeGatt()
                throw if (e is IOException) e else IOException(context.getString(R.string.ble_could_not_connect, "${e.message}"), e)
            } finally {
                pending = null
            }
        }
    }

    /** Calls the hidden BluetoothGatt.refresh(), which clears the stack's cache for this device. Best effort. */
    private fun refreshCache() {
        val g = gatt ?: return
        try {
            val ok = g.javaClass.getMethod("refresh").invoke(g) as? Boolean
            Log.d(TAG, "GATT cache refresh after status 133: $ok")
        } catch (e: Exception) {
            Log.d(TAG, "GATT cache refresh unavailable: $e")
        }
    }

    override suspend fun requestMtu(mtu: Int): Int = op(PendingOp.MTU) { it.requestMtu(mtu) }

    private fun find(g: BluetoothGatt, uuid: UUID): BluetoothGattCharacteristic =
        g.services.firstNotNullOfOrNull { it.getCharacteristic(uuid) } ?: throw IOException("Characteristic $uuid not found") // i18n 0.3: left literal, a technical detail

    override suspend fun read(characteristic: UUID): ByteArray = op(PendingOp.READ) { it.readCharacteristic(find(it, characteristic)) }

    override suspend fun write(characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        op<Unit>(PendingOp.WRITE) { it.writeCharacteristic(find(it, characteristic), value, type) == BluetoothStatusCodes.SUCCESS }
    }

    override suspend fun enableNotifications(characteristic: UUID) {
        op<Unit>(PendingOp.DESCRIPTOR) { g ->
            val c = find(g, characteristic)
            if (!g.setCharacteristicNotification(c, true)) return@op false
            val descriptor = c.getDescriptor(CCCD) ?: throw IOException("Characteristic $characteristic cannot notify") // i18n 0.3: left literal, a technical detail
            val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            }
            g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        }
    }

    override suspend fun disconnect() {
        connected = false
        closeGatt()
    }

    private fun closeGatt() {
        val g = gatt ?: return
        gatt = null
        runCatching { g.disconnect() }
        runCatching { g.close() }
    }

    companion object {
        private const val TAG = "CasambiBle"
        private const val GATT_ERROR = 133
        /** How long a device from a scan is preferred over one made from the bare address. */
        private const val SCAN_FRESH_MS = 5 * 60_000L
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
