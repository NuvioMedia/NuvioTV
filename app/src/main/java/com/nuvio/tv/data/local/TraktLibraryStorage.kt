package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.PosterShape
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class TraktLibraryDiskSnapshot(
    val version: Int,
    val updatedAtMs: Long = 0L,
    val listTabs: List<CachedTraktListTab> = emptyList(),
    val entriesByList: Map<String, List<CachedTraktLibraryEntry>> = emptyMap(),
    val markers: TraktLibraryMarkers = TraktLibraryMarkers()
)

@Serializable
data class TraktLibraryMarkers(
    val watchlistUpdatedAt: String? = null,
    val listsUpdatedAt: String? = null,
    val listUpdatedAt: Map<String, String> = emptyMap(),
    val fullRefreshAtMs: Long = 0L
)

@Serializable
data class CachedTraktListTab(
    val key: String,
    val title: String,
    val type: String,
    val traktListId: Long? = null,
    val slug: String? = null,
    val description: String? = null,
    val privacy: String? = null,
    val sortBy: String? = null,
    val sortHow: String? = null
) {
    fun toDomain(watchlistTitleOverride: String? = null): LibraryListTab {
        val resolvedType = LibraryListTab.Type.entries.firstOrNull { it.name == type }
            ?: LibraryListTab.Type.PERSONAL
        val resolvedTitle = if (resolvedType == LibraryListTab.Type.WATCHLIST && !watchlistTitleOverride.isNullOrBlank()) {
            watchlistTitleOverride
        } else {
            title
        }
        return LibraryListTab(
            key = key,
            title = resolvedTitle,
            type = resolvedType,
            traktListId = traktListId,
            slug = slug,
            description = description,
            privacy = privacy?.let(LibraryListPrivacy::fromApi),
            sortBy = sortBy,
            sortHow = sortHow
        )
    }

    companion object {
        fun fromDomain(tab: LibraryListTab): CachedTraktListTab = CachedTraktListTab(
            key = tab.key,
            title = tab.title,
            type = tab.type.name,
            traktListId = tab.traktListId,
            slug = tab.slug,
            description = tab.description,
            privacy = tab.privacy?.apiValue,
            sortBy = tab.sortBy,
            sortHow = tab.sortHow
        )
    }
}

@Serializable
data class CachedTraktLibraryEntry(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val posterShape: String = PosterShape.POSTER.name,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val addonBaseUrl: String? = null,
    val listedAt: Long = 0L,
    val traktRank: Int? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val traktId: Int? = null,
    val rawPosterUrl: String? = null,
    val landscapePoster: String? = null
) {
    fun toDomain(): LibraryEntry = LibraryEntry(
        id = id,
        type = type,
        name = name,
        poster = poster,
        posterShape = PosterShape.entries.firstOrNull { it.name == posterShape } ?: PosterShape.POSTER,
        background = background,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        addonBaseUrl = addonBaseUrl,
        listedAt = listedAt,
        traktRank = traktRank,
        imdbId = imdbId,
        tmdbId = tmdbId,
        traktId = traktId,
        rawPosterUrl = rawPosterUrl,
        landscapePoster = landscapePoster
    )

    companion object {
        fun fromDomain(entry: LibraryEntry): CachedTraktLibraryEntry = CachedTraktLibraryEntry(
            id = entry.id,
            type = entry.type,
            name = entry.name,
            poster = entry.poster,
            posterShape = entry.posterShape.name,
            background = entry.background,
            logo = entry.logo,
            description = entry.description,
            releaseInfo = entry.releaseInfo,
            imdbRating = entry.imdbRating,
            genres = entry.genres,
            addonBaseUrl = entry.addonBaseUrl,
            listedAt = entry.listedAt,
            traktRank = entry.traktRank,
            imdbId = entry.imdbId,
            tmdbId = entry.tmdbId,
            traktId = entry.traktId,
            rawPosterUrl = entry.rawPosterUrl,
            landscapePoster = entry.landscapePoster
        )
    }
}

interface TraktLibraryStorage {
    suspend fun load(profileId: Int): String?
    suspend fun save(profileId: Int, payload: String)
    suspend fun remove(profileId: Int)
}

@Singleton
class AndroidTraktLibraryStorage @Inject constructor(
    private val factory: ProfileDataStoreFactory
) : TraktLibraryStorage {
    override suspend fun load(profileId: Int): String? =
        factory.get(profileId, FEATURE_NAME).data.first()[SNAPSHOT_KEY]

    override suspend fun save(profileId: Int, payload: String) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences[SNAPSHOT_KEY] = payload
        }
    }

    override suspend fun remove(profileId: Int) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences.remove(SNAPSHOT_KEY)
        }
    }

    private companion object {
        const val FEATURE_NAME = "trakt_library"
        val SNAPSHOT_KEY = stringPreferencesKey("snapshot")
    }
}
