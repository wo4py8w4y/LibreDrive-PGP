package org.libredrive.app.ui.config

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.libredrive.app.AppContainer
import org.libredrive.app.domain.model.OAuthClientCredentials
import org.libredrive.app.domain.model.OAuthScopeOption
import org.libredrive.app.domain.util.CredentialsJsonParser
import org.libredrive.app.domain.util.CredentialsParseResult

data class ConfigMessageState(
    val isTestingConnection: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val lastCredentialsError: String? = null,
)

class ConfigViewModel(
    private val container: AppContainer,
) : ViewModel() {

    val authState = container.authRepository.state
    val settings = container.settingsRepository.settings

    private val _uiMessage = MutableStateFlow(ConfigMessageState())
    val uiMessage: StateFlow<ConfigMessageState> = _uiMessage.asStateFlow()

    fun saveManualCredentials(clientId: String, clientSecret: String?) {
        val cleanId = clientId.trim()
        if (!CredentialsJsonParser.isValidClientId(cleanId)) {
            _uiMessage.update {
                it.copy(
                    lastCredentialsError = "Client ID must end in '.apps.googleusercontent.com' and contain no spaces.",
                    errorMessage = null,
                )
            }
            return
        }
        viewModelScope.launch {
            container.authRepository.saveCredentials(
                OAuthClientCredentials(
                    clientId = cleanId,
                    clientSecret = clientSecret?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
            container.settingsRepository.setWizardStepCompleted(4, true)
            _uiMessage.update {
                it.copy(
                    lastCredentialsError = null,
                    statusMessage = "OAuth credentials encrypted with Android Keystore AES-256-GCM.",
                )
            }
        }
    }

    fun importCredentialsJson(rawJson: String) {
        when (val result = CredentialsJsonParser.parse(rawJson)) {
            is CredentialsParseResult.Error -> {
                _uiMessage.update { it.copy(lastCredentialsError = result.userMessage) }
            }
            is CredentialsParseResult.Success -> {
                viewModelScope.launch {
                    container.authRepository.saveCredentials(result.credentials)
                    container.settingsRepository.setWizardStepCompleted(4, true)
                    _uiMessage.update {
                        it.copy(
                            lastCredentialsError = null,
                            statusMessage = "Imported Desktop OAuth client and encrypted locally.",
                        )
                    }
                }
            }
        }
    }

    fun startSignIn(scope: OAuthScopeOption, openBrowser: (String) -> Unit) {
        viewModelScope.launch {
            container.settingsRepository.setSelectedScope(scope)
            val result = container.authRepository.performBrowserSignIn(
                scope = scope,
                openBrowser = openBrowser,
            )
            result.onSuccess {
                container.settingsRepository.setWizardStepCompleted(5, true)
                testConnection()
            }.onFailure { err ->
                _uiMessage.update { it.copy(errorMessage = err.message ?: "Sign-in failed.") }
            }
        }
    }

    fun cancelSignIn() {
        container.authRepository.cancelActiveSignIn()
    }

    fun testConnection() {
        viewModelScope.launch {
            _uiMessage.update { it.copy(isTestingConnection = true, errorMessage = null) }
            try {
                val about = container.driveClient.getAbout()
                container.authRepository.updateUserProfile(about.user)
                _uiMessage.update {
                    it.copy(
                        isTestingConnection = false,
                        statusMessage = "Connected as ${about.user.emailAddress}.",
                    )
                }
            } catch (e: Exception) {
                _uiMessage.update {
                    it.copy(
                        isTestingConnection = false,
                        errorMessage = e.message ?: "Connection test failed.",
                    )
                }
            }
        }
    }

    fun signOutAndRevoke() {
        viewModelScope.launch {
            container.authRepository.signOutAndRevoke()
            _uiMessage.update { it.copy(statusMessage = "Signed out and requested Google token revocation.") }
        }
    }

    fun wipeAllCredentialsAndData() {
        viewModelScope.launch {
            container.authRepository.wipeAllData()
            container.settingsRepository.clearAll()
            container.telemetryRepository.resetSession()
            _uiMessage.update { it.copy(statusMessage = "All credentials, tokens, and settings were wiped.") }
        }
    }

    fun setWizardStep(step: Int, completed: Boolean) {
        viewModelScope.launch { container.settingsRepository.setWizardStepCompleted(step, completed) }
    }

    fun setChunkSize(bytes: Int) {
        viewModelScope.launch { container.settingsRepository.setChunkSizeBytes(bytes) }
    }

    fun setVerifyChecksum(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setVerifyChecksumOnMove(enabled) }
    }

    fun setTrashOnMove(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setTrashOnDriveMove(enabled) }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setWifiOnlyTransfers(enabled) }
    }

    fun setRefreshBuffer(seconds: Long) {
        viewModelScope.launch { container.settingsRepository.setTokenRefreshBufferSeconds(seconds) }
    }

    fun setScope(scope: OAuthScopeOption) {
        viewModelScope.launch { container.settingsRepository.setSelectedScope(scope) }
    }

    fun addSafFolder(uri: Uri) {
        container.localFileRepository.persistSafPermission(uri)
        viewModelScope.launch {
            container.settingsRepository.addSafTreeUri(uri.toString())
            _uiMessage.update { it.copy(statusMessage = "Linked local folder.") }
        }
    }

    fun removeSafFolder(uriString: String) {
        container.localFileRepository.releaseSafPermission(Uri.parse(uriString))
        viewModelScope.launch {
            container.settingsRepository.removeSafTreeUri(uriString)
            _uiMessage.update { it.copy(statusMessage = "Removed linked folder.") }
        }
    }

    fun clearMessages() {
        _uiMessage.update { it.copy(statusMessage = null, errorMessage = null) }
    }
}
