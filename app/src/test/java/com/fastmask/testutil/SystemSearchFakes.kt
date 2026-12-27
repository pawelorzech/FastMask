package com.fastmask.testutil

import com.fastmask.domain.model.SystemSearchIndexStatus
import com.fastmask.domain.repository.SystemSearchIndexer
import com.fastmask.domain.repository.SystemSearchSetting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeSystemSearchSetting(initial: Boolean = false) : SystemSearchSetting {
    private val _enabled = MutableStateFlow(initial)
    override val enabled: Flow<Boolean> = _enabled
    var setCalls = 0
        private set

    override suspend fun setEnabled(enabled: Boolean) {
        setCalls++
        _enabled.value = enabled
    }

    val current: Boolean get() = _enabled.value
}

class FakeSystemSearchIndexer(
    initialStatus: SystemSearchIndexStatus = SystemSearchIndexStatus(),
) : SystemSearchIndexer {
    private val _status = MutableStateFlow(initialStatus)
    override val status: StateFlow<SystemSearchIndexStatus> = _status.asStateFlow()

    var reindexCalls = 0
        private set
    var purgeCalls = 0
        private set

    fun emitStatus(status: SystemSearchIndexStatus) {
        _status.value = status
    }

    override suspend fun reindexNow() {
        reindexCalls++
    }

    override suspend fun purge() {
        purgeCalls++
        _status.value = SystemSearchIndexStatus()
    }
}
