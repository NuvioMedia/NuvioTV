package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.TmdbDiscoverEntity
import com.nuvio.tv.domain.model.TmdbDiscoverFilters
import com.nuvio.tv.domain.model.TmdbDiscoverSort
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.domain.model.TmdbIncludeMode
import com.nuvio.tv.domain.model.TmdbReleaseType
import com.nuvio.tv.domain.model.TmdbShowStatus
import com.nuvio.tv.domain.model.TmdbShowType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** The TMDB Discover tab and each tab's filters, as last left by the user. */
data class TmdbDiscoverSavedState(
    val tab: TmdbDiscoverTab,
    val filtersByTab: Map<TmdbDiscoverTab, TmdbDiscoverFilters>
)

/**
 * Remembers where the user left TMDB Discover, so it reopens on the same tab with the same filters. It is kept
 * on the device for each profile and is not part of profile settings sync.
 */
@Singleton
class TmdbDiscoverStateDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "tmdb_discover_state"
        private const val SAVE_DELAY_MS = 1_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateKey = stringPreferencesKey("tmdb_discover_state")
    private var saveJob: Job? = null

    suspend fun load(): TmdbDiscoverSavedState? {
        val json = factory.get(profileManager.activeProfileId.value, FEATURE).data.first()[stateKey]
        return json?.let(TmdbDiscoverStateCodec::decode)
    }

    /**
     * Saves after a short pause, so a run of filter presses is written once. It runs outside the screen's own
     * scope, so leaving Discover straight after a change still saves it.
     */
    fun save(state: TmdbDiscoverSavedState) {
        val profileId = profileManager.activeProfileId.value
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS)
            val json = TmdbDiscoverStateCodec.encode(state)
            factory.get(profileId, FEATURE).edit { it[stateKey] = json }
        }
    }
}

/**
 * JSON form of [TmdbDiscoverSavedState]. Every stored field is optional and enums are stored by name, so a
 * state saved by an older version still loads, and anything unknown falls back to its default.
 */
internal object TmdbDiscoverStateCodec {
    private val gson = Gson()

    fun encode(state: TmdbDiscoverSavedState): String = gson.toJson(
        StoredState(
            tab = state.tab.name,
            tabs = state.filtersByTab.entries.associate { (tab, filters) -> tab.name to filters.toStored() }
        )
    )

    fun decode(json: String): TmdbDiscoverSavedState? {
        val stored = runCatching { gson.fromJson(json, StoredState::class.java) }.getOrNull() ?: return null
        val tab = enumOrNull<TmdbDiscoverTab>(stored.tab) ?: return null
        val filtersByTab = TmdbDiscoverTab.entries.associateWith { entry ->
            stored.tabs?.get(entry.name)?.toFilters() ?: TmdbDiscoverFilters()
        }
        return TmdbDiscoverSavedState(tab, filtersByTab)
    }

    private fun TmdbDiscoverFilters.toStored() = StoredFilters(
        sort = sort.name,
        animeMovies = animeMovies,
        minRatingTenths = minRatingTenths,
        minVotes = minVotes,
        includedGenres = includedGenres.toList(),
        excludedGenres = excludedGenres.toList(),
        matchAllGenres = matchAllGenres,
        statuses = statuses.map { it.name },
        showTypes = showTypes.map { it.name },
        runtimeMin = runtimeMin,
        runtimeMax = runtimeMax,
        yearFrom = yearFrom,
        yearTo = yearTo,
        airedWithinDays = airedWithinDays,
        originalLanguage = originalLanguage,
        originCountry = originCountry,
        companies = companies.map { it.toStored() },
        networks = networks.map { it.toStored() },
        people = people.map { it.toStored() },
        keywords = keywords.map { it.toStored() },
        certifications = certifications.toList(),
        releaseTypes = releaseTypes.map { it.name }
    )

    private fun StoredFilters.toFilters(): TmdbDiscoverFilters {
        val defaults = TmdbDiscoverFilters()
        return TmdbDiscoverFilters(
            sort = enumOrNull<TmdbDiscoverSort>(sort) ?: defaults.sort,
            animeMovies = animeMovies ?: defaults.animeMovies,
            minRatingTenths = minRatingTenths ?: defaults.minRatingTenths,
            minVotes = minVotes ?: defaults.minVotes,
            includedGenres = includedGenres.orEmpty().toSet(),
            excludedGenres = excludedGenres.orEmpty().toSet(),
            matchAllGenres = matchAllGenres ?: defaults.matchAllGenres,
            statuses = statuses.orEmpty().mapNotNull { enumOrNull<TmdbShowStatus>(it) }.toSet(),
            showTypes = showTypes.orEmpty().mapNotNull { enumOrNull<TmdbShowType>(it) }.toSet(),
            runtimeMin = runtimeMin,
            runtimeMax = runtimeMax,
            yearFrom = yearFrom,
            yearTo = yearTo,
            airedWithinDays = airedWithinDays,
            originalLanguage = originalLanguage,
            originCountry = originCountry,
            companies = companies.toEntities(),
            networks = networks.toEntities(),
            people = people.toEntities(),
            keywords = keywords.toEntities(),
            certifications = certifications.orEmpty().toSet(),
            releaseTypes = releaseTypes.orEmpty().mapNotNull { enumOrNull<TmdbReleaseType>(it) }.toSet()
        )
    }

    private fun TmdbDiscoverEntity.toStored() = StoredEntity(id = id, name = name, mode = mode.name, imagePath = imagePath)

    private fun List<StoredEntity>?.toEntities(): List<TmdbDiscoverEntity> = orEmpty().mapNotNull { stored ->
        val id = stored.id ?: return@mapNotNull null
        val name = stored.name ?: return@mapNotNull null
        TmdbDiscoverEntity(
            id = id,
            name = name,
            mode = enumOrNull<TmdbIncludeMode>(stored.mode) ?: TmdbIncludeMode.INCLUDE,
            imagePath = stored.imagePath?.takeIf { it.isNotBlank() }
        )
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
        name?.let { value -> enumValues<T>().firstOrNull { it.name == value } }

    // Stored names are pinned with @SerializedName so a minified build keeps reading older saves.
    private data class StoredState(
        @SerializedName("tab") val tab: String? = null,
        @SerializedName("tabs") val tabs: Map<String, StoredFilters>? = null
    )

    private data class StoredFilters(
        @SerializedName("sort") val sort: String? = null,
        @SerializedName("animeMovies") val animeMovies: Boolean? = null,
        @SerializedName("minRatingTenths") val minRatingTenths: Int? = null,
        @SerializedName("minVotes") val minVotes: Int? = null,
        @SerializedName("includedGenres") val includedGenres: List<Int>? = null,
        @SerializedName("excludedGenres") val excludedGenres: List<Int>? = null,
        @SerializedName("matchAllGenres") val matchAllGenres: Boolean? = null,
        @SerializedName("statuses") val statuses: List<String>? = null,
        @SerializedName("showTypes") val showTypes: List<String>? = null,
        @SerializedName("runtimeMin") val runtimeMin: Int? = null,
        @SerializedName("runtimeMax") val runtimeMax: Int? = null,
        @SerializedName("yearFrom") val yearFrom: Int? = null,
        @SerializedName("yearTo") val yearTo: Int? = null,
        @SerializedName("airedWithinDays") val airedWithinDays: Int? = null,
        @SerializedName("originalLanguage") val originalLanguage: String? = null,
        @SerializedName("originCountry") val originCountry: String? = null,
        @SerializedName("companies") val companies: List<StoredEntity>? = null,
        @SerializedName("networks") val networks: List<StoredEntity>? = null,
        @SerializedName("people") val people: List<StoredEntity>? = null,
        @SerializedName("keywords") val keywords: List<StoredEntity>? = null,
        @SerializedName("certifications") val certifications: List<String>? = null,
        @SerializedName("releaseTypes") val releaseTypes: List<String>? = null
    )

    private data class StoredEntity(
        @SerializedName("id") val id: Int? = null,
        @SerializedName("name") val name: String? = null,
        @SerializedName("mode") val mode: String? = null,
        @SerializedName("imagePath") val imagePath: String? = null
    )
}
