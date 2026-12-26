package org.libredrive.app.ui.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.libredrive.app.AppContainer
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.StorageBreakdown
import org.libredrive.app.domain.model.StorageQuota

data class StorageUiState(
    val quota: StorageQuota? = null,
    val breakdown: StorageBreakdown? = null,
    val isLoadingQuota: Boolean = false,
    val isAnalyzing: Boolean = false,
    val scannedFiles: Int = 0,
    val scannedBytes: Long = 0L,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
)

class StorageViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val _uiState = MutableStateFlow(StorageUiState())
    val uiState: StateFlow<StorageUiState> = _uiState.asStateFlow()

    val authState = container.authRepository.state
    val pgpState = container.pgpKeyRepository.state

    private var scanJob: Job? = null

    fun loadQuotaIfNeeded() {
        if (!container.authRepository.state.value.isSignedIn) return
        if (_uiState.value.quota != null || _uiState.value.isLoadingQuota) return
        refreshQuota()
    }

    fun refreshQuota() {
        if (!container.authRepository.state.value.isSignedIn) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingQuota = true, errorMessage = null) }
            try {
                val about = container.driveClient.getAbout()
                container.authRepository.updateUserProfile(about.user)
                _uiState.update { it.copy(quota = about.quota, isLoadingQuota = false) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingQuota = false,
                        errorMessage = e.message ?: "Failed to load Drive quota.",
                    )
                }
            }
        }
    }

    fun startDeepAnalysis() {
        if (!container.authRepository.state.value.isSignedIn) return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAnalyzing = true,
                    scannedFiles = 0,
                    scannedBytes = 0L,
                    errorMessage = null,
                )
            }
            try {
                val result = container.storageAnalyzer.analyze { filesCount, bytesCount ->
                    _uiState.update { it.copy(scannedFiles = filesCount, scannedBytes = bytesCount) }
                }
                _uiState.update {
                    it.copy(
                        quota = result.quota,
                        breakdown = result,
                        isAnalyzing = false,
                        infoMessage = "Analyzed ${result.totalFilesScanned} file(s).",
                    )
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(isAnalyzing = false, infoMessage = "Storage analysis cancelled.") }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isAnalyzing = false,
                        errorMessage = e.message ?: "Storage analysis failed.",
                    )
                }
            }
        }
    }

    fun cancelAnalysis() {
        scanJob?.cancel()
    }

    fun trashFileToReclaimSpace(file: DriveFile) {
        viewModelScope.launch {
            try {
                container.driveClient.trashFile(file.id)
                _uiState.update { it.copy(infoMessage = "Moved '${file.name}' to Trash.") }
                startDeepAnalysis()
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to move file to Trash.") }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }
}
