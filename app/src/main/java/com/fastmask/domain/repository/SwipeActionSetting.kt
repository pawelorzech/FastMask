package com.fastmask.domain.repository

import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import kotlinx.coroutines.flow.Flow

interface SwipeActionSetting {
    val rowTapAction: Flow<RowTapAction>
    val swipeStartToEnd: Flow<SwipeAction>
    val swipeEndToStart: Flow<SwipeAction>
    suspend fun setRowTapAction(action: RowTapAction)
    suspend fun setSwipeStartToEnd(action: SwipeAction)
    suspend fun setSwipeEndToStart(action: SwipeAction)
}
