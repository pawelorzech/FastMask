package com.fastmask.domain.model

enum class RowTapAction {
    OPEN_DETAILS,
    COPY_EMAIL;

    companion object {
        val DEFAULT: RowTapAction = OPEN_DETAILS

        fun fromName(name: String?): RowTapAction =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
