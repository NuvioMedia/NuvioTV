package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.remote.api.HueApiClient
import com.nuvio.tv.data.remote.api.HueApiException
import com.nuvio.tv.data.remote.api.HuePairAttempt
import com.nuvio.tv.domain.model.HueArea
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueDiscoveredBridge
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    private val clock: Clock = Clock.systemUTC(),
    private val zoneIdProvider: () -> ZoneId = { clock.zone },
    private val refreshDispatcher: CoroutineDispatcher = Dispatchers.IO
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
        clock = Clock.systemUTC(),
        zoneIdProvider = { ZoneId.systemDefault() }
    )

    private val refreshMutex = Mutex()
    private val bridgeGeneration = AtomicLong(0L)
    private val refreshScope = CoroutineScope(SupervisorJob() + refreshDispatcher)
    private val sunsetMutex = Mutex()
    private val sunsetLock = Any()
    private var sunsetGeneration = 0L
    private var sunsetFetchedEpochDay: Long? = null
    private var sunsetFailureCount = 0
    private var sunsetRetryAtMs = 0L
    private val sunsetByEpochDay = mutableMapOf<Long, Int>()

    private val _scenes = MutableStateFlow<List<HueScene>>(emptyList())
    val scenes: StateFlow<List<HueScene>> = _scenes.asStateFlow()

    private val _areas = MutableStateFlow<List<HueArea>>(emptyList())
    val areas: StateFlow<List<HueArea>> = _areas.asStateFlow()

    private val _status = MutableStateFlow(HueBridgeStatus.UNPAIRED)
    val status: StateFlow<HueBridgeStatus> = _status.asStateFlow()

    /**
     * Hue's sunset time in local minutes since midnight for [epochDay], when previously fetched
     * for the current bridge. Recent days are kept so after-midnight parts of a sunset window use
     * the previous day's sunset. Access is safe from any thread.
     */
    fun sunsetMinutesForDay(epochDay: Long): Int? =
        synchronized(sunsetLock) { sunsetByEpochDay[epochDay] }

    /** Most recent cached sunset on or before [epochDay], used while a fresh lookup is failing. */
    fun latestSunsetMinutes(epochDay: Long): Int? =
        synchronized(sunsetLock) {
            sunsetByEpochDay
                .filterKeys { it <= epochDay }
                .maxByOrNull { it.key }
                ?.value
        }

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
        var consecutiveTransientFailures = 0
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
                val attempt = try {
                    withTimeoutOrNull(remainingMs) { api.pair(baseUrl) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!e.isTransientPairingError() ||
                        ++consecutiveTransientFailures >= MAX_CONSECUTIVE_PAIRING_FAILURES
                    ) {
                        return Result.failure(e)
                    }
                    val leftMs = (deadlineNanos - nowNanos()) / NANOS_PER_MILLISECOND
                    if (leftMs <= 0L) break
                    delay(minOf(PAIRING_RETRY_DELAY_MS, leftMs))
                    continue
                }
                if (attempt != null) consecutiveTransientFailures = 0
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
            val settings = try {
                dataStore.settings.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (bridgeGeneration.get() == generation) {
                    _status.value = HueBridgeStatus.UNREACHABLE
                }
                return
            }
            if (!settings.isPaired) {
                _scenes.value = emptyList()
                _areas.value = emptyList()
                _status.value = HueBridgeStatus.UNPAIRED
                return
            }
            invalidateSunsetForToday()
            _status.value = HueBridgeStatus.LOADING
            try {
                val snapshot = api.fetchSnapshot(
                    baseUrl = bridgeBaseUrl(settings.bridgeIp),
                    appKey = settings.appKey
                )
                if (bridgeGeneration.get() != generation) return
                _scenes.value = snapshot.scenes
                _areas.value = snapshot.areas
                _status.value = HueBridgeStatus.CONNECTED
            } catch (e: CancellationException) {
                throw e
            } catch (e: HueApiException) {
                if (bridgeGeneration.get() != generation) return
                _status.value = if (e.statusCode.isUnauthorizedHueStatus()) {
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
     * over a stale lookup. A successful lookup without geolocation clears today's entry, leaving
     * the fallback in place until the next refresh or day. Network failures are not cached as a
     * result: the previous days stay available and the lookup retries after an exponential backoff.
     */
    suspend fun ensureSunsetTime() {
        sunsetMutex.withLock {
            val today = currentEpochDay()
            var generation = 0L
            synchronized(sunsetLock) {
                if (sunsetFetchedEpochDay == today) return
                if (clock.millis() < sunsetRetryAtMs) return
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
            val result = try {
                Result.success(
                    api.fetchSunsetMinutes(
                        baseUrl = bridgeBaseUrl(settings.bridgeIp),
                        appKey = settings.appKey
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            synchronized(sunsetLock) {
                if (sunsetGeneration != generation) return
                if (result.isSuccess) {
                    val fetched = result.getOrNull()
                    if (fetched != null) {
                        sunsetByEpochDay[today] = fetched
                    } else {
                        sunsetByEpochDay.remove(today)
                    }
                    sunsetFetchedEpochDay = today
                    sunsetFailureCount = 0
                    sunsetRetryAtMs = 0L
                    val oldestKeptDay = today - SUNSET_HISTORY_DAYS
                    sunsetByEpochDay.keys.removeAll { it < oldestKeptDay }
                } else {
                    sunsetFailureCount = (sunsetFailureCount + 1).coerceAtMost(MAX_SUNSET_BACKOFF_STEPS)
                    sunsetRetryAtMs = clock.millis() + sunsetRetryDelayMs(sunsetFailureCount)
                }
            }
        }
    }

    /** Re-fetches today's sunset on the next call while keeping previous days for after-midnight windows. */
    private fun invalidateSunsetForToday() {
        val today = currentEpochDay()
        synchronized(sunsetLock) {
            sunsetGeneration++
            sunsetFetchedEpochDay = null
            sunsetFailureCount = 0
            sunsetRetryAtMs = 0L
            sunsetByEpochDay.remove(today)
        }
    }

    private fun clearSunsetHistory() {
        synchronized(sunsetLock) {
            sunsetGeneration++
            sunsetFetchedEpochDay = null
            sunsetFailureCount = 0
            sunsetRetryAtMs = 0L
            sunsetByEpochDay.clear()
        }
    }

    private fun currentEpochDay(): Long =
        Instant.ofEpochMilli(clock.millis()).atZone(zoneIdProvider()).toLocalDate().toEpochDay()

    private fun sunsetRetryDelayMs(failureCount: Int): Long {
        val shift = (failureCount - 1).coerceIn(0, MAX_SUNSET_BACKOFF_STEPS - 1)
        return (SUNSET_RETRY_BASE_DELAY_MS shl shift).coerceAtMost(SUNSET_RETRY_MAX_DELAY_MS)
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
            when {
                e.statusCode.isUnauthorizedHueStatus() ->
                    _status.value = HueBridgeStatus.UNAUTHORIZED
                // The scene was deleted in the Hue app. Refresh the picker list in the background
                // so a slow bridge does not delay the next recall (for example Stop).
                e.statusCode == HTTP_NOT_FOUND -> launchSceneRefresh()
            }
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun turnOffGroup(
        bridgeIp: String,
        appKey: String,
        groupedLightId: String,
        transitionMs: Int
    ): Result<Unit> {
        if (groupedLightId.isBlank()) {
            return Result.failure(IllegalArgumentException("Grouped light id is blank"))
        }
        return try {
            api.turnOffGroup(
                baseUrl = bridgeBaseUrl(bridgeIp),
                appKey = appKey,
                groupedLightId = groupedLightId,
                durationMs = transitionMs.coerceIn(
                    HueSettings.MIN_TRANSITION_MS,
                    HueSettings.MAX_TRANSITION_MS
                )
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HueApiException) {
            when {
                e.statusCode.isUnauthorizedHueStatus() ->
                    _status.value = HueBridgeStatus.UNAUTHORIZED
                e.statusCode == HTTP_NOT_FOUND -> launchSceneRefresh()
            }
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * True when any light targeted by [sceneId] is currently on. Used to skip the active-window
     * check for scenes that are already visible in the room. Bridge failures return false.
     */
    suspend fun isSceneLightOn(bridgeIp: String, appKey: String, sceneId: String): Boolean {
        val targetIds = _scenes.value
            .firstOrNull { it.id == sceneId }
            ?.targetLightIds
            .orEmpty()
        if (targetIds.isEmpty()) return false
        return try {
            val states = api.fetchLightOnStates(bridgeBaseUrl(bridgeIp), appKey)
            targetIds.any { lightId -> states[lightId] == true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read Hue light states", e)
            false
        }
    }

    /** True when the grouped light for a room/zone is currently on. Bridge failures return false. */
    suspend fun isGroupOn(bridgeIp: String, appKey: String, groupedLightId: String): Boolean {
        if (groupedLightId.isBlank()) return false
        return try {
            api.fetchGroupedLightOn(bridgeBaseUrl(bridgeIp), appKey, groupedLightId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read Hue grouped light state", e)
            false
        }
    }

    private fun launchSceneRefresh() {
        refreshScope.launch {
            try {
                refreshScenes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // refreshScenes records its own failure state; a stale scene list stays usable.
            }
        }
    }

    fun clearBridge() {
        bridgeGeneration.incrementAndGet()
        clearSunsetHistory()
        _scenes.value = emptyList()
        _areas.value = emptyList()
        _status.value = HueBridgeStatus.UNPAIRED
    }

    private companion object {
        const val TAG = "HueRepository"
        const val PAIRING_WINDOW_MS = 60_000L
        const val PAIRING_RETRY_DELAY_MS = 1_000L
        const val MAX_CONSECUTIVE_PAIRING_FAILURES = 3
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MILLIS_PER_SECOND = 1_000L
        const val SUNSET_HISTORY_DAYS = 7L
        const val SUNSET_RETRY_BASE_DELAY_MS = 15_000L
        const val SUNSET_RETRY_MAX_DELAY_MS = 300_000L
        const val MAX_SUNSET_BACKOFF_STEPS = 5
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
    }
}

internal fun Int?.isUnauthorizedHueStatus(): Boolean =
    this == 401 || this == 403

private fun Exception.isTransientPairingError(): Boolean =
    this is HueApiException &&
        (statusCode == null || statusCode == 429 || statusCode >= 500)

/**
 * Accepts a bare IP/hostname, with an optional port, and normalizes accidental scheme/path input.
 * The bridge API itself is always reached over HTTPS, so an HTTP URL's implicit port 80 means the
 * default HTTPS port 443, while an explicit port is preserved. IPv6 literals stay bracketed.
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
    val host = url.host
    if (host.isBlank()) return null
    val bracketedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
    val schemeDefaultPort = if (url.scheme.equals("https", ignoreCase = true)) 443 else 80
    val usesImplicitOrDefaultHttpsPort =
        url.port == schemeDefaultPort || url.port == HTTPS_PORT
    return if (usesImplicitOrDefaultHttpsPort) bracketedHost else "$bracketedHost:${url.port}"
}

internal fun bridgeBaseUrl(address: String): String = "https://${address.trim()}"

private const val HTTPS_PORT = 443
