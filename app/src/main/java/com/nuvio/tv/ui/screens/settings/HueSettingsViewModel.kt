package com.nuvio.tv.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.remote.api.HueApiException
import com.nuvio.tv.data.repository.HuePairingFailedException
import com.nuvio.tv.data.repository.HuePairingTimeoutException
import com.nuvio.tv.data.repository.HueRepository
import com.nuvio.tv.data.repository.InvalidHueBridgeAddressException
import com.nuvio.tv.data.repository.normalizeHueBridgeAddress
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueDiscoveredBridge
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class HuePairingError {
    INVALID_ADDRESS,
    TIMEOUT,
    BRIDGE_UNREACHABLE,
    FAILED
}

data class HuePairingUiState(
    val isDiscovering: Boolean = false,
    val discoveredBridges: List<HueDiscoveredBridge> = emptyList(),
    val isPairing: Boolean = false,
    val pairingIp: String? = null,
    val secondsRemaining: Int = 0,
    val error: HuePairingError? = null
)

data class HueSettingsUiState(
    val settings: HueSettings = HueSettings(),
    val scenes: List<HueScene> = emptyList(),
    val bridgeStatus: HueBridgeStatus = HueBridgeStatus.UNPAIRED,
    val pairing: HuePairingUiState = HuePairingUiState()
)

@HiltViewModel
class HueSettingsViewModel @Inject constructor(
    private val repository: HueRepository,
    private val dataStore: HueSettingsDataStore
) : ViewModel() {

    private val pairing = MutableStateFlow(HuePairingUiState())

    val uiState: StateFlow<HueSettingsUiState> = combine(
        dataStore.settings,
        repository.scenes,
        repository.status,
        pairing
    ) { settings, scenes, bridgeStatus, pairingState ->
        HueSettingsUiState(
            settings = settings,
            scenes = scenes,
            bridgeStatus = bridgeStatus,
            pairing = pairingState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STATE_SUBSCRIPTION_TIMEOUT_MS),
        initialValue = HueSettingsUiState()
    )

    private var pairingJob: Job? = null
    private var discoveryJob: Job? = null

    init {
        viewModelScope.launch {
            if (dataStore.settings.first().isPaired) {
                repository.refreshScenes()
            }
        }
    }

    fun refreshScenes() {
        viewModelScope.launch { repository.refreshScenes() }
    }

    fun startDiscovery() {
        if (pairing.value.isPairing) return
        discoveryJob?.cancel()
        pairing.update {
            it.copy(
                isDiscovering = true,
                discoveredBridges = emptyList(),
                error = null
            )
        }
        discoveryJob = viewModelScope.launch {
            val bridges = try {
                repository.discoverBridges()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            pairing.update {
                it.copy(
                    isDiscovering = false,
                    discoveredBridges = bridges
                )
            }
        }
    }

    fun startPairing(rawAddress: String) {
        if (pairing.value.isPairing) return
        val address = normalizeHueBridgeAddress(rawAddress)
        if (address == null) {
            pairing.update { it.copy(error = HuePairingError.INVALID_ADDRESS) }
            return
        }
        discoveryJob?.cancel()
        pairingJob?.cancel()
        pairing.update {
            it.copy(
                isDiscovering = false,
                isPairing = true,
                pairingIp = address,
                secondsRemaining = PAIRING_WINDOW_SECONDS,
                error = null
            )
        }
        pairingJob = viewModelScope.launch {
            val result = repository.pair(address) { seconds ->
                pairing.update { state ->
                    if (state.isPairing) state.copy(secondsRemaining = seconds) else state
                }
            }
            result.fold(
                onSuccess = { pairing.value = HuePairingUiState() },
                onFailure = { error ->
                    pairing.update {
                        it.copy(
                            isPairing = false,
                            pairingIp = null,
                            secondsRemaining = 0,
                            error = error.toPairingError()
                        )
                    }
                }
            )
        }
    }

    fun cancelPairing() {
        pairingJob?.cancel()
        pairingJob = null
        pairing.update {
            it.copy(isPairing = false, pairingIp = null, secondsRemaining = 0)
        }
    }

    fun clearPairingError() {
        pairing.update { if (it.error == null) it else it.copy(error = null) }
    }

    fun onPairDialogDismissed() {
        pairingJob?.cancel()
        discoveryJob?.cancel()
        pairingJob = null
        discoveryJob = null
        pairing.value = HuePairingUiState()
    }

    fun selectTriggerScene(trigger: HueTrigger, sceneId: String?) {
        viewModelScope.launch {
            if (sceneId == null) {
                dataStore.disableTrigger(trigger)
            } else {
                val scene = repository.scenes.value.firstOrNull { it.id == sceneId } ?: return@launch
                dataStore.selectTriggerScene(trigger, scene)
            }
        }
    }

    fun setTriggerTransitionMs(trigger: HueTrigger, transitionMs: Int) {
        val snapped = snapHueTransitionMs(transitionMs)
        viewModelScope.launch {
            dataStore.setTriggerTransitionMs(trigger, snapped)
        }
    }

    fun setScheduleMode(mode: HueScheduleMode) {
        viewModelScope.launch {
            dataStore.updateSchedule { it.copy(mode = mode) }
        }
    }

    fun setScheduleStartMinutes(minutes: Int) {
        viewModelScope.launch {
            dataStore.updateSchedule { it.copy(startMinutes = minutes) }
        }
    }

    fun setScheduleEndMinutes(minutes: Int) {
        viewModelScope.launch {
            dataStore.updateSchedule { it.copy(endMinutes = minutes) }
        }
    }

    fun setScheduleMorningMinutes(minutes: Int) {
        viewModelScope.launch {
            dataStore.updateSchedule { it.copy(morningMinutes = minutes) }
        }
    }

    fun setSunsetOffsetMinutes(minutes: Int) {
        val snapped = snapHueSunsetOffsetMinutes(minutes)
        viewModelScope.launch {
            dataStore.updateSchedule { it.copy(sunsetOffsetMinutes = snapped) }
        }
    }

    fun setActivateDuringPlayback(enabled: Boolean) {
        viewModelScope.launch {
            dataStore.updateSchedule { it.copy(activateDuringPlayback = enabled) }
        }
    }

    fun setMoviesEnabled(enabled: Boolean) {
        viewModelScope.launch {
            dataStore.updateMediaSettings { it.copy(moviesEnabled = enabled) }
        }
    }

    fun setShowsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            dataStore.updateMediaSettings { it.copy(showsEnabled = enabled) }
        }
    }

    fun setOtherMediaEnabled(enabled: Boolean) {
        viewModelScope.launch {
            dataStore.updateMediaSettings { it.copy(otherEnabled = enabled) }
        }
    }

    fun setMinDurationMinutes(minutes: Int) {
        viewModelScope.launch {
            dataStore.updateMediaSettings {
                it.copy(
                    minDurationMinutes = minutes.coerceIn(
                        0,
                        HueMediaSettings.MAX_MIN_DURATION_MINUTES
                    )
                )
            }
        }
    }

    fun unpair() {
        pairingJob?.cancel()
        discoveryJob?.cancel()
        pairingJob = null
        discoveryJob = null
        pairing.value = HuePairingUiState()
        viewModelScope.launch {
            dataStore.clearAll()
            repository.clearBridge()
        }
    }

    private fun Throwable.toPairingError(): HuePairingError = when (this) {
        is InvalidHueBridgeAddressException -> HuePairingError.INVALID_ADDRESS
        is HuePairingTimeoutException -> HuePairingError.TIMEOUT
        is HuePairingFailedException -> HuePairingError.FAILED
        is HueApiException -> if (statusCode == null) {
            HuePairingError.BRIDGE_UNREACHABLE
        } else {
            HuePairingError.FAILED
        }
        else -> HuePairingError.FAILED
    }

    private companion object {
        const val STATE_SUBSCRIPTION_TIMEOUT_MS = 5_000L
        const val PAIRING_WINDOW_SECONDS = 60
    }
}

internal fun snapHueTransitionMs(value: Int): Int {
    val clamped = value.coerceIn(HueSettings.MIN_TRANSITION_MS, HueSettings.MAX_TRANSITION_MS)
    val step = HueSettings.TRANSITION_STEP_MS
    return (((clamped + step / 2) / step) * step)
        .coerceIn(HueSettings.MIN_TRANSITION_MS, HueSettings.MAX_TRANSITION_MS)
}

internal fun snapHueSunsetOffsetMinutes(value: Int): Int {
    val clamped = value.coerceIn(
        HueScheduleSettings.MIN_SUNSET_OFFSET_MINUTES,
        HueScheduleSettings.MAX_SUNSET_OFFSET_MINUTES
    )
    val step = HueScheduleSettings.SUNSET_OFFSET_STEP_MINUTES
    val snapped = if (clamped >= 0) {
        ((clamped + step / 2) / step) * step
    } else {
        -(((-clamped + step / 2) / step) * step)
    }
    return snapped.coerceIn(
        HueScheduleSettings.MIN_SUNSET_OFFSET_MINUTES,
        HueScheduleSettings.MAX_SUNSET_OFFSET_MINUTES
    )
}
