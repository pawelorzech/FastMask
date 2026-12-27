package com.fastmask.data.local

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import com.fastmask.domain.model.MIN_BACKUP_PASSPHRASE_LENGTH
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import javax.crypto.AEADBadTagException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores the automatic backup passphrase encrypted in an app-private file using
 * Android Keystore AES-256-GCM ([KeystoreAesGcm]).
 *
 * The passphrase is never stored in plaintext [SettingsDataStore] or SharedPreferences.
 */
@Singleton
class AutoBackupPassphraseStoreImpl internal constructor(
    private val filesDir: File,
    private val crypto: AesGcmCrypto,
) : AutoBackupPassphraseStore {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        filesDir = context.filesDir,
        crypto = KeystoreAesGcm,
    )

    private val lock = Any()
    private val passphraseFile: File get() = File(filesDir, FILE_NAME)
    private val tempFile: File get() = File(filesDir, TEMP_FILE_NAME)

    private val _hasPassphraseFlow = MutableStateFlow(passphraseFile.isFile)
    override val hasPassphraseFlow: Flow<Boolean> = _hasPassphraseFlow.asStateFlow()

    override fun savePassphrase(passphrase: CharArray): Boolean {
        return try {
            if (passphrase.size < MIN_BACKUP_PASSPHRASE_LENGTH) {
                return false
            }
            val utf8Bytes = encodeUtf8(passphrase)
            try {
                synchronized(lock) {
                    val encrypted = runCatching {
                        crypto.encrypt(utf8Bytes, AAD)
                    }.getOrNull() ?: return false
                    val written = writeFileAtomically(passphraseFile, tempFile, encrypted)
                    if (written) {
                        _hasPassphraseFlow.value = true
                    }
                    written
                }
            } finally {
                utf8Bytes.fill(0)
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override fun readPassphrase(): CharArray? = synchronized(lock) {
        val target = passphraseFile
        if (!target.isFile) {
            _hasPassphraseFlow.value = false
            return@synchronized null
        }
        val result = runCatching {
            val plaintext = crypto.decrypt(target.readBytes(), AAD)
            try {
                decodeUtf8(plaintext)
            } finally {
                plaintext.fill(0)
            }
        }
        val chars = result.getOrNull()
        if (chars != null) {
            if (chars.size < MIN_BACKUP_PASSPHRASE_LENGTH) {
                chars.fill('\u0000')
                deleteFilesLocked()
                return@synchronized null
            }
            _hasPassphraseFlow.value = true
            return@synchronized chars
        }
        val error = result.exceptionOrNull()
        if (error != null && isPermanentDecryptFailure(error)) {
            deleteFilesLocked()
        }
        null
    }

    override fun hasPassphrase(): Boolean = synchronized(lock) {
        val exists = passphraseFile.isFile
        _hasPassphraseFlow.value = exists
        exists
    }

    override fun clearPassphrase() {
        synchronized(lock) {
            deleteFilesLocked()
        }
    }

    private fun deleteFilesLocked() {
        runCatching {
            passphraseFile.delete()
            tempFile.delete()
        }
        _hasPassphraseFlow.value = false
    }

    private fun isPermanentDecryptFailure(error: Throwable): Boolean =
        error is CorruptEnvelopeException ||
            error is KeyMissingException ||
            error is AEADBadTagException ||
            error is KeyPermanentlyInvalidatedException

    private fun encodeUtf8(chars: CharArray): ByteArray {
        val byteBuffer = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
        return try {
            ByteArray(byteBuffer.remaining()).also { byteBuffer.get(it) }
        } finally {
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
        }
    }

    private fun decodeUtf8(bytes: ByteArray): CharArray {
        val charBuffer = Charsets.UTF_8.decode(ByteBuffer.wrap(bytes))
        return try {
            CharArray(charBuffer.remaining()).also { charBuffer.get(it) }
        } finally {
            if (charBuffer.hasArray()) {
                charBuffer.array().fill('\u0000')
            }
        }
    }

    companion object {
        internal const val FILE_NAME = "auto_backup_passphrase.v1.enc"
        internal const val TEMP_FILE_NAME = "auto_backup_passphrase.v1.enc.tmp"
        private val AAD = "com.fastmask.autobackup.passphrase.v1".toByteArray(Charsets.UTF_8)
    }
}
