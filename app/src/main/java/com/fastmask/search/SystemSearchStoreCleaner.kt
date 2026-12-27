package com.fastmask.search

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.SystemSearchCleaner
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SystemSearchStoreCleaner @Inject constructor(
    private val appSearchStore: MaskAppSearchStore,
    private val shortcutPublisher: MaskDynamicShortcutPublisher,
) : SystemSearchCleaner {
    override suspend fun purge() {
        runSuspendCatching { appSearchStore.clear() }
        runSuspendCatching { shortcutPublisher.clear() }
    }
}
