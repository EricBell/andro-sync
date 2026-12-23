package com.localgallery.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localgallery.data.NasDraft
import com.localgallery.data.NasRepository
import com.localgallery.data.SaveResult
import com.localgallery.data.prefs.NasSettings
import com.localgallery.data.remote.CertificateInfo
import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.NasResult
import com.localgallery.data.remote.NasUrl
import com.localgallery.data.remote.NasUrlCheck
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface TestOutcome {
    data object Success : TestOutcome
    data class Failed(val message: String) : TestOutcome
}

/** A certificate the user is being asked to trust. */
data class CertificatePrompt(val certificate: CertificateInfo, val changed: Boolean)

data class SettingsUiState(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val allowCleartext: Boolean = false,
    val trustedFingerprint: String? = null,
    val showPassword: Boolean = false,
    val loaded: Boolean = false,
    val testing: Boolean = false,
    val testResult: TestOutcome? = null,
    val certificatePrompt: CertificatePrompt? = null,
    val message: String? = null,
    /** The phone is blocking local-network access, so a test can't work until the user allows it. */
    val localNetworkBlocked: Boolean = false,
) {
    /** Advice or an error about the address field, shown as you type. Empty input shows nothing yet. */
    val urlHint: UrlHint? by lazy(LazyThreadSafetyMode.NONE) {
        if (url.isBlank()) {
            null
        } else {
            when (val check = NasUrl.check(url)) {
                is NasUrlCheck.Invalid -> UrlHint(check.reason, isError = true)
                is NasUrlCheck.Valid -> check.warning?.let { UrlHint(it, isError = false) }
            }
        }
    }
}

data class UrlHint(val text: String, val isError: Boolean)

class SettingsViewModel(private val repository: NasRepository) : ViewModel() {

    private val state = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = state

    /** Short description of the saved NAS for the Menu row, e.g. "eric @ nas.local". */
    val summary: StateFlow<String> = repository.settings
        .map(::summarize)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    init {
        viewModelScope.launch {
            val saved = repository.settings.first()
            state.update {
                it.copy(
                    url = saved.baseUrl,
                    username = saved.username,
                    password = saved.password,
                    allowCleartext = saved.allowCleartext,
                    trustedFingerprint = saved.trustedFingerprint,
                    loaded = true,
                )
            }
        }
    }

    fun onUrlChange(value: String) = edit { it.copy(url = value) }
    fun onUsernameChange(value: String) = edit { it.copy(username = value) }
    fun onPasswordChange(value: String) {
        if (value != state.value.password) edit { it.copy(password = value) }
    }
    fun onAllowCleartextChange(value: Boolean) = edit { it.copy(allowCleartext = value) }
    fun forgetCertificate() = edit { it.copy(trustedFingerprint = null) }
    fun togglePasswordVisible() = state.update { it.copy(showPassword = !it.showPassword) }
    fun dismissMessage() = state.update { it.copy(message = null) }
    fun dismissCertificatePrompt() = state.update { it.copy(certificatePrompt = null) }

    /** Any edit invalidates the last test result and any saved/err message. */
    private fun edit(change: (SettingsUiState) -> SettingsUiState) =
        state.update { change(it).copy(testResult = null, message = null) }

    /** The user declined the local-network permission: explain instead of letting the test time out. */
    fun onLocalNetworkDenied() = state.update {
        it.copy(
            testing = false,
            localNetworkBlocked = true,
            testResult = TestOutcome.Failed(
                "This phone is blocking the app from reaching devices on your home network, so the NAS can't be " +
                    "tested. Allow \"Nearby devices\" (local network) for this app in its settings.",
            ),
        )
    }

    fun testConnection() {
        if (state.value.testing) return
        val draft = draft()
        state.update { it.copy(testing = true, testResult = null, message = null, certificatePrompt = null, localNetworkBlocked = false) }
        viewModelScope.launch {
            val outcome = try {
                repository.testConnection(draft)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NasResult.Failure(NasError.Other("Test failed: ${e.message ?: e.javaClass.simpleName}"))
            }
            state.update { current ->
                when (outcome) {
                    is NasResult.Success -> current.copy(testing = false, testResult = TestOutcome.Success)
                    is NasResult.Failure -> {
                        val error = outcome.error
                        current.copy(
                            testing = false,
                            testResult = TestOutcome.Failed(describe(error)),
                            certificatePrompt = (error as? NasError.UntrustedCertificate)
                                ?.let { CertificatePrompt(it.certificate, it.pinChanged) },
                        )
                    }
                }
            }
        }
    }

    /** The user compared the fingerprint and chose to trust it. Pins it for this profile and re-tests. */
    fun trustCertificate() {
        val prompt = state.value.certificatePrompt ?: return
        state.update { it.copy(trustedFingerprint = prompt.certificate.sha256, certificatePrompt = null, testResult = null) }
        testConnection()
    }

    fun save() {
        val draft = draft()
        viewModelScope.launch {
            val message = when (val result = repository.save(draft)) {
                is SaveResult.Saved -> "Saved."
                is SaveResult.Invalid -> result.reason
            }
            val normalized = (NasUrl.check(draft.baseUrl) as? NasUrlCheck.Valid)?.url?.toString()
            state.update { it.copy(message = message, url = if (message == "Saved." && normalized != null) normalized else it.url) }
        }
    }

    private fun draft(): NasDraft = state.value.let {
        NasDraft(it.url, it.username, it.password, it.allowCleartext, it.trustedFingerprint)
    }

    private fun summarize(settings: NasSettings): String {
        if (!settings.isConfigured) return "Not set up"
        val host = (NasUrl.check(settings.baseUrl) as? NasUrlCheck.Valid)?.url?.host ?: settings.baseUrl
        return "${settings.username} @ $host"
    }

    class Factory(private val repository: NasRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(repository) as T
    }
}
