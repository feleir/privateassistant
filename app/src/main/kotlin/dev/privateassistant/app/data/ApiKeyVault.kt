package dev.privateassistant.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals and opens a small secret. The app's is [AndroidKeystoreCipher]; the JVM tests use a fake, since Robolectric has
 * no Android Keystore.
 */
interface KeyCipher {
    /** [plain] sealed, with whatever the cipher needs to open it again (its IV) inside. */
    fun seal(plain: ByteArray): ByteArray

    /** @throws GeneralSecurityException when [sealed] was not made by this cipher's key, or was changed. */
    fun open(sealed: ByteArray): ByteArray
}

/**
 * AES-256-GCM with a key generated inside the Android Keystore under [alias]: the key never leaves the Keystore and is
 * not in any backup. No user authentication is required (the tablet uses the key unattended). Each [seal] takes a fresh
 * random IV from the Keystore (randomized encryption is required by default), stored before the ciphertext.
 */
class AndroidKeystoreCipher(private val alias: String) : KeyCipher {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val body = cipher.doFinal(plain)
        return byteArrayOf(iv.size.toByte()) + iv + body
    }

    override fun open(sealed: ByteArray): ByteArray {
        val ivSize = sealed.firstOrNull()?.toInt() ?: throw GeneralSecurityException("empty")
        if (ivSize !in 12..16 || sealed.size <= 1 + ivSize) throw GeneralSecurityException("not sealed here")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 1, ivSize))
        return cipher.doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
    }

    /** Deletes the Keystore key: whatever it sealed can never be opened again. */
    fun destroy() {
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias) }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/** What the vault holds, for Settings: never the key itself. */
sealed interface StoredKey {
    data object None : StoredKey

    /** A key is stored; [last4] are its last four characters, all Settings shows ("•••• 3f9a"). */
    data class Stored(val last4: String) : StoredKey

    /** A file is there but cannot be opened: damaged, or sealed by a Keystore key that is gone. Reads as no key. */
    data object Unreadable : StoredKey
}

/**
 * One API key (the household's Watchmode key, docs/TV.md "What to watch"), sealed by [cipher] in [file] in the app's
 * no-backup folder: never in settings.json, a backup, a diagnostics report or a log. The file is a version byte
 * followed by what [cipher] sealed; it holds no part of the key in the clear.
 *
 * The key is opened for each request ([read]) and not kept in memory; [state] keeps only its last four characters.
 * Nothing here logs.
 *
 * @param cipher made when first needed, so building the vault never touches the Keystore.
 */
class ApiKeyVault(private val file: File, cipher: () -> KeyCipher) {
    private val cipher by lazy(cipher)

    private val _state by lazy { MutableStateFlow(load()) }

    /** Whether a key is stored, and its last four characters. Read lazily: the first reader opens the file once. */
    val state: StateFlow<StoredKey> get() = _state.asStateFlow()

    /** The key, or null when none is stored or the file cannot be opened. */
    @Synchronized
    fun read(): String? {
        val bytes = runCatching { if (file.isFile) file.readBytes() else null }.getOrNull() ?: return null
        return open(bytes)
    }

    /**
     * Seals and stores [key] (spaces and line ends around it removed), replacing any stored before.
     * @return false when [key] does not look like a key ([looksLikeKey]); nothing is stored then.
     */
    @Synchronized
    fun store(key: String): Boolean {
        val clean = key.trim()
        if (!looksLikeKey(clean)) return false
        val sealed = byteArrayOf(VERSION) + cipher.seal(clean.toByteArray(Charsets.UTF_8))
        DurableFiles.write(file, sealed, keepBackup = false)
        _state.value = StoredKey.Stored(clean.takeLast(4))
        return true
    }

    /** Deletes the stored key, and any leftover of a write. */
    @Synchronized
    fun remove() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
        DurableFiles.backupOf(file).delete()
        _state.value = StoredKey.None
    }

    /** Reads the file again into [state]: for a test that damaged it after the app started. */
    @Synchronized
    internal fun refresh() {
        _state.value = load()
    }

    private fun load(): StoredKey {
        if (!file.isFile) return StoredKey.None
        val key = read() ?: return StoredKey.Unreadable
        return StoredKey.Stored(key.takeLast(4))
    }

    private fun open(bytes: ByteArray): String? {
        if (bytes.size < 2 || bytes[0] != VERSION) return null
        val plain = try {
            cipher.open(bytes.copyOfRange(1, bytes.size))
        } catch (e: GeneralSecurityException) {
            return null
        } catch (e: RuntimeException) {
            // A Keystore that is unavailable or was reset throws its own unchecked exceptions.
            return null
        }
        return plain.toString(Charsets.UTF_8).takeIf(::looksLikeKey)
    }

    companion object {
        private const val VERSION: Byte = 1

        /** Keystore alias of the Watchmode key's sealing key. */
        const val WATCHMODE_ALIAS = "privateassistant.watchmode"

        /** The vault's file in [noBackupDir] (the app's no-backup folder). */
        fun watchmodeFile(noBackupDir: File): File = File(noBackupDir, "watchmode/key")

        /**
         * A key as pasted or typed: 8 to 200 visible ASCII characters, no spaces. Watchmode's keys are letters and digits;
         * this only refuses what is plainly not a key (a sentence, an empty field).
         */
        fun looksLikeKey(text: String): Boolean = text.length in 8..200 && text.all { it in '!'..'~' }
    }
}
