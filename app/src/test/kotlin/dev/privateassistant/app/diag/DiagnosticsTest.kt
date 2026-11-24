package dev.privateassistant.app.diag

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RedactionTest {
    private fun r(text: String, keep: List<String> = emptyList(), secrets: List<String> = emptyList()) = Redaction.redact(text, keep, secrets)

    @Test
    fun quotedTextIsRemovedInEveryQuoteStyle() {
        val out = r("""Heard "turn on the bedroom" then “call mum” and 'secret plan' and ‘x’""")
        assertFalse("bedroom" in out)
        assertFalse("mum" in out)
        assertFalse("secret" in out)
        assertEquals(4, Regex.escape(Redaction.MASK).toRegex().findAll(out).count())
    }

    @Test
    fun apostrophesInWordsAreNotQuotes() {
        assertEquals("I didn't catch that, it's fine", r("I didn't catch that, it's fine"))
    }

    @Test
    fun wakePhraseIsKept() {
        assertEquals("""Listening for "hey computer"""", r("""Listening for "hey computer"""", keep = listOf("Hey Computer")))
    }

    @Test
    fun bluetoothAndIpAddressesAreRemoved() {
        val out = r("connect AA:BB:cc:12:34:56 at 192.168.1.20:6466 or fe80::1c2a:3bff:fe4d:5e6f, also 2001:db8:0:0:0:0:2:1")
        assertFalse("AA:BB" in out)
        assertFalse("192.168" in out)
        assertFalse("fe80" in out)
        assertFalse("2001:db8" in out)
    }

    @Test
    fun logTimestampsVersionsAndClassNamesSurvive() {
        val line = "11-24 12:30:05.123  4321  4400 W Casambi : connection failed in dev.privateassistant.casambi.Gatt v1.13.8 after 1500 ms"
        assertEquals(line, r(line))
    }

    @Test
    fun keysEmailsCoordinatesAndNamedSecretsAreRemoved() {
        val out = r(
            "key=00112233445566778899aabbccddeeff cert=MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA owner me@example.com at 51.50722,-0.12750 network Smith House tv Living Room TV",
            secrets = listOf("Smith House", "Living Room TV"),
        )
        for (leak in listOf("00112233", "MIIBIj", "me@example.com", "51.50722", "0.12750", "Smith", "Living Room")) assertFalse(leak in out, "$leak in $out")
    }

    @Test
    fun secretsMatchWholeWordsOnly() {
        assertEquals("Hallway and ${Redaction.MASK}", r("Hallway and Hal", secrets = listOf("Hal")))
    }
}

class DiagnosticsReportTest {
    @Test
    fun reportHasEverySectionAndRedactsTheLog() {
        val text = DiagnosticsReport.build(
            DiagnosticsInput(
                appVersion = "0.1.42", versionCode = 42, android = "16 (API 36)", device = "Amazon Tablet", theme = "auto",
                health = listOf(Triple("Lights", "working", "12 lights connected.")),
                drivers = mapOf("lights (casambi)" to "CONNECTED"),
                models = mapOf("Wake word" to "ready"),
                voice = "phase=IDLE, wake word=\"hey computer\"",
                log = listOf("I Voice : heard \"unlock the front door\" from AA:BB:CC:DD:EE:FF"),
                keepPhrases = listOf("hey computer"),
            ),
        )
        for (part in listOf("App: 0.1.42 (versionCode 42)", "Android: 16 (API 36)", "Device: Amazon Tablet", "== Status ==", "Lights: working. 12 lights connected.", "== Devices ==", "== Models ==", "== Voice ==", "\"hey computer\"", "== Log")) {
            assertTrue(part in text, "missing $part")
        }
        assertFalse("front door" in text)
        assertFalse("AA:BB" in text)
    }
}

class PinTest {
    @Test
    fun onlyFourToEightDigits() {
        assertTrue(Pin.isValid("1234"))
        assertTrue(Pin.isValid("12345678"))
        assertFalse(Pin.isValid("123"))
        assertFalse(Pin.isValid("123456789"))
        assertFalse(Pin.isValid("12a4"))
    }

    @Test
    fun hashIsSaltedAndVerifies() {
        val a = Pin.hash("2468", iterations = 1000)
        val b = Pin.hash("2468", iterations = 1000)
        assertTrue(a.startsWith("pbkdf2-sha256$1000$"))
        assertFalse("2468" in a)
        assertTrue(a != b, "same PIN must hash differently with a new salt")
        assertTrue(Pin.verify("2468", a))
        assertFalse(Pin.verify("2469", a))
        assertFalse(Pin.verify("2468", "garbage"))
    }

    @Test
    fun sessionUnlocksForFiveMinutesAndPausesAfterRepeatedFailures() {
        PinSession.lock()
        assertFalse(PinSession.isUnlocked(1_000))
        PinSession.unlock(1_000)
        assertTrue(PinSession.isUnlocked(1_000 + PinSession.UNLOCK_MILLIS - 1))
        assertFalse(PinSession.isUnlocked(1_000 + PinSession.UNLOCK_MILLIS))
        repeat(PinSession.ATTEMPTS) { PinSession.recordFailure(5_000) }
        assertEquals(PinSession.PAUSE_MILLIS, PinSession.waitMillis(5_000))
        assertEquals(0, PinSession.waitMillis(5_000 + PinSession.PAUSE_MILLIS))
        PinSession.lock()
    }
}

class UpdateCheckTest {
    private val release = """{"tag_name":"v0.3.0","html_url":"https://github.com/feleir/privateassistant/releases/tag/v0.3.0","body":"SHA-256: `abc`\nversionCode: 120"}"""

    @Test
    fun repositoryNamesCannotLeaveApiGithubCom() {
        assertTrue(UpdateCheck.isValidRepository("feleir/privateassistant"))
        assertEquals("https://api.github.com/repos/feleir/privateassistant/releases/latest", UpdateCheck.apiUrl("feleir/privateassistant"))
        for (bad in listOf("evil.com/x", "a/../../x", "a/b/c", "@evil.com/x", "a b/c", "", "owner/")) assertFalse(UpdateCheck.isValidRepository(bad), bad)
    }

    @Test
    fun parsesReleaseAndComparesByVersionCode() {
        val r = UpdateCheck.parseRelease(release)!!
        assertEquals(120L, r.versionCode)
        assertEquals(UpdateCheck.Result.Newer("0.3.0", r.pageUrl), UpdateCheck.evaluate(r, "0.1.100", 100))
        assertEquals(UpdateCheck.Result.UpToDate("0.3.0"), UpdateCheck.evaluate(r, "0.3.0", 120))
    }

    @Test
    fun fallsBackToTagWithoutVersionCode() {
        val r = UpdateCheck.parseRelease("""{"tag_name":"v0.2.10","html_url":"https://github.com/o/r/releases/tag/v0.2.10","body":null}""")!!
        assertTrue(UpdateCheck.isNewer(r, "0.2.9", 999))
        assertFalse(UpdateCheck.isNewer(r, "0.2.10", 1))
        assertTrue(UpdateCheck.compareVersions("v1.0", "0.9.9") > 0)
    }

    @Test
    fun rejectsPagesOutsideGithub() {
        assertEquals(null, UpdateCheck.parseRelease("""{"tag_name":"v9","html_url":"https://evil.example/x"}"""))
    }
}
