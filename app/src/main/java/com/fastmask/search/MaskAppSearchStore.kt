package com.fastmask.search

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.appsearch.app.AppSearchSession
import androidx.appsearch.app.PutDocumentsRequest
import androidx.appsearch.app.SearchSpec
import androidx.appsearch.app.SetSchemaRequest
import androidx.appsearch.platformstorage.PlatformStorage
import com.fastmask.domain.model.MaskedEmail
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface MaskAppSearchStore {
    suspend fun replaceAll(masks: List<MaskedEmail>)
    suspend fun clear()
}

/**
 * On-device PlatformStorage AppSearch store for active masks.
 * Gated to Android 12+ (API 31+); API 26–30 devices are a safe no-op and rely on dynamic shortcuts.
 */
@Singleton
class PlatformMaskAppSearchStore internal constructor(
    private val context: Context,
    private val sdkInt: Int,
) : MaskAppSearchStore {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        sdkInt = Build.VERSION.SDK_INT,
    )

    override suspend fun replaceAll(masks: List<MaskedEmail>) {
        if (sdkInt < Build.VERSION_CODES.S || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        replaceAllApi31(masks)
    }

    override suspend fun clear() {
        if (sdkInt < Build.VERSION_CODES.S || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        clearApi31()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun replaceAllApi31(masks: List<MaskedEmail>) {
        val session = openSessionApi31()
        try {
            val schemaRequest = SetSchemaRequest.Builder()
                .addDocumentClasses(IndexedMaskedEmailDocument::class.java)
                .setSchemaTypeDisplayedBySystem(SCHEMA_NAME, true)
                .setForceOverride(true)
                .build()
            session.setSchemaAsync(schemaRequest).await()

            val clearSpec = SearchSpec.Builder()
                .addFilterNamespaces(IndexedMaskedEmailDocument.NAMESPACE)
                .build()
            session.removeAsync("", clearSpec).await()

            if (masks.isNotEmpty()) {
                val documents = masks.map { it.toSearchDocument() }
                val putRequest = PutDocumentsRequest.Builder()
                    .addDocuments(documents)
                    .build()
                session.putAsync(putRequest).await()
            }
        } finally {
            session.close()
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun clearApi31() {
        val session = openSessionApi31()
        try {
            val clearSpec = SearchSpec.Builder()
                .addFilterNamespaces(IndexedMaskedEmailDocument.NAMESPACE)
                .build()
            session.removeAsync("", clearSpec).await()
            val emptySchema = SetSchemaRequest.Builder()
                .setForceOverride(true)
                .build()
            session.setSchemaAsync(emptySchema).await()
        } finally {
            session.close()
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun openSessionApi31(): AppSearchSession {
        val searchContext = PlatformStorage.SearchContext.Builder(context, DATABASE_NAME).build()
        return PlatformStorage.createSearchSessionAsync(searchContext).await()
    }

    internal companion object {
        internal const val DATABASE_NAME = "fastmask_active_masks"
        private const val SCHEMA_NAME = "IndexedMaskedEmail"
    }
}
