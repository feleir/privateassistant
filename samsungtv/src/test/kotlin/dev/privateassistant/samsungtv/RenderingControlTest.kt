package dev.privateassistant.samsungtv

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** UPnP RenderingControl and `/api/v2/` against [FakeSamsungTv]'s HTTP server. */
class RenderingControlTest {
    private val tv = FakeSamsungTv()
    private val upnp = RenderingControl("127.0.0.1", tv.config())

    @AfterTest
    fun tearDown() = tv.close()

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun volumeAndMuteAreRead() = test {
        assertEquals(32, upnp.volume())
        assertFalse(upnp.muted())
        tv.muted = true
        tv.volume = 7
        assertTrue(upnp.muted())
        assertEquals(7, upnp.volume())
        assertEquals(listOf("GetVolume", "GetMute", "GetMute", "GetVolume"), tv.soapActions)
        val body = tv.soapBodies.first()
        assertTrue("<u:GetVolume xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\">" in body, body)
        assertTrue("<InstanceID>0</InstanceID><Channel>Master</Channel>" in body, body)
    }

    @Test
    fun volumeIsSet() = test {
        upnp.setVolume(20)
        assertEquals(20, tv.volume)
        assertTrue("<DesiredVolume>20</DesiredVolume>" in tv.soapBodies.last())
        upnp.setVolume(150)
        assertTrue("<DesiredVolume>100</DesiredVolume>" in tv.soapBodies.last(), "clamped to the TV's scale")
    }

    @Test
    fun aSoapFaultIsAProtocolError() = test {
        tv.refuseSetVolume = true
        val e = assertFailsWith<SamsungProtocolException> { upnp.setVolume(20) }
        assertTrue("402" in e.message.orEmpty(), e.message)
    }

    @Test
    fun aTvThatDoesNotAnswerIsUnreachable() = test {
        tv.httpUp = false
        assertFailsWith<SamsungUnreachableException> { upnp.volume() }
        tv.unplug()
        assertFailsWith<SamsungUnreachableException> { upnp.muted() }
    }

    @Test
    fun theTvsInfoIsRead() = test {
        val info = SamsungTvInfo.fetch("127.0.0.1", tv.config())
        assertEquals("[TV] Samsung Q60AA 85", info.name)
        assertEquals("Samsung Q60AA 85", info.displayName)
        assertEquals("QE85Q60AAUXXN", info.model)
        assertTrue(info.tokenAuth)
        assertEquals("on", info.powerState)
    }

    @Test
    fun somethingElseAnsweringIsNotTakenForASamsung() {
        assertFailsWith<SamsungProtocolException> { SamsungTvInfo.parse("""{"name":"router"}""") }
        assertFailsWith<SamsungProtocolException> { SamsungTvInfo.parse("<html>") }
    }
}
