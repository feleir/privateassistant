package dev.privateassistant.androidtv

import java.math.BigInteger
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PairingSecretTest {
    private val n = BigInteger.valueOf(0xABC)
    private val e = BigInteger.valueOf(0x11)

    /**
     * The reference's test_finish_pairing_handles_odd_hex_length_modulus_and_even_hex_exponent:
     * modulus 0xABC, exponent 0x11 on both sides, nonce "ABCD". Expected value computed with
     * Python's hashlib exactly as pairing.py does.
     */
    @Test
    fun referenceVector() {
        val expected = "1688846fd5cafaa650e862e17f7f3cc1665c0b7ff5e5f0e4793609cda38ba22d"
        assertEquals(expected, PairingSecret.hash(n, e, n, e, "ABCD").hex())
        // First byte 0x16 is the check byte, so the TV would show 16ABCD.
        assertEquals(expected, PairingSecret.secretForCode(n, e, n, e, "16ABCD").hex())
        assertEquals(expected, PairingSecret.secretForCode(n, e, n, e, "16abcd").hex())
        // Spelled out: sha256(0abc ‖ 11 ‖ 0abc ‖ 11 ‖ abcd)
        assertEquals(expected, MessageDigest.getInstance("SHA-256").digest("0abc110abc11abcd".hexBytes()).hex())
    }

    @Test
    fun intToBytesIsMinimalBigEndian() {
        assertContentEquals("0abc".hexBytes(), PairingSecret.intToBytes(n))
        assertContentEquals("11".hexBytes(), PairingSecret.intToBytes(e))
        assertContentEquals("010001".hexBytes(), PairingSecret.intToBytes(BigInteger.valueOf(65537)))
        // The top bit set must not produce BigInteger's leading sign byte.
        assertContentEquals("ff00".hexBytes(), PairingSecret.intToBytes(BigInteger.valueOf(0xFF00)))
        assertContentEquals("80".hexBytes(), PairingSecret.intToBytes(BigInteger.valueOf(0x80)))
        assertEquals(0, PairingSecret.intToBytes(BigInteger.ZERO).size)
    }

    @Test
    fun realCertificatesModulusHasNoSignByte() {
        val a = Pem.parseCertificate(TestCerts.client.certificatePem)
        val b = Pem.parseCertificate(TestCerts.server.certificatePem)
        val key = a.publicKey as java.security.interfaces.RSAPublicKey
        assertEquals(256, PairingSecret.intToBytes(key.modulus).size)
        val code = PairingSecret.codeForNonce(a, b, "12ef")
        assertEquals(6, code.length)
        assertTrue(code.endsWith("12EF"))
        val secret = PairingSecret.secretForCode(a, b, code)
        assertEquals(32, secret.size)
        assertEquals(code.substring(0, 2).toInt(16), secret[0].toInt() and 0xFF)
        assertContentEquals(PairingSecret.hash(a, b, "12EF"), secret)
        // Swapping the roles gives a different secret.
        assertTrue(!PairingSecret.hash(b, a, "12EF").contentEquals(secret))
    }

    @Test
    fun codeMustBeSixCharacters() {
        for (code in listOf("", "12345", "1234567")) {
            val ex = assertFailsWith<InvalidAuthException> { PairingSecret.secretForCode(n, e, n, e, code) }
            assertTrue("exactly 6" in ex.message!!)
        }
    }

    @Test
    fun codeMustBeHex() {
        for (code in listOf("12345G", "+1ABCD", "１６ABCD".take(6))) {
            val ex = assertFailsWith<InvalidAuthException> { PairingSecret.secretForCode(n, e, n, e, code) }
            assertTrue("hex" in ex.message!!, ex.message)
        }
    }

    @Test
    fun wrongCheckByteIsRejected() {
        val ex = assertFailsWith<InvalidAuthException> { PairingSecret.secretForCode(n, e, n, e, "17ABCD") }
        assertTrue("Unexpected hash" in ex.message!!)
        assertFailsWith<InvalidAuthException> { PairingSecret.secretForCode(n, e, n, e, "16ABCE") }
    }
}
