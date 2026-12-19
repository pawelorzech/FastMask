package com.fastmask.core.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Appended to the application id to form the FileProvider authority; the
 * manifest's `${applicationId}.fileprovider` must stay equal to it.
 */
private const val FILE_PROVIDER_AUTHORITY_SUFFIX = ".fileprovider"

/**
 * Builds a share intent with a temporary read grant on the FileProvider URI so
 * the share target needs no storage permission.
 */
fun csvShareIntent(
    context: Context,
    file: File,
): Intent {
    val uri: Uri =
        FileProvider.getUriForFile(
            context,
            context.packageName + FILE_PROVIDER_AUTHORITY_SUFFIX,
            file,
        )
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
