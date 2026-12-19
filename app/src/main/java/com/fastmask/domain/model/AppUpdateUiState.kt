package com.fastmask.domain.model

sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState

    data object ReadyToInstall : AppUpdateUiState
}
