package com.fastmask.domain.repository

/** Purges all on-device system search documents and dynamic mask shortcuts immediately. */
fun interface SystemSearchCleaner {
    suspend fun purge()
}
