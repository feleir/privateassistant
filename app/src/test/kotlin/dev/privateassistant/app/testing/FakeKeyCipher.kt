package dev.privateassistant.app.testing

import dev.privateassistant.app.data.KeyCipher
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Random
import java.util.zip.CRC32

/**
 * The JVM tests' stand-in for the Android Keystore's AES-GCM ([dev.privateassistant.app.data.AndroidKeystoreCipher]),
 * which Robolectric does not have. Not secure, but shaped like it where the tests look: a fresh random "IV" for every
 * seal, nothing of the plain text readable in what it writes, and anything changed, cut or not made by it refused with a
 * [GeneralSecurityException], as GCM's tag check refuses it.
 */
class FakeKeyCipher : KeyCipher {
    override fun seal(plain: ByteArray): ByteArray {
        val iv = ByteArray(IV).also { SecureRandom().nextBytes(it) }
        val crc = CRC32().apply { update(plain) }.value.toInt()
        return MAGIC + iv + scramble(plain, iv) + ByteBuffer.allocate(4).putInt(crc).array()
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (sealed.size < MAGIC.size + IV + 4 || !sealed.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw GeneralSecurityException("not sealed here")
        val iv = sealed.copyOfRange(MAGIC.size, MAGIC.size + IV)
        val body = sealed.copyOfRange(MAGIC.size + IV, sealed.size - 4)
        val plain = scramble(body, iv)
        val crc = ByteBuffer.wrap(sealed, sealed.size - 4, 4).int
        if (CRC32().apply { update(plain) }.value.toInt() != crc) throw GeneralSecurityException("changed")
        return plain
    }

    private fun scramble(bytes: ByteArray, iv: ByteArray): ByteArray {
        val stream = Random(ByteBuffer.wrap(iv).long)
        return ByteArray(bytes.size) { i -> (bytes[i].toInt() xor stream.nextInt(256)).toByte() }
    }

    private companion object {
        const val IV = 12
        val MAGIC = byteArrayOf(0x46, 0x4B, 0x43, 0x31)
    }
}
