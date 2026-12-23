package com.fastmask.domain.model

enum class WatchInterval(val minutes: Long) {
    FIFTEEN_MINUTES(15L),
    THIRTY_MINUTES(30L),
    ONE_HOUR(60L),
    THREE_HOURS(180L);

    companion object {
        val DEFAULT: WatchInterval = FIFTEEN_MINUTES

        fun fromName(name: String?): WatchInterval =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
