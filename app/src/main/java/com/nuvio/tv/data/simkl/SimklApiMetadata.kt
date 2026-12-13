package com.nuvio.tv.data.simkl

import com.nuvio.tv.BuildConfig
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl

@Serializable
enum class SimklAuthVersion {
    V1,
    V2
}

const val SIMKL_V2_ACCESS_TOKEN_PREFIX = "simkl_at_"
const val SIMKL_V2_REFRESH_TOKEN_PREFIX = "simkl_rt_"
const val SIMKL_V2_REQUIRED_SCOPE = "media:read media:write"
const val SIMKL_V2_WRITE_SCOPE = "media:write"
const val SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS = 180L * 24L * 60L * 60L * 1_000L

fun detectSimklAuthVersion(accessToken: String?): SimklAuthVersion =
    if (accessToken?.trim()?.startsWith(SIMKL_V2_ACCESS_TOKEN_PREFIX) == true) {
        SimklAuthVersion.V2
    } else {
        SimklAuthVersion.V1
    }

fun simklScopeIncludesWrite(scope: String?): Boolean = scope
    ?.trim()
    ?.split(Regex("\\s+"))
    ?.any { token -> token == SIMKL_V2_WRITE_SCOPE }
    ?: false

data class SimklApiConfiguration(
    val clientId: String,
    val appName: String,
    val appVersion: String,
    val baseUrl: String = "https://api.simkl.com",
    val v2ClientId: String = ""
) {
    val hasV1Credentials: Boolean
        get() = clientId.isNotBlank()

    val hasV2Credentials: Boolean
        get() = v2ClientId.isNotBlank()

    val hasAnyCredentials: Boolean
        get() = hasV2Credentials || hasV1Credentials

    fun preferredAuthVersionForNewSignIn(): SimklAuthVersion? = when {
        hasV2Credentials -> SimklAuthVersion.V2
        hasV1Credentials -> SimklAuthVersion.V1
        else -> null
    }

    fun clientIdFor(authVersion: SimklAuthVersion): String = when (authVersion) {
        SimklAuthVersion.V1 -> clientId
        SimklAuthVersion.V2 -> v2ClientId
    }

    fun publicClientId(): String = v2ClientId.ifBlank { clientId }
}

fun simklUserAgent(configuration: SimklApiConfiguration): String =
    "$SIMKL_USER_AGENT_APP_NAME/${configuration.appVersion}"

fun buildSimklApiUrl(
    configuration: SimklApiConfiguration,
    path: String,
    query: Map<String, String> = emptyMap(),
    clientIdOverride: String? = null
): String {
    val resolvedClientId = (clientIdOverride ?: configuration.publicClientId()).trim()
    val normalizedPath = path.trim().let { value -> if (value.startsWith('/')) value else "/$value" }
    val builder = configuration.baseUrl.toHttpUrl().newBuilder().encodedPath(normalizedPath)
    query.filterKeys { it !in SIMKL_REQUIRED_QUERY_KEYS }.forEach { (key, value) ->
        builder.addQueryParameter(key, value)
    }
    builder.addQueryParameter("client_id", resolvedClientId)
    builder.addQueryParameter("app-name", configuration.appName)
    builder.addQueryParameter("app-version", configuration.appVersion)
    return builder.build().toString()
}

fun simklRequestHeaders(
    configuration: SimklApiConfiguration,
    accessToken: String? = null,
    contentTypeJson: Boolean = false
): Map<String, String> = buildMap {
    put("User-Agent", simklUserAgent(configuration))
    put("Accept", "application/json")
    accessToken?.trim()?.takeIf(String::isNotBlank)?.let { token ->
        put("Authorization", "Bearer $token")
    }
    if (contentTypeJson) put("Content-Type", "application/json")
}

fun defaultSimklApiConfiguration(): SimklApiConfiguration = SimklApiConfiguration(
    clientId = BuildConfig.SIMKL_CLIENT_ID,
    appName = BuildConfig.SIMKL_APP_NAME.ifBlank { "nuvio" },
    appVersion = BuildConfig.VERSION_NAME.ifBlank { "dev" },
    v2ClientId = BuildConfig.SIMKL_V2_CLIENT_ID
)

private val SIMKL_REQUIRED_QUERY_KEYS = setOf("client_id", "app-name", "app-version")
private const val SIMKL_USER_AGENT_APP_NAME = "NuvioTV"
