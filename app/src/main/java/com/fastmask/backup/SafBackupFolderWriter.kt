package com.fastmask.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import com.fastmask.domain.model.AutoBackupFailureReason
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

internal sealed interface FolderWriteResult {
    data class Written(val displayName: String) : FolderWriteResult
    data class Failed(val reason: AutoBackupFailureReason, val retryable: Boolean) : FolderWriteResult
}

internal interface BackupFolderClient {
    fun writeBackup(treeUriString: String, fileName: String, bytes: ByteArray): FolderWriteResult
    fun listFiles(treeUriString: String): List<BackupFolderEntry>
    fun deleteFile(treeUriString: String, documentId: String): Boolean
}

@Singleton
internal class SafBackupFolderClient @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : BackupFolderClient {

    override fun writeBackup(
        treeUriString: String,
        fileName: String,
        bytes: ByteArray,
    ): FolderWriteResult {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull()
            ?: return FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)

        if (!hasPersistedWritePermission(treeUri)) {
            return FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)
        }

        val resolver = context.contentResolver
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)
        val parentDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        var createdUri: Uri? = null
        return try {
            createdUri = DocumentsContract.createDocument(
                resolver,
                parentDocumentUri,
                BACKUP_MIME_TYPE,
                fileName,
            ) ?: return FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)

            val wrote = resolver.openOutputStream(createdUri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
                true
            } ?: false

            if (!wrote) {
                runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
                FolderWriteResult.Failed(AutoBackupFailureReason.WRITE_FAILED, retryable = true)
            } else {
                FolderWriteResult.Written(fileName)
            }
        } catch (security: SecurityException) {
            FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)
        } catch (io: IOException) {
            createdUri?.let { uri -> runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
            if (isNoSpaceError(io)) {
                FolderWriteResult.Failed(AutoBackupFailureReason.STORAGE_FULL, retryable = true)
            } else {
                FolderWriteResult.Failed(AutoBackupFailureReason.WRITE_FAILED, retryable = true)
            }
        } catch (error: Exception) {
            createdUri?.let { uri -> runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
            if (isPermissionOrMissingFolderError(error)) {
                FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)
            } else {
                FolderWriteResult.Failed(AutoBackupFailureReason.WRITE_FAILED, retryable = true)
            }
        }
    }

    override fun listFiles(treeUriString: String): List<BackupFolderEntry> {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return emptyList()
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        return runCatching {
            val entries = mutableListOf<BackupFolderEntry>()
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val modifiedIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val modified = if (modifiedIdx >= 0 && !cursor.isNull(modifiedIdx)) {
                        cursor.getLong(modifiedIdx)
                    } else {
                        0L
                    }
                    if (!docId.isNullOrBlank() && !name.isNullOrBlank()) {
                        entries += BackupFolderEntry(
                            documentId = docId,
                            displayName = name,
                            lastModifiedEpochMs = modified,
                        )
                    }
                }
            }
            entries
        }.getOrDefault(emptyList())
    }

    override fun deleteFile(treeUriString: String, documentId: String): Boolean {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return false
        return runCatching {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
            DocumentsContract.deleteDocument(context.contentResolver, docUri)
        }.getOrDefault(false)
    }

    private fun hasPersistedWritePermission(treeUri: Uri): Boolean =
        runCatching {
            context.contentResolver.persistedUriPermissions.any { permission ->
                permission.uri == treeUri && permission.isWritePermission && permission.isReadPermission
            }
        }.getOrDefault(false)

    private fun isNoSpaceError(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is ErrnoException && current.errno == OsConstants.ENOSPC) return true
            val msg = current.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("No space left", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun isPermissionOrMissingFolderError(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is SecurityException || current is IllegalArgumentException) return true
            current = current.cause
        }
        return false
    }

    private companion object {
        const val BACKUP_MIME_TYPE = "application/octet-stream"
    }
}
