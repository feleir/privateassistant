package dev.privateassistant.samsungtv

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The remote-control WebSocket against [FakeSamsungTv] on localhost. */
class SamsungTvRemoteTest {
    private val tv = FakeSamsungTv()
    private val tokens = InMemoryTokenStore()
    private val remote = SamsungTvRemote("127.0.0.1", tokens, clientName = "Home tablet", config = tv.config())

    @AfterTest
    fun tearDown() = tv.close()

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun allowingOnTheTvSavesTheTokenItHandsOut() = test {
        assertEquals(PairResult.ALLOWED, remote.pair(waitMillis = 5_000))
        assertEquals("12345678", tokens.load())
        // The name the TV shows in its prompt, base64 as the TV expects; no token on a first connection.
        assertEquals(listOf("/api/v2/channels/samsung.remote.control?name=SG9tZSB0YWJsZXQ="), tv.paths)
        assertTrue(remote.isPaired)
    }

    @Test
    fun denyingOnTheTvSavesNothing() = test {
        tv.answer = FakeSamsungTv.Answer.DENY
        assertEquals(PairResult.DENIED, remote.pair(waitMillis = 5_000))
        assertNull(tokens.load())
    }

    @Test
    fun aPromptNobodyAnswersTimesOut() = test {
        tv.answer = FakeSamsungTv.Answer.TIME_OUT
        assertEquals(PairResult.TIMED_OUT, remote.pair(waitMillis = 5_000))
        tv.answer = FakeSamsungTv.Answer.SILENT
        assertEquals(PairResult.TIMED_OUT, remote.pair(waitMillis = 300))
        assertNull(tokens.load())
    }

    @Test
    fun keysGoOutWithTheSavedTokenAsTheRemoteSendsThem() = test {
        tv.acceptedTokens += "12345678"
        tokens.save("12345678")
        remote.sendKeys(listOf(SamsungKey.VOLUME_UP, SamsungKey.VOLUME_UP, SamsungKey.MUTE))
        assertEquals(listOf("KEY_VOLUP", "KEY_VOLUP", "KEY_MUTE"), tv.awaitKeys(3))
        assertEquals(
            """{"method":"ms.remote.control","params":{"Cmd":"Click","DataOfCmd":"KEY_VOLUP","Option":"false","TypeOfRemote":"SendRemoteKey"}}""",
            tv.messages.first(),
        )
        assertEquals("/api/v2/channels/samsung.remote.control?name=SG9tZSB0YWJsZXQ=&token=12345678", tv.paths.single())
        assertEquals(0, tv.unmaskedFrames)
        remote.sendKeys(listOf(SamsungKey.VOLUME_DOWN))
        assertEquals("KEY_VOLDOWN", tv.awaitKeys(4).last())
    }

    @Test
    fun aTvThatSendsNoTokenOnLaterConnectsKeepsTheSavedOne() = test {
        tv.acceptedTokens += "12345678"
        tv.tokenOnEveryConnect = false
        tokens.save("12345678")
        remote.sendKeys(listOf(SamsungKey.MUTE))
        assertEquals("12345678", tokens.load())
    }

    @Test
    fun pingsFromTheTvAreAnswered() = test {
        tv.acceptedTokens += "12345678"
        tv.pingBeforeAnswer = true
        tokens.save("12345678")
        remote.sendKeys(listOf(SamsungKey.VOLUME_UP, SamsungKey.VOLUME_UP))
        assertEquals(listOf("KEY_VOLUP", "KEY_VOLUP"), tv.awaitKeys(2))
        assertEquals(listOf("are you there"), tv.pongs)
    }

    @Test
    fun theTvsSelfSignedCertificateIsAcceptedOverTls() = test {
        FakeSamsungTv(secure = true).use { tls ->
            val store = InMemoryTokenStore()
            val r = SamsungTvRemote("127.0.0.1", store, config = tls.config())
            assertEquals(PairResult.ALLOWED, r.pair(waitMillis = 5_000))
            r.sendKeys(listOf(SamsungKey.VOLUME_DOWN))
            assertEquals(listOf("KEY_VOLDOWN"), tls.awaitKeys(1))
            assertEquals(0, tls.unmaskedFrames)
        }
    }

    @Test
    fun withoutAPairingNothingIsOpened() = test {
        assertFailsWith<SamsungNotAllowedException> { remote.sendKeys(listOf(SamsungKey.VOLUME_UP)) }
        assertTrue(tv.paths.isEmpty())
    }

    @Test
    fun aTokenTheTvNoLongerAcceptsIsNotAllowedAndSendsNothing() = test {
        tokens.save("forgotten")
        tv.answer = FakeSamsungTv.Answer.DENY
        assertFailsWith<SamsungNotAllowedException> { remote.sendKeys(listOf(SamsungKey.VOLUME_UP)) }
        // The TV is asking on screen instead of answering at once: not allowed either, and nothing sent.
        tv.answer = FakeSamsungTv.Answer.SILENT
        assertFailsWith<SamsungNotAllowedException> { remote.sendKeys(listOf(SamsungKey.VOLUME_UP)) }
        assertTrue(tv.keys.isEmpty())
    }

    @Test
    fun checkingTheTokenOpensAndClosesWithoutSendingAKey() = test {
        // After the TV moved to a new address: does it still take this tablet's token there?
        tv.acceptedTokens += "12345678"
        tokens.save("12345678")
        assertTrue(remote.check())
        assertEquals("/api/v2/channels/samsung.remote.control?name=SG9tZSB0YWJsZXQ=&token=12345678", tv.paths.single())
        // Rejected, or the TV asking on screen instead of answering: false, and the token is kept for Connect.
        tokens.save("forgotten")
        tv.answer = FakeSamsungTv.Answer.DENY
        assertFalse(remote.check())
        tv.answer = FakeSamsungTv.Answer.SILENT
        assertFalse(remote.check())
        assertEquals("forgotten", tokens.load())
        assertTrue(tv.keys.isEmpty())
        // Never paired: nothing is opened.
        tokens.save(null)
        val opened = tv.paths.size
        assertFalse(remote.check())
        assertEquals(opened, tv.paths.size)
        tv.unplug()
        tokens.save("12345678")
        val dead = SamsungTvRemote("127.0.0.1", tokens, clientName = "Home tablet", config = tv.config().copy(remotePort = 1))
        assertFailsWith<SamsungUnreachableException> { dead.check() }
    }

    @Test
    fun aTvThatDoesNotAnswerIsUnreachable() = test {
        tokens.save("12345678")
        // Port 1 on loopback is privileged and never allocated by ServerSocket(0), avoiding ephemeral port reuse races in parallel CI.
        val dead = SamsungTvRemote("127.0.0.1", tokens, clientName = "Home tablet", config = tv.config().copy(remotePort = 1))
        assertFailsWith<SamsungUnreachableException> { dead.sendKeys(listOf(SamsungKey.VOLUME_UP)) }
        assertFailsWith<SamsungUnreachableException> { dead.pair(waitMillis = 1_000) }
    }
}
