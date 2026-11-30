package dev.privateassistant.androidtv

import dev.privateassistant.androidtv.FakeTv.Companion.await
import dev.privateassistant.androidtv.proto.RemoteError
import dev.privateassistant.androidtv.proto.RemoteImeBatchEdit
import dev.privateassistant.androidtv.proto.RemoteImeShowRequest
import dev.privateassistant.androidtv.proto.RemoteMessage
import dev.privateassistant.androidtv.proto.RemoteSetVolumeLevel
import dev.privateassistant.androidtv.proto.RemoteStart
import dev.privateassistant.androidtv.proto.RemoteTextFieldStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The client against [FakeTv] over real TLS sockets on localhost. */
class AndroidTvRemoteEndToEndTest {
    private val tvs = CopyOnWriteArrayList<FakeTv>()
    private val remotes = CopyOnWriteArrayList<AndroidTvRemote>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = CopyOnWriteArrayList<String>()

    private fun fakeTv(tlsProtocol: String? = null) = FakeTv(tlsProtocol).also { tvs += it }

    private fun remote(
        tv: FakeTv,
        store: CertificateStore = InMemoryCertificateStore(TestCerts.client),
        config: AndroidTvConfig = AndroidTvConfig(),
    ) = AndroidTvRemote(
        host = tv.host,
        certificateStore = store,
        clientName = "unit test client",
        config = config.copy(apiPort = tv.apiPort, pairPort = tv.pairPort),
    ).also {
        it.logger = { line -> log += line }
        remotes += it
    }

    /** A remote whose certificate the TV already knows. */
    private fun pairedRemote(tv: FakeTv, config: AndroidTvConfig = AndroidTvConfig()): AndroidTvRemote {
        tv.pair(TestCerts.client)
        return remote(tv, config = config)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        remotes.forEach { it.close() }
        tvs.forEach { it.close() }
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private suspend fun <T> StateFlow<T>.awaitValue(expected: T) {
        try {
            withTimeout(10_000) { first { it == expected } }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("expected $expected but the value stayed $value\n" + log.takeLast(20).joinToString("\n"))
        }
    }

    // ------------------------------------------------------------ pairing

    @Test
    fun pairWithTheCorrectCodeThenConnect() = test {
        val tv = fakeTv()
        val store = InMemoryCertificateStore()
        val remote = remote(tv, store)

        // Not paired, no certificate yet.
        assertFailsWith<InvalidAuthException> { remote.connect() }
        assertEquals(ConnectionState.PAIRING_REQUIRED, remote.connectionState.value)
        assertNull(store.load())

        remote.startPairing()
        val generated = assertNotNull(store.load(), "startPairing generates and stores the certificate")
        assertEquals("CN=unit test client", Pem.parseCertificate(generated.certificatePem).subjectX500Principal.name)
        assertEquals("unit test client", tv.pairingClientNames.await())
        val code = tv.shownCodes.await()
        assertFalse(tv.isPaired(generated))

        remote.finishPairing(code)
        assertTrue(tv.isPaired(generated))
        assertEquals(ConnectionState.DISCONNECTED, remote.connectionState.value)

        remote.connect()
        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
        assertEquals(generated, store.load(), "the certificate is not regenerated")
    }

    @Test
    fun lowerCaseCodeWithWhitespaceIsAccepted() = test {
        val tv = fakeTv()
        val remote = remote(tv)
        remote.startPairing()
        remote.finishPairing(" " + tv.shownCodes.await().lowercase() + "\n")
        assertTrue(tv.isPaired(TestCerts.client))
    }

    @Test
    fun mistypedCodeIsRejectedLocallyAndCanBeCorrected() = test {
        val tv = fakeTv()
        val remote = remote(tv)
        remote.startPairing()
        val code = tv.shownCodes.await()

        assertTrue("exactly 6" in assertFailsWith<InvalidAuthException> { remote.finishPairing("123") }.message!!)
        assertTrue("hex" in assertFailsWith<InvalidAuthException> { remote.finishPairing("XYZXYZ") }.message!!)
        // Wrong check byte: the first two digits don't match the hash of the rest.
        val wrongCheck = "%02X".format((code.substring(0, 2).toInt(16) + 1) and 0xFF) + code.substring(2)
        assertTrue("Unexpected hash" in assertFailsWith<InvalidAuthException> { remote.finishPairing(wrongCheck) }.message!!)
        assertFalse(tv.isPaired(TestCerts.client))

        // The pairing connection is still open: the right code works.
        assertTrue(remote.isPairing)
        remote.finishPairing(code)
        assertFalse(remote.isPairing)
        assertTrue(tv.isPaired(TestCerts.client))
    }

    @Test
    fun codeThatPassesTheLocalCheckButIsWrongIsRejectedByTheTv() = test {
        val tv = fakeTv()
        val remote = remote(tv)
        remote.startPairing()
        tv.shownCodes.await()
        // A self-consistent code for another nonce: the local check byte matches, the secret doesn't.
        val other = PairingSecret.codeForNonce(
            Pem.parseCertificate(TestCerts.client.certificatePem), tv.certificate, "1234",
        )
        val ex = assertFailsWith<InvalidAuthException> { remote.finishPairing(other) }
        assertTrue("rejected" in ex.message!!, ex.message)
        assertFalse(tv.isPaired(TestCerts.client))
        assertFalse(remote.isPairing)
        // The TV closed the pairing: it has to be started again.
        assertFailsWith<ConnectionClosedException> { remote.finishPairing(other) }
        assertFailsWith<InvalidAuthException> { remote.connect() }
    }

    @Test
    fun cancelOnTheTvClosesThePairing() = test {
        val tv = fakeTv()
        tv.cancelPairingAfterCode = true
        val remote = remote(tv)
        remote.startPairing()
        val code = tv.shownCodes.await()
        assertFailsWith<ConnectionClosedException> { remote.finishPairing(code) }
        assertFalse(tv.isPaired(TestCerts.client))
    }

    @Test
    fun finishPairingWithoutStartPairingFails() = test {
        val remote = remote(fakeTv())
        assertFailsWith<ConnectionClosedException> { remote.finishPairing("123456") }
        remote.startPairing()
        remote.disconnect()
        assertFailsWith<ConnectionClosedException> { remote.finishPairing("123456") }
    }

    @Test
    fun pairingTimesOutWhenTheTvDoesNotAnswer() = test {
        val tv = fakeTv()
        tv.silentPairing = true
        val remote = remote(tv, config = AndroidTvConfig(pairingTimeoutMillis = 300))
        val ex = assertFailsWith<ConnectionClosedException> { remote.startPairing() }
        assertTrue("No response" in ex.message!!, ex.message)
    }

    @Test
    fun startPairingCannotConnectToAClosedPort() = test {
        val tv = fakeTv()
        val freePort = ServerSocket(0).use { it.localPort }
        val remote = AndroidTvRemote(tv.host, InMemoryCertificateStore(), config = AndroidTvConfig(pairPort = freePort, apiPort = freePort))
            .also { remotes += it }
        assertFailsWith<CannotConnectException> { remote.startPairing() }
        assertFailsWith<CannotConnectException> { remote.connect() }
        assertEquals(ConnectionState.DISCONNECTED, remote.connectionState.value)
        assertFailsWith<CannotConnectException> { remote.getNameAndMac() }
    }

    @Test
    fun nameAndMacComeFromTheTvCertificate() = test {
        val remote = remote(fakeTv())
        assertEquals(TvIdentity("Fake TV", "AA:BB:CC:DD:EE:FF"), remote.getNameAndMac())
    }

    @Test
    fun startPairingReadsTheTvNameWithoutAnEarlierCertificate() = test {
        val tv = fakeTv()
        val remote = remote(tv, store = InMemoryCertificateStore())
        remote.startPairing()
        assertEquals(TvIdentity("Fake TV", "AA:BB:CC:DD:EE:FF"), remote.pairingTvIdentity)
        assertTrue(remote.isPairing)
    }

    // ------------------------------------------------------------ remote session

    @Test
    fun connectNegotiatesAndReportsState() = test {
        val tv = fakeTv()
        tv.currentApp = "com.netflix.ninja"
        tv.volume = 7
        val remote = pairedRemote(tv)
        assertNull(remote.isOn.value)
        assertNull(remote.deviceInfo.value)

        remote.connect()

        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
        assertTrue(remote.isConnected)
        assertEquals(true, remote.isOn.value)
        assertEquals(DeviceInfo(manufacturer = "FakeCorp", model = "Fake Box S", swVersion = "6.5.1"), remote.deviceInfo.value)
        remote.volumeInfo.awaitValue(VolumeInfo(level = 7, max = 15, muted = false))
        remote.currentApp.awaitValue("com.netflix.ninja")

        // The client's side of the handshake, as the reference sends it: features are the
        // intersection of ours (615) and the TV's (622) = 614, in both configure and set_active.
        val configure = tv.clientConfigures.await()
        assertEquals(614, configure.code1)
        val info = assertNotNull(configure.deviceInfo)
        assertEquals(1, info.unknown1)
        assertEquals("1", info.unknown2)
        assertEquals("atvremote", info.packageName)
        assertEquals("1.0.0", info.appVersion)
        assertEquals(614, tv.clientSetActives.await())
        assertEquals(0, tv.rejectedHandshakes.get())
    }

    @Test
    fun imeCanBeDisabled() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv, AndroidTvConfig(enableIme = false))
        remote.connect()
        assertEquals(614 and 4.inv(), tv.clientConfigures.await().code1)
    }

    @Test
    fun unpairedCertificateIsInvalidAuth() = test {
        for (protocol in listOf("TLSv1.3", "TLSv1.2")) {
            val tv = fakeTv(protocol)
            val remote = remote(tv) // has a certificate, but the TV doesn't know it
            val ex = assertFailsWith<InvalidAuthException>(protocol) { remote.connect() }
            assertTrue("pair" in ex.message!!)
            assertEquals(ConnectionState.PAIRING_REQUIRED, remote.connectionState.value, protocol)
            assertTrue(tv.rejectedHandshakes.get() >= 1)
            assertEquals(0, tv.remoteConnections.get())
            assertFailsWith<ConnectionClosedException> { remote.sendKey(KeyCode.HOME) }
        }
    }

    @Test
    fun connectionClosedBeforeStartIsConnectionClosed() = test {
        val tv = fakeTv()
        tv.closeInsteadOfStart = true
        val remote = pairedRemote(tv)
        assertFailsWith<ConnectionClosedException> { remote.connect() }
        assertEquals(ConnectionState.DISCONNECTED, remote.connectionState.value)
    }

    @Test
    fun keysAreSentWithDirections() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()

        remote.sendKey(KeyCode.DPAD_CENTER)
        tv.keys.await().let { assertEquals(23 to 3, it.keyCode to it.direction) }
        remote.sendKey(KeyCode.HOME, KeyDirection.START_LONG)
        remote.sendKey(KeyCode.HOME, KeyDirection.END_LONG)
        tv.keys.await().let { assertEquals(3 to 1, it.keyCode to it.direction) }
        tv.keys.await().let { assertEquals(3 to 2, it.keyCode to it.direction) }
        remote.sendKeyCode(999)
        assertEquals(999, tv.keys.await().keyCode)

        val started = System.nanoTime()
        remote.longPress(KeyCode.BACK, holdMillis = 150)
        tv.keys.await().let { assertEquals(4 to 1, it.keyCode to it.direction) }
        tv.keys.await().let { assertEquals(4 to 2, it.keyCode to it.direction) }
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 150)
    }

    @Test
    fun powerKeyTogglesIsOn() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        remote.isOn.awaitValue(true)
        remote.sendKey(KeyCode.POWER)
        remote.isOn.awaitValue(false)
        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
        remote.sendKey(KeyCode.POWER)
        remote.isOn.awaitValue(true)
    }

    @Test
    fun tvInStandbyConnectsWithIsOnFalse() = test {
        val tv = fakeTv()
        tv.isOn = false
        val remote = pairedRemote(tv)
        remote.connect() // remote_start(started=false) still completes the connect
        assertEquals(false, remote.isOn.value)
        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
    }

    @Test
    fun appLinksAndAppIds() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        remote.launchApp("https://www.netflix.com/title")
        assertEquals("https://www.netflix.com/title", tv.appLinks.await())
        remote.launchApp("com.google.android.youtube.tv")
        assertEquals("market://launch?id=com.google.android.youtube.tv", tv.appLinks.await())
        remote.launchApp(AppLink("Plex", "plex://", "com.plexapp.android"))
        assertEquals("plex://", tv.appLinks.await())

        tv.currentApp = "com.plexapp.android"
        tv.broadcast(tv.appMessage())
        remote.currentApp.awaitValue("com.plexapp.android")
    }

    @Test
    fun inboundListenerSeesEveryMessageFromTheTv() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        val seen = CopyOnWriteArrayList<RemoteMessage?>()
        remote.inboundListener = { msg, raw -> assertTrue(raw.isNotEmpty()); seen += msg }
        remote.connect()
        tv.broadcast(tv.appMessage())
        remote.currentApp.awaitValue(tv.currentApp)
        assertTrue(seen.any { it?.remoteConfigure != null }, "the handshake's remote_configure")
        assertTrue(seen.any { it?.remoteImeKeyInject != null }, "the current app's remote_ime_key_inject")
    }

    @Test
    fun textIsSentWithTheFocusedFieldsCounters() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        remote.currentApp.awaitValue(tv.currentApp) // ime_key_inject carried counters 3 and 4

        remote.sendText("héllo 😀")
        val edit = tv.textEdits.await()
        assertEquals(3, edit.imeCounter)
        assertEquals(4, edit.fieldCounter)
        val info = edit.editInfo.single()
        assertEquals(1, info.insert)
        val obj = assertNotNull(info.textFieldStatus)
        assertEquals("héllo 😀", obj.value)
        assertEquals(7, obj.start, "length in code points, like Python's len()")
        assertEquals(7, obj.end)

        // remote_ime_show_request moves to another field.
        tv.broadcast(RemoteMessage(remoteImeShowRequest = RemoteImeShowRequest(RemoteTextFieldStatus(counterField = 11))))
        tv.ping(1); tv.pongs.await() // processed in order: the show request has been handled
        remote.sendText("a")
        assertEquals(3 to 11, tv.textEdits.await().let { it.imeCounter to it.fieldCounter })

        assertFailsWith<IllegalArgumentException> { remote.sendText("") }
    }

    @Test
    fun imeBatchEditCountersAreUsedOnlyWhenKeyInjectHadNone() = test {
        val tv = fakeTv()
        tv.imeCounter = 0
        tv.imeFieldCounter = 0
        val remote = pairedRemote(tv)
        remote.connect()
        remote.currentApp.awaitValue(tv.currentApp)
        tv.broadcast(RemoteMessage(remoteImeBatchEdit = RemoteImeBatchEdit(imeCounter = 21, fieldCounter = 22)))
        tv.ping(1); tv.pongs.await()
        remote.sendText("x")
        assertEquals(21 to 22, tv.textEdits.await().let { it.imeCounter to it.fieldCounter })

        // Once a key inject carried counters, batch edits no longer override them.
        tv.imeCounter = 5
        tv.imeFieldCounter = 6
        tv.broadcast(tv.appMessage())
        tv.broadcast(RemoteMessage(remoteImeBatchEdit = RemoteImeBatchEdit(imeCounter = 31, fieldCounter = 32)))
        tv.ping(2); tv.pongs.await()
        remote.sendText("y")
        assertEquals(5 to 6, tv.textEdits.await().let { it.imeCounter to it.fieldCounter })
    }

    @Test
    fun pingIsAnsweredWithTheSameValue() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        for (value in listOf(1, 2, 12345, -7, 0)) {
            tv.ping(value)
            assertEquals(value, tv.pongs.await())
        }
    }

    @Test
    fun volumeUpdatesAndSetVolume() = test {
        val tv = fakeTv()
        tv.volume = 10
        val remote = pairedRemote(tv)
        remote.connect()
        remote.volumeInfo.awaitValue(VolumeInfo(10, 15, false))

        remote.sendKey(KeyCode.VOLUME_MUTE)
        remote.volumeInfo.awaitValue(VolumeInfo(10, 15, true))

        assertTrue(remote.setVolume(13))
        assertEquals(13, tv.volume)
        assertEquals(13, remote.volumeInfo.value?.level)
        assertTrue(remote.setVolume(8))
        assertEquals(8, tv.volume)
        assertTrue(remote.setVolume(8), "already there")
        assertTrue(remote.setVolume(99), "clamped to max")
        assertEquals(15, tv.volume)

        // A TV that reports a volume but ignores the keys: give up instead of spinning.
        tv.volumeStep = 0
        tv.broadcast(RemoteMessage(remoteSetVolumeLevel = RemoteSetVolumeLevel(volumeMax = 15, volumeLevel = 15)))
        tv.keys.clear()
        assertFalse(remote.setVolume(3, stepTimeoutMillis = 200))
        assertEquals(1, tv.keys.size)
    }

    /** Ducking stops lowering the moment listening ends (TvDuck in the app). */
    @Test
    fun setVolumeStopsWhenToldTo() = test {
        val tv = fakeTv()
        tv.volume = 15
        val remote = pairedRemote(tv)
        remote.connect()
        remote.volumeInfo.awaitValue(VolumeInfo(15, 15, false))
        var steps = 0
        assertFalse(remote.setVolume(9, keepGoing = { steps++ < 2 }))
        assertEquals(13, tv.volume)
        assertEquals(13, remote.volumeInfo.value?.level)
        assertTrue(remote.setVolume(9, keepGoing = { true }))
        assertEquals(9, tv.volume)
    }

    @Test
    fun setVolumeWithoutVolumeInfoReturnsFalse() = test {
        val remote = pairedRemote(fakeTv())
        assertFalse(remote.setVolume(5))
    }

    @Test
    fun errorsAndUnknownMessagesFromTheTvAreTolerated() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        tv.broadcast(RemoteMessage(remoteError = RemoteError(true, RemoteMessage(remoteStart = RemoteStart(true)))))
        tv.broadcast(RemoteMessage(remoteAdjustVolumeLevel = true))
        tv.broadcast(RemoteMessage()) // empty frame
        tv.ping(9)
        assertEquals(9, tv.pongs.await())
        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
        assertTrue(log.any { "error from the device" in it })
    }

    @Test
    fun commandsWithoutConnectionFail() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        assertFailsWith<ConnectionClosedException> { remote.sendKey(KeyCode.HOME) }
        assertFailsWith<ConnectionClosedException> { remote.launchApp("plex://") }
        assertFailsWith<ConnectionClosedException> { remote.sendText("x") }
        remote.connect()
        remote.disconnect()
        assertEquals(ConnectionState.DISCONNECTED, remote.connectionState.value)
        assertNull(remote.isOn.value)
        assertFailsWith<ConnectionClosedException> { remote.sendKey(KeyCode.HOME) }
        remote.disconnect() // idempotent
        remote.connect() // and reusable
        remote.sendKey(KeyCode.HOME)
        assertEquals(3, tv.keys.await().keyCode)
    }

    @Test
    fun droppedConnectionIsNoticedWithoutReconnectLoop() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        tv.dropConnections()
        remote.connectionState.awaitValue(ConnectionState.DISCONNECTED)
        assertFailsWith<ConnectionClosedException> { remote.sendKey(KeyCode.HOME) }
        assertEquals(1, tv.remoteConnections.get())
    }

    @Test
    fun idleConnectionIsClosed() = test {
        val tv = fakeTv() // the fake never pings by itself
        val remote = pairedRemote(tv, AndroidTvConfig(idleTimeoutMillis = 400))
        remote.connect()
        remote.connectionState.awaitValue(ConnectionState.DISCONNECTED)
    }

    // ------------------------------------------------------------ reconnect loop

    @Test
    fun keepConnectedReconnectsAfterTheServerDropsTheConnection() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        val job = remote.keepConnected(scope)

        repeat(3) { round ->
            tv.volume = round
            tv.dropConnections()
            withTimeout(10_000) { while (tv.remoteConnections.get() < round + 2) delay(10) }
            remote.connectionState.awaitValue(ConnectionState.CONNECTED)
            remote.volumeInfo.awaitValue(VolumeInfo(round, 15, false))
            remote.sendKey(KeyCode.DPAD_DOWN)
            assertEquals(20, tv.keys.await().keyCode)
        }
        assertTrue(job.isActive)
        assertEquals(4, tv.remoteConnections.get())

        remote.disconnect()
        job.join()
        assertEquals(ConnectionState.DISCONNECTED, remote.connectionState.value)
        delay(300)
        assertEquals(4, tv.remoteConnections.get(), "no reconnect after disconnect()")
    }

    @Test
    fun keepConnectedMakesTheFirstConnectionAndBacksOffWhileTheTvIsUnreachable() = test {
        // Reserve a port, start with nothing listening on it.
        val tv = fakeTv()
        tv.pair(TestCerts.client)
        val deadPort = ServerSocket(0).use { it.localPort }
        val attempts = AtomicInteger()
        val unreachable = AndroidTvRemote(
            tv.host, InMemoryCertificateStore(TestCerts.client),
            config = AndroidTvConfig(apiPort = deadPort, reconnectInitialDelayMillis = 20, reconnectMaxDelayMillis = 80),
        ).also { remotes += it }
        unreachable.logger = { if ("Will retry" in it) attempts.incrementAndGet() }
        val job = unreachable.keepConnected(scope)
        withTimeout(10_000) { while (attempts.get() < 5) delay(10) }
        assertTrue(job.isActive, "keeps trying")
        job.cancelAndJoin()

        // Against a reachable TV the loop connects by itself.
        val remote = remote(tv)
        remote.keepConnected(scope)
        remote.connectionState.awaitValue(ConnectionState.CONNECTED)
        assertEquals(1, tv.remoteConnections.get())
    }

    @Test
    fun retryNowEndsTheReconnectWaitAtOnce() = test {
        // A loop that would wait a minute before reconnecting: a command, or the TV seen on the network, should not wait.
        val tv = fakeTv()
        val remote = pairedRemote(tv, AndroidTvConfig(reconnectInitialDelayMillis = 60_000, reconnectMaxDelayMillis = 60_000))
        remote.connect()
        remote.keepConnected(scope)
        tv.dropConnections()
        remote.connectionState.awaitValue(ConnectionState.DISCONNECTED)
        delay(300)
        assertEquals(1, tv.remoteConnections.get(), "still waiting")
        remote.retryNow()
        remote.connectionState.awaitValue(ConnectionState.CONNECTED)
        assertEquals(2, tv.remoteConnections.get())
        remote.sendKey(KeyCode.HOME)
        assertEquals(3, tv.keys.await().keyCode)
    }

    @Test
    fun keepConnectedStopsOnInvalidAuth() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        val invalidAuth = AtomicInteger()
        val job = remote.keepConnected(scope) { invalidAuth.incrementAndGet() }

        tv.forgetPairings() // e.g. the Android TV Remote Service's data was cleared
        tv.dropConnections()

        withTimeout(10_000) { job.join() }
        assertEquals(1, invalidAuth.get())
        assertEquals(ConnectionState.PAIRING_REQUIRED, remote.connectionState.value)
        assertEquals(1, tv.remoteConnections.get())

        // Pairing again fixes it.
        remote.startPairing()
        remote.finishPairing(tv.shownCodes.await())
        remote.connect()
        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
    }

    @Test
    fun cancellingTheScopeStopsTheLoopAndClosesTheConnection() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        val loopScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val job = remote.keepConnected(loopScope)
        remote.connectionState.awaitValue(ConnectionState.CONNECTED)

        loopScope.cancel()
        job.join()
        remote.connectionState.awaitValue(ConnectionState.DISCONNECTED)
        assertFailsWith<ConnectionClosedException> { remote.sendKey(KeyCode.HOME) }
        delay(300)
        assertEquals(1, tv.remoteConnections.get())
    }

    @Test
    fun callingKeepConnectedAgainReplacesTheLoopAndKeepsTheConnection() = test {
        val tv = fakeTv()
        val remote = pairedRemote(tv)
        remote.connect()
        val first = remote.keepConnected(scope)
        val second = remote.keepConnected(scope)
        first.join()
        assertTrue(second.isActive)
        assertEquals(ConnectionState.CONNECTED, remote.connectionState.value)
        remote.sendKey(KeyCode.HOME)
        assertEquals(3, tv.keys.await().keyCode)
        assertEquals(1, tv.remoteConnections.get())

        tv.dropConnections()
        withTimeout(10_000) { while (tv.remoteConnections.get() < 2) delay(10) }
        remote.connectionState.awaitValue(ConnectionState.CONNECTED)
        delay(300)
        assertEquals(2, tv.remoteConnections.get(), "only one loop reconnects")
    }

    @Test
    fun cancellingConnectClosesTheSocket() = test {
        val tv = fakeTv()
        tv.closeInsteadOfStart = false
        tv.features = 622
        // A TV that completes TLS but never sends anything: plain TCP listener that just holds the socket.
        ServerSocket(0).use { blackHole ->
            val remote = AndroidTvRemote(
                "127.0.0.1", InMemoryCertificateStore(TestCerts.client),
                config = AndroidTvConfig(apiPort = blackHole.localPort, connectTimeoutMillis = 30_000),
            ).also { remotes += it }
            val attempt = scope.async { runCatching { remote.connect() } }
            val accepted = blackHole.accept() // the TLS handshake now waits for a ServerHello forever
            delay(100)
            val started = System.nanoTime()
            attempt.cancelAndJoin()
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "cancellation doesn't wait for the timeout")
            accepted.soTimeout = 5_000
            // The client's socket was closed: reading its ClientHello ends with EOF.
            val buf = ByteArray(8192)
            while (true) { if (accepted.getInputStream().read(buf) < 0) break }
            accepted.close()
        }
    }
}
