package com.nuvio.tv.data.remote.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class HuePairRequestDto(
    val devicetype: String,
    val generateclientkey: Boolean = true
)

@JsonClass(generateAdapter = true)
data class HuePairResultDto(
    val success: HuePairSuccessDto? = null,
    val error: HuePairErrorDto? = null
)

@JsonClass(generateAdapter = true)
data class HuePairSuccessDto(
    val username: String? = null,
    val clientkey: String? = null
)

@JsonClass(generateAdapter = true)
data class HuePairErrorDto(
    val type: Int? = null,
    val description: String? = null
)

@JsonClass(generateAdapter = true)
data class HueDiscoveredBridgeDto(
    val id: String = "",
    @Json(name = "internalipaddress") val internalIpAddress: String = "",
    val port: Int? = null
)

@JsonClass(generateAdapter = true)
data class HueScenesResponseDto(
    val errors: List<HueApiErrorDto> = emptyList(),
    val data: List<HueSceneDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueAreasResponseDto(
    val errors: List<HueApiErrorDto> = emptyList(),
    val data: List<HueAreaDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueCommandResponseDto(
    val errors: List<HueApiErrorDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueApiErrorDto(
    val description: String? = null
)

@JsonClass(generateAdapter = true)
data class HueSceneDto(
    val id: String = "",
    val metadata: HueMetadataDto? = null,
    val group: HueResourceRefDto? = null,
    val actions: List<HueSceneActionDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueSceneActionDto(
    val target: HueResourceRefDto? = null
)

@JsonClass(generateAdapter = true)
data class HueAreaDto(
    val id: String = "",
    val metadata: HueMetadataDto? = null
)

@JsonClass(generateAdapter = true)
data class HueLightsResponseDto(
    val errors: List<HueApiErrorDto> = emptyList(),
    val data: List<HueLightDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueLightDto(
    val id: String = "",
    val on: HueOnStateDto? = null
)

@JsonClass(generateAdapter = true)
data class HueGroupedLightsResponseDto(
    val errors: List<HueApiErrorDto> = emptyList(),
    val data: List<HueGroupedLightDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueGroupedLightDto(
    val id: String = "",
    val owner: HueResourceRefDto? = null,
    val on: HueOnStateDto? = null
)

@JsonClass(generateAdapter = true)
data class HueOnStateDto(
    val on: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class HueTurnOffRequestDto(
    val on: HueOnStateDto,
    val dynamics: HueDynamicsDto
)

@JsonClass(generateAdapter = true)
data class HueDynamicsDto(
    val duration: Int
)

@JsonClass(generateAdapter = true)
data class HueMetadataDto(
    val name: String? = null
)

@JsonClass(generateAdapter = true)
data class HueResourceRefDto(
    val rid: String? = null,
    val rtype: String? = null
)

@JsonClass(generateAdapter = true)
data class HueRecallRequestDto(
    val recall: HueRecallDto
)

@JsonClass(generateAdapter = true)
data class HueGeolocationResponseDto(
    val errors: List<HueApiErrorDto> = emptyList(),
    val data: List<HueGeolocationDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HueGeolocationDto(
    @Json(name = "is_configured") val isConfigured: Boolean? = null,
    @Json(name = "sun_today") val sunToday: HueSunTodayDto? = null
)

@JsonClass(generateAdapter = true)
data class HueSunTodayDto(
    @Json(name = "sunset_time") val sunsetTime: String? = null
)

@JsonClass(generateAdapter = true)
data class HueRecallDto(
    val action: String = "active",
    val duration: Int
)
