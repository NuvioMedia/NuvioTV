package com.nuvio.tv

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CachedInProgressItem
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.model.WatchProgress
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

internal fun cachedInProgress(
    contentId: String, name: String = contentId, backdrop: String? = null, lastWatched: Long = 1_000L, episodeThumbnail: String? = null
) = CachedInProgressItem(
    contentId, "movie", name, null, backdrop, null, contentId, null, null, null,
    30_000L, 120_000L, lastWatched, 0.25f, episodeThumbnail = episodeThumbnail
)

internal fun cachedNextUp(
    contentId: String, season: Int = 1, episode: Int = 2, episodeTitle: String? = "Ep $episode", hasAired: Boolean = true
) = CachedNextUpItem(
    contentId, "series", contentId, null, null, null, "$contentId:$season:$episode", season, episode,
    episodeTitle, thumbnail = null, hasAired = hasAired, lastWatched = 1_000L, sortTimestamp = 1_000L
)

internal fun testWatchProgress(
    contentId: String, contentType: String = "movie", name: String = contentId, videoId: String = contentId,
    season: Int? = null, episode: Int? = null, episodeTitle: String? = null,
    position: Long = 30_000L, duration: Long = 120_000L, lastWatched: Long = 1_000L, progressPercent: Float? = null
) = WatchProgress(
    contentId, contentType, name, null, null, null, videoId, season, episode, episodeTitle,
    position, duration, lastWatched, progressPercent = progressPercent
)

internal fun profileManagerMock(
    activeProfileId: StateFlow<Int> = MutableStateFlow(1),
    ready: StateFlow<Boolean> = MutableStateFlow(true),
    deleted: (Int) -> Boolean = { false }
): ProfileManager = mockk(relaxed = true) {
    every { this@mockk.activeProfileId } returns activeProfileId
    every { activeProfileReady } returns ready
    every { isProfileDeleted(any()) } answers { deleted(firstArg()) }
}

internal fun inMemoryStoreFactory(
    stores: MutableMap<Pair<Int, String>, DataStore<Preferences>> = ConcurrentHashMap(),
    deleted: (Int) -> Boolean = { false }
): ProfileDataStoreFactory = mockk {
    every { get(any(), any()) } answers { stores.computeIfAbsent(firstArg<Int>() to secondArg<String>()) { TestPreferencesStore() } }
    every { isProfileDeleted(any()) } answers { deleted(firstArg()) }
}
