package com.fastmask.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal const val BACKUP_MIME_TYPE = "application/octet-stream"
internal val BACKUP_OPEN_MIME_TYPES = arrayOf(BACKUP_MIME_TYPE, "*/*")
private const val BACKUP_FILE_EXTENSION = ".fastmask-backup"
private const val MAX_BACKUP_FILE_BYTES = 5 * 1024 * 1024 // 5 MiB safety cap

internal fun suggestedBackupFileName(date: LocalDate = LocalDate.now()): String =
    "fastmask-${date.format(DateTimeFormatter.ISO_LOCAL_DATE)}$BACKUP_FILE_EXTENSION"

internal suspend fun writeBackupBytesToUri(
    context: Context,
    uri: Uri,
    bytes: ByteArray,
): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
            true
        } ?: false
    }.getOrDefault(false)
}

internal suspend fun deleteBackupDocument(
    context: Context,
    uri: Uri,
    onlyIfEmpty: Boolean,
): Unit = withContext(Dispatchers.IO) {
    runCatching {
        val empty = !onlyIfEmpty ||
            context.contentResolver.openInputStream(uri)?.use { it.read() == -1 } == true
        if (empty) DocumentsContract.deleteDocument(context.contentResolver, uri)
    }
}

internal suspend fun readBackupFromUri(
    context: Context,
    uri: Uri,
): Pair<String, ByteArray>? = withContext(Dispatchers.IO) {
    runCatching {
        val displayName = queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "backup$BACKUP_FILE_EXTENSION"
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > MAX_BACKUP_FILE_BYTES) return@runCatching null
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } ?: return@runCatching null
        displayName to bytes
    }.getOrNull()
}

private fun queryDisplayName(context: Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
            } else {
                null
            }
        }
    }.getOrNull()

/**
 * Persists read+write SAF permission for [treeUri] and returns a human-readable folder label,
 * or `null` if the permission could not be persisted.
 */
internal suspend fun takeBackupFolderPermission(
    context: Context,
    treeUri: Uri,
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(treeUri, flags)
        deriveFolderDisplayName(context, treeUri)
    }.getOrNull()
}

internal fun deriveFolderDisplayName(context: Context, treeUri: Uri): String {
    val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
    if (!treeDocId.isNullOrBlank()) {
        val afterColon = treeDocId.substringAfter(':', missingDelimiterValue = "").trim('/')
        if (afterColon.isNotBlank()) return afterColon
    }
    val docUri = runCatching {
        treeDocId?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
    }.getOrNull()
    val queried = docUri?.let { queryDisplayName(context, it) }
    if (!queried.isNullOrBlank()) return queried
    return treeUri.lastPathSegment
        ?.substringAfter(':', missingDelimiterValue = treeUri.lastPathSegment.orEmpty())
        ?.trim('/')
        ?.takeIf { it.isNotBlank() }
        ?: treeUri.toString()
}
