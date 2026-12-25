package com.nuvio.tv.core.hue

import android.util.Log
import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.repository.HueRepository
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueTrigger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Applies playback transitions to Hue scenes off the playback path.
 *
 * Signals are conflated: if the bridge is slow, playback still proceeds and the latest lighting
 * state wins. A failing bridge never propagates an error back into the player.
 */
@Singleton
class HuePlaybackCoordinator internal constructor(
    private val repository: HueRepository,
    private val dataStore: HueSettingsDataStore,
    dispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(
        repository: HueRepository,
        dataStore: HueSettingsDataStore
    ) : this(repository, dataStore, Dispatchers.IO)

    private val policy = HuePlaybackPolicy()
    private val events = Channel<HueTrigger>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    init {
        scope.launch {
            for (trigger in events) {
                recall(trigger)
            }
        }
    }

    @Synchronized
    fun onPlayerStart(key: String, firstFrameReady: Boolean) {
        publish(policy.onStart(key, firstFrameReady))
    }

    @Synchronized
    fun onPlayerFirstFrame(key: String? = null) {
        publish(policy.onFirstFrame(key))
    }

    @Synchronized
    fun onPlayerPause(key: String? = null) {
        publish(policy.onPause(key))
    }

    @Synchronized
    fun onPlayerStop(key: String? = null) {
        publish(policy.onStop(key))
    }

    private fun publish(effect: HuePlaybackEffect?) {
        if (effect == null) return
        events.trySend(effect.toTrigger())
    }

    private suspend fun recall(trigger: HueTrigger) {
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
        val config = settings.trigger(trigger)
        val sceneId = config.sceneId
        if (!config.enabled || sceneId.isNullOrBlank()) return
        // When the scene list for this bridge is already loaded, do not keep sending a deleted scene.
        if (
            repository.status.value == HueBridgeStatus.CONNECTED &&
            repository.scenes.value.none { it.id == sceneId }
        ) {
            return
        }
        repository.recallScene(
            bridgeIp = settings.bridgeIp,
            appKey = settings.appKey,
            sceneId = sceneId,
            transitionMs = config.transitionMs
        ).onFailure { error ->
            Log.w(TAG, "Hue scene recall failed for ${trigger.storageKey}", error)
        }
    }

    private fun HuePlaybackEffect.toTrigger(): HueTrigger = when (this) {
        HuePlaybackEffect.STARTED -> HueTrigger.START
        HuePlaybackEffect.PAUSED -> HueTrigger.PAUSE
        HuePlaybackEffect.RESUMED -> HueTrigger.PLAY
        HuePlaybackEffect.STOPPED -> HueTrigger.STOP
    }

    private companion object {
        const val TAG = "HuePlayback"
    }
}
