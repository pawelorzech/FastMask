package com.fastmask.domain.model

import java.time.Instant

data class SystemSearchIndexStatus(
    val indexedCount: Int = 0,
    val isIndexing: Boolean = false,
    val lastIndexedAt: Instant? = null,
)
