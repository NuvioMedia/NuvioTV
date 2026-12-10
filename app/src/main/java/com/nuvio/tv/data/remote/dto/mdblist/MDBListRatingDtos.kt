package com.nuvio.tv.data.remote.dto.mdblist

import com.nuvio.tv.domain.model.MDBListRatings
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class MDBListMediaRequestDto(
    val ids: List<String>,
    @Json(name = "append_to_response") val appendToResponse: List<String> = listOf("keyword")
)

@JsonClass(generateAdapter = true)
data class MDBListMediaResponseDto(
    val ratings: List<MDBListMediaRatingDto>? = null,
    val keywords: List<Any?>? = null,
    val ids: Map<String, Any?>? = null,
    @Json(name = "imdb_id") val imdbId: String? = null,
    val imdbid: String? = null
) {
    fun resolvedImdbId(): String? = imdbId ?: imdbid ?: ids?.get("imdb") as? String

    fun toRatings(): MDBListRatings {
        val values = ratings.orEmpty().mapNotNull { rating ->
            val source = when (rating.source) {
                "popcorn", "audience", "tomatoesaudience" -> "audience"
                "myanimelist", "mal" -> "mal"
                "imdb", "trakt", "tmdb", "letterboxd", "tomatoes", "metacritic" -> rating.source
                else -> return@mapNotNull null
            }
            val maximum = when (source) {
                "imdb", "mal" -> 10.0
                "letterboxd" -> 5.0
                else -> 100.0
            }
            val rawValue = rating.value?.takeIf { it >= 0 } ?: return@mapNotNull null
            val value = if (source == "letterboxd" && rating.score != null) rating.score / 20.0 else rawValue
            if (value !in 0.0..maximum) return@mapNotNull null
            source to value
        }.distinctBy { it.first }.toMap()
        return MDBListRatings(
            trakt = values["trakt"],
            imdb = values["imdb"],
            tmdb = values["tmdb"],
            letterboxd = values["letterboxd"],
            tomatoes = values["tomatoes"],
            audience = values["audience"],
            metacritic = values["metacritic"],
            mal = values["mal"],
            tomatoesCertified = values["tomatoes"] != null && hasKeyword(CERTIFIED_FRESH),
            audienceCertified = values["audience"] != null && hasKeyword(CERTIFIED_HOT)
        )
    }

    /**
     * True when a keyword name, after its last dot, equals [keyword]. A title can carry hundreds
     * of keywords, so names are matched in place instead of copied into a set.
     */
    private fun hasKeyword(keyword: String): Boolean = keywords.orEmpty().any { entry ->
        val name = when (entry) {
            is Map<*, *> -> entry["name"] as? String
            is String -> entry
            else -> null
        }
        name != null && name.endsWith(keyword) &&
            (name.length == keyword.length || name[name.length - keyword.length - 1] == '.')
    }

    private companion object {
        const val CERTIFIED_FRESH = "certified-fresh"
        const val CERTIFIED_HOT = "certified-hot"
    }
}

@JsonClass(generateAdapter = true)
data class MDBListMediaRatingDto(
    val source: String,
    val value: Double? = null,
    val score: Double? = null
)
