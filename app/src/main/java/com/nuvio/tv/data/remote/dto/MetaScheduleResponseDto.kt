package com.nuvio.tv.data.remote.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class MetaScheduleResponseDto(
    @Json(name = "meta") val meta: MetaScheduleDto? = null
)

@JsonClass(generateAdapter = true)
data class MetaScheduleDto(
    @Json(name = "name") val name: String? = null,
    @Json(name = "poster") val poster: String? = null,
    @Json(name = "background") val background: String? = null,
    @Json(name = "logo") val logo: String? = null,
    @Json(name = "videos") val videos: List<ScheduleVideoDto>? = null
)

@JsonClass(generateAdapter = true)
data class ScheduleVideoDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "name") val name: String? = null,
    @Json(name = "title") val title: String? = null,
    @Json(name = "released") val released: String? = null,
    @Json(name = "thumbnail") val thumbnail: String? = null,
    @Json(name = "season") val season: Int? = null,
    @Json(name = "episode") val episode: Int? = null,
    @Json(name = "number") val number: Int? = null
)
