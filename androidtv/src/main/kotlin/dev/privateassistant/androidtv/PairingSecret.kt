package dev.privateassistant.androidtv

import java.math.BigInteger
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey

/**
 * The secret both sides compute while pairing.
 *
 * The TV shows 6 hex digits: the last 4 are a nonce, the first 2 are the first byte of
 * `SHA-256(client modulus ‖ client exponent ‖ server modulus ‖ server exponent ‖ nonce)`,
 * where the numbers are minimal big-endian byte strings taken from the RSA public keys of
 * the two TLS certificates. The client sends the whole hash as the secret.
 */
object PairingSecret {
    /** Minimal big-endian bytes of a positive integer (empty for 0), like the reference's `_int_to_bytes`. */
    fun intToBytes(value: BigInteger): ByteArray {
        require(value.signum() >= 0) { "value must not be negative" }
        if (value.signum() == 0) return ByteArray(0)
        val bytes = value.toByteArray()
        return if (bytes[0].toInt() == 0) bytes.copyOfRange(1, bytes.size) else bytes
    }

    /** @param nonceHex the last 4 hex digits of the pairing code. */
    fun hash(
        clientModulus: BigInteger,
        clientExponent: BigInteger,
        serverModulus: BigInteger,
        serverExponent: BigInteger,
        nonceHex: String,
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(intToBytes(clientModulus))
        digest.update(intToBytes(clientExponent))
        digest.update(intToBytes(serverModulus))
        digest.update(intToBytes(serverExponent))
        digest.update(hexToBytes(nonceHex))
        return digest.digest()
    }

    fun hash(client: X509Certificate, server: X509Certificate, nonceHex: String): ByteArray {
        val c = rsaKey(client, "client")
        val s = rsaKey(server, "TV")
        return hash(c.modulus, c.publicExponent, s.modulus, s.publicExponent, nonceHex)
    }

    /** The code a TV shows for [nonceHex] (4 hex digits): check byte followed by the nonce. */
    fun codeForNonce(client: X509Certificate, server: X509Certificate, nonceHex: String): String =
        "%02X".format(hash(client, server, nonceHex)[0].toInt() and 0xFF) + nonceHex.uppercase()

    /**
     * Validates [pairingCode] and returns the secret to send.
     *
     * @throws InvalidAuthException if the code isn't 6 hex digits or doesn't match the certificates,
     *         i.e. it was mistyped.
     */
    fun secretForCode(client: X509Certificate, server: X509Certificate, pairingCode: String): ByteArray {
        val c = rsaKey(client, "client")
        val s = rsaKey(server, "TV")
        return secretForCode(c.modulus, c.publicExponent, s.modulus, s.publicExponent, pairingCode)
    }

    fun secretForCode(
        clientModulus: BigInteger,
        clientExponent: BigInteger,
        serverModulus: BigInteger,
        serverExponent: BigInteger,
        pairingCode: String,
    ): ByteArray {
        if (pairingCode.length != 6) throw InvalidAuthException("Length of PIN should be exactly 6")
        val codeBytes = try {
            hexToBytes(pairingCode)
        } catch (e: IllegalArgumentException) {
            throw InvalidAuthException("PIN should be in hex", e)
        }
        val result = hash(clientModulus, clientExponent, serverModulus, serverExponent, pairingCode.substring(2))
        if (result[0] != codeBytes[0]) throw InvalidAuthException("Unexpected hash for pairing code: $pairingCode")
        return result
    }

    private fun rsaKey(cert: X509Certificate, who: String): RSAPublicKey =
        cert.publicKey as? RSAPublicKey
            ?: throw InvalidAuthException("The $who certificate doesn't have an RSA key (${cert.publicKey.algorithm})")

    internal fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd number of hex digits" }
        return ByteArray(hex.length / 2) { i ->
            val hi = Character.digit(hex[2 * i], 16)
            val lo = Character.digit(hex[2 * i + 1], 16)
            require(hi >= 0 && lo >= 0 && hex[2 * i].code < 128 && hex[2 * i + 1].code < 128) { "not a hex digit" }
            ((hi shl 4) or lo).toByte()
        }
    }
}
