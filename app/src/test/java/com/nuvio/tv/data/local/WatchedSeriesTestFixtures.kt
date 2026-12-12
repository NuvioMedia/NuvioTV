package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.google.gson.Gson
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingHistoryWriterRegistry
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProgressProviderRegistry
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.repository.WatchProgressRepositoryImpl
import io.mockk.every
import io.mockk.mockk
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

internal const val WATCHED_SERIES_FEATURE = "watched_series_cache"
internal val WATCHED_SERIES_IDS_KEY = stringSetPreferencesKey("fully_watched_ids")
internal val WATCHED_SERIES_REVALIDATE_KEY = stringPreferencesKey("revalidate_after")
internal val WATCHED_SERIES_RESET_KEY = intPreferencesKey("validation_reset_version")

internal fun savedWatchedPrefs(ids: Set<String>, deadlines: Map<String, Long> = emptyMap()): Preferences =
    preferencesOf(WATCHED_SERIES_IDS_KEY to ids, WATCHED_SERIES_RESET_KEY to 1).toMutablePreferences().apply {
        if (deadlines.isNotEmpty()) this[WATCHED_SERIES_REVALIDATE_KEY] = Gson().toJson(deadlines)
    }

internal fun watchedSeriesFactory(
    stores: MutableMap<Int, DataStore<Preferences>>,
    deleted: (Int) -> Boolean = { false }
): ProfileDataStoreFactory = mockk {
    every { get(any(), WATCHED_SERIES_FEATURE) } answers { stores.computeIfAbsent(firstArg<Int>()) { TestPreferencesStore() } }
    every { isProfileDeleted(any()) } answers { deleted(firstArg()) }
}

internal fun traktProgressProviderMock(loaded: MutableStateFlow<Boolean>): TrackingProgressProvider = mockk(relaxed = true) {
    every { providerId } returns TrackingProviderId.TRAKT
    every { isAuthenticated } returns MutableStateFlow(true)
    every { remoteProgressLoaded } returns loaded
    every { reportedWatchedMovieIds } returns MutableStateFlow(emptySet())
}

internal fun testWatchProgressRepository(
    settings: TraktSettingsDataStore,
    profileManager: ProfileManager,
    providers: Set<TrackingProgressProvider>,
    syncDispatcher: CoroutineDispatcher
) = WatchProgressRepositoryImpl(
    mockk(relaxed = true), settings, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
    mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), profileManager,
    TrackingProgressProviderRegistry(providers), TrackingHistoryWriterRegistry(emptySet()),
    mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), syncDispatcher
)

/** In-memory Preferences store with optional read failures, read/update gates, and scope-cancellation hook. */
internal class HookedPreferencesStore(
    initial: Preferences,
    vararg readFailures: Throwable,
    private val holdFirstRead: Boolean = false,
    private val holdFirstUpdate: Boolean = false,
    private val onFirstRead: () -> Unit = {}
) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    private val failures = ArrayDeque(readFailures.toList())
    private val firstRead = CompletableDeferred<Unit>()
    private val firstUpdate = CompletableDeferred<Unit>()
    var reads = 0; private set
    var updates = 0; private set
    var updateDispatcher: ContinuationInterceptor? = null; private set
    val value: Preferences get() = state.value

    fun releaseFirstRead() { firstRead.complete(Unit) }
    fun releaseFirstUpdate() { firstUpdate.complete(Unit) }
    fun cancelScope() { firstUpdate.cancel(CancellationException("DataStore scope cancelled")) }

    override val data: Flow<Preferences> = flow {
        failures.removeFirstOrNull()?.let { throw it }
        val first = reads++ == 0
        val snapshot = state.value
        if (first) { onFirstRead(); if (holdFirstRead) firstRead.await() }
        emit(snapshot)
    }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        updateDispatcher = currentCoroutineContext()[ContinuationInterceptor]
        if (updates++ == 0 && holdFirstUpdate) firstUpdate.await()
        return transform(state.value).also { state.value = it }
    }
}
