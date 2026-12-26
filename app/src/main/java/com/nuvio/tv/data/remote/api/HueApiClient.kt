package com.nuvio.tv.data.remote.api

import com.nuvio.tv.data.remote.dto.HueAreaDto
import com.nuvio.tv.data.remote.dto.HueAreasResponseDto
import com.nuvio.tv.data.remote.dto.HueCommandResponseDto
import com.nuvio.tv.data.remote.dto.HueDynamicsDto
import com.nuvio.tv.data.remote.dto.HueDiscoveredBridgeDto
import com.nuvio.tv.data.remote.dto.HueGeolocationResponseDto
import com.nuvio.tv.data.remote.dto.HueGroupedLightsResponseDto
import com.nuvio.tv.data.remote.dto.HueLightsResponseDto
import com.nuvio.tv.data.remote.dto.HueOnStateDto
import com.nuvio.tv.data.remote.dto.HuePairRequestDto
import com.nuvio.tv.data.remote.dto.HuePairResultDto
import com.nuvio.tv.data.remote.dto.HueRecallDto
import com.nuvio.tv.data.remote.dto.HueRecallRequestDto
import com.nuvio.tv.data.remote.dto.HueSceneDto
import com.nuvio.tv.data.remote.dto.HueScenesResponseDto
import com.nuvio.tv.data.remote.dto.HueTurnOffRequestDto
import com.nuvio.tv.domain.model.HueArea
import com.nuvio.tv.domain.model.HueDiscoveredBridge
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSnapshot
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class HueApiException(
    val statusCode: Int?,
    val errors: List<String> = emptyList(),
    cause: Throwable? = null
) : Exception(
    buildString {
        if (statusCode != null) append("Hue API HTTP ").append(statusCode)
        if (errors.isNotEmpty()) {
            if (isNotEmpty()) append(": ")
            append(errors.joinToString("; "))
        }
        if (isEmpty()) append(cause?.message ?: "Hue API request failed")
    },
    cause
)

internal sealed interface HuePairAttempt {
    data class Paired(val appKey: String) : HuePairAttempt
    data object LinkButtonNotPressed : HuePairAttempt
    data class Failed(val reason: String?) : HuePairAttempt
}

/**
 * Local Philips Hue CLIP v2 client.
 *
 * The local bridge uses HTTPS with a Signify/self-signed certificate, so it gets a dedicated
 * trust configuration. Cloud discovery uses a normal validating client.
 */
@Singleton
class HueApiClient @Inject constructor(
    @Named("hueLocal") private val localClient: OkHttpClient,
    @Named("hueDiscovery") private val discoveryClient: OkHttpClient,
    moshi: Moshi
) {
    private val discoveredBridgesAdapter = moshi.adapter<List<HueDiscoveredBridgeDto>>(
        Types.newParameterizedType(List::class.java, HueDiscoveredBridgeDto::class.java)
    )
    private val pairResultAdapter = moshi.adapter<List<HuePairResultDto>>(
        Types.newParameterizedType(List::class.java, HuePairResultDto::class.java)
    )
    private val pairRequestAdapter = moshi.adapter(HuePairRequestDto::class.java)
    private val scenesResponseAdapter = moshi.adapter(HueScenesResponseDto::class.java)
    private val areasResponseAdapter = moshi.adapter(HueAreasResponseDto::class.java)
    private val commandResponseAdapter = moshi.adapter(HueCommandResponseDto::class.java)
    private val geolocationResponseAdapter = moshi.adapter(HueGeolocationResponseDto::class.java)
    private val recallRequestAdapter = moshi.adapter(HueRecallRequestDto::class.java)
    private val lightsResponseAdapter = moshi.adapter(HueLightsResponseDto::class.java)
    private val groupedLightsResponseAdapter = moshi.adapter(HueGroupedLightsResponseDto::class.java)
    private val turnOffRequestAdapter = moshi.adapter(HueTurnOffRequestDto::class.java)

    suspend fun discoverBridges(): List<HueDiscoveredBridge> {
        val request = Request.Builder().url(DISCOVERY_URL).get().build()
        val response = discoveryClient.newCall(request).await()
        response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) {
                throw HueApiException(result.code, parseApiErrors(body))
            }
            return runCatching { discoveredBridgesAdapter.fromJson(body).orEmpty() }
                .getOrElse { throw HueApiException(result.code, emptyList(), it) }
                .filter { it.internalIpAddress.isNotBlank() }
                .map { dto ->
                    val ip = dto.internalIpAddress.trim()
                    val address = if (dto.port != null && dto.port != 443) "$ip:${dto.port}" else ip
                    HueDiscoveredBridge(id = dto.id, ipAddress = address)
                }
                .distinctBy { it.ipAddress }
        }
    }

    internal suspend fun pair(baseUrl: String): HuePairAttempt {
        val bodyJson = pairRequestAdapter.toJson(
            HuePairRequestDto(devicetype = "nuvio_tv#android_tv")
        )
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val response = localClient.newCall(request).await()
        return response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) {
                throw HueApiException(result.code, parseApiErrors(body))
            }
            val attempts = runCatching { pairResultAdapter.fromJson(body).orEmpty() }
                .getOrElse { throw HueApiException(result.code, emptyList(), it) }
            val appKey = attempts.firstNotNullOfOrNull { attempt ->
                attempt.success?.username?.takeIf { it.isNotBlank() }
            }
            when {
                appKey != null -> HuePairAttempt.Paired(appKey)
                attempts.any { it.error?.type == LINK_BUTTON_NOT_PRESSED } ->
                    HuePairAttempt.LinkButtonNotPressed
                else -> HuePairAttempt.Failed(
                    attempts.firstNotNullOfOrNull { it.error?.description?.takeIf(String::isNotBlank) }
                )
            }
        }
    }

    suspend fun fetchSnapshot(baseUrl: String, appKey: String): HueSnapshot {
        val scenes = fetchScenes(baseUrl, appKey)
        val rooms = fetchAreasOrEmpty(baseUrl, appKey, "room")
        val zones = fetchAreasOrEmpty(baseUrl, appKey, "zone")
        val groupedLights = fetchGroupedLightsOrEmpty(baseUrl, appKey)
        val groupedLightByAreaId = groupedLights
            .mapNotNull { grouped ->
                val ownerId = grouped.owner?.rid?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val groupedId = grouped.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ownerId to groupedId
            }
            .toMap()
        val areaNames = (rooms + zones).associate { area ->
            area.id to (area.metadata?.name?.takeIf { it.isNotBlank() } ?: OTHER_AREA)
        }
        val mappedScenes = scenes
            .asSequence()
            .filter { it.id.isNotBlank() }
            .map { scene ->
                val group = scene.group
                HueScene(
                    id = scene.id,
                    name = scene.metadata?.name?.takeIf { it.isNotBlank() } ?: UNNAMED_SCENE,
                    areaName = group?.rid?.let { areaNames[it] } ?: OTHER_AREA,
                    areaType = group?.rtype.orEmpty(),
                    targetLightIds = scene.actions
                        .mapNotNull { action -> action.target?.rid?.takeIf { it.isNotBlank() } }
                        .distinct()
                )
            }
            .sortedWith(
                compareBy<HueScene>(
                    { it.areaName.lowercase(Locale.ROOT) },
                    { it.name.lowercase(Locale.ROOT) }
                )
            )
            .toList()
        val mappedAreas = buildList {
            rooms.forEach { room ->
                addArea(room.id, room.metadata?.name, "room", groupedLightByAreaId)
            }
            zones.forEach { zone ->
                addArea(zone.id, zone.metadata?.name, "zone", groupedLightByAreaId)
            }
        }.sortedWith(
            compareBy<HueArea>(
                { it.name.lowercase(Locale.ROOT) },
                { it.type.lowercase(Locale.ROOT) }
            )
        )
        return HueSnapshot(scenes = mappedScenes, areas = mappedAreas)
    }

    private fun MutableList<HueArea>.addArea(
        areaId: String,
        rawName: String?,
        type: String,
        groupedLightByAreaId: Map<String, String>
    ) {
        if (areaId.isBlank()) return
        val groupedLightId = groupedLightByAreaId[areaId]?.takeIf { it.isNotBlank() } ?: return
        add(
            HueArea(
                id = areaId,
                name = rawName?.takeIf { it.isNotBlank() } ?: OTHER_AREA,
                groupedLightId = groupedLightId,
                type = type
            )
        )
    }

    /**
     * Hue bridge sunset time in local minutes since midnight, or null when the bridge has no
     * geolocation configured. The bridge's `sun_today.sunset_time` is "HH:MM:SS" local time.
     */
    suspend fun fetchSunsetMinutes(baseUrl: String, appKey: String): Int? {
        val body = getV2(
            url = "${baseUrl.trimEnd('/')}/clip/v2/resource/geolocation",
            appKey = appKey
        )
        val parsed = runCatching { geolocationResponseAdapter.fromJson(body) }.getOrNull()
            ?: return null
        if (parsed.errors.isNotEmpty()) return null
        return parsed.data
            .asSequence()
            .filter { it.isConfigured != false }
            .mapNotNull { parseHueClockMinutes(it.sunToday?.sunsetTime) }
            .firstOrNull()
    }

    suspend fun fetchLightOnStates(baseUrl: String, appKey: String): Map<String, Boolean> {
        val body = getV2(
            url = "${baseUrl.trimEnd('/')}/clip/v2/resource/light",
            appKey = appKey
        )
        val parsed = runCatching { lightsResponseAdapter.fromJson(body) }.getOrNull()
            ?: return emptyMap()
        if (parsed.errors.isNotEmpty()) return emptyMap()
        return parsed.data
            .mapNotNull { light ->
                val id = light.id.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                id to (light.on?.on == true)
            }
            .toMap()
    }

    suspend fun fetchGroupedLightOn(
        baseUrl: String,
        appKey: String,
        groupedLightId: String
    ): Boolean {
        val body = getV2(
            url = "${baseUrl.trimEnd('/')}/clip/v2/resource/grouped_light/$groupedLightId",
            appKey = appKey
        )
        val parsed = runCatching { groupedLightsResponseAdapter.fromJson(body) }.getOrNull()
            ?: return false
        if (parsed.errors.isNotEmpty()) return false
        val grouped = parsed.data.firstOrNull { it.id == groupedLightId }
            ?: parsed.data.singleOrNull()
            ?: return false
        return grouped.on?.on == true
    }

    suspend fun turnOffGroup(
        baseUrl: String,
        appKey: String,
        groupedLightId: String,
        durationMs: Int
    ) {
        val bodyJson = turnOffRequestAdapter.toJson(
            HueTurnOffRequestDto(
                on = HueOnStateDto(on = false),
                dynamics = HueDynamicsDto(duration = durationMs)
            )
        )
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/clip/v2/resource/grouped_light/$groupedLightId")
            .header(APP_KEY_HEADER, appKey)
            .put(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val response = executeLocalWithRetries(request)
        response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) {
                throw HueApiException(result.code, parseApiErrors(body))
            }
            val errors = parseApiErrors(body)
            if (errors.isNotEmpty()) throw HueApiException(result.code, errors)
        }
    }

    suspend fun recallScene(
        baseUrl: String,
        appKey: String,
        sceneId: String,
        durationMs: Int
    ) {
        val bodyJson = recallRequestAdapter.toJson(
            HueRecallRequestDto(recall = HueRecallDto(action = "active", duration = durationMs))
        )
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/clip/v2/resource/scene/$sceneId")
            .header(APP_KEY_HEADER, appKey)
            .put(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val response = executeLocalWithRetries(request)
        response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) {
                throw HueApiException(result.code, parseApiErrors(body))
            }
            val errors = parseApiErrors(body)
            if (errors.isNotEmpty()) throw HueApiException(result.code, errors)
        }
    }

    private suspend fun fetchScenes(baseUrl: String, appKey: String): List<HueSceneDto> {
        val body = getV2(
            url = "${baseUrl.trimEnd('/')}/clip/v2/resource/scene",
            appKey = appKey
        )
        val parsed = runCatching { scenesResponseAdapter.fromJson(body) }
            .getOrElse { throw HueApiException(null, emptyList(), it) }
            ?: throw HueApiException(null, listOf("Empty Hue scenes response"))
        if (parsed.errors.isNotEmpty()) {
            throw HueApiException(null, parsed.errors.mapNotNull { it.description })
        }
        return parsed.data
    }

    private suspend fun fetchGroupedLightsOrEmpty(
        baseUrl: String,
        appKey: String
    ): List<com.nuvio.tv.data.remote.dto.HueGroupedLightDto> {
        val body = try {
            getV2(
                url = "${baseUrl.trimEnd('/')}/clip/v2/resource/grouped_light",
                appKey = appKey
            )
        } catch (_: HueApiException) {
            return emptyList()
        }
        val parsed = runCatching { groupedLightsResponseAdapter.fromJson(body) }.getOrNull()
            ?: return emptyList()
        if (parsed.errors.isNotEmpty()) return emptyList()
        return parsed.data
    }

    private suspend fun fetchAreasOrEmpty(
        baseUrl: String,
        appKey: String,
        resource: String
    ): List<HueAreaDto> {
        val body = try {
            getV2(url = "${baseUrl.trimEnd('/')}/clip/v2/resource/$resource", appKey = appKey)
        } catch (_: HueApiException) {
            return emptyList()
        }
        val parsed = runCatching { areasResponseAdapter.fromJson(body) }.getOrNull() ?: return emptyList()
        if (parsed.errors.isNotEmpty()) return emptyList()
        return parsed.data
    }

    private suspend fun getV2(url: String, appKey: String): String {
        val request = Request.Builder()
            .url(url)
            .header(APP_KEY_HEADER, appKey)
            .get()
            .build()
        val response = executeLocalWithRetries(request)
        response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) {
                throw HueApiException(result.code, parseApiErrors(body))
            }
            return body
        }
    }

    /**
     * Busy bridges answer 429/503 while they process another request; retrying briefly avoids
     * losing a lighting transition to a single transient response.
     */
    private suspend fun executeLocalWithRetries(request: Request): Response {
        var attempt = 0
        while (true) {
            val response = localClient.newCall(request).await()
            if (response.code !in RETRYABLE_STATUS_CODES || attempt >= MAX_LOCAL_RETRIES) {
                return response
            }
            val retryDelayMs = retryDelayMs(response.header(RETRY_AFTER_HEADER), attempt)
            response.close()
            delay(retryDelayMs)
            attempt++
        }
    }

    private fun retryDelayMs(retryAfterHeader: String?, attempt: Int): Long {
        val retryAfterMs = retryAfterHeader
            ?.trim()
            ?.toLongOrNull()
            ?.let { (it * 1_000L).coerceAtLeast(0L) }
        val fallbackMs = BASE_RETRY_DELAY_MS * (attempt + 1)
        return (retryAfterMs ?: fallbackMs).coerceAtMost(MAX_RETRY_DELAY_MS)
    }

    private fun parseApiErrors(body: String): List<String> =
        runCatching {
            commandResponseAdapter.fromJson(body)
                ?.errors
                ?.mapNotNull { it.description }
                .orEmpty()
        }.getOrDefault(emptyList())

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        HueApiException(statusCode = null, errors = emptyList(), cause = e)
                    )
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }

    private companion object {
        const val DISCOVERY_URL = "https://discovery.meethue.com/"
        const val APP_KEY_HEADER = "hue-application-key"
        const val RETRY_AFTER_HEADER = "Retry-After"
        const val LINK_BUTTON_NOT_PRESSED = 101
        const val OTHER_AREA = "Other"
        const val UNNAMED_SCENE = "Unnamed scene"
        const val MAX_LOCAL_RETRIES = 2
        const val BASE_RETRY_DELAY_MS = 150L
        const val MAX_RETRY_DELAY_MS = 1_000L
        val RETRYABLE_STATUS_CODES = setOf(429, 503)
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

private val HUE_CLOCK_TIME_REGEX = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?$""")

/** Parses Hue's local "HH:MM:SS" (or "HH:MM") clock strings into minutes since midnight. */
internal fun parseHueClockMinutes(raw: String?): Int? {
    val match = HUE_CLOCK_TIME_REGEX.matchEntire(raw?.trim().orEmpty()) ?: return null
    val hour = match.groupValues[1].toIntOrNull() ?: return null
    val minute = match.groupValues[2].toIntOrNull() ?: return null
    val second = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
    if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
    return hour * 60 + minute
}
