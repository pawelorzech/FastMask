package com.fastmask.ui.common

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.WatchInterval

@get:StringRes
val WatchInterval.labelRes: Int
    get() = when (this) {
        WatchInterval.FIFTEEN_MINUTES -> R.string.watch_interval_15m
        WatchInterval.THIRTY_MINUTES -> R.string.watch_interval_30m
        WatchInterval.ONE_HOUR -> R.string.watch_interval_1h
        WatchInterval.THREE_HOURS -> R.string.watch_interval_3h
    }

@get:StringRes
val WatchInterval.shortLabelRes: Int
    get() = when (this) {
        WatchInterval.FIFTEEN_MINUTES -> R.string.watch_interval_15m_short
        WatchInterval.THIRTY_MINUTES -> R.string.watch_interval_30m_short
        WatchInterval.ONE_HOUR -> R.string.watch_interval_1h_short
        WatchInterval.THREE_HOURS -> R.string.watch_interval_3h_short
    }
