package dev.privateassistant.androidtv

import dev.privateassistant.androidtv.proto.Framing
import dev.privateassistant.androidtv.proto.OuterMessage
import dev.privateassistant.androidtv.proto.PoloConfiguration
import dev.privateassistant.androidtv.proto.PoloEncoding
import dev.privateassistant.androidtv.proto.PoloOptions
import dev.privateassistant.androidtv.proto.PoloPairingRequest
import dev.privateassistant.androidtv.proto.PoloPairingRequestAck
import dev.privateassistant.androidtv.proto.PoloSecret
import dev.privateassistant.androidtv.proto.ProtoException
import dev.privateassistant.androidtv.proto.ProtoReader
import dev.privateassistant.androidtv.proto.ProtoWriter
import dev.privateassistant.androidtv.proto.RemoteAppInfo
import dev.privateassistant.androidtv.proto.RemoteAppLinkLaunchRequest
import dev.privateassistant.androidtv.proto.RemoteConfigure
import dev.privateassistant.androidtv.proto.RemoteDeviceInfo
import dev.privateassistant.androidtv.proto.RemoteEditInfo
import dev.privateassistant.androidtv.proto.RemoteError
import dev.privateassistant.androidtv.proto.RemoteImeBatchEdit
import dev.privateassistant.androidtv.proto.RemoteImeKeyInject
import dev.privateassistant.androidtv.proto.RemoteImeObject
import dev.privateassistant.androidtv.proto.RemoteImeShowRequest
import dev.privateassistant.androidtv.proto.RemoteKeyInject
import dev.privateassistant.androidtv.proto.RemoteMessage
import dev.privateassistant.androidtv.proto.RemotePingRequest
import dev.privateassistant.androidtv.proto.RemotePingResponse
import dev.privateassistant.androidtv.proto.RemoteSetActive
import dev.privateassistant.androidtv.proto.RemoteSetVolumeLevel
import dev.privateassistant.androidtv.proto.RemoteStart
import dev.privateassistant.androidtv.proto.RemoteTextFieldStatus
import dev.privateassistant.androidtv.proto.RemoteVoiceBegin
import dev.privateassistant.androidtv.proto.RemoteVoiceEnd
import dev.privateassistant.androidtv.proto.RemoteVoicePayload
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

fun String.hexBytes(): ByteArray = ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/**
 * Byte-exact vectors. The expected bytes were produced with Google's Python protobuf runtime
 * from the descriptors embedded in androidtvremote2 0.3.3 (polo_pb2.py, remotemessage_pb2.py),
 * building the same messages the reference's pairing.py / remote.py and its tests build.
 */
class ProtoCodecTest {
    private val hex6 = PoloEncoding(PoloEncoding.TYPE_HEXADECIMAL, 6)
    private val secretHash = "1688846fd5cafaa650e862e17f7f3cc1665c0b7ff5e5f0e4793609cda38ba22d"

    private val poloVectors: List<Pair<String, OuterMessage>> = listOf(
        "080210c80152130a0961747672656d6f74651206707974657374" to
            OuterMessage(pairingRequest = PoloPairingRequest(serviceName = "atvremote", clientName = "pytest")),
        "080210c8015a080a06545620426f78" to OuterMessage(pairingRequestAck = PoloPairingRequestAck("TV Box")),
        "080210c8015a00" to OuterMessage(pairingRequestAck = PoloPairingRequestAck()),
        "080210c801a201080a04080310061801" to
            OuterMessage(options = PoloOptions(inputEncodings = listOf(hex6), preferredRole = PoloOptions.ROLE_INPUT)),
        "080210c801f201080a04080310061001" to
            OuterMessage(configuration = PoloConfiguration(encoding = hex6, clientRole = PoloOptions.ROLE_INPUT)),
        "080210c801fa0100" to OuterMessage(configurationAck = true),
        "080210c801c202220a20$secretHash" to OuterMessage(secret = PoloSecret(secretHash.hexBytes())),
        "080210c801ca02220a20" + "00".repeat(32) to OuterMessage(secretAck = PoloSecret(ByteArray(32))),
        "0802109203" to OuterMessage(status = OuterMessage.STATUS_BAD_SECRET),
    )

    private val remoteVectors: List<Pair<String, RemoteMessage>> = listOf(
        // What the client answers to remote_configure (features 615 = PING|KEY|IME|POWER|VOLUME|APP_LINK).
        "0a1c08e704121718012201312a0961747672656d6f74653205312e302e30" to RemoteMessage(
            remoteConfigure = RemoteConfigure(
                615, RemoteDeviceInfo(unknown1 = 1, unknown2 = "1", packageName = "atvremote", appVersion = "1.0.0"),
            ),
        ),
        "0a4c08ee0412470a0a4d6954562d415946523012065869616f6d691801220231322a24636f6d2e676f6f676c652e616e64726f69642e74762e72656d6f74652e736572766963653205362e352e31" to
            RemoteMessage(
                remoteConfigure = RemoteConfigure(
                    622,
                    RemoteDeviceInfo("MiTV-AYFR0", "Xiaomi", 1, "12", "com.google.android.tv.remote.service", "6.5.1"),
                ),
            ),
        "120308e704" to RemoteMessage(remoteSetActive = RemoteSetActive(615)),
        "420408071001" to RemoteMessage(remotePingRequest = RemotePingRequest(7, 1)),
        "4a020807" to RemoteMessage(remotePingResponse = RemotePingResponse(7)),
        "4a0b08ffffffffffffffffff01" to RemoteMessage(remotePingResponse = RemotePingResponse(-1)),
        "5204081a1003" to RemoteMessage(remoteKeyInject = RemoteKeyInject(KeyCode.POWER.code, KeyDirection.SHORT.code)),
        "520508e0011001" to RemoteMessage(remoteKeyInject = RemoteKeyInject(KeyCode.WAKEUP.code, KeyDirection.START_LONG.code)),
        "5200" to RemoteMessage(remoteKeyInject = RemoteKeyInject()),
        "d2051f0a1d68747470733a2f2f7777772e6e6574666c69782e636f6d2f7469746c65" to
            RemoteMessage(remoteAppLinkLaunchRequest = RemoteAppLinkLaunchRequest("https://www.netflix.com/title")),
        "d205260a246d61726b65743a2f2f6c61756e63683f69643d636f6d2e6e6574666c69782e6e696e6a61" to
            RemoteMessage(remoteAppLinkLaunchRequest = RemoteAppLinkLaunchRequest("market://launch?id=com.netflix.ninja")),
        "aa0116080510091a100801120c080510051a0668c3a96c6c6f" to RemoteMessage(
            remoteImeBatchEdit = RemoteImeBatchEdit(5, 9, listOf(RemoteEditInfo(1, RemoteImeObject(5, 5, "héllo")))),
        ),
        "a201390a2a08035207596f7554756265621d636f6d2e676f6f676c652e616e64726f69642e796f75747562652e7476120b0804120361626318032003" to
            RemoteMessage(
                remoteImeKeyInject = RemoteImeKeyInject(
                    RemoteAppInfo(counter = 3, label = "YouTube", appPackage = "com.google.android.youtube.tv"),
                    RemoteTextFieldStatus(counterField = 4, value = "abc", start = 3, end = 3),
                ),
            ),
        "b201041202080b" to RemoteMessage(remoteImeShowRequest = RemoteImeShowRequest(RemoteTextFieldStatus(counterField = 11))),
        "9203121a0a4d6954562d4159465230306438254001" to RemoteMessage(
            remoteSetVolumeLevel = RemoteSetVolumeLevel(playerModel = "MiTV-AYFR0", volumeMax = 100, volumeLevel = 37, volumeMuted = true),
        ),
        "c202020801" to RemoteMessage(remoteStart = RemoteStart(true)),
        "c20200" to RemoteMessage(remoteStart = RemoteStart(false)),
        "1a080801120452020803" to
            RemoteMessage(remoteError = RemoteError(true, RemoteMessage(remoteKeyInject = RemoteKeyInject(KeyCode.HOME.code)))),
        "f20105084d120178" to RemoteMessage(remoteVoiceBegin = RemoteVoiceBegin(77, "x")),
        "fa0107084d1203010203" to RemoteMessage(remoteVoicePayload = RemoteVoicePayload(77, byteArrayOf(1, 2, 3))),
        "820202084d" to RemoteMessage(remoteVoiceEnd = RemoteVoiceEnd(77)),
    )

    @Test
    fun poloMessagesEncodeByteExact() {
        for ((hex, msg) in poloVectors) assertEquals(hex, msg.encode().hex(), msg.toString())
    }

    @Test
    fun poloMessagesDecodeAndRoundTrip() {
        for ((hex, msg) in poloVectors) {
            assertEquals(msg, OuterMessage.decode(hex.hexBytes()))
            assertEquals(msg, OuterMessage.decode(msg.encode()))
        }
    }

    @Test
    fun remoteMessagesEncodeByteExact() {
        for ((hex, msg) in remoteVectors) assertEquals(hex, msg.encode().hex(), msg.toString())
    }

    @Test
    fun remoteMessagesDecodeAndRoundTrip() {
        for ((hex, msg) in remoteVectors) {
            assertEquals(msg, RemoteMessage.decode(hex.hexBytes()))
            assertEquals(msg, RemoteMessage.decode(msg.encode()))
        }
    }

    @Test
    fun emptyRemoteMessageIsZeroBytesAndEmptySubMessagesKeepPresence() {
        assertEquals(0, RemoteMessage().encode().size)
        assertEquals(RemoteMessage(), RemoteMessage.decode(ByteArray(0)))
        val flags = RemoteMessage(remoteAdjustVolumeLevel = true, remoteSetPreferredAudioDevice = true, remoteResetPreferredAudioDevice = true)
        assertEquals("9a0300e20300ea0300", flags.encode().hex())
        assertEquals(flags, RemoteMessage.decode(flags.encode()))
    }

    @Test
    fun outerMessageDefaultsWhenFieldsAreMissing() {
        // proto2 defaults: protocol_version 1, status STATUS_OK (first enum value).
        val msg = OuterMessage.decode(ByteArray(0))
        assertEquals(1, msg.protocolVersion)
        assertEquals(OuterMessage.STATUS_OK, msg.status)
    }

    @Test
    fun varintEncoding() {
        fun enc(v: Long) = ProtoWriter().apply { rawVarint(v) }.toByteArray().hex()
        assertEquals("00", enc(0))
        assertEquals("7f", enc(127))
        assertEquals("8001", enc(128))
        assertEquals("ac02", enc(300))
        assertEquals("ffffffff0f", enc(0xFFFFFFFFL))
        assertEquals("ffffffffffffffffff01", enc(-1))
        for (v in longArrayOf(0, 1, 127, 128, 300, 16383, 16384, Int.MAX_VALUE.toLong(), Long.MAX_VALUE, -1, Long.MIN_VALUE)) {
            assertEquals(v, ProtoReader(ProtoWriter().apply { rawVarint(v) }.toByteArray()).readVarint())
        }
    }

    @Test
    fun uint32AboveIntMaxAndNegativeInt32() {
        val w = ProtoWriter().apply { uint32(1, -1); int32(2, -2) }.toByteArray()
        assertEquals("08ffffffff0f10feffffffffffffffff01", w.hex())
        val r = ProtoReader(w)
        assertEquals(1, r.nextField()); assertEquals(-1, r.readInt32())
        assertEquals(2, r.nextField()); assertEquals(-2, r.readInt32())
        assertEquals(0, r.nextField())
    }

    @Test
    fun unknownFieldsOfEveryWireTypeAreSkipped() {
        // field 100 varint, 101 fixed64, 102 length-delimited, 103 fixed32, then remote_start.
        val unknown = "a00601" + "a906" + "0102030405060708" + "b206" + "03616263" + "bd06" + "01020304"
        val msg = RemoteMessage.decode((unknown + "c202020801").hexBytes())
        assertEquals(RemoteMessage(remoteStart = RemoteStart(true)), msg)
        // Unknown fields inside a nested message.
        assertEquals(RemoteStart(true), RemoteStart.decode("0801a00601".hexBytes()))
    }

    @Test
    fun malformedInputThrowsProtoException() {
        assertFailsWith<ProtoException> { RemoteMessage.decode("03ffff".hexBytes().copyOfRange(1, 3)) }
        assertFailsWith<ProtoException> { RemoteMessage.decode("c20205".hexBytes()) } // length beyond the buffer
        assertFailsWith<ProtoException> { RemoteMessage.decode("c2".hexBytes()) } // truncated tag
        assertFailsWith<ProtoException> { RemoteMessage.decode("c00200".hexBytes()) } // wrong wire type
        assertFailsWith<ProtoException> { RemoteMessage.decode("00".hexBytes()) } // field number 0
        assertFailsWith<ProtoException> { ProtoReader("ff".repeat(11).hexBytes()).readVarint() }
        assertFailsWith<ProtoException> { OuterMessage.decode("ffffff".hexBytes()) }
    }

    // ---- stream framing (the reference's test_base.py)

    private val bodies = listOf("5204081a1003".hexBytes(), ByteArray(0), ByteArray(300) { it.toByte() }, "c202020801".hexBytes())

    private fun readAll(input: InputStream): List<ByteArray> = generateSequence { Framing.read(input) }.toList()

    private fun assertBodies(actual: List<ByteArray>) {
        assertEquals(bodies.size, actual.size)
        bodies.zip(actual).forEach { (e, a) -> assertContentEquals(e, a) }
    }

    @Test
    fun frameIsLengthPrefixed() {
        assertEquals("065204081a1003", Framing.frame(bodies[0]).hex())
        assertEquals("ac02", Framing.frame(bodies[2]).copyOfRange(0, 2).hex())
    }

    @Test
    fun multipleMessagesInOneRead() {
        val data = bodies.map { Framing.frame(it) }.reduce { a, b -> a + b }
        assertBodies(readAll(ByteArrayInputStream(data)))
    }

    @Test
    fun messagesSplitAtArbitraryPoints() {
        val data = bodies.map { Framing.frame(it) }.reduce { a, b -> a + b }
        for (chunk in listOf(1, 2, 3, 7, 64)) {
            // A stream that returns at most `chunk` bytes per read, splitting varints and bodies.
            val input = object : InputStream() {
                val inner = ByteArrayInputStream(data)
                override fun read(): Int = inner.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, chunk))
            }
            assertBodies(readAll(input))
        }
    }

    @Test
    fun cleanEndOfStreamReturnsNull() {
        assertNull(Framing.read(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun endOfStreamInsideAMessageThrows() {
        assertFailsWith<EOFException> { Framing.read(ByteArrayInputStream("03ffff".hexBytes())) }
        assertFailsWith<EOFException> { Framing.read(ByteArrayInputStream("ac".hexBytes())) }
    }

    @Test
    fun corruptLengthVarintThrows() {
        assertFailsWith<ProtoException> { Framing.read(ByteArrayInputStream(ByteArray(11) { 0xFF.toByte() })) }
        assertFailsWith<ProtoException> { Framing.read(ByteArrayInputStream("ffffffff7f".hexBytes())) } // 32 GB
    }

    @Test
    fun undecodableBodyIsDeliveredAsAFrameButFailsToParse() {
        // The reference's b"\x03\xff\xff\xff": framing is fine, the body isn't a message.
        val body = Framing.read(ByteArrayInputStream("03ffffff".hexBytes()))!!
        assertTrue(body.size == 3)
        assertFailsWith<ProtoException> { RemoteMessage.decode(body) }
    }
}
