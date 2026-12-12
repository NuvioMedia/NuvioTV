package com.nuvio.tv.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.simkl.SimklAuthError
import com.nuvio.tv.data.simkl.SimklAuthException
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.data.simkl.SimklConnectionMode
import com.nuvio.tv.data.simkl.SimklPinPollResult
import com.nuvio.tv.data.simkl.SimklRewatchConsentRepository
import com.nuvio.tv.data.simkl.SimklSyncRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SimklSettingsUiState(
    val mode: SimklConnectionMode = SimklConnectionMode.DISCONNECTED,
    val credentialsConfigured: Boolean = true,
    val isLoading: Boolean = false,
    val isPolling: Boolean = false,
    val username: String? = null,
    val userCode: String? = null,
    val verificationUri: String? = null,
    val qrUri: String? = null,
    val expiresAtEpochMs: Long? = null,
    val pollIntervalSeconds: Int = 5,
    val needsV2Reconnect: Boolean = false,
    val isReconnecting: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class SimklSettingsViewModel @Inject constructor(
    private val authRepository: SimklAuthRepository,
    private val syncRepository: SimklSyncRepository,
    private val rewatchConsentRepository: SimklRewatchConsentRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        SimklSettingsUiState(credentialsConfigured = authRepository.hasRequiredCredentials())
    )
    val uiState: StateFlow<SimklSettingsUiState> = _uiState.asStateFlow()
    private var connectJob: Job? = null
    private var identityRefreshJob: Job? = null
    private var pollJob: Job? = null
    private var reconnectFlowActive: Boolean = false

    init {
        viewModelScope.launch {
            authRepository.state.collectLatest { state ->
                if (!state.isAuthenticated) {
                    reconnectFlowActive = false
                } else if (
                    shouldClearSimklCacheOnReconnect(
                        previousAccountId = state.pendingReconnectPreviousAccountId,
                        currentAccountId = state.accountId
                    )
                ) {
                    rewatchConsentRepository.clear()
                    syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
                }
                val isReconnecting = state.isAuthenticated && (reconnectFlowActive || state.isReconnecting)
                val needsV2Reconnect = shouldOfferSimklV2Reconnect(
                    state = state,
                    hasV2Credentials = authRepository.hasV2Credentials()
                )
                _uiState.update { current ->
                    current.copy(
                        mode = state.mode,
                        credentialsConfigured = authRepository.hasRequiredCredentials(),
                        isPolling = shouldPollSimklPin(state) && current.isPolling,
                        username = state.username,
                        userCode = state.pinSession?.userCode,
                        verificationUri = state.pinSession?.verificationUri,
                        qrUri = state.pinSession?.qrUri,
                        expiresAtEpochMs = state.pinSession?.expiresAtEpochMs,
                        pollIntervalSeconds = state.pinSession?.intervalSeconds ?: 5,
                        needsV2Reconnect = needsV2Reconnect,
                        isReconnecting = isReconnecting,
                        errorMessage = state.error?.message()
                    )
                }
                if (
                    shouldRefreshMissingSimklIdentity(
                        state = state,
                        isRefreshBlocked = identityRefreshJob?.isActive == true || pollJob?.isActive == true
                    )
                ) {
                    identityRefreshJob = viewModelScope.launch {
                        try {
                            authRepository.refreshUserSettings()
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Throwable) {
                            Unit
                        } finally {
                            identityRefreshJob = null
                        }
                    }
                }
                if (shouldPollSimklPin(state)) {
                    startPolling(false)
                } else if (shouldCancelSimklPolling(state.mode)) {
                    pollJob?.cancel()
                    pollJob = null
                }
            }
        }
    }

    fun onConnect() {
        if (connectJob?.isActive == true || _uiState.value.isLoading) return
        if (!authRepository.hasRequiredCredentials()) {
            _uiState.update {
                it.copy(
                    credentialsConfigured = false,
                    errorMessage = context.getString(R.string.simkl_missing_credentials)
                )
            }
            return
        }
        reconnectFlowActive = false
        _uiState.update { it.copy(isLoading = true, isReconnecting = false, errorMessage = null, statusMessage = null) }
        connectJob = viewModelScope.launch {
            try {
                authRepository.startPinAuth()
                _uiState.update {
                    it.copy(
                        statusMessage = context.getString(R.string.simkl_status_enter_code)
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _uiState.update {
                    it.copy(errorMessage = error.toUserMessage())
                }
            } finally {
                connectJob = null
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun onReconnect() {
        if (connectJob?.isActive == true || _uiState.value.isLoading) return
        if (!authRepository.hasV2Credentials()) {
            _uiState.update {
                it.copy(errorMessage = context.getString(R.string.simkl_missing_credentials))
            }
            return
        }
        reconnectFlowActive = true
        _uiState.update {
            it.copy(
                isReconnecting = true,
                isLoading = true,
                errorMessage = null,
                statusMessage = null
            )
        }
        connectJob = viewModelScope.launch {
            try {
                authRepository.startPinAuth(forceV2 = true)
                _uiState.update {
                    it.copy(
                        statusMessage = context.getString(R.string.simkl_status_enter_code)
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _uiState.update {
                    it.copy(errorMessage = error.toUserMessage())
                }
            } finally {
                connectJob = null
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun onRetryPolling() = startPolling(true)

    fun onCancel() {
        connectJob?.cancel()
        connectJob = null
        pollJob?.cancel()
        pollJob = null
        reconnectFlowActive = false
        authRepository.cancelPinAuth()
        val currentState = authRepository.state.value
        _uiState.update {
            it.copy(
                mode = currentState.mode,
                isReconnecting = false,
                isLoading = false,
                isPolling = false,
                statusMessage = null,
                errorMessage = null
            )
        }
    }

    fun onDisconnect() {
        viewModelScope.launch {
            connectJob?.cancel()
            connectJob = null
            pollJob?.cancel()
            pollJob = null
            reconnectFlowActive = false
            // The answers and the question must not survive signing out: the overlay would stay on
            // screen, and a confirmation or an earlier yes would then write to an account that is no
            // longer connected.
            rewatchConsentRepository.clear()
            authRepository.disconnect {
                syncRepository.clearCurrentProfile()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isPolling = false,
                        isReconnecting = false,
                        statusMessage = context.getString(R.string.simkl_status_disconnected),
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun onSyncNow() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorMessage = null,
                    statusMessage = context.getString(R.string.simkl_status_syncing)
                )
            }
            syncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
            val error = syncRepository.state.value.errorMessage
            _uiState.update {
                it.copy(
                    isLoading = false,
                    statusMessage = if (error == null) context.getString(R.string.simkl_status_synced) else null,
                    errorMessage = error
                )
            }
        }
    }

    private fun startPolling(force: Boolean) {
        if (pollJob?.isActive == true && !force) return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            _uiState.update { it.copy(isPolling = true, errorMessage = null) }
            while (isActive) {
                val authStateBeforePoll = authRepository.state.value
                val session = authStateBeforePoll.pinSession ?: break
                val remaining = session.expiresAtEpochMs - System.currentTimeMillis()
                if (remaining <= 0L) {
                    authRepository.cancelPinAuth()
                    _uiState.update {
                        it.copy(
                            isPolling = false,
                            errorMessage = context.getString(R.string.simkl_error_code_expired)
                        )
                    }
                    break
                }
                delay((session.intervalSeconds * 1_000L).coerceAtMost(remaining))
                val wasReconnecting = reconnectFlowActive || authStateBeforePoll.isReconnecting
                val previousAccountId = authStateBeforePoll.accountId
                try {
                    when (authRepository.pollPin()) {
                        SimklPinPollResult.Pending -> _uiState.update {
                            it.copy(statusMessage = context.getString(R.string.simkl_status_waiting))
                        }
                        SimklPinPollResult.Authorized -> {
                            reconnectFlowActive = false
                            val currentState = authRepository.state.value
                            val effectivePreviousId = currentState.pendingReconnectPreviousAccountId ?: previousAccountId
                            val currentAccountId = currentState.accountId
                            if (shouldClearSimklCacheOnReconnect(effectivePreviousId, currentAccountId)) {
                                rewatchConsentRepository.clear()
                            }
                            if (!wasReconnecting || currentAccountId != null || effectivePreviousId == null) {
                                syncRepository.refresh(TrackingRefreshIntent.INVALIDATED)
                            }
                            _uiState.update {
                                it.copy(
                                    isPolling = false,
                                    isReconnecting = false,
                                    statusMessage = context.getString(
                                        if (wasReconnecting) {
                                            R.string.simkl_status_reconnected
                                        } else {
                                            R.string.simkl_status_connected
                                        }
                                    )
                                )
                            }
                            break
                        }
                        SimklPinPollResult.Expired,
                        SimklPinPollResult.Invalidated -> {
                            _uiState.update {
                                it.copy(
                                    isPolling = false,
                                    errorMessage = context.getString(R.string.simkl_error_code_expired)
                                )
                            }
                            break
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    _uiState.update {
                        it.copy(isPolling = false, errorMessage = error.toUserMessage())
                    }
                    break
                }
            }
        }
    }

    private fun SimklAuthError.message(): String = when (this) {
        SimklAuthError.MISSING_CLIENT_ID -> context.getString(R.string.simkl_missing_credentials)
        SimklAuthError.INVALID_CLIENT -> context.getString(R.string.simkl_error_invalid_client)
        SimklAuthError.INSUFFICIENT_SCOPE -> context.getString(R.string.simkl_error_insufficient_scope)
        SimklAuthError.PIN_EXPIRED,
        SimklAuthError.PIN_INVALIDATED -> context.getString(R.string.simkl_error_code_expired)
        SimklAuthError.AUTHORIZATION_REVOKED -> context.getString(R.string.simkl_error_authorization_revoked)
        SimklAuthError.INVALID_PIN_RESPONSE,
        SimklAuthError.NETWORK -> context.getString(R.string.simkl_error_network)
    }

    private fun Throwable.toUserMessage(): String =
        (this as? SimklAuthException)?.error?.message()
            ?: message?.takeIf(String::isNotBlank)
            ?: context.getString(R.string.simkl_error_network)
}
