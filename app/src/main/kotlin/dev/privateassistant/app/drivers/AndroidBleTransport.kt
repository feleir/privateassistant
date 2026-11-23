package dev.privateassistant.app.drivers

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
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

/**
 * Bluetooth LE link to one Casambi node using Android's GATT client.
 *
 * Android allows a single outstanding GATT operation per connection, so every
 * call is serialised and suspends until the matching callback arrives.
 */
@SuppressLint("MissingPermission") // The controller checks BLUETOOTH_CONNECT before using this class.
class AndroidBleTransport(private val context: Context) : BleTransport {
    private val operation = Mutex()
    private var gatt: BluetoothGatt? = null
    @Volatile private var pending: CompletableDeferred<Any>? = null
    @Volatile private var connected = false

    private val _notifications = MutableSharedFlow<BleNotification>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _connectionLost = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val notifications: Flow<BleNotification> = _notifications
    override val connectionLost: Flow<Unit> = _connectionLost

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                if (!g.discoverServices()) fail("Service discovery could not start")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasConnected = connected
                connected = false
                fail("Bluetooth connection lost (status $status)")
                if (wasConnected) _connectionLost.tryEmit(Unit)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = finish(status, Unit)

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = finish(status, mtu)

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = finish(status, value)

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = finish(status, Unit)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = finish(status, Unit)

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            _notifications.tryEmit(BleNotification(c.uuid, value))
        }
    }

    private fun finish(status: Int, value: Any) {
        val p = pending ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) p.complete(value) else p.completeExceptionally(IOException("Bluetooth operation failed (status $status)"))
    }

    private fun fail(message: String) {
        pending?.completeExceptionally(IOException(message))
    }

    /** Runs one GATT operation: [start] kicks it off, the callback completes it. */
    private suspend fun <T> op(timeoutMs: Long = 10_000, start: (BluetoothGatt) -> Boolean): T = operation.withLock {
        val g = gatt ?: throw IOException("Not connected")
        val deferred = CompletableDeferred<Any>()
        pending = deferred
        try {
            if (!start(g)) throw IOException("Bluetooth refused the operation")
            @Suppress("UNCHECKED_CAST")
            withTimeout(timeoutMs) { deferred.await() } as T
        } finally {
            pending = null
        }
    }

    override suspend fun connect(address: String) {
        disconnect()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("This device has no Bluetooth")
        if (!adapter.isEnabled) throw IOException("Bluetooth is turned off")
        val device = try {
            adapter.getRemoteDevice(address.uppercase())
        } catch (e: IllegalArgumentException) {
            throw IOException("Bad Bluetooth address $address")
        }
        operation.withLock {
            val deferred = CompletableDeferred<Any>()
            pending = deferred
            try {
                gatt = device.connectGatt(context, false, callback, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
                    ?: throw IOException("Could not open a Bluetooth connection")
                // Completes when services have been discovered.
                withTimeout(25_000) { deferred.await() }
            } catch (e: Exception) {
                closeGatt()
                throw if (e is IOException) e else IOException("Could not connect to the light: ${e.message}", e)
            } finally {
                pending = null
            }
        }
    }

    override suspend fun requestMtu(mtu: Int): Int = op { it.requestMtu(mtu) }

    private fun find(g: BluetoothGatt, uuid: UUID): BluetoothGattCharacteristic =
        g.services.firstNotNullOfOrNull { it.getCharacteristic(uuid) } ?: throw IOException("Characteristic $uuid not found")

    override suspend fun read(characteristic: UUID): ByteArray = op { it.readCharacteristic(find(it, characteristic)) }

    override suspend fun write(characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        op<Unit> { it.writeCharacteristic(find(it, characteristic), value, type) == BluetoothStatusCodes.SUCCESS }
    }

    override suspend fun enableNotifications(characteristic: UUID) {
        op<Unit> { g ->
            val c = find(g, characteristic)
            if (!g.setCharacteristicNotification(c, true)) return@op false
            val descriptor = c.getDescriptor(CCCD) ?: throw IOException("Characteristic $characteristic cannot notify")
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
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
