package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.simkl.SimklAnimeIdPreference
import com.nuvio.tv.data.simkl.SimklRewatchMode
import com.nuvio.tv.data.simkl.coerceSimklWatchedThresholdPercent
import com.nuvio.tv.domain.model.LibrarySourceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

enum class WatchProgressSource {
    TRAKT,
    SIMKL,
    MDBLIST,
    WETRAKR,
    NUVIO_SYNC;

    companion object {
        fun fromStorage(value: String?): WatchProgressSource {
            return entries.firstOrNull { it.name == value } ?: TRAKT
        }
    }
}

enum class MoreLikeThisSourcePreference {
    TRAKT,
    TMDB,
    SIMKL,
    WETRAKR
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class TraktSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "trakt_settings"
        const val CONTINUE_WATCHING_DAYS_CAP_ALL = 0
        const val DEFAULT_CONTINUE_WATCHING_DAYS_CAP = 60
        const val DEFAULT_SHOW_UNAIRED_NEXT_UP = true
        const val DEFAULT_SHOW_META_COMMENTS = true
        const val DEFAULT_WETRAKR_WATCHED_PERCENT = 80
        val DEFAULT_WATCH_PROGRESS_SOURCE = WatchProgressSource.TRAKT
        val DEFAULT_LIBRARY_SOURCE_MODE = LibrarySourceMode.TRAKT
        val DEFAULT_MORE_LIKE_THIS_SOURCE = MoreLikeThisSourcePreference.TRAKT
        const val MIN_CONTINUE_WATCHING_DAYS_CAP = 7
        const val MAX_CONTINUE_WATCHING_DAYS_CAP = 365
        const val DEFAULT_SIMKL_WATCHED_THRESHOLD_PERCENT = 80
        const val DEFAULT_MDBLIST_WATCHED_THRESHOLD_PERCENT = 80
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val continueWatchingDaysCapKey = intPreferencesKey("continue_watching_days_cap")
    private val dismissedNextUpKeysKey = stringSetPreferencesKey("dismissed_next_up_keys")
    private val showUnairedNextUpKey = booleanPreferencesKey("show_unaired_next_up")
    private val nextUpFromFurthestEpisodeKey = booleanPreferencesKey("next_up_from_furthest_episode")
    private val showMetaCommentsKey = booleanPreferencesKey("show_meta_comments")
    private val showWeTrakrCommentsKey = booleanPreferencesKey("show_wetrakr_comments")
    private val weTrakrWatchedPercentKey = intPreferencesKey("wetrakr_watched_percent")
    private val showWeTrakrRatingKey = booleanPreferencesKey("show_wetrakr_rating")
    private val watchProgressSourceKey = stringPreferencesKey("watch_progress_source")
    private val librarySourceModeKey = stringPreferencesKey("library_source_mode")
    private val rememberedWatchProgressSourceKey = stringPreferencesKey("remembered_watch_progress_source")
    private val rememberedLibrarySourceModeKey = stringPreferencesKey("remembered_library_source_mode")
    private val moreLikeThisSourceKey = stringPreferencesKey("more_like_this_source")
    private val simklAnimeIdPreferenceKey = stringPreferencesKey("simkl_anime_id_preference")
    /*
     * The rewatch settings belong here even though they carry SIMKL in the name: this store is the
     * cross-provider tracking store and `simkl_anime_id_preference` already sits next to them. The
     * keys are new, so nothing is migrated. The mode is stored as `mode.name`, the threshold as an
     * `Int` inside `coerceSimklWatchedThresholdPercent`.
     */
    private val simklRewatchModeKey = stringPreferencesKey("simkl_rewatch_mode")
    private val simklWatchedThresholdPercentKey = intPreferencesKey("simkl_watched_threshold_percent")
    private val mdbListWatchedThresholdPercentKey = intPreferencesKey("mdblist_watched_threshold_percent")
    private val ratingSourceKey = stringPreferencesKey("rating_source")

    val continueWatchingDaysCap: Flow<Int> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            normalizeContinueWatchingDaysCap(
                prefs[continueWatchingDaysCapKey] ?: DEFAULT_CONTINUE_WATCHING_DAYS_CAP
            )
        }
    }

    val dismissedNextUpKeys: Flow<Set<String>> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            val raw = prefs[dismissedNextUpKeysKey] ?: emptySet()
            // Normalize: extract contentId from legacy "contentId|season|episode" keys
            // so the check `contentId in dismissedSet` works for both old and new formats.
            raw.mapTo(mutableSetOf()) { it.substringBefore("|") }
        }
    }

    val showUnairedNextUp: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[showUnairedNextUpKey] ?: DEFAULT_SHOW_UNAIRED_NEXT_UP
        }
    }

    val nextUpFromFurthestEpisode: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[nextUpFromFurthestEpisodeKey] ?: true
        }
    }

    val showMetaComments: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[showMetaCommentsKey] ?: DEFAULT_SHOW_META_COMMENTS
        }
    }

    val showWeTrakrComments: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[showWeTrakrCommentsKey] ?: false
        }
    }

    val showWeTrakrRating: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[showWeTrakrRatingKey] ?: true
        }
    }

    suspend fun setShowWeTrakrRating(enabled: Boolean) {
        store().edit { prefs ->
            prefs[showWeTrakrRatingKey] = enabled
        }
    }

    val weTrakrWatchedPercent: Flow<Int> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            (prefs[weTrakrWatchedPercentKey] ?: DEFAULT_WETRAKR_WATCHED_PERCENT).coerceIn(80, 100)
        }
    }

    val watchProgressSource: StateFlow<WatchProgressSource> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            WatchProgressSource.fromStorage(prefs[watchProgressSourceKey])
        }
    }.stateIn(scope, SharingStarted.Eagerly, DEFAULT_WATCH_PROGRESS_SOURCE)

    suspend fun getWatchProgressSource(profileId: Int): WatchProgressSource =
        WatchProgressSource.fromStorage(store(profileId).data.first()[watchProgressSourceKey])

    /**
     * [profileId]'s stored progress source, read from that profile's own store. Unlike [watchProgressSource],
     * it never holds another profile's value, e.g. the previous profile's right after a switch.
     */
    fun observeWatchProgressSource(profileId: Int): Flow<WatchProgressSource> =
        store(profileId).data.map { prefs ->
            WatchProgressSource.fromStorage(prefs[watchProgressSourceKey])
        }.distinctUntilChanged()

    suspend fun getLibrarySourceMode(profileId: Int): LibrarySourceMode {
        val stored = store(profileId).data.first()[librarySourceModeKey]
        return LibrarySourceMode.entries.firstOrNull { it.name == stored } ?: DEFAULT_LIBRARY_SOURCE_MODE
    }

    suspend fun setContinueWatchingDaysCap(days: Int) {
        store().edit { prefs ->
            prefs[continueWatchingDaysCapKey] = normalizeContinueWatchingDaysCap(days)
        }
    }

    private fun normalizeContinueWatchingDaysCap(days: Int): Int {
        return if (days == CONTINUE_WATCHING_DAYS_CAP_ALL) {
            CONTINUE_WATCHING_DAYS_CAP_ALL
        } else {
            days.coerceIn(MIN_CONTINUE_WATCHING_DAYS_CAP, MAX_CONTINUE_WATCHING_DAYS_CAP)
        }
    }

    suspend fun setNextUpFromFurthestEpisode(enabled: Boolean) {
        store().edit { prefs ->
            prefs[nextUpFromFurthestEpisodeKey] = enabled
        }
    }

    suspend fun addDismissedNextUpKey(key: String) {
        if (key.isBlank()) return
        // Store just the contentId (no season/episode suffix) so dismiss
        // survives anime episode remapping and seed changes.
        val contentIdOnly = key.trim().substringBefore("|")
        store().edit { prefs ->
            val current = prefs[dismissedNextUpKeysKey] ?: emptySet()
            prefs[dismissedNextUpKeysKey] = current + contentIdOnly
        }
    }

    suspend fun removeDismissedNextUpKeysForContent(
        contentId: String,
        profileId: Int = profileManager.activeProfileId.value
    ) {
        if (contentId.isBlank()) return
        val trimmed = contentId.trim()
        val prefix = "$trimmed|"
        store(profileId).edit { prefs ->
            val current = prefs[dismissedNextUpKeysKey] ?: emptySet()
            // Remove both legacy format ("contentId|season|episode") and new format ("contentId")
            val filtered = current.filterNot { it == trimmed || it.startsWith(prefix) }
            if (filtered.size != current.size) {
                prefs[dismissedNextUpKeysKey] = filtered.toSet()
            }
        }
    }

    suspend fun setShowUnairedNextUp(enabled: Boolean) {
        store().edit { prefs ->
            prefs[showUnairedNextUpKey] = enabled
        }
    }

    suspend fun setShowMetaComments(enabled: Boolean) {
        store().edit { prefs ->
            prefs[showMetaCommentsKey] = enabled
            if (enabled) prefs[showWeTrakrCommentsKey] = false
        }
    }

    suspend fun setWeTrakrWatchedPercent(percent: Int) {
        store().edit { prefs ->
            prefs[weTrakrWatchedPercentKey] = percent.coerceIn(80, 100)
        }
    }

    suspend fun setShowWeTrakrComments(enabled: Boolean) {
        store().edit { prefs ->
            prefs[showWeTrakrCommentsKey] = enabled
            if (enabled) prefs[showMetaCommentsKey] = false
        }
    }

    suspend fun setWatchProgressSource(
        source: WatchProgressSource,
        profileId: Int = profileManager.activeProfileId.value
    ) {
        store(profileId).edit { prefs ->
            prefs[watchProgressSourceKey] = source.name
        }
    }

    val librarySourceMode: Flow<LibrarySourceMode> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            val stored = prefs[librarySourceModeKey]
            LibrarySourceMode.entries.firstOrNull { it.name == stored } ?: DEFAULT_LIBRARY_SOURCE_MODE
        }
    }

    suspend fun setLibrarySourceMode(
        mode: LibrarySourceMode,
        profileId: Int = profileManager.activeProfileId.value
    ) {
        store(profileId).edit { prefs ->
            prefs[librarySourceModeKey] = mode.name
        }
    }

    suspend fun getRememberedWatchProgressSource(profileId: Int): WatchProgressSource? {
        val stored = store(profileId).data.first()[rememberedWatchProgressSourceKey]
        return WatchProgressSource.entries.firstOrNull { it.name == stored }
    }

    suspend fun setRememberedWatchProgressSource(source: WatchProgressSource?, profileId: Int) {
        store(profileId).edit { prefs ->
            if (source == null) prefs.remove(rememberedWatchProgressSourceKey)
            else prefs[rememberedWatchProgressSourceKey] = source.name
        }
    }

    suspend fun getRememberedLibrarySourceMode(profileId: Int): LibrarySourceMode? {
        val stored = store(profileId).data.first()[rememberedLibrarySourceModeKey]
        return LibrarySourceMode.entries.firstOrNull { it.name == stored }
    }

    suspend fun setRememberedLibrarySourceMode(mode: LibrarySourceMode?, profileId: Int) {
        store(profileId).edit { prefs ->
            if (mode == null) prefs.remove(rememberedLibrarySourceModeKey)
            else prefs[rememberedLibrarySourceModeKey] = mode.name
        }
    }

    val moreLikeThisSource: Flow<MoreLikeThisSourcePreference> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            val stored = prefs[moreLikeThisSourceKey]
            MoreLikeThisSourcePreference.entries.firstOrNull { it.name == stored }
                ?: DEFAULT_MORE_LIKE_THIS_SOURCE
        }
    }

    suspend fun setMoreLikeThisSource(source: MoreLikeThisSourcePreference) {
        store().edit { prefs ->
            prefs[moreLikeThisSourceKey] = source.name
        }
    }

    val simklAnimeIdPreference: Flow<SimklAnimeIdPreference> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            SimklAnimeIdPreference.fromStorage(prefs[simklAnimeIdPreferenceKey])
        }
    }

    suspend fun setSimklAnimeIdPreference(preference: SimklAnimeIdPreference) {
        store().edit { prefs ->
            prefs[simklAnimeIdPreferenceKey] = preference.name
        }
    }

    val simklRewatchMode: Flow<SimklRewatchMode> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            SimklRewatchMode.fromStorage(prefs[simklRewatchModeKey])
        }
    }

    suspend fun setSimklRewatchMode(mode: SimklRewatchMode) {
        store().edit { prefs ->
            prefs[simklRewatchModeKey] = mode.name
        }
    }

    val simklWatchedThresholdPercent: Flow<Int> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            coerceSimklWatchedThresholdPercent(
                prefs[simklWatchedThresholdPercentKey] ?: DEFAULT_SIMKL_WATCHED_THRESHOLD_PERCENT
            )
        }
    }

    suspend fun setSimklWatchedThresholdPercent(percent: Int) {
        store().edit { prefs ->
            prefs[simklWatchedThresholdPercentKey] = coerceSimklWatchedThresholdPercent(percent)
        }
    }

    val mdbListWatchedThresholdPercent: Flow<Int> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            coerceSimklWatchedThresholdPercent(
                prefs[mdbListWatchedThresholdPercentKey] ?: DEFAULT_MDBLIST_WATCHED_THRESHOLD_PERCENT
            )
        }
    }

    suspend fun setMdbListWatchedThresholdPercent(percent: Int) {
        store().edit { prefs ->
            prefs[mdbListWatchedThresholdPercentKey] = coerceSimklWatchedThresholdPercent(percent)
        }
    }

    val ratingSource: StateFlow<TrackingProviderId?> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            TrackingProviderId.fromStorage(prefs[ratingSourceKey])
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    suspend fun setRatingSource(source: TrackingProviderId?) {
        store().edit { prefs ->
            if (source == null) {
                prefs.remove(ratingSourceKey)
            } else {
                prefs[ratingSourceKey] = source.storageId
            }
        }
    }
}
