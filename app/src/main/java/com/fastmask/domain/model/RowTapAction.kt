package com.fastmask.domain.model

enum class RowTapAction {
    COPY_EMAIL,
    OPEN_DETAILS;

    companion object {
        val DEFAULT: RowTapAction = COPY_EMAIL

        fun fromName(name: String?): RowTapAction =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
