package org.libredrive.app.ui.status

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.libredrive.app.AppContainer

data class StatusScreenExtras(
    val nowEpochMs: Long = System.currentTimeMillis(),
    val networkLabel: String = "Checking...",
    val message: String? = null,
    val errorMessage: String? = null,
)

class StatusViewModel(
    private val container: AppContainer,
) : ViewModel() {

    val telemetry = container.telemetryRepository.snapshot
    val authState = container.authRepository.state
    val pgpState = container.pgpKeyRepository.state
    val transfers = container.transferManager.tasks

    private val _extras = MutableStateFlow(
        StatusScreenExtras(networkLabel = container.networkStatusLabel()),
    )
    val extras: StateFlow<StatusScreenExtras> = _extras.asStateFlow()

    init {
        viewModelScope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                container.telemetryRepository.refreshTimeWindow(now)
                _extras.update {
                    it.copy(
                        nowEpochMs = now,
                        networkLabel = container.networkStatusLabel(),
                    )
                }
                delay(1000L)
            }
        }
    }

    fun refreshTokenNow() {
        viewModelScope.launch {
            val result = container.authRepository.forceRefreshNow()
            result.onSuccess {
                _extras.update { it.copy(message = "Access token refreshed successfully.", errorMessage = null) }
            }.onFailure { err ->
                _extras.update { it.copy(errorMessage = err.message ?: "Token refresh failed.") }
            }
        }
    }

    fun cancelTransfer(taskId: String) {
        container.transferManager.cancelTask(taskId)
    }

    fun clearFinishedTransfers() {
        container.transferManager.clearFinished()
    }

    fun resetTelemetry() {
        container.telemetryRepository.resetSession()
        _extras.update { it.copy(message = "Telemetry session counters reset.") }
    }

    fun exportTelemetrySummary(): String = container.telemetryRepository.exportSummaryJson()

    fun clearMessages() {
        _extras.update { it.copy(message = null, errorMessage = null) }
    }
}
