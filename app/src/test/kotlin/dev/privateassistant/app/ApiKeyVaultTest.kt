package dev.privateassistant.app

import dev.privateassistant.app.data.ApiKeyVault
import dev.privateassistant.app.data.DurableFiles
import dev.privateassistant.app.data.StoredKey
import dev.privateassistant.app.testing.FakeKeyCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The household's Watchmode key at rest ([ApiKeyVault], docs/TV.md): sealed in one file, nothing of it readable there,
 * a fresh IV for every write, gone when removed, and a damaged file read as no key. The Android Keystore cipher is
 * replaced by [FakeKeyCipher] (Robolectric has no Keystore); the vault's own handling is what is tested.
 */
class ApiKeyVaultTest {
    private val dir: File = Files.createTempDirectory("vault").toFile()
    private val file = ApiKeyVault.watchmodeFile(dir)
    private val cipher = FakeKeyCipher()
    private fun vault() = ApiKeyVault(file) { cipher }

    @Test
    fun theStoredFileHoldsNoPartOfTheKey() {
        assertTrue(vault().store("  $KEY\n"))
        val bytes = file.readBytes()
        val text = bytes.toString(Charsets.ISO_8859_1)
        assertFalse(KEY in text)
        assertFalse(KEY.take(12) in text)
        assertFalse(KEY.toByteArray().toList().windowed(8).any { w -> text.contains(w.toByteArray().toString(Charsets.ISO_8859_1)) })
        // A new vault (the app restarted) opens it again; only the last four characters are kept for Settings.
        val again = vault()
        assertEquals(KEY, again.read())
        assertEquals(StoredKey.Stored("dddd"), again.state.value)
    }

    @Test
    fun everyWriteHasAFreshIv() {
        val vault = vault()
        vault.store(KEY)
        val first = file.readBytes()
        vault.store(KEY)
        val second = file.readBytes()
        assertFalse(first.contentEquals(second))
        assertEquals(KEY, vault.read())
    }

    @Test
    fun replacingKeepsNoCopyOfTheOldKey() {
        val vault = vault()
        vault.store(KEY)
        vault.store(OTHER)
        assertEquals(OTHER, vault.read())
        assertEquals(StoredKey.Stored("9999"), vault.state.value)
        assertFalse(DurableFiles.backupOf(file).exists())
        assertEquals(listOf("key"), file.parentFile!!.list()!!.toList())
    }

    @Test
    fun removeDeletesTheFile() {
        val vault = vault()
        vault.store(KEY)
        vault.remove()
        assertFalse(file.exists())
        assertTrue(file.parentFile!!.list()!!.isEmpty())
        assertNull(vault.read())
        assertEquals(StoredKey.None, vault.state.value)
        assertEquals(StoredKey.None, vault().state.value)
    }

    @Test
    fun aDamagedFileReadsAsNoKey() {
        vault().store(KEY)
        val bytes = file.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x20).toByte()
        file.writeBytes(bytes)
        val vault = vault()
        assertNull(vault.read())
        assertEquals(StoredKey.Unreadable, vault.state.value)
        // Anything else in its place (a restored file, another tablet's): the same.
        file.writeBytes("not a sealed key".toByteArray())
        assertNull(vault().read())
        assertEquals(StoredKey.Unreadable, vault().state.value)
        file.writeBytes(ByteArray(0))
        assertEquals(StoredKey.Unreadable, vault().state.value)
        // Replacing it with a good key mends it.
        assertTrue(vault.store(KEY))
        assertEquals(StoredKey.Stored("dddd"), vault.state.value)
    }

    @Test
    fun aKeySealedByAnotherKeystoreKeyCannotBeOpened() {
        // A reset Keystore, or the file copied to another tablet: the seal does not open.
        vault().store(KEY)
        val strangers = ApiKeyVault(file) {
            object : dev.privateassistant.app.data.KeyCipher {
                override fun seal(plain: ByteArray) = plain
                override fun open(sealed: ByteArray): ByteArray = throw java.security.GeneralSecurityException("not ours")
            }
        }
        assertNull(strangers.read())
        assertEquals(StoredKey.Unreadable, strangers.state.value)
    }

    @Test
    fun whatIsNotAKeyIsNotStored() {
        val vault = vault()
        for (text in listOf("", "   ", "short", "two words in a sentence", "x".repeat(201), "tab\tinside1234")) {
            assertFalse(text, vault.store(text))
        }
        assertFalse(file.exists())
        assertEquals(StoredKey.None, vault.state.value)
    }

    @Test
    fun buildingTheVaultNeverTouchesTheCipher() {
        var made = 0
        val vault = ApiKeyVault(file) { made++; cipher }
        assertEquals(0, made)
        assertEquals(StoredKey.None, vault.state.value)
        assertEquals("no file: nothing to open", 0, made)
        vault.store(KEY)
        assertEquals(1, made)
        assertArrayEquals(byteArrayOf(1), file.readBytes().copyOfRange(0, 1))
    }

    companion object {
        /** Made up: no real key is anywhere in the repository. */
        const val KEY = "TESTKEY0000aaaa1111bbbb2222cccc3333dddd"
        const val OTHER = "TESTKEY1111eeee2222ffff3333gggg4444hhhh9999"
    }
}
