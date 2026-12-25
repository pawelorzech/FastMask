package com.fastmask.domain.repository

/**
 * Persists the version and locale fingerprint of the last Glance widget preview
 * successfully registered on Android 15+, so steady-state cold starts skip
 * redundant Glance composition and AppWidgetManager IPC.
 */
interface WidgetPreviewStore {
    suspend fun widgetPreviewFingerprint(): String?
    suspend fun setWidgetPreviewFingerprint(fingerprint: String)
}
