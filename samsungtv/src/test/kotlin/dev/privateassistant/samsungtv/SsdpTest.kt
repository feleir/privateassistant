package dev.privateassistant.samsungtv

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SSDP: the M-SEARCH the tablet sends, the answers in the shape Samsung TVs give (`resources/samsung/ssdp-*.txt`,
 * fake uuids), and one search over UDP against a responder on localhost. Nothing is multicast.
 */
class SsdpTest {
    private val responder = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
    private val received = CopyOnWriteArrayList<String>()

    @AfterTest
    fun tearDown() = responder.close()

    @Test
    fun theSearchIsAStandardMSearch() {
        val text = Ssdp.search("urn:samsung.com:device:RemoteControlReceiver:1", mxSeconds = 2)
        assertEquals(
            "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
                "ST: urn:samsung.com:device:RemoteControlReceiver:1\r\n\r\n",
            text,
        )
        // What Samsung TVs answer: their remote's receiver, DIAL and the media renderer (docs/TV.md).
        assertEquals(
            listOf(
                "urn:samsung.com:device:RemoteControlReceiver:1",
                "urn:dial-multiscreen-org:service:dial:1",
                "urn:schemas-upnp-org:device:MediaRenderer:1",
            ),
            Ssdp.SAMSUNG_TARGETS,
        )
    }

    @Test
    fun aSamsungsAnswersAreRead() {
        val rcr = Ssdp.parse(FakeSamsungTv.fixture("ssdp-remote-control-receiver.txt"), from = "192.168.1.54")!!
        assertEquals("192.168.1.54", rcr.from)
        assertEquals("urn:samsung.com:device:RemoteControlReceiver:1", rcr.st)
        assertEquals("uuid:00000000-0000-0000-0000-000000000000", rcr.uuid)
        assertEquals("http://192.168.1.54:7678/nservice/", rcr.header("location"))
        assertTrue(rcr.looksLikeSamsung)

        val dmr = Ssdp.parse(FakeSamsungTv.fixture("ssdp-media-renderer.txt"), from = "192.168.1.54")!!
        assertEquals("urn:schemas-upnp-org:device:MediaRenderer:1", dmr.st)
        assertEquals("uuid:00000000-0000-0000-0000-0000000000d1", dmr.uuid)
        assertTrue(dmr.looksLikeSamsung)

        // Line ends as LF only (a fixture edited by hand) read the same.
        val lf = Ssdp.parse(FakeSamsungTv.fixture("ssdp-dial.txt").replace("\r\n", "\n"), from = "192.168.1.54")!!
        assertEquals("urn:dial-multiscreen-org:service:dial:1", lf.st)
    }

    @Test
    fun otherDevicesAndOtherMessagesAreTold() {
        // The Android TV box answers DIAL too: a sighting, which /api/v2/ will rule out.
        val box = Ssdp.parse(FakeSamsungTv.fixture("ssdp-android-tv-box-dial.txt"), from = "192.168.1.40")!!
        assertFalse(box.looksLikeSamsung)
        // A router's announcement is not an answer to the search.
        assertNull(Ssdp.parse(FakeSamsungTv.fixture("ssdp-router-notify.txt"), from = "192.168.1.1"))
        assertNull(Ssdp.parse("garbage", from = "192.168.1.9"))
        assertNull(Ssdp.parse("HTTP/1.1 404 Not Found\r\n\r\n", from = "192.168.1.9"))
    }

    @Test
    fun answersBecomeSightingsOnTheHomeNetworkOnly() {
        val answers = listOf(
            Ssdp.parse(FakeSamsungTv.fixture("ssdp-remote-control-receiver.txt"), "192.168.1.54")!!,
            Ssdp.parse(FakeSamsungTv.fixture("ssdp-media-renderer.txt"), "192.168.1.54")!!,
            Ssdp.parse(FakeSamsungTv.fixture("ssdp-android-tv-box-dial.txt"), "192.168.1.40")!!,
            // Spoofed or misrouted: an address off the home network is never contacted.
            Ssdp.parse(FakeSamsungTv.fixture("ssdp-dial.txt"), "203.0.113.7")!!,
        )
        val sightings = Ssdp.sightings(answers)
        assertEquals(listOf("192.168.1.54", "192.168.1.40"), sightings.map { it.host })
        assertEquals("uuid:00000000-0000-0000-0000-000000000000", sightings.first().uuid)
        assertTrue(sightings.first().samsung)
        assertFalse(sightings.last().samsung)
    }

    @Test
    fun homeNetworkAddresses() {
        for (lan in listOf("192.168.68.20", "10.0.0.5", "172.16.0.1", "172.31.255.254", "169.254.3.4", "127.0.0.1")) {
            assertTrue(Lan.isLocal(lan), lan)
        }
        for (off in listOf("8.8.8.8", "172.32.0.1", "203.0.113.7", "192.0.2.54", "tv.example.com", "192.168.1", "192.168.1.256", "", "::1", "fe80::1")) {
            assertFalse(Lan.isLocal(off), off)
        }
    }

    @Test
    fun aSearchOverUdpCollectsTheAnswers() = runBlocking {
        withTimeout(10_000) {
            // Answers each M-SEARCH with the TV's answer for that target, as the TV does, from localhost.
            thread(isDaemon = true) {
                val buffer = ByteArray(2048)
                while (!responder.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    runCatching { responder.receive(packet) }.getOrNull() ?: break
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    received += text
                    val st = text.lineSequence().first { it.startsWith("ST:") }.substringAfter(':').trim()
                    val fixture = when (st) {
                        "urn:samsung.com:device:RemoteControlReceiver:1" -> "ssdp-remote-control-receiver.txt"
                        "urn:dial-multiscreen-org:service:dial:1" -> "ssdp-dial.txt"
                        else -> "ssdp-media-renderer.txt"
                    }
                    val reply = FakeSamsungTv.fixture(fixture).toByteArray()
                    runCatching { responder.send(DatagramPacket(reply, reply.size, packet.socketAddress)) }
                }
            }
            val ssdp = UdpSsdp(local = InetAddress.getLoopbackAddress(), target = responder.localSocketAddress as InetSocketAddress)
            val answers = ssdp.search(Ssdp.SAMSUNG_TARGETS, millis = 600)
            // Each target is asked twice (UDP may lose one); every answer is kept, from the address it came from.
            assertEquals(6, received.size)
            assertTrue(received.all { it.startsWith("M-SEARCH * HTTP/1.1\r\n") })
            assertEquals(6, answers.size)
            assertTrue(answers.all { it.from == "127.0.0.1" })
            assertEquals(Ssdp.SAMSUNG_TARGETS.toSet(), answers.map { it.st }.toSet())
        }
    }

    @Test
    fun aSearchWithNobodyAnsweringEndsOnTime() = runBlocking {
        withTimeout(10_000) {
            responder.close()
            val ssdp = UdpSsdp(local = InetAddress.getLoopbackAddress(), target = InetSocketAddress(InetAddress.getLoopbackAddress(), 9))
            val start = System.currentTimeMillis()
            assertEquals(emptyList(), ssdp.search(Ssdp.SAMSUNG_TARGETS, millis = 300))
            assertTrue(System.currentTimeMillis() - start < 3_000)
        }
    }
}
