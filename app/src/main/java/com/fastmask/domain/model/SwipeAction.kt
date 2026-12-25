package com.fastmask.domain.model

enum class SwipeAction {
    TOGGLE_STATE,
    PIN_UNPIN,
    COPY,
    ARCHIVE,
    NONE;

    companion object {
        val DEFAULT_START_TO_END: SwipeAction = TOGGLE_STATE
        val DEFAULT_END_TO_START: SwipeAction = ARCHIVE

        fun fromName(name: String?, default: SwipeAction): SwipeAction =
            entries.firstOrNull { it.name == name } ?: default
    }
}
