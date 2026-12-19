package com.fastmask.domain.repository

import com.fastmask.domain.model.MaskedEmail
import java.io.File

interface MaskExporter {
    suspend fun export(fetch: suspend () -> Result<List<MaskedEmail>>): ExportOutcome
}

sealed interface ExportOutcome {
    data class Written(
        val file: File,
    ) : ExportOutcome

    data class FetchFailed(
        val error: Throwable,
    ) : ExportOutcome

    data object WriteFailed : ExportOutcome

    /** A sign-out landed during the export; the file was never written and the user needs no error. */
    data object Cancelled : ExportOutcome
}
