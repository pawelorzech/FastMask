package com.fastmask.domain.model

enum class AppLockTimeout(val durationMillis: Long) {
    IMMEDIATE(0L),
    ONE_MINUTE(60_000L),
    TWO_MINUTES(120_000L),
    FIVE_MINUTES(300_000L),
    TEN_MINUTES(600_000L),
    ONE_HOUR(3_600_000L);

    companion object {
        val DEFAULT: AppLockTimeout = IMMEDIATE

        fun fromName(name: String?): AppLockTimeout =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
