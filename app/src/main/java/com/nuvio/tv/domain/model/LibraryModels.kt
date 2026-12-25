package com.nuvio.tv.domain.model

import androidx.compose.runtime.Immutable
import com.nuvio.tv.core.tracking.TrackingListStatus

@Immutable
data class LibraryEntry(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val posterShape: PosterShape = PosterShape.POSTER,
    val background: String?,
    val logo: String?,
    val description: String?,
    val releaseInfo: String?,
    val imdbRating: Float?,
    val genres: List<String>,
    val addonBaseUrl: String?,
    val listKeys: Set<String> = emptySet(),
    val listRanks: Map<String, Int> = emptyMap(),
    val listedAt: Long = 0L,
    val traktRank: Int? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val traktId: Int? = null,
    val simklId: Long? = null,
    /** Original media category from the tracking provider (e.g. "anime").
     *  Used for UI filtering while [type] stays as "movie"/"series" for meta addon compatibility. */
    val mediaCategory: String? = null,
    val rawPosterUrl: String? = null,
    val landscapePoster: String? = null,
    override val trackingProviderId: String? = null,
    override val trackingProviderItemId: String? = null,
    override val trackingSourceUrl: String? = null
) : TrackingAttributedItem {
    override val trackingContentId: String
        get() = id

    fun toMetaPreview(): MetaPreview {
        return MetaPreview(
            id = id,
            type = ContentType.fromString(type),
            rawType = type,
            name = name,
            poster = poster,
            posterShape = posterShape,
            background = background,
            logo = logo,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres,
            rawPosterUrl = rawPosterUrl,
            landscapePoster = landscapePoster
        )
    }
}

enum class LibrarySourceMode {
    LOCAL,
    TRAKT,
    SIMKL,
    MDBLIST,
    WETRAKR
}

enum class LibraryListPrivacy(val apiValue: String) {
    PRIVATE("private"),
    LINK("link"),
    FRIENDS("friends"),
    PUBLIC("public");

    companion object {
        fun fromApi(value: String?): LibraryListPrivacy {
            return entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: PRIVATE
        }
    }
}

@Immutable
data class LibraryListTab(
    val key: String,
    val title: String,
    val type: Type,
    val traktListId: Long? = null,
    val slug: String? = null,
    val description: String? = null,
    val privacy: LibraryListPrivacy? = null,
    val sortBy: String? = null,
    val sortHow: String? = null,
    val trackingProviderId: String? = null,
    val selectionGroup: String? = null,
    val supportedContentTypes: Set<String>? = null,
    val isMembershipDestination: Boolean = true,
    val status: TrackingListStatus? = null
) {
    enum class Type {
        WATCHLIST,
        PERSONAL,
        STATUS,
        EXTERNAL
    }
}

@Immutable
data class ListMembershipSnapshot(
    val listMembership: Map<String, Boolean> = emptyMap()
)

@Immutable
data class ListMembershipChanges(
    val desiredMembership: Map<String, Boolean>
)

@Immutable
data class LibraryEntryInput(
    val itemId: String,
    val itemType: String,
    val title: String,
    val year: Int? = null,
    val traktId: Int? = null,
    val simklId: Long? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val poster: String? = null,
    val posterShape: PosterShape = PosterShape.POSTER,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val addonBaseUrl: String? = null
)
