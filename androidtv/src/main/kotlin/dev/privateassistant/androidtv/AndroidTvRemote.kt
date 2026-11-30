package dev.privateassistant.androidtv

import dev.privateassistant.androidtv.proto.Framing
import dev.privateassistant.androidtv.proto.OuterMessage
import dev.privateassistant.androidtv.proto.PoloConfiguration
import dev.privateassistant.androidtv.proto.PoloEncoding
import dev.privateassistant.androidtv.proto.PoloOptions
import dev.privateassistant.androidtv.proto.PoloPairingRequest
import dev.privateassistant.androidtv.proto.PoloSecret
import dev.privateassistant.androidtv.proto.ProtoException
import dev.privateassistant.androidtv.proto.RemoteAppLinkLaunchRequest
import dev.privateassistant.androidtv.proto.RemoteConfigure
import dev.privateassistant.androidtv.proto.RemoteDeviceInfo
import dev.privateassistant.androidtv.proto.RemoteEditInfo
import dev.privateassistant.androidtv.proto.RemoteImeBatchEdit
import dev.privateassistant.androidtv.proto.RemoteImeObject
import dev.privateassistant.androidtv.proto.RemoteKeyInject
import dev.privateassistant.androidtv.proto.RemoteMessage
import dev.privateassistant.androidtv.proto.RemotePingResponse
import dev.privateassistant.androidtv.proto.RemoteSetActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Client for the Android TV Remote protocol v2, the protocol of the Google TV mobile app.
 * It needs neither ADB nor developer options, only the "Android TV Remote Service" that is
 * preinstalled on Android TV / Google TV devices. A Kotlin port of the Python library
 * androidtvremote2 (see NOTICE).
 *
 * Typical use:
 * ```
 * val tv = AndroidTvRemote("192.168.1.20", FileCertificateStore(dir), "Private Assistant")
 * try {
 *     tv.connect()
 * } catch (e: InvalidAuthException) {      // not paired yet (or the TV forgot us)
 *     tv.startPairing()                    // the TV shows a 6 digit hex code
 *     tv.finishPairing(codeTypedByUser)
 *     tv.connect()
 * }
 * tv.keepConnected(appScope)               // reconnect whenever the connection drops
 * tv.sendKey(KeyCode.DPAD_CENTER)
 * ```
 * [keepConnected] can also be used without calling [connect] first.
 *
 * All functions are safe to call from any thread/dispatcher; blocking socket work runs on
 * [ioDispatcher].
 *
 * @param host IP address or host name of the TV.
 * @param certificateStore persistence of the client certificate the TV pairs with.
 * @param clientName shown on the TV while pairing; also the common name of the certificate.
 */
class AndroidTvRemote(
    val host: String,
    private val certificateStore: CertificateStore,
    private val clientName: String = "Private Assistant",
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val config: AndroidTvConfig = AndroidTvConfig(),
) {
    /** Optional sink for debug messages (protocol traces, reconnect attempts). May be called from any thread. */
    @Volatile
    var logger: ((String) -> Unit)? = null

    /**
     * Debug only; null (off) by default and set by nothing in the app. Called with every message the TV sends on the
     * remote session, pings included, before it is handled: the decoded message (null if it could not be decoded) and
     * its raw bytes. For the on-device search probe (`app/src/androidTest/.../TvSearchProbe.kt`, docs/TV.md "Search
     * probe"). Called on the reader thread; must not block.
     */
    @Volatile
    var inboundListener: ((RemoteMessage?, ByteArray) -> Unit)? = null

    private val readerScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val connectMutex = Mutex()
    private val pairingMutex = Mutex()
    private val stateLock = Any()

    @Volatile private var identity: TlsIdentity? = null
    @Volatile private var session: RemoteSession? = null
    @Volatile private var pairing: PairingSession? = null
    @Volatile private var reconnectJob: Job? = null

    /** Ends the reconnect loop's current wait ([retryNow]). */
    private val retrySoon = Channel<Unit>(Channel.CONFLATED)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val _isOn = MutableStateFlow<Boolean?>(null)
    private val _currentApp = MutableStateFlow<String?>(null)
    private val _volumeInfo = MutableStateFlow<VolumeInfo?>(null)
    private val _deviceInfo = MutableStateFlow<DeviceInfo?>(null)
    private val _textFieldsFocused = MutableStateFlow(0L)

    /** State of the remote session. */
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    /**
     * Whether the TV is on (awake) or in standby, as last reported by the TV; null until the
     * first report. Only meaningful while [connectionState] is CONNECTED: the last value is kept
     * while reconnecting, and a TV in deep standby may simply drop off the network.
     */
    val isOn: StateFlow<Boolean?> = _isOn.asStateFlow()

    /**
     * Package of the app in the foreground, e.g. `com.google.android.youtube.tv`; null until
     * reported. Needs [AndroidTvConfig.enableIme]. The TV reports it with its IME messages,
     * so it can lag or be missing for some apps.
     */
    val currentApp: StateFlow<String?> = _currentApp.asStateFlow()

    /** Volume level, maximum and mute state; null until reported (some devices never report it, e.g. with CEC/fixed volume). */
    val volumeInfo: StateFlow<VolumeInfo?> = _volumeInfo.asStateFlow()

    /** Manufacturer, model and software version; null until connected once. */
    val deviceInfo: StateFlow<DeviceInfo?> = _deviceInfo.asStateFlow()

    /**
     * How many times the TV has reported a text field taking focus, counted from 0 for the life of this object: a
     * `remote_ime_show_request` (the TV asks for a keyboard), or a `remote_ime_key_inject` naming a field other than the
     * one before. To know that a field opened after something was pressed, read it before and wait for a larger value
     * (the search probe, `app/src/androidTest/.../TvSearchProbe.kt`). Needs [AndroidTvConfig.enableIme]. Which of the two
     * messages a given TV sends is for its probe (docs/TV.md, "Search probe").
     */
    val textFieldsFocused: StateFlow<Long> = _textFieldsFocused.asStateFlow()

    // ---------------------------------------------------------------- certificate

    /**
     * Generates and stores the client certificate if the store has none.
     * [startPairing] does this itself; [connect] never does.
     *
     * @return true if a new certificate was generated.
     */
    suspend fun generateCertificateIfMissing(): Boolean = withContext(ioDispatcher) {
        synchronized(stateLock) {
            if (certificateStore.load() != null) return@withContext false
            certificateStore.save(CertificateGenerator.generate(clientName))
            identity = null
            true
        }
    }

    private suspend fun loadIdentity(): TlsIdentity {
        identity?.let { return it }
        return withContext(ioDispatcher) {
            synchronized(stateLock) {
                identity ?: run {
                    val stored = certificateStore.load()
                        ?: throw InvalidAuthException("No client certificate: pairing is needed")
                    val loaded = try {
                        TlsIdentity.from(stored)
                    } catch (e: Exception) {
                        throw InvalidAuthException("The stored client certificate is unusable: pairing is needed", e)
                    }
                    identity = loaded
                    loaded
                }
            }
        }
    }

    // ---------------------------------------------------------------- pairing

    /**
     * Connects to the TV's certificate-less pairing port and reads its name and MAC address
     * from its certificate. Needs a client certificate (see [generateCertificateIfMissing]).
     *
     * @throws CannotConnectException if the TV can't be reached.
     * @throws InvalidAuthException if there is no client certificate.
     */
    suspend fun getNameAndMac(): TvIdentity {
        val id = loadIdentity()
        val connection = openConnection(id, config.pairPort) { CannotConnectException(it.describe(config.pairPort), it) }
        try {
            return parseNameAndMac(connection.peerCertificate)
        } finally {
            connection.close()
        }
    }

    /**
     * Starts pairing: the TV shows a 6 digit hexadecimal code, to be passed to [finishPairing].
     * Closes any remote session and stops [keepConnected] first, and generates the client
     * certificate if there is none yet.
     *
     * @throws CannotConnectException if the TV can't be reached.
     * @throws ConnectionClosedException if the connection was lost or the TV didn't answer in time.
     */
    suspend fun startPairing() {
        disconnect()
        generateCertificateIfMissing()
        val id = loadIdentity()
        pairingMutex.withLock {
            val connection = openConnection(id, config.pairPort) { CannotConnectException(it.describe(config.pairPort), it) }
            val p = PairingSession(connection, id)
            pairing = p
            // Free on the connection we already hold: on first pairing there was no certificate for getNameAndMac() yet.
            pairingTvIdentity = runCatching { parseNameAndMac(connection.peerCertificate) }.getOrNull()
            blocking(onCancel = p::close) { p.start() }
        }
    }

    /**
     * Finishes pairing with the code shown on the TV. Afterwards [connect] works.
     *
     * @throws InvalidAuthException if the code is wrong. When it is detected locally (not 6 hex
     *         digits, or the check byte doesn't match) the pairing stays open and this can be
     *         called again with the corrected code; when the TV rejects it, start over.
     * @throws ConnectionClosedException if [startPairing] wasn't called, or the connection was
     *         lost, e.g. the user pressed cancel on the TV or the code timed out.
     */
    suspend fun finishPairing(code: String) {
        pairingMutex.withLock {
            val p = pairing ?: throw ConnectionClosedException("finishPairing called without a pairing in progress")
            blocking(onCancel = p::close) { p.finish(code.trim()) }
            p.close()
            pairing = null
            _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    /**
     * Whether a pairing started by [startPairing] is still open, so [finishPairing] can be called
     * (again). Stays true after a code that failed the local check; false once the TV rejected a
     * code, cancelled or timed out — pairing has to be started again then.
     */
    val isPairing: Boolean get() = pairing?.isOpen == true

    /** Name and MAC from the TV's certificate, read by the last [startPairing]; null before or if unreadable. */
    @Volatile
    var pairingTvIdentity: TvIdentity? = null
        private set

    private inner class PairingSession(private val connection: TlsConnection, private val id: TlsIdentity) {
        private val closed = AtomicBoolean(false)

        val isOpen: Boolean get() = !closed.get()

        fun close() {
            closed.set(true)
            connection.close()
        }

        private fun raiseIfNotConnected() {
            if (closed.get()) throw ConnectionClosedException("Connection has been lost")
        }

        private fun send(msg: OuterMessage) {
            log { "Pairing, sending: $msg" }
            try {
                Framing.write(connection.output, msg.encode())
            } catch (e: IOException) {
                close()
                throw ConnectionClosedException("Connection has been lost", e)
            }
        }

        fun start() {
            raiseIfNotConnected()
            connection.setReadTimeout(config.pairingTimeoutMillis)
            send(OuterMessage(pairingRequest = PoloPairingRequest(serviceName = "atvremote", clientName = clientName)))
            awaitMessage { it.configurationAck }
        }

        fun finish(pairingCode: String) {
            raiseIfNotConnected()
            val secret = PairingSecret.secretForCode(id.certificate, connection.peerCertificate, pairingCode)
            send(OuterMessage(secret = PoloSecret(secret)))
            awaitMessage(badSecretIsInvalidAuth = true) { it.secretAck != null }
        }

        /** Answers the TV's messages like the reference's `_handle_message` until [done] matches. */
        private fun awaitMessage(badSecretIsInvalidAuth: Boolean = false, done: (OuterMessage) -> Boolean) {
            while (true) {
                val raw = try {
                    Framing.read(connection.input)
                } catch (e: SocketTimeoutException) {
                    close()
                    throw ConnectionClosedException(
                        "No response from the Android TV within ${config.pairingTimeoutMillis / 1000.0} seconds", e,
                    )
                } catch (e: IOException) {
                    close()
                    throw ConnectionClosedException("Connection has been lost", e)
                }
                if (raw == null) {
                    close()
                    throw ConnectionClosedException("Connection has been lost")
                }
                val msg = try {
                    OuterMessage.decode(raw)
                } catch (e: ProtoException) {
                    close()
                    throw ConnectionClosedException("Couldn't parse the TV's pairing message", e)
                }
                log { "Pairing, received: $msg" }
                if (msg.status != OuterMessage.STATUS_OK) {
                    close()
                    if (badSecretIsInvalidAuth && msg.status == OuterMessage.STATUS_BAD_SECRET) {
                        throw InvalidAuthException("The TV rejected the pairing code")
                    }
                    throw ConnectionClosedException("Received status: ${msg.status}")
                }
                if (done(msg)) return
                val hex6 = PoloEncoding(PoloEncoding.TYPE_HEXADECIMAL, 6)
                when {
                    msg.pairingRequestAck != null -> send(
                        OuterMessage(options = PoloOptions(inputEncodings = listOf(hex6), preferredRole = PoloOptions.ROLE_INPUT)),
                    )
                    msg.options != null -> send(
                        OuterMessage(configuration = PoloConfiguration(encoding = hex6, clientRole = PoloOptions.ROLE_INPUT)),
                    )
                    // A late or duplicate acknowledgement is harmless.
                    msg.configurationAck || msg.secretAck != null -> Unit
                    else -> {
                        close()
                        throw ConnectionClosedException("Unhandled msg: $msg")
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- remote session

    /**
     * Connects to the TV and waits until it is ready to receive commands. An existing
     * connection is replaced.
     *
     * @throws CannotConnectException if the TV can't be reached (wrong address, off, ...).
     * @throws ConnectionClosedException if the connection was lost while waiting for the TV to start the session.
     * @throws InvalidAuthException if pairing is needed first; [connectionState] becomes PAIRING_REQUIRED.
     */
    suspend fun connect() {
        try {
            connectMutex.withLock { connectLocked() }
        } catch (e: InvalidAuthException) {
            _connectionState.value = ConnectionState.PAIRING_REQUIRED
            throw e
        }
    }

    private suspend fun connectLocked() {
        val id = loadIdentity()
        session?.close(null)
        _connectionState.value = ConnectionState.CONNECTING
        val connection = try {
            openConnection(id, config.apiPort) {
                if (isCertificateRejection(it)) InvalidAuthException("Need to pair", it)
                else CannotConnectException(it.describe(config.apiPort), it)
            }
        } catch (e: Throwable) {
            _connectionState.value = ConnectionState.DISCONNECTED
            throw e
        }
        val s = RemoteSession(connection)
        session = s
        readerScope.launch { s.readLoop() }
        try {
            select<Unit> {
                s.started.onAwait { }
                s.closed.onAwait { }
            }
        } catch (e: CancellationException) {
            s.close(null)
            throw e
        }
        if (s.closed.isCompleted) {
            val cause = s.closed.await()
            log { "Couldn't connect to $host:${config.apiPort}. Error: $cause" }
            if (isCertificateRejection(cause)) throw InvalidAuthException("Need to pair again", cause)
            throw ConnectionClosedException("Connection closed", cause)
        }
        synchronized(stateLock) {
            if (!s.closed.isCompleted && session === s) _connectionState.value = ConnectionState.CONNECTED
        }
    }

    /**
     * Keeps the TV connected: connects if needed and reconnects whenever the connection is
     * lost, first after 0.1 s, then with a delay doubling after every failure up to 30 s
     * ([retryNow] ends a wait early). Stops, calling [onInvalidAuth], when the TV rejects the
     * certificate; pair again then.
     *
     * The loop runs in [scope] and ends when the returned job or the scope is cancelled (the
     * connection is closed then), on [disconnect], [startPairing] or [close], or when this is
     * called again.
     */
    fun keepConnected(scope: CoroutineScope, onInvalidAuth: (() -> Unit)? = null): Job {
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                reconnectLoop(onInvalidAuth)
            } finally {
                // Cancelled from outside (not replaced or stopped by disconnect()): don't leak the connection.
                val owner = synchronized(stateLock) { if (reconnectJob === job) { reconnectJob = null; true } else false }
                if (owner) closeSession()
            }
        }
        val previous = synchronized(stateLock) { reconnectJob.also { reconnectJob = job } }
        previous?.cancel()
        job.start()
        return job
    }

    private suspend fun reconnectLoop(onInvalidAuth: (() -> Unit)?) {
        while (true) {
            val current = session
            if (current != null) {
                val cause = current.closed.await()
                log { "Disconnected from $host. Error: $cause" }
            }
            var delayMillis = config.reconnectInitialDelayMillis
            while (true) {
                log { "Trying to connect to $host in $delayMillis ms" }
                // [retryNow] ends the wait early: something is about to be sent, or the TV was just seen on the network.
                withTimeoutOrNull(delayMillis) { retrySoon.receive() }
                // Someone else (a direct connect() call) may have replaced the session meanwhile.
                val replaced = session
                if (replaced != null && replaced !== current && !replaced.closed.isCompleted) break
                try {
                    connect()
                    break
                } catch (e: InvalidAuthException) {
                    log { "Couldn't connect to $host. Won't retry. Error: $e" }
                    onInvalidAuth?.invoke()
                    return
                } catch (e: AndroidTvException) {
                    delayMillis = minOf(2 * delayMillis, config.reconnectMaxDelayMillis)
                    log { "Couldn't connect to $host. Will retry in $delayMillis ms. Error: $e" }
                }
            }
        }
    }

    /**
     * Makes [keepConnected]'s next attempt now instead of after its current wait (up to 30 s): for a command waiting to
     * be sent, or a TV just seen on the network. The backoff goes on from where it was if this attempt fails too. Does
     * nothing without the loop, and while connected only shortens the first wait after the next drop (0.1 s).
     */
    fun retryNow() {
        retrySoon.trySend(Unit)
    }

    /** Whether a remote session is established. */
    val isConnected: Boolean get() = _connectionState.value == ConnectionState.CONNECTED

    /**
     * Closes the remote session and any pairing in progress and stops [keepConnected].
     * The object can be used again afterwards. State flows other than [connectionState] keep
     * their last value until [isOn], [currentApp] and [volumeInfo] are reset here to null.
     */
    fun disconnect() {
        val job = synchronized(stateLock) { reconnectJob.also { reconnectJob = null } }
        job?.cancel()
        closeSession()
        pairing?.close()
        pairing = null
        _isOn.value = null
        _currentApp.value = null
        _volumeInfo.value = null
    }

    /** [disconnect] and release the internal coroutine scope. The object can't be used afterwards. */
    fun close() {
        disconnect()
        readerScope.cancel()
    }

    private fun closeSession() {
        val s = session
        session = null
        s?.close(null)
        synchronized(stateLock) {
            if (_connectionState.value != ConnectionState.PAIRING_REQUIRED) _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    // ---------------------------------------------------------------- commands

    /**
     * Sends a key. [KeyDirection.SHORT] is a normal press; for a long press send
     * [KeyDirection.START_LONG], wait, then [KeyDirection.END_LONG] (or use [longPress]).
     *
     * @throws ConnectionClosedException if not connected.
     */
    suspend fun sendKey(key: KeyCode, direction: KeyDirection = KeyDirection.SHORT) = sendKeyCode(key.code, direction)

    /** Like [sendKey] for a raw `KEYCODE_*` value that [KeyCode] doesn't list. */
    suspend fun sendKeyCode(keyCode: Int, direction: KeyDirection = KeyDirection.SHORT) =
        send(RemoteMessage(remoteKeyInject = RemoteKeyInject(keyCode, direction.code)))

    /** Holds [key] down for [holdMillis], e.g. a long press of DPAD_CENTER or HOME. */
    suspend fun longPress(key: KeyCode, holdMillis: Long = 1_000) {
        sendKey(key, KeyDirection.START_LONG)
        try {
            delay(holdMillis)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { sendKey(key, KeyDirection.END_LONG) }
            }
        }
    }

    /**
     * Launches an app. [appLinkOrAppId] is a deep link the app is registered for (anything with
     * a URL scheme, see [AppLinks]) or a package name such as `com.netflix.ninja`, which is
     * sent as `market://launch?id=<package>`.
     *
     * @throws ConnectionClosedException if not connected.
     */
    suspend fun launchApp(appLinkOrAppId: String) =
        send(RemoteMessage(remoteAppLinkLaunchRequest = RemoteAppLinkLaunchRequest(AppLinks.normalize(appLinkOrAppId))))

    /** Launches an app by its (best effort) deep link. */
    suspend fun launchApp(app: AppLink) = launchApp(app.link)

    /**
     * Types [text] into the text field focused on the TV, through the input method channel.
     * It is inserted at the cursor. Only works while a text field has focus, needs
     * [AndroidTvConfig.enableIme], and may not work as expected while a virtual keyboard is
     * shown by the app itself.
     *
     * @throws IllegalArgumentException if [text] is empty.
     * @throws ConnectionClosedException if not connected.
     */
    suspend fun sendText(text: String) {
        require(text.isNotEmpty()) { "Text cannot be empty" }
        val s = session ?: throw ConnectionClosedException("Not connected")
        // The reference uses Python's len(): the number of code points.
        val length = text.codePointCount(0, text.length)
        val edit = RemoteEditInfo(insert = 1, textFieldStatus = RemoteImeObject(start = length, end = length, value = text))
        send(RemoteMessage(remoteImeBatchEdit = RemoteImeBatchEdit(s.imeCounter, s.imeFieldCounter, listOf(edit))), s)
    }

    /**
     * Brings the volume to [level] (0..[VolumeInfo.max]) by sending VOLUME_UP / VOLUME_DOWN key
     * presses and watching [volumeInfo].
     *
     * The protocol has no known client command to set an absolute volume (the reference only
     * ever receives `remote_set_volume_level`), so this is a best-effort addition: it needs the
     * TV to have reported its volume, and gives up when a key press doesn't change the level
     * within [stepTimeoutMillis] (e.g. volume handled by a CEC amplifier).
     *
     * [keepGoing] is asked before each key press; when it says false this stops where the volume is.
     *
     * @return true if the target level was reached.
     * @throws ConnectionClosedException if not connected.
     */
    suspend fun setVolume(level: Int, stepTimeoutMillis: Long = 1_000, keepGoing: () -> Boolean = { true }): Boolean {
        val start = _volumeInfo.value ?: return false
        val target = level.coerceIn(0, start.max)
        // Bounded so a TV with odd step sizes can't make this oscillate forever.
        repeat(start.max + 2) {
            val now = _volumeInfo.value ?: return false
            if (now.level == target) return true
            if (!keepGoing()) return false
            sendKey(if (now.level < target) KeyCode.VOLUME_UP else KeyCode.VOLUME_DOWN)
            val changed = withTimeoutOrNull(stepTimeoutMillis) { _volumeInfo.first { it != null && it.level != now.level } }
            if (changed == null) return false
            // Stepped over the target (step size > 1): close enough, don't bounce around it.
            if ((now.level < target) != (changed.level < target) && changed.level != target) return false
        }
        return _volumeInfo.value?.level == target
    }

    private suspend fun send(msg: RemoteMessage, on: RemoteSession? = null) {
        val s = on ?: session ?: throw ConnectionClosedException("Not connected")
        withContext(ioDispatcher) { s.send(msg) }
    }

    private inner class RemoteSession(private val connection: TlsConnection) {
        val started = CompletableDeferred<Unit>()

        /** Completed when the connection is gone, with the error that ended it (null for a regular close). */
        val closed = CompletableDeferred<Throwable?>()

        private val writeLock = Any()
        private var activeFeatures: Int =
            Feature.PING or Feature.KEY or Feature.POWER or Feature.VOLUME or Feature.APP_LINK or
                (if (config.enableIme) Feature.IME else 0)

        @Volatile var imeCounter = 0
        @Volatile var imeFieldCounter = 0
        private var hasImeCounter = false
        private var hasImeFieldCounter = false

        fun close(cause: Throwable?) {
            closed.complete(cause)
            connection.close()
            synchronized(stateLock) {
                if (session === this && _connectionState.value != ConnectionState.PAIRING_REQUIRED) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
            }
        }

        /** Blocking. */
        fun send(msg: RemoteMessage, log: Boolean = true) {
            if (closed.isCompleted) throw ConnectionClosedException("Connection has been lost")
            if (log) log { "Sending: $msg" }
            try {
                synchronized(writeLock) { Framing.write(connection.output, msg.encode()) }
            } catch (e: IOException) {
                close(e)
                throw ConnectionClosedException("Connection has been lost", e)
            }
        }

        /** Blocking; returns when the connection is gone. */
        fun readLoop() {
            var cause: Throwable? = null
            try {
                // No message from the TV for this long means the connection is dead: the TV
                // pings every 5 seconds when idle.
                connection.setReadTimeout(config.idleTimeoutMillis)
                while (true) {
                    val raw = Framing.read(connection.input) ?: break
                    handle(raw)
                }
            } catch (e: SocketTimeoutException) {
                cause = IOException("Closed idle connection", e)
            } catch (e: ConnectionClosedException) {
                cause = e.cause
            } catch (e: Exception) {
                cause = e
            } finally {
                close(cause)
            }
        }

        private fun handle(raw: ByteArray) {
            val msg = try {
                RemoteMessage.decode(raw)
            } catch (e: ProtoException) {
                log { "Couldn't parse as RemoteMessage. $e" }
                inboundListener?.let { runCatching { it(null, raw) } }
                return
            }
            inboundListener?.let { runCatching { it(msg, raw) } }
            if (msg.remotePingRequest == null) log { "Received: $msg" }

            when {
                msg.remoteConfigure != null -> {
                    val cfg = msg.remoteConfigure
                    val info = cfg.deviceInfo ?: RemoteDeviceInfo()
                    _deviceInfo.value = DeviceInfo(manufacturer = info.vendor, model = info.model, swVersion = info.appVersion)
                    val supported = cfg.code1
                    if (supported and Feature.KEY == 0) log { "Device doesn't support sending keys. $ERROR_SUGGESTION" }
                    if (supported and Feature.APP_LINK == 0) log { "Device doesn't support sending app links. $ERROR_SUGGESTION" }
                    activeFeatures = activeFeatures and supported
                    send(
                        RemoteMessage(
                            remoteConfigure = RemoteConfigure(
                                code1 = activeFeatures,
                                deviceInfo = RemoteDeviceInfo(unknown1 = 1, unknown2 = "1", packageName = "atvremote", appVersion = "1.0.0"),
                            ),
                        ),
                    )
                }
                msg.remoteSetActive != null -> send(RemoteMessage(remoteSetActive = RemoteSetActive(activeFeatures)))
                msg.remoteImeKeyInject != null -> {
                    val inject = msg.remoteImeKeyInject
                    val field = inject.textFieldStatus?.counterField ?: 0
                    if (field != 0 && field != imeFieldCounter) _textFieldsFocused.update { it + 1 }
                    imeCounter = inject.appInfo?.counter ?: 0
                    imeFieldCounter = field
                    hasImeCounter = imeCounter != 0
                    hasImeFieldCounter = imeFieldCounter != 0
                    // Publish the foreground app after the IME counters and focused-field count, so anyone
                    // waiting on currentApp already sees the updated counters from the same message.
                    _currentApp.value = inject.appInfo?.appPackage ?: ""
                }
                msg.remoteImeShowRequest != null -> {
                    msg.remoteImeShowRequest.remoteTextFieldStatus?.let {
                        imeFieldCounter = it.counterField
                        hasImeFieldCounter = true
                    }
                    _textFieldsFocused.update { it + 1 }
                }
                msg.remoteImeBatchEdit != null -> {
                    if (!hasImeCounter) imeCounter = msg.remoteImeBatchEdit.imeCounter
                    if (!hasImeFieldCounter) imeFieldCounter = msg.remoteImeBatchEdit.fieldCounter
                }
                msg.remoteSetVolumeLevel != null -> {
                    val v = msg.remoteSetVolumeLevel
                    _volumeInfo.value = VolumeInfo(level = v.volumeLevel, max = v.volumeMax, muted = v.volumeMuted)
                }
                msg.remoteStart != null -> {
                    _isOn.value = msg.remoteStart.started
                    started.complete(Unit)
                }
                msg.remotePingRequest != null ->
                    send(RemoteMessage(remotePingResponse = RemotePingResponse(msg.remotePingRequest.val1)), log = false)
                msg.remoteError != null -> log { "Received an error from the device: ${msg.remoteError}" }
                else -> log { "Unhandled: $msg" }
            }
        }
    }

    // ---------------------------------------------------------------- plumbing

    private suspend fun openConnection(id: TlsIdentity, port: Int, mapError: (IOException) -> AndroidTvException): TlsConnection {
        val plain = Socket()
        return try {
            blocking(onCancel = { runCatching { plain.close() } }) {
                TlsConnection.open(plain, id, host, port, config.connectTimeoutMillis)
            }
        } catch (e: IOException) {
            log { "Couldn't connect to $host:$port. Error: $e" }
            throw mapError(e)
        } catch (e: IllegalArgumentException) { // e.g. port out of range
            throw mapError(IOException(e))
        }
    }

    private fun IOException.describe(port: Int) = "Couldn't connect to $host:$port (${this.message ?: this::class.simpleName})"

    /**
     * Runs blocking socket work on [ioDispatcher]. Blocking reads can't be interrupted, so when
     * the caller is cancelled [onCancel] closes the socket, which makes them fail right away.
     */
    private suspend fun <T> blocking(onCancel: () -> Unit, block: () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) onCancel()
            }
        }
        try {
            withContext(ioDispatcher) { block() }
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    private inline fun log(message: () -> String) {
        logger?.let { sink -> runCatching { sink(message()) } }
    }

    /** Feature bits negotiated in `remote_configure.code1` / `remote_set_active.active`. */
    internal object Feature {
        const val PING = 1 shl 0
        const val KEY = 1 shl 1
        const val IME = 1 shl 2
        const val VOICE = 1 shl 3
        const val UNKNOWN_1 = 1 shl 4
        const val POWER = 1 shl 5
        const val VOLUME = 1 shl 6
        const val APP_LINK = 1 shl 9
    }

    private companion object {
        const val ERROR_SUGGESTION =
            "Try clearing the storage of the Android TV Remote Service system app. " +
                "On the Android TV device, go to Settings > Apps > See all apps > Show system apps. " +
                "Then, select Android TV Remote Service > Storage > Clear data/storage."
    }
}
