package com.phoneautopilot.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates, wraps, and retrieves the 256-bit SQLCipher database passphrase.
 */
@Singleton
class DatabasePassphraseProvider
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val keystoreManager: KeystoreManager,
) {
    private val keyFile: File
        get() = File(context.noBackupFilesDir, PASSPHRASE_FILE_NAME)

    /** Returns the decrypted 32-byte passphrase, creating and persisting a random one on first run. */
    @Synchronized
    fun getOrCreatePassphrase(): ByteArray {
        if (keyFile.exists()) {
            val wrapped = keyFile.readBytes()
            return keystoreManager.decrypt(wrapped)
        }
        val rawPassphrase = ByteArray(PASSPHRASE_BYTES).also { SecureRandom().nextBytes(it) }
        val wrapped = keystoreManager.encrypt(rawPassphrase)
        keyFile.parentFile?.mkdirs()
        keyFile.writeBytes(wrapped)
        return rawPassphrase
    }

    /** Securely wipes both the wrapped passphrase file and the Keystore master key. */
    @Synchronized
    fun wipeAllKeys() {
        if (keyFile.exists()) {
            val len = keyFile.length().toInt().coerceAtLeast(1)
            keyFile.writeBytes(ByteArray(len))
            keyFile.delete()
        }
        keystoreManager.deleteMasterKey()
    }

    companion object {
        private const val PASSPHRASE_FILE_NAME = "autopilot_db_key.enc"
        private const val PASSPHRASE_BYTES = 32
    }
}
