package com.nuvio.tv.data.repository

import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.remote.api.HueApiClient
import com.nuvio.tv.data.remote.api.HueApiException
import com.nuvio.tv.data.remote.api.HuePairAttempt
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueDiscoveredBridge
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class InvalidHueBridgeAddressException : Exception("Invalid Hue bridge address")

class HuePairingTimeoutException : Exception("Hue bridge link button was not pressed in time")

class HuePairingFailedException(val reason: String?) : Exception(reason ?: "Hue bridge pairing failed")

/**
 * Bridges the Hue cloud discovery endpoint and local Bridge API with device-local preferences.
 *
 * Network state lives here so settings UI and playback lighting share one scene list and one
 * connection status, while the coordinator only reads target credentials from [HueSettingsDataStore].
 */
@Singleton
class HueRepository internal constructor(
    private val api: HueApiClient,
    private val dataStore: HueSettingsDataStore,
    private val nowNanos: () -> Long,
    private val pairingWindowMs: Long,
    private val clock: Clock = Clock.systemDefaultZone()
) {
    @Inject
    constructor(
        api: HueApiClient,
        dataStore: HueSettingsDataStore
    ) : this(
        api = api,
        dataStore = dataStore,
        nowNanos = System::nanoTime,
        pairingWindowMs = PAIRING_WINDOW_MS,
        clock = Clock.systemDefaultZone()
    )

    private val refreshMutex = Mutex()
    private val bridgeGeneration = AtomicLong(0L)
    private val sunsetMutex = Mutex()
    private val sunsetLock = Any()
    private var sunsetGeneration = 0L
    private var sunsetFetchedEpochDay: Long? = null
    private val sunsetByEpochDay = mutableMapOf<Long, Int>()

    private val _scenes = MutableStateFlow<List<HueScene>>(emptyList())
    val scenes: StateFlow<List<HueScene>> = _scenes.asStateFlow()

    private val _status = MutableStateFlow(HueBridgeStatus.UNPAIRED)
    val status: StateFlow<HueBridgeStatus> = _status.asStateFlow()

    /**
     * Hue's sunset time in local minutes since midnight for [epochDay], when previously fetched
     * for the current bridge. Recent days are kept so after-midnight parts of a sunset window use
     * the previous day's sunset. Access is safe from any thread.
     */
    fun sunsetMinutesForDay(epochDay: Long): Int? =
        synchronized(sunsetLock) { sunsetByEpochDay[epochDay] }

    suspend fun discoverBridges(): List<HueDiscoveredBridge> = api.discoverBridges()

    /**
     * Polls the bridge pairing endpoint while the user presses the physical link button.
     *
     * The whole flow is bounded by wall-clock time: a slow bridge cannot stretch the 60 second
     * window, because each attempt is cancelled when the remaining window expires. On success the
     * bridge credentials are saved and scenes are loaded.
     */
    suspend fun pair(
        rawAddress: String,
        onWaitingSeconds: (Int) -> Unit
    ): Result<Unit> {
        val address = normalizeHueBridgeAddress(rawAddress)
            ?: return Result.failure(InvalidHueBridgeAddressException())
        val baseUrl = bridgeBaseUrl(address)
        val deadlineNanos = nowNanos() + pairingWindowMs * NANOS_PER_MILLISECOND
        var lastReportedSeconds = -1
        try {
            while (true) {
                val remainingMs = (deadlineNanos - nowNanos()) / NANOS_PER_MILLISECOND
                if (remainingMs <= 0L) break
                val remainingSeconds = ((remainingMs + MILLIS_PER_SECOND - 1L) / MILLIS_PER_SECOND)
                    .toInt()
                    .coerceAtLeast(1)
                if (remainingSeconds != lastReportedSeconds) {
                    onWaitingSeconds(remainingSeconds)
                    lastReportedSeconds = remainingSeconds
                }
                val attempt = withTimeoutOrNull(remainingMs) { api.pair(baseUrl) }
                when (attempt) {
                    null, HuePairAttempt.LinkButtonNotPressed -> {
                        val leftMs = (deadlineNanos - nowNanos()) / NANOS_PER_MILLISECOND
                        if (leftMs <= 0L) break
                        delay(minOf(PAIRING_RETRY_DELAY_MS, leftMs))
                    }
                    is HuePairAttempt.Paired -> {
                        bridgeGeneration.incrementAndGet()
                        clearSunsetHistory()
                        dataStore.saveBridge(address, attempt.appKey)
                        refreshScenes()
                        return Result.success(Unit)
                    }
                    is HuePairAttempt.Failed -> {
                        return Result.failure(HuePairingFailedException(attempt.reason))
                    }
                }
            }
            return Result.failure(HuePairingTimeoutException())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
    }

    suspend fun refreshScenes() {
        refreshMutex.withLock {
            val generation = bridgeGeneration.get()
            val settings = dataStore.settings.first()
            if (!settings.isPaired) {
                _scenes.value = emptyList()
                _status.value = HueBridgeStatus.UNPAIRED
                return
            }
            invalidateSunsetForToday()
            _status.value = HueBridgeStatus.LOADING
            try {
                val scenes = api.fetchSceneSnapshot(
                    baseUrl = bridgeBaseUrl(settings.bridgeIp),
                    appKey = settings.appKey
                )
                if (bridgeGeneration.get() != generation) return
                _scenes.value = scenes
                _status.value = HueBridgeStatus.CONNECTED
            } catch (e: CancellationException) {
                throw e
            } catch (e: HueApiException) {
                if (bridgeGeneration.get() != generation) return
                _status.value = if (e.statusCode == HTTP_UNAUTHORIZED) {
                    HueBridgeStatus.UNAUTHORIZED
                } else {
                    HueBridgeStatus.UNREACHABLE
                }
            } catch (e: Exception) {
                if (bridgeGeneration.get() != generation) return
                _status.value = HueBridgeStatus.UNREACHABLE
            }
        }
    }

    /**
     * Fetches the bridge's sunset time once per local day. Called only when a sunset-based
     * schedule is running; concurrent callers are serialized and an unpair/refresh in flight wins
     * over a stale lookup. A null result (no geolocation) or a failed lookup clears today's entry,
     * leaving the coordinator's 19:00 fallback in place until the next refresh or day.
     */
    suspend fun ensureSunsetTime() {
        sunsetMutex.withLock {
            val today = LocalDate.now(clock).toEpochDay()
            var generation = 0L
            synchronized(sunsetLock) {
                if (sunsetFetchedEpochDay == today) return
                generation = sunsetGeneration
            }
            val settings = try {
                dataStore.settings.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return
            }
            if (!settings.isPaired) return
            val fetched = try {
                api.fetchSunsetMinutes(
                    baseUrl = bridgeBaseUrl(settings.bridgeIp),
                    appKey = settings.appKey
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            synchronized(sunsetLock) {
                if (sunsetGeneration != generation) return
                if (fetched != null) {
                    sunsetByEpochDay[today] = fetched
                } else {
                    sunsetByEpochDay.remove(today)
                }
                sunsetFetchedEpochDay = today
                val oldestKeptDay = today - SUNSET_HISTORY_DAYS
                sunsetByEpochDay.keys.removeAll { it < oldestKeptDay }
            }
        }
    }

    /** Re-fetches today's sunset on the next call while keeping previous days for after-midnight windows. */
    private fun invalidateSunsetForToday() {
        val today = LocalDate.now(clock).toEpochDay()
        synchronized(sunsetLock) {
            sunsetGeneration++
            sunsetFetchedEpochDay = null
            sunsetByEpochDay.remove(today)
        }
    }

    private fun clearSunsetHistory() {
        synchronized(sunsetLock) {
            sunsetGeneration++
            sunsetFetchedEpochDay = null
            sunsetByEpochDay.clear()
        }
    }

    suspend fun recallScene(
        bridgeIp: String,
        appKey: String,
        sceneId: String,
        transitionMs: Int
    ): Result<Unit> {
        if (sceneId.isBlank()) return Result.failure(IllegalArgumentException("Scene id is blank"))
        return try {
            api.recallScene(
                baseUrl = bridgeBaseUrl(bridgeIp),
                appKey = appKey,
                sceneId = sceneId,
                durationMs = transitionMs.coerceIn(
                    HueSettings.MIN_TRANSITION_MS,
                    HueSettings.MAX_TRANSITION_MS
                )
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HueApiException) {
            when (e.statusCode) {
                HTTP_UNAUTHORIZED -> _status.value = HueBridgeStatus.UNAUTHORIZED
                // The scene was deleted in the Hue app. Refresh the picker list so later recalls
                // skip the stale id and the settings screen can mark it unavailable.
                HTTP_NOT_FOUND -> refreshScenes()
            }
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun clearBridge() {
        bridgeGeneration.incrementAndGet()
        clearSunsetHistory()
        _scenes.value = emptyList()
        _status.value = HueBridgeStatus.UNPAIRED
    }

    private companion object {
        const val PAIRING_WINDOW_MS = 60_000L
        const val PAIRING_RETRY_DELAY_MS = 1_000L
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MILLIS_PER_SECOND = 1_000L
        const val SUNSET_HISTORY_DAYS = 7L
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_NOT_FOUND = 404
    }
}

/**
 * Accepts a bare IP/hostname, with an optional port, and normalizes accidental scheme/path input.
 * The bridge API itself is always reached over HTTPS.
 */
internal fun normalizeHueBridgeAddress(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val candidate = if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        trimmed
    } else {
        "https://$trimmed"
    }
    val url = candidate.toHttpUrlOrNull() ?: return null
    if (url.host.isBlank()) return null
    return if (url.port == HTTPS_PORT) url.host else "${url.host}:${url.port}"
}

internal fun bridgeBaseUrl(address: String): String = "https://${address.trim()}"

private const val HTTPS_PORT = 443
