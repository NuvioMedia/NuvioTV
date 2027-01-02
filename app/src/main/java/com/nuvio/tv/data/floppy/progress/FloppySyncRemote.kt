package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.data.floppy.FloppyApiClient
import com.nuvio.tv.data.floppy.FloppyApiException
import com.nuvio.tv.data.floppy.FloppyCredentials
import com.nuvio.tv.data.floppy.FloppyHttpMethod
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** One row of a Floppy watched or progress snapshot/feed. Fields a resource does not carry stay null. */
@Serializable
internal data class FloppySyncRow(
    @SerialName("item_id") val itemId: Long? = null,
    val sequence: Long? = null,
    val revision: Long? = null,
    val kind: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode_number") val episodeNumber: Int? = null,
    @SerialName("position_seconds") val positionSeconds: Long? = null,
    @SerialName("duration_seconds") val durationSeconds: Long? = null,
    val watched: Boolean? = null,
    val completed: Boolean? = null,
    @SerialName("watched_at") val watchedAt: String? = null,
    val ids: Map<String, String> = emptyMap()
)

@Serializable
internal data class FloppyPage(
    val results: List<FloppySyncRow> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
    val after: String? = null,
    @SerialName("next_cursor") val nextCursor: Long? = null
)

@Serializable
internal data class FloppyBootstrap(
    val contract: Int = 0,
    val context: String,
    val generation: String? = null,
    val cursors: Map<String, Long> = emptyMap(),
    val feeds: Map<String, String> = emptyMap(),
    val snapshots: Map<String, String> = emptyMap()
)

/** A Floppy sync answer that is not a page: [code] is the server's machine-readable `code`, if any. */
internal class FloppySyncException(val status: Int, val code: String?) :
    IOException("Floppy sync responded with HTTP $status${code?.let { " ($it)" }.orEmpty()}") {
    /** The saved context or cursor can no longer be used; bootstrap again. */
    val requiresBootstrap: Boolean
        get() = code in REBOOTSTRAP_CODES
    val isInitializing: Boolean
        get() = code == "sync_initializing"

    companion object {
        private val REBOOTSTRAP_CODES = setOf(
            "cursor_expired", "sync_reset_required", "cursor_invalid", "sync_not_initialized",
            "invalid_context", "invalid_page"
        )
    }
}

internal interface FloppySyncRemote {
    suspend fun bootstrap(credentials: FloppyCredentials): FloppyBootstrap
    suspend fun page(credentials: FloppyCredentials, url: String, cursor: Long? = null, after: String? = null): FloppyPage
    suspend fun clearProgress(credentials: FloppyCredentials, body: JsonObject)
}

/**
 * `POST /api/v1/sync/bootstrap/`, snapshot and feed reads, and `DELETE /api/v1/playback/progress/`,
 * sent through [FloppyApiClient] so the signed-in profile's token is refreshed and a revoked
 * credential is handled in one place. The [FloppyCredentials] argument only names the server
 * the paths resolve against; the token always comes from the client.
 */
internal class HttpFloppySyncRemote(
    private val api: FloppyApiClient
) : FloppySyncRemote {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    override suspend fun bootstrap(credentials: FloppyCredentials): FloppyBootstrap =
        json.decodeFromString(
            FloppyBootstrap.serializer(),
            execute(FloppyHttpMethod.POST, resolveFloppyUrl(credentials.serverUrl, "/api/v1/sync/bootstrap/"), credentials)
        )

    override suspend fun page(credentials: FloppyCredentials, url: String, cursor: Long?, after: String?): FloppyPage {
        val resolved = resolveFloppyUrl(credentials.serverUrl, url).newBuilder().apply {
            if (cursor != null) setQueryParameter("cursor", cursor.toString())
            if (after != null) setQueryParameter("after", after)
            if (url.contains("/sync/") && !url.contains("limit=")) setQueryParameter("limit", PAGE_LIMIT.toString())
        }.build()
        return json.decodeFromString(FloppyPage.serializer(), execute(FloppyHttpMethod.GET, resolved, credentials))
    }

    override suspend fun clearProgress(credentials: FloppyCredentials, body: JsonObject) {
        execute(
            FloppyHttpMethod.DELETE,
            resolveFloppyUrl(credentials.serverUrl, "/api/v1/playback/progress/"),
            credentials,
            body.toString()
        )
    }

    private suspend fun execute(method: FloppyHttpMethod, url: HttpUrl, credentials: FloppyCredentials, body: String? = null): String {
        // The client adds a reverse-proxy prefix itself, so send the path without the one in the saved address.
        val prefix = credentials.serverUrl.toHttpUrl().encodedPath.trimEnd('/')
        val full = url.encodedPath + (url.encodedQuery?.let { "?$it" }.orEmpty())
        val path = if (prefix.isNotEmpty() && full.startsWith("$prefix/")) full.removePrefix(prefix) else full
        try {
            return api.send(method = method, path = path, json = body).body
        } catch (error: FloppyApiException) {
            // Not an auth failure: pass the status and the server's machine-readable code on.
            throw FloppySyncException(error.status, error.code)
        }
    }

    private companion object {
        const val PAGE_LIMIT = 500
    }
}

/**
 * Turns a path the server returned into a URL on the connected server. Feed and snapshot URLs are
 * relative to the Floppy origin, and a reverse-proxy prefix in the address the user typed is kept.
 * An absolute URL for any other host is refused so the bearer token is never sent elsewhere.
 */
internal fun resolveFloppyUrl(baseUrl: String, path: String): HttpUrl {
    val base = baseUrl.toHttpUrl()
    if ("://" in path) {
        val absolute = path.toHttpUrl()
        require(absolute.scheme == base.scheme && absolute.host == base.host && absolute.port == base.port) {
            "Floppy returned a URL for another host"
        }
        return absolute
    }
    require(path.startsWith("/") && !path.startsWith("//")) { "Floppy returned an unusable URL" }
    val prefix = base.encodedPath.trimEnd('/')
    val full = if (prefix.isNotEmpty() && !path.startsWith("$prefix/")) prefix + path else path
    return base.newBuilder().encodedPath("/").query(null).build().resolve(full)
        ?: throw IllegalArgumentException("Floppy returned an unusable URL")
}

internal fun floppyClearProgressBody(contentId: String, season: Int?, episode: Int?): JsonObject? {
    val ids = buildJsonObject {
        when {
            contentId.matches(IMDB) -> put("imdb", contentId)
            contentId.startsWith("tmdb:") -> contentId.removePrefix("tmdb:").toLongOrNull()?.takeIf { it > 0 }
                ?.let { put("tmdb", it.toString()) }
        }
    }
    if (ids.isEmpty()) return null
    return buildJsonObject {
        put("media_type", if (season != null && episode != null) "episode" else "movie")
        put("ids", ids)
        if (season != null && episode != null) {
            put("season_number", season)
            put("episode_number", episode)
        }
    }
}

private val IMDB = Regex("tt[0-9]+")
