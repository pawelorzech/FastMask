package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

/** Whether turning a mask off from the detail screen asks for confirmation first. Off until opted in. */
interface ConfirmDisableSetting {
    val confirmBeforeDisable: Flow<Boolean>
    suspend fun setConfirmBeforeDisable(confirm: Boolean)
}
