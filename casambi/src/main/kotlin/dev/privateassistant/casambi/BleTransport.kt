package dev.privateassistant.casambi

import java.util.UUID
import kotlinx.coroutines.flow.Flow

/** GATT UUIDs used by Casambi devices. */
object CasambiUuids {
    /** Service advertised by Evolution and by "conformant" Classic firmware. */
    val SERVICE: UUID = UUID.fromString("0000fe4d-0000-1000-8000-00805f9b34fb")

    /**
     * Main characteristic inside [SERVICE] (read / write / notify). Evolution: NodeInfo, key exchange
     * and all encrypted traffic. Conformant Classic: connection hash (read), signed commands (write)
     * and state notifications.
     */
    val AUTH_CHAR: UUID = UUID.fromString("c9ffde48-ca5a-0001-ab83-8f519b482f77")

    /** Conformant Classic only: time-sync is written here ("CA51" mapped into [SERVICE]). */
    val CLASSIC_CONFORMANT_CA51_CHAR: UUID = UUID.fromString("c9ffde48-ca5a-0002-ab83-8f519b482f77")

    /** Conformant Classic only: optional extra notify characteristic ("CA53" mapped into [SERVICE]). */
    val CLASSIC_CONFORMANT_CA53_CHAR: UUID = UUID.fromString("c9ffde48-ca5a-0003-ab83-8f519b482f77")

    /** Service advertised by legacy Classic firmware. */
    val SERVICE_CLASSIC: UUID = UUID.fromString("0000ca5a-0000-1000-8000-00805f9b34fb")

    /** Legacy Classic: connection hash (read), time-sync (write). */
    val CLASSIC_HASH_CHAR: UUID = UUID.fromString("0000ca51-0000-1000-8000-00805f9b34fb")

    /** Legacy Classic: signed data channel (write + notify). */
    val CLASSIC_DATA_CHAR: UUID = UUID.fromString("0000ca52-0000-1000-8000-00805f9b34fb")

    /** Legacy Classic: optional extra notify characteristic. */
    val CLASSIC_CA53_CHAR: UUID = UUID.fromString("0000ca53-0000-1000-8000-00805f9b34fb")
}

/** A value notified (or indicated) by the peripheral on [characteristic]. */
class BleNotification(val characteristic: UUID, val value: ByteArray)

/**
 * The platform seam for Bluetooth LE. One instance represents one (re-usable) GATT client connection.
 *
 * Contract expected by [CasambiClient]:
 *
 * - All functions suspend until the GATT operation has completed (Android: the matching
 *   `BluetoothGattCallback` fired) and throw on failure. Throwing for a characteristic that does
 *   not exist is **required** — protocol detection probes characteristics and relies on the failure.
 *   The client never issues two operations concurrently.
 * - Characteristics are addressed by UUID only; they are unique across the services Casambi
 *   devices expose ([CasambiUuids]). Look them up across all discovered services.
 * - [connect] must leave the link ready for GATT operations (Android: `connectGatt(..., TRANSPORT_LE)`
 *   and `discoverServices()` finished). If a stale connection to the device exists, close it first —
 *   the Evolution key exchange fails on a link another client already negotiated on.
 * - [notifications] and [connectionLost] must be *hot* flows that deliver events to collectors that
 *   are already subscribed without dropping any (e.g. a `MutableSharedFlow` with a generous
 *   `extraBufferCapacity` fed with `tryEmit` from the GATT callback), in arrival order. The client
 *   subscribes before it enables notifications.
 */
interface BleTransport {
    /**
     * Connects to the device with the given MAC address (`AA:BB:CC:DD:EE:FF`) and discovers services.
     * @throws Exception if the device cannot be found or connected.
     */
    suspend fun connect(address: String)

    /**
     * Requests an ATT MTU and returns the negotiated value. The client asks for
     * [CasambiConfig.requestedMtu] right after [connect]; failures are ignored. The Evolution key
     * exchange writes 67 bytes and manager-signed Classic packets are longer than 20 bytes, so with
     * the default MTU of 23 the transport has to fall back to long (prepared) writes.
     */
    suspend fun requestMtu(mtu: Int): Int

    /** Reads the characteristic value. */
    suspend fun read(characteristic: UUID): ByteArray

    /**
     * Writes [value]. [withResponse] `true` = write request (Android `WRITE_TYPE_DEFAULT`), `false` =
     * write command (`WRITE_TYPE_NO_RESPONSE`). If the characteristic does not support the requested
     * type the transport should use the type it does support rather than fail.
     */
    suspend fun write(characteristic: UUID, value: ByteArray, withResponse: Boolean)

    /**
     * Enables notifications (or indications, if that is all the characteristic offers): Android
     * `setCharacteristicNotification(true)` plus writing the CCCD descriptor (0x2902) and awaiting
     * `onDescriptorWrite`. Must throw if the characteristic does not exist or cannot notify.
     */
    suspend fun enableNotifications(characteristic: UUID)

    /** Every notification / indication received on any enabled characteristic. */
    val notifications: Flow<BleNotification>

    /**
     * Emits once whenever an established link goes down (peer disconnect, supervision timeout,
     * Bluetooth switched off, and also after a local [disconnect]).
     */
    val connectionLost: Flow<Unit>

    /** Disconnects and releases the GATT client. Must be safe to call when not connected. */
    suspend fun disconnect()
}
