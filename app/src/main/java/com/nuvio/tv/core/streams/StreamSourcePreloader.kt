package com.nuvio.tv.core.streams

import android.util.Log
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.domain.repository.StreamRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts source searches in the background for titles the user is likely to play next: the
 * cards shown in Continue Watching and the detail page's Play/Resume target.
 *
 * Searches go through [StreamRepository.getStreamsFromAllAddons] with the same arguments as the
 * stream screen, so they warm the shared search session it observes and opening playback reuses
 * the results instead of searching again. Work is skipped while playback owns the device.
 */
@Singleton
class StreamSourcePreloader @Inject constructor(
    private val streamRepository: StreamRepository,
    private val profileManager: ProfileManager,
    playerSettingsDataStore: PlayerSettingsDataStore
) {
    data class Media(val type: String, val videoId: String, val season: Int?, val episode: Int?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val settings: StateFlow<PlayerSettings?> = playerSettingsDataStore.playerSettings
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val queue = StreamPreloadQueue(
        scope = scope,
        profileId = { profileManager.activeProfileId.value },
        enabled = ::isEnabled,
        paused = streamRepository::isLocalPluginSearchPaused,
        search = ::search,
        onEvent = { target, event, elapsedMs ->
            Log.d(TAG, "Preload $event ${target.label()} elapsedMs=$elapsedMs")
        },
        onError = { error -> Log.e(TAG, "Stream preload failed", error) }
    )

    init {
        StreamPreloadOrigin.entries.forEach { origin ->
            settings.map { it != null && isEnabled(origin, it) }
                .distinctUntilChanged()
                .drop(1)
                .onEach { enabled -> if (!enabled) queue.disable(origin) }
                .launchIn(scope)
        }
    }

    fun isEnabled(origin: StreamPreloadOrigin): Boolean =
        settings.value?.let { isEnabled(origin, it) } == true

    /** Queues a background search for [media]; ignored when the origin's setting is off. */
    fun preload(origin: StreamPreloadOrigin, media: Media?) {
        val target = normalize(media) ?: return
        if (!isEnabled(origin)) return
        queue.offer(
            StreamPreloadQueue.Target(
                origin = origin,
                profileId = profileManager.activeProfileId.value,
                type = target.type,
                videoId = target.videoId,
                season = target.season,
                episode = target.episode
            )
        )
    }

    private suspend fun search(target: StreamPreloadQueue.Target): Boolean {
        fun allowed() = isEnabled(target.origin) &&
            profileManager.activeProfileId.value == target.profileId &&
            !streamRepository.isLocalPluginSearchPaused()

        if (!allowed()) return false
        var groups = 0
        var sources = 0
        streamRepository.getStreamsFromAllAddons(
            type = target.type,
            videoId = target.videoId,
            season = target.season,
            episode = target.episode
        ).takeWhile { allowed() }.collect { result ->
            if (result is NetworkResult.Success) {
                groups = result.data.size
                sources = result.data.sumOf { it.streams.size }
            }
        }
        Log.d(TAG, "Preload results ${target.label()} addonGroups=$groups sources=$sources")
        return sources > 0
    }

    companion object {
        private const val TAG = "StreamSourcePreloader"
        private val STANDARD_ID = Regex("(?:tt[0-9]+|tmdb:[0-9]+)(?::[0-9]+)*")

        private fun isEnabled(origin: StreamPreloadOrigin, settings: PlayerSettings): Boolean = when (origin) {
            StreamPreloadOrigin.CONTINUE_WATCHING -> settings.preloadContinueWatchingSources
            StreamPreloadOrigin.DETAILS -> settings.preloadDetailSources
        }

        /**
         * Keeps only targets the stream screen can open as-is: movies by id, and series episodes
         * with a known season and episode. Never guesses episode numbering.
         */
        internal fun normalize(media: Media?): Media? {
            media ?: return null
            val type = media.type.lowercase(Locale.ROOT)
            if (media.videoId.isBlank()) return null
            return when (type) {
                "movie" -> Media(type, media.videoId, null, null)
                "series" -> {
                    val season = media.season ?: return null
                    val episode = media.episode ?: return null
                    if (season < 0 || episode < 1) null else Media(type, media.videoId, season, episode)
                }
                else -> null
            }
        }

        // Custom addon ids can carry URLs or tokens; only standard catalog ids are logged.
        private fun StreamPreloadQueue.Target.label(): String {
            val id = videoId.takeIf { STANDARD_ID.matches(it) } ?: "custom-id"
            return "origin=$origin type=$type video=$id season=$season episode=$episode"
        }
    }
}
