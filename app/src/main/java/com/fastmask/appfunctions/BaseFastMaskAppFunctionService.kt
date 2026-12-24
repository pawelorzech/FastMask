package com.fastmask.appfunctions

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint

/**
 * Android 16+ (API 36) create-only AppFunctions entry point for FastMask.
 *
 * KSP generates the concrete `FastMaskAppFunctionService` subclass and `fastmask_app_functions.xml`
 * schema asset from this declaration. Existing masked email addresses are never exposed for read,
 * list, search, update, archive, or delete operations.
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
@AppFunctionServiceEntryPoint(
    serviceName = "FastMaskAppFunctionService",
    appFunctionXmlFileName = "fastmask_app_functions",
)
abstract class BaseFastMaskAppFunctionService : AppFunctionService() {

    /**
     * Creates a new enabled FastMask masked email address on the user's signed-in Fastmail
     * account. Fails closed without creating an address if FastMask app lock is enabled, if
     * FastMask is in demo mode, or if no Fastmail account is signed in.
     *
     * @param forDomain Optional website domain or URL where the masked email will be used (for
     *   example, "example.com" or "https://example.com").
     * @param description Optional short note describing what the masked email is for.
     * @return A [CreatedMaskResult] containing the structured status and, when created, the new
     *   masked email address, identifier, normalized domain, and description.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun createMaskedEmail(
        forDomain: String? = null,
        description: String? = null,
    ): CreatedMaskResult {
        val provider = applicationContext as? MaskedEmailAppFunctionProvider
            ?: return CreatedMaskResult(status = CreatedMaskStatus.FAILED)
        return provider.maskedEmailAppFunctionHandler.createMaskedEmail(
            forDomain = forDomain,
            description = description,
        )
    }
}
