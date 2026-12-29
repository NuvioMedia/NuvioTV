package com.nuvio.tv.core.hue

import android.util.Log
import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.repository.HueRepository
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HuePlaybackContext
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerAction
import com.nuvio.tv.domain.model.HueTriggerSettings
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Applies playback transitions to Hue scenes off the playback path.
 *
 * Signals are conflated: if the bridge is slow, playback still proceeds and the latest lighting
 * state wins. A failing bridge never propagates an error back into the player.
 *
 * Recalls are gated by the optional active window and media filters. While playback is active
 * (playing or paused), a schedule watcher also applies the scene for the current state when an
 * inactive window opens during playback.
 */
@Singleton
class HuePlaybackCoordinator internal constructor(
    private val repository: HueRepository,
    private val dataStore: HueSettingsDataStore,
    dispatcher: CoroutineDispatcher,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneIdProvider: () -> ZoneId = { clock.zone },
    private val schedulePollMs: Long = DEFAULT_SCHEDULE_POLL_MS
) {
    @Inject
    constructor(
        repository: HueRepository,
        dataStore: HueSettingsDataStore
    ) : this(
        repository = repository,
        dataStore = dataStore,
        dispatcher = Dispatchers.IO,
        clock = Clock.systemUTC(),
        zoneIdProvider = { ZoneId.systemDefault() }
    )

    private data class RecallRequest(
        val trigger: HueTrigger,
        val context: HuePlaybackContext
    )

    private data class ScheduleWatchConfig(
        val isPaired: Boolean,
        val schedule: HueScheduleSettings
    )

    private val policy = HuePlaybackPolicy()
    private val events = Channel<RecallRequest>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val playbackPhase = MutableStateFlow(policy.state.phase)
    private val appForeground = MutableStateFlow(true)
    private var activeContext: HuePlaybackContext? = null
    private var sessionApplied = false

    init {
        scope.launch {
            for (request in events) {
                recall(request)
            }
        }
        scope.launch {
            combine(
                combine(
                    playbackPhase
                        .map { it != HuePlaybackPhase.IDLE }
                        .distinctUntilChanged(),
                    appForeground
                ) { hasPlayback, isForeground ->
                    hasPlayback && isForeground
                }.distinctUntilChanged(),
                dataStore.settings
                    .map { ScheduleWatchConfig(isPaired = it.isPaired, schedule = it.schedule) }
                    .catch { error ->
                        if (error is CancellationException) throw error
                        Log.w(TAG, "Could not observe Hue schedule settings", error)
                        emit(ScheduleWatchConfig(isPaired = false, schedule = HueScheduleSettings()))
                    }
                    .distinctUntilChanged()
            ) { hasPlayback, config ->
                hasPlayback to config
            }.collectLatest { (hasPlayback, config) ->
                val schedule = config.schedule
                if (!hasPlayback || !config.isPaired || schedule.mode == HueScheduleMode.OFF) {
                    return@collectLatest
                }
                monitorSchedule(schedule)
            }
        }
    }

    /** Stops the opening-window watcher while the player activity is not in the foreground. */
    fun onAppBackground() {
        appForeground.value = false
    }

    fun onAppForeground() {
        appForeground.value = true
    }

    @Synchronized
    fun onPlayerStart(
        key: String,
        firstFrameReady: Boolean,
        context: HuePlaybackContext = HuePlaybackContext(type = "")
    ) {
        val effect = policy.onStart(key, firstFrameReady)
        val state = policy.state
        if (state.activeKey == key) {
            activeContext = context
        } else if (state.phase == HuePlaybackPhase.IDLE) {
            activeContext = null
        }
        playbackPhase.value = state.phase
        if (effect != null) publish(effect, activeContext ?: context)
    }

    @Synchronized
    fun onPlayerFirstFrame(
        key: String? = null,
        context: HuePlaybackContext? = null
    ) {
        val effect = policy.onFirstFrame(key)
        val state = policy.state
        if (context != null && state.activeKey != null && (key == null || state.activeKey == key)) {
            activeContext = context
        }
        playbackPhase.value = state.phase
        if (effect != null) publish(effect, activeContext)
    }

    @Synchronized
    fun onPlayerPause(
        key: String? = null,
        context: HuePlaybackContext? = null
    ) {
        val effect = policy.onPause(key)
        val state = policy.state
        if (context != null && state.activeKey != null && (key == null || state.activeKey == key)) {
            activeContext = context
        }
        if (state.phase == HuePlaybackPhase.IDLE) {
            activeContext = null
        }
        playbackPhase.value = state.phase
        if (effect != null) publish(effect, activeContext ?: context)
    }

    /**
     * Fires the Credits trigger when playback reaches an end-credits/outro marker. The player
     * notifies this once per playback at the marker boundary; the marker can come from IntroDB,
     * AniSkip/AnimeSkip, or Matroska chapter titles merged by the existing skip pipeline.
     */
    @Synchronized
    fun onPlayerCredits(
        key: String,
        context: HuePlaybackContext = HuePlaybackContext(type = "")
    ) {
        val state = policy.state
        if (state.phase != HuePlaybackPhase.PLAYING || state.activeKey != key) return
        if (context.type.isNotBlank()) activeContext = context
        events.trySend(RecallRequest(HueTrigger.CREDITS, activeContext ?: context))
    }

    @Synchronized
    fun onPlayerStop(key: String? = null) {
        val context = activeContext
        val effect = policy.onStop(key)
        val state = policy.state
        if (state.phase == HuePlaybackPhase.IDLE) {
            activeContext = null
        }
        playbackPhase.value = state.phase
        if (effect != null) publish(effect, context)
    }

    @Synchronized
    private fun currentActiveRequest(): RecallRequest? {
        val context = activeContext ?: return null
        val trigger = when (policy.state.phase) {
            HuePlaybackPhase.PLAYING -> HueTrigger.PLAY
            HuePlaybackPhase.PAUSED -> HueTrigger.PAUSE
            else -> return null
        }
        return RecallRequest(trigger, context)
    }

    private fun publish(effect: HuePlaybackEffect?, context: HuePlaybackContext?) {
        if (effect == null) return
        events.trySend(RecallRequest(effect.toTrigger(), context ?: HuePlaybackContext(type = "")))
    }

    /**
     * Sends the opening-window recall under the same lock as playback transitions, so a Stop
     * published while the watcher polls cannot be overwritten by a stale Start/Pause request.
     */
    @Synchronized
    private fun notifyScheduleWindowOpened() {
        currentActiveRequest()?.let { events.trySend(it) }
    }

    private suspend fun monitorSchedule(schedule: HueScheduleSettings) {
        var wasActive: Boolean? = null
        while (currentCoroutineContext().isActive) {
            try {
                if (schedule.mode == HueScheduleMode.SUNSET) {
                    repository.ensureSunsetTime()
                }
                val nowMinutes = currentLocalMinutes()
                val active = HueActivationPolicy.isScheduleActive(
                    schedule = schedule,
                    nowMinutes = nowMinutes,
                    sunsetMinutes = effectiveSunsetMinutes(schedule, nowMinutes)
                )
                val previous = wasActive
                wasActive = active
                if (active && previous == false && schedule.activateDuringPlayback) {
                    notifyScheduleWindowOpened()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not evaluate Hue schedule", e)
            }
            delay(schedulePollMs)
        }
    }

    private suspend fun recall(request: RecallRequest) {
        val isStop = request.trigger == HueTrigger.STOP
        val restoreStopAfterAppliedScene = isStop && sessionApplied
        try {
            val settings = try {
                dataStore.settings.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read Hue settings", e)
                return
            }
            if (!settings.isPaired) return
            if (repository.status.value == HueBridgeStatus.UNAUTHORIZED) return
            val config = settings.trigger(request.trigger)
            if (!config.enabled || !config.hasTarget) return
            // When the bridge snapshot is already loaded, do not keep sending a deleted scene/group.
            if (repository.status.value == HueBridgeStatus.CONNECTED) {
                when (config.action) {
                    HueTriggerAction.SCENE -> if (
                        repository.scenes.value.none { it.id == config.sceneId }
                    ) {
                        return
                    }
                    HueTriggerAction.TURN_OFF -> if (
                        repository.areas.value.isNotEmpty() &&
                        repository.areas.value.none { it.groupedLightId == config.targetGroupId }
                    ) {
                        return
                    }
                }
            }
            val schedule = settings.schedule
            if (schedule.mode == HueScheduleMode.SUNSET) {
                try {
                    repository.ensureSunsetTime()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not load Hue sunset time", e)
                }
            }
            if (!restoreStopAfterAppliedScene) {
                if (!HueActivationPolicy.isMediaAllowed(settings.media, request.context)) {
                    return
                }
                val nowMinutes = currentLocalMinutes()
                val scheduleActive = HueActivationPolicy.isScheduleActive(
                    schedule = schedule,
                    nowMinutes = nowMinutes,
                    sunsetMinutes = effectiveSunsetMinutes(schedule, nowMinutes)
                )
                if (!scheduleActive) {
                    val skipWindow = schedule.skipWindowWhenLightOn &&
                        isActionTargetOn(settings, config)
                    if (!skipWindow) return
                }
            }
            val result = when (config.action) {
                HueTriggerAction.SCENE -> repository.recallScene(
                    bridgeIp = settings.bridgeIp,
                    appKey = settings.appKey,
                    sceneId = config.sceneId.orEmpty(),
                    transitionMs = config.transitionMs
                )
                HueTriggerAction.TURN_OFF -> repository.turnOffGroup(
                    bridgeIp = settings.bridgeIp,
                    appKey = settings.appKey,
                    groupedLightId = config.targetGroupId.orEmpty(),
                    transitionMs = config.transitionMs
                )
            }
            result.onFailure { error ->
                Log.w(TAG, "Hue action failed for ${request.trigger.storageKey}", error)
            }
            if (!isStop && result.isSuccess) {
                sessionApplied = true
            }
        } finally {
            if (isStop) sessionApplied = false
        }
    }

    /** Evaluates the "skip window if a light is already on" rule against the bridge's live state. */
    private suspend fun isActionTargetOn(
        settings: HueSettings,
        config: HueTriggerSettings
    ): Boolean = when (config.action) {
        HueTriggerAction.SCENE -> config.sceneId?.let { sceneId ->
            repository.isSceneLightOn(settings.bridgeIp, settings.appKey, sceneId)
        } ?: false
        HueTriggerAction.TURN_OFF -> config.targetGroupId?.let { groupedLightId ->
            repository.isGroupOn(settings.bridgeIp, settings.appKey, groupedLightId)
        } ?: false
    }

    private fun currentLocalMinutes(): Int =
        Instant.ofEpochMilli(clock.millis())
            .atZone(zoneIdProvider())
            .let { it.hour * 60 + it.minute }

    /**
     * Picks the sunset that governs [schedule] at [nowMinutes]. Before the morning stop the active
     * window (if any) belongs to yesterday's sunset; using today's would shift the after-midnight
     * portion of a window whose sunset offset crosses midnight. If a fresh lookup is failing, the
     * most recent cached day is used instead of jumping straight to the 19:00 fallback.
     */
    private fun effectiveSunsetMinutes(schedule: HueScheduleSettings, nowMinutes: Int): Int {
        if (schedule.mode != HueScheduleMode.SUNSET) {
            return HueScheduleSettings.DEFAULT_SUNSET_MINUTES
        }
        val normalized = schedule.normalized()
        val today = Instant.ofEpochMilli(clock.millis())
            .atZone(zoneIdProvider())
            .toLocalDate()
            .toEpochDay()
        val preferredDay = if (nowMinutes < normalized.morningMinutes) today - 1 else today
        return repository.sunsetMinutesForDay(preferredDay)
            ?: repository.sunsetMinutesForDay(today)
            ?: repository.latestSunsetMinutes(today)
            ?: HueScheduleSettings.DEFAULT_SUNSET_MINUTES
    }

    private fun HuePlaybackEffect.toTrigger(): HueTrigger = when (this) {
        HuePlaybackEffect.PLAYING -> HueTrigger.PLAY
        HuePlaybackEffect.PAUSED -> HueTrigger.PAUSE
        HuePlaybackEffect.STOPPED -> HueTrigger.STOP
    }

    private companion object {
        const val TAG = "HuePlayback"
        const val DEFAULT_SCHEDULE_POLL_MS = 15_000L
    }
}
