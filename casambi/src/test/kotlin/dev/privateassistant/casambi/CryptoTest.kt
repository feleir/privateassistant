package dev.privateassistant.casambi

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CryptoTest {
    private val rfcKey = hex("2b7e151628aed2a6abf7158809cf4f3c")
    private val rfcMsg = hex(
        "6bc1bee22e409f96e93d7e117393172a" + "ae2d8a571e03ac9c9eb76fac45af8e51" +
            "30c81c46a35ce411e5fbc1191a0a52ef" + "f69f2445df4f9b17ad2b417be66c3710",
    )

    @Test
    fun cmacMatchesRfc4493Vectors() {
        val cmac = AesCmac(rfcKey)
        // RFC 4493 section 4, examples 1-4.
        assertEquals("bb1d6929e95937287fa37d129b756746", cmac.mac(ByteArray(0)).toHex())
        assertEquals("070a16b46b4d4144f79bdd9dd04a287c", cmac.mac(rfcMsg.copyOf(16)).toHex())
        assertEquals("dfa66747de9ae63030ca32611497c827", cmac.mac(rfcMsg.copyOf(40)).toHex())
        assertEquals("51f0bebf7e3b9d92fc49741779363cfe", cmac.mac(rfcMsg).toHex())
        // Vectors used by the reference test-suite (32 and 48 byte messages).
        assertEquals("ce0cbf1738f4df6428b1d93bf12081c9", cmac.mac(rfcMsg.copyOf(32)).toHex())
        assertEquals("c47c4d9d64588f67fb9de6fe745d7fbf", cmac.mac(rfcMsg.copyOf(48)).toHex())
    }

    @Test
    fun cmacSubkeysMatchRfc4493() {
        // K1/K2 are observable through single-block messages: mac(M) = AES(M xor K1).
        val ecb = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(rfcKey, "AES")) }
        val k1 = ecb.doFinal(AesCmac(rfcKey).mac(ByteArray(16)))
        assertEquals("fbeed618357133667c85e08f7236a8de", k1.toHex())
    }

    @Test
    fun classicCmacIsCmacOverConnectionHashAndPayload() {
        for ((len, expected) in listOf(
            16 to "070a16b46b4d4144f79bdd9dd04a287c",
            32 to "ce0cbf1738f4df6428b1d93bf12081c9",
            48 to "c47c4d9d64588f67fb9de6fe745d7fbf",
        )) {
            val msg = rfcMsg.copyOf(len)
            val hash = msg.copyOfRange(0, 8)
            val payload = msg.copyOfRange(8, len)
            assertEquals(expected, ClassicCrypto.cmac(rfcKey, hash, payload).toHex())
            assertEquals(expected.take(8), ClassicCrypto.cmacPrefix(rfcKey, hash, payload, 4).toHex())
            assertEquals(expected, ClassicCrypto.cmacPrefix(rfcKey, hash, payload, 16).toHex())
            assertTrue(ClassicCrypto.verify(rfcKey, hash, payload, hex(expected.take(8))))
            assertTrue(ClassicCrypto.verify(rfcKey, hash, payload, hex(expected)))
            assertFalse(ClassicCrypto.verify(rfcKey, hash, payload, hex("00000000")))
        }
        assertFailsWith<IllegalArgumentException> { ClassicCrypto.cmac(rfcKey, ByteArray(7), ByteArray(1)) }
    }

    /** `crypto_session_vectors` of the casambi-classic-ble golden vector file. */
    @Test
    fun classicSessionGoldenVectors() {
        data class V(val auth: Int, val sigLen: Int, val key: String, val packet: String, val sig: String, val wire: String)
        val hash = hex("a1b2c3d4e5f60718")
        val vectors = listOf(
            V(2, 4, "0102030405060708090a0b0c0d0e0f10", "00010301ff", "1459c583", "021459c58300010301ff"),
            V(2, 4, "0102030405060708090a0b0c0d0e0f10", "000204010bb8", "b6eea225", "02b6eea225000204010bb8"),
            V(3, 16, "100f0e0d0c0b0a090807060504030201", "00010301ff", "bccc01763aa898e160f3710cd4dbaa1d", "03bccc01763aa898e160f3710cd4dbaa1d00010301ff"),
        )
        for (v in vectors) {
            val sig = ClassicCrypto.cmacPrefix(hex(v.key), hash, hex(v.packet), v.sigLen)
            assertEquals(v.sig, sig.toHex())
            assertEquals(v.wire, (bytes(v.auth) + sig + hex(v.packet)).toHex())
            assertTrue(ClassicCrypto.verify(hex(v.key), hash, hex(v.packet), hex(v.sig)))
        }
    }

    @Test
    fun classicSignatureRejectsTampering() {
        val key = ByteArray(16) { 0x42 }
        val hash = ByteArray(8) { 0x99.toByte() }
        val packet = hex("00010301ff")
        val sig = ClassicCrypto.cmacPrefix(key, hash, packet, 4)
        assertTrue(ClassicCrypto.verify(key, hash, packet, sig))
        assertFalse(ClassicCrypto.verify(key, hash, hex("00010301fe"), sig)) // altered payload
        assertFalse(ClassicCrypto.verify(ByteArray(16) { 0x22 }, hash, packet, sig)) // wrong key
        assertFalse(ClassicCrypto.verify(key, ByteArray(8) { 0x02 }, packet, sig)) // wrong connection hash
        // A different sequence number gives a different signature.
        assertFalse(sig.contentEquals(ClassicCrypto.cmacPrefix(key, hash, hex("00020301ff"), 4)))
    }

    /** Vectors computed independently (Python `cryptography`: AES-ECB keystream + CMAC). */
    @Test
    fun evolutionEncryptThenMacGoldenVectors() {
        val key = ByteArray(16) { it.toByte() }
        val nonce = hex("a0a1a2a3a4a5a6a7a8a9aaabacadaeaf")
        val enc = EvolutionEncryptor(key)

        val op = EvolutionPackets.operationPacket(2, hex("28010100010501000080"))
        assertEquals("020000000728010100010501000080", op.toHex())
        val wire = enc.encryptThenMac(op, EvolutionPackets.outgoingNonce(nonce, 2))
        assertEquals("020000009629fcb7594cc323da9c4331a3a168f3b84d36d5f0e0100fb2486a", wire.toHex())

        val auth = EvolutionPackets.authPacket(7, hex("00112233445566778899aabbccddeeff"), nonce, key)
        assertEquals("010000000407544ce9ad75d9faf59d880e991ac8774e62cf3053971aa6d811c8e9753474e11d", auth.toHex())
        val authWire = enc.encryptThenMac(auth, EvolutionPackets.outgoingNonce(nonce, 1))
        assertEquals(
            "010000009003cb68bb7c283c5787b9bd743bf4121672dae43c9d763867241189ccd07bd88b9281859cc94f468a7110177461537be509",
            authWire.toHex(),
        )

        // Round trip + tamper detection.
        assertContentEquals(op.copyOfRange(4, op.size), enc.decryptAndVerify(wire, EvolutionPackets.outgoingNonce(nonce, 2)))
        val tampered = wire.copyOf().also { it[6] = (it[6].toInt() xor 1).toByte() }
        assertFailsWith<InvalidSignatureException> { enc.decryptAndVerify(tampered, EvolutionPackets.outgoingNonce(nonce, 2)) }
        assertFailsWith<InvalidSignatureException> { enc.decryptAndVerify(ByteArray(10), nonce) }
    }

    @Test
    fun evolutionKeystreamFirstBlockEqualsStandardCtrWithZeroCounter() {
        // Block 0 uses nonce[0:12] || 00000000 as counter block, which is what AES/CTR does first too.
        val key = hex("000102030405060708090a0b0c0d0e0f")
        val nonce = hex("f0f1f2f3f4f5f6f7f8f9fafbdeadbeef")
        val data = ByteArray(16) { (it * 7).toByte() }
        val iv = nonce.copyOf().also { for (i in 12..15) it[i] = 0 }
        val ctr = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
        val ours = EvolutionEncryptor(key).encryptThenMac(data, nonce, headerLen = 0)
        assertContentEquals(ctr.doFinal(data), ours.copyOf(16))
    }

    @Test
    fun nonceConstruction() {
        val nonce = hex("000102030405060708090a0b0c0d0e0f")
        assertEquals("00010203785634120 8090a0b0c0d0e0f".replace(" ", ""), EvolutionPackets.outgoingNonce(nonce, 0x12345678).toHex())
        assertEquals("aabbccdd0405060708090a0b0c0d0e0f", EvolutionPackets.incomingNonce(nonce, hex("aabbccddeeff")).toHex())
    }

    @Test
    fun ecdhBothSidesDeriveTheSameTransportKey() {
        val a = EvolutionKeyExchange.generateKeyPair()
        val b = EvolutionKeyExchange.generateKeyPair()
        val encodedA = EvolutionKeyExchange.encodePublicKey(a.public)
        assertEquals(64, encodedA.size)
        val ka = EvolutionKeyExchange.deriveTransportKey(a, EvolutionKeyExchange.decodePublicKey(EvolutionKeyExchange.encodePublicKey(b.public)))
        val kb = EvolutionKeyExchange.deriveTransportKey(b, EvolutionKeyExchange.decodePublicKey(encodedA))
        assertEquals(16, ka.size)
        assertContentEquals(ka, kb)
    }

    @Test
    fun publicKeyIsEncodedLittleEndian() {
        // P-256 base point G (SEC 2), big-endian coordinates.
        val gx = hex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")
        val gy = hex("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")
        val wire = gx.reversedArray() + gy.reversedArray()
        val key = EvolutionKeyExchange.decodePublicKey(wire)
        assertContentEquals(wire, EvolutionKeyExchange.encodePublicKey(key))
        val w = (key as java.security.interfaces.ECPublicKey).w
        assertEquals(java.math.BigInteger(1, gx), w.affineX)
        assertEquals(java.math.BigInteger(1, gy), w.affineY)
        // A point that is not on the curve is refused.
        assertFailsWith<ProtocolException> {
            EvolutionKeyExchange.deriveTransportKey(EvolutionKeyExchange.generateKeyPair(), EvolutionKeyExchange.decodePublicKey(ByteArray(64) { 1 }))
        }
    }

    @Test
    fun keyExchangeResponseMatchesOfficialLayout() {
        val pub = ByteArray(64) { it.toByte() }
        val packet = EvolutionPackets.keyExchangeResponse(pub)
        assertEquals(67, packet.size)
        assertEquals(0x02, packet[0].toInt())
        assertContentEquals(pub, packet.copyOfRange(1, 65))
        assertContentEquals(bytes(0x0D, 0x01), packet.copyOfRange(65, 67))
    }
}
