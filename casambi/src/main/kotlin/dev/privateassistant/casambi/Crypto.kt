package dev.privateassistant.casambi

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.SecretKeySpec

/**
 * AES-CMAC (RFC 4493 / NIST SP 800-38B) built on "AES/ECB/NoPadding", because the JCA
 * providers shipped with Android do not offer an "AESCMAC" Mac.
 */
internal class AesCmac(key: ByteArray) {
    private val ecb: Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
    }
    private val k1: ByteArray
    private val k2: ByteArray

    init {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "Invalid AES key length ${key.size}" }
        val l = ecb.doFinal(ByteArray(16))
        k1 = doubleBlock(l)
        k2 = doubleBlock(k1)
    }

    @Synchronized
    fun mac(message: ByteArray): ByteArray {
        val n = if (message.isEmpty()) 1 else (message.size + 15) / 16
        val complete = message.isNotEmpty() && message.size % 16 == 0
        val last = ByteArray(16)
        val lastOff = (n - 1) * 16
        val lastLen = message.size - lastOff
        System.arraycopy(message, lastOff, last, 0, lastLen)
        if (complete) {
            for (i in 0 until 16) last[i] = (last[i].toInt() xor k1[i].toInt()).toByte()
        } else {
            last[lastLen] = 0x80.toByte()
            for (i in 0 until 16) last[i] = (last[i].toInt() xor k2[i].toInt()).toByte()
        }
        var x = ByteArray(16)
        val y = ByteArray(16)
        for (b in 0 until n - 1) {
            for (i in 0 until 16) y[i] = (x[i].toInt() xor message[b * 16 + i].toInt()).toByte()
            x = ecb.doFinal(y)
        }
        for (i in 0 until 16) y[i] = (x[i].toInt() xor last[i].toInt()).toByte()
        return ecb.doFinal(y)
    }

    private companion object {
        /** Multiplication by x in GF(2^128) with the CMAC polynomial (Rb = 0x87). */
        fun doubleBlock(block: ByteArray): ByteArray {
            val out = ByteArray(16)
            var carry = 0
            for (i in 15 downTo 0) {
                val v = block[i].toInt() and 0xFF
                out[i] = ((v shl 1) or carry).toByte()
                carry = v ushr 7
            }
            if (carry != 0) out[15] = (out[15].toInt() xor 0x87).toByte()
            return out
        }
    }
}

/** Thrown internally when a MAC does not verify. */
internal class InvalidSignatureException : Exception("Invalid signature")

/**
 * Evolution transport encryption: AES in a Casambi-specific counter mode (the last four nonce bytes
 * are replaced by a little-endian block counter starting at 0) followed by an AES-CMAC over the
 * clear header plus ciphertext. Port of `Encryptor` in the reference.
 */
internal class EvolutionEncryptor(key: ByteArray) {
    private val ecb: Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
    }
    private val cmac = AesCmac(key)

    fun encryptThenMac(packet: ByteArray, nonce: ByteArray, headerLen: Int = 4): ByteArray {
        val body = packet.copyOfRange(0, headerLen) + crypt(packet.copyOfRange(headerLen, packet.size), nonce)
        return body + cmac.mac(body)
    }

    /** Returns the decrypted payload (without the [headerLen] clear bytes). */
    fun decryptAndVerify(packet: ByteArray, nonce: ByteArray, headerLen: Int = 4): ByteArray {
        if (packet.size < headerLen + 16) throw InvalidSignatureException()
        val ciphertext = packet.copyOfRange(0, packet.size - 16)
        val mac = packet.copyOfRange(packet.size - 16, packet.size)
        val plaintext = crypt(ciphertext.copyOfRange(headerLen, ciphertext.size), nonce)
        if (!MessageDigest.isEqual(cmac.mac(ciphertext), mac)) throw InvalidSignatureException()
        return plaintext
    }

    @Synchronized
    private fun crypt(data: ByteArray, nonce: ByteArray): ByteArray {
        require(nonce.size == 16) { "Nonce must be 16 bytes long." }
        val ctr = nonce.copyOf()
        val out = ByteArray(data.size)
        var counter = 0
        var i = 0
        while (i < data.size) {
            ctr[12] = counter.toByte()
            ctr[13] = (counter ushr 8).toByte()
            ctr[14] = (counter ushr 16).toByte()
            ctr[15] = (counter ushr 24).toByte()
            val block = ecb.doFinal(ctr)
            val end = minOf(i + 16, data.size)
            for (j in i until end) out[j] = (data[j].toInt() xor block[j - i].toInt()).toByte()
            counter++
            i += 16
        }
        return out
    }
}

/** Classic packet signing: `CMAC(key, connectionHash[0:8] || payload)`, truncated to the signature length. */
internal object ClassicCrypto {
    fun cmac(key: ByteArray, connHash8: ByteArray, payload: ByteArray): ByteArray {
        require(connHash8.size == 8) { "conn_hash8 must be 8 bytes" }
        return AesCmac(key).mac(connHash8 + payload)
    }

    fun cmacPrefix(key: ByteArray, connHash8: ByteArray, payload: ByteArray, prefixLen: Int): ByteArray =
        cmac(key, connHash8, payload).copyOfRange(0, prefixLen)

    fun verify(key: ByteArray, connHash8: ByteArray, payload: ByteArray, expectedPrefix: ByteArray): Boolean =
        MessageDigest.isEqual(cmacPrefix(key, connHash8, payload, expectedPrefix.size), expectedPrefix)
}

/** P-256 ECDH as used by the Evolution key exchange (coordinates travel little-endian on the wire). */
internal object EvolutionKeyExchange {
    private val params: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** `x(32, little-endian) || y(32, little-endian)`. */
    fun encodePublicKey(key: PublicKey): ByteArray {
        val w = (key as ECPublicKey).w
        return toLe32(w.affineX) + toLe32(w.affineY)
    }

    fun decodePublicKey(data: ByteArray, offset: Int = 0): PublicKey {
        if (data.size < offset + 64) throw ProtocolException("Public key too short.")
        val x = fromLe(data, offset, 32)
        val y = fromLe(data, offset + 32, 32)
        return try {
            KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params))
        } catch (e: Exception) {
            throw ProtocolException("Invalid device public key.", e)
        }
    }

    /**
     * transportKey[i] = d[i] xor d[16 + i] where d = SHA-256(reverse(ECDH shared secret x-coordinate)).
     */
    fun deriveTransportKey(own: KeyPair, peer: PublicKey): ByteArray {
        val secret = try {
            KeyAgreement.getInstance("ECDH").run {
                init(own.private)
                doPhase(peer, true)
                generateSecret()
            }
        } catch (e: Exception) {
            throw ProtocolException("ECDH key agreement failed.", e)
        }
        // JCA returns the x coordinate as 32 big-endian bytes (like `cryptography`'s exchange()).
        val padded = ByteArray(32)
        val src = if (secret.size > 32) secret.copyOfRange(secret.size - 32, secret.size) else secret
        System.arraycopy(src, 0, padded, 32 - src.size, src.size)
        padded.reverse()
        val digest = MessageDigest.getInstance("SHA-256").digest(padded)
        return ByteArray(16) { (digest[it].toInt() xor digest[16 + it].toInt()).toByte() }
    }

    private fun toLe32(v: BigInteger): ByteArray {
        val be = v.toByteArray()
        val out = ByteArray(32)
        for (i in 0 until minOf(32, be.size)) out[i] = be[be.size - 1 - i]
        return out
    }

    private fun fromLe(data: ByteArray, offset: Int, len: Int): BigInteger {
        val be = ByteArray(len) { data[offset + len - 1 - it] }
        return BigInteger(1, be)
    }
}

internal fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

internal fun String.hexToBytesOrNull(): ByteArray? {
    val s = trim()
    if (s.isEmpty() || s.length % 2 != 0) return null
    val out = ByteArray(s.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(s[2 * i], 16)
        val lo = Character.digit(s[2 * i + 1], 16)
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
