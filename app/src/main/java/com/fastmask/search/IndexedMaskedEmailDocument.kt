package com.fastmask.search

import androidx.appsearch.annotation.Document
import androidx.appsearch.app.AppSearchSchema
import com.fastmask.domain.model.MaskedEmail

@Document(name = "IndexedMaskedEmail")
data class IndexedMaskedEmailDocument(
    @Document.Namespace
    val namespace: String = NAMESPACE,
    @Document.Id
    val id: String,
    @Document.StringProperty(
        indexingType = AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES,
    )
    val email: String,
    @Document.StringProperty(
        indexingType = AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES,
    )
    val localPart: String,
    @Document.StringProperty(
        indexingType = AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES,
    )
    val siteHost: String,
    @Document.StringProperty(
        indexingType = AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES,
    )
    val forDomain: String,
    @Document.StringProperty(
        indexingType = AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES,
    )
    val description: String,
) {
    companion object {
        const val NAMESPACE = "active_masks"
    }
}

internal fun MaskedEmail.toSearchDocument(): IndexedMaskedEmailDocument =
    IndexedMaskedEmailDocument(
        id = id,
        email = email,
        localPart = localPart,
        siteHost = siteHost.orEmpty(),
        forDomain = forDomain.orEmpty(),
        description = description.orEmpty(),
    )
