package com.fastmask.domain.repository

import com.fastmask.domain.model.SwipeAction
import kotlinx.coroutines.flow.Flow

interface SwipeActionSetting {
    val swipeStartToEnd: Flow<SwipeAction>
    val swipeEndToStart: Flow<SwipeAction>
    suspend fun setSwipeStartToEnd(action: SwipeAction)
    suspend fun setSwipeEndToStart(action: SwipeAction)
}
