package com.nuvio.tv.data.simkl

import android.util.Log
import com.nuvio.tv.core.tracking.TRACKING_SCROBBLE_DIAGNOSTIC_TAG
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.random.Random

enum class SimklHttpMethod {
    GET,
    POST,
    DELETE
}

enum class SimklRetryPolicy {
    TRANSIENT_FAILURES,
    SYNC_WRITE,
    NEVER
}

data class SimklApiRequest(
    val method: SimklHttpMethod,
    val path: String,
    val query: Map<String, String> = emptyMap(),
    val body: String = "",
    val requiresAuthentication: Boolean = true,
    val retryPolicy: SimklRetryPolicy = SimklRetryPolicy.TRANSIENT_FAILURES,
    val scrobbleStopConflictIsSuccess: Boolean = false,
    val authVersionOverride: SimklAuthVersion? = null
)

data class SimklRawHttpResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap()
)

data class SimklApiResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String>,
    val isSoftSuccess: Boolean = false
)

class SimklApiException(
    val status: Int?,
    val errorCode: String?,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

fun interface SimklHttpEngine {
    suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String
    ): SimklRawHttpResponse
}

class SimklApiClient(
    private val engine: SimklHttpEngine,
    private val configuration: SimklApiConfiguration,
    private val authorization: () -> SimklAuthorization?,
    private val onUnauthorized: (SimklAuthorization) -> Unit,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val retryJitterMs: () -> Long = { Random.nextLong(RETRY_JITTER_BOUND_MS + 1L) },
    private val onTokensRefreshed: (SimklAuthorization, SimklRefreshedTokens) -> Boolean = { _, _ -> false }
) {
    private val requestMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private var nextGetAtEpochMs = 0L
    private var nextPostAtEpochMs = 0L
    private var refreshBackoff: SimklRefreshBackoff? = null

    suspend fun execute(
        request: SimklApiRequest,
        expectedAuthScope: SimklAuthScope? = null
    ): SimklApiResponse {
        val queuedAtEpochMs = nowEpochMs()
        if (request.path.startsWith("/scrobble/")) {
            Log.d(
                TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
                "simkl client queued path=${request.path}"
            )
        }
        return requestMutex.withLock {
            if (request.path.startsWith("/scrobble/")) {
                Log.d(
                    TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
                    "simkl client acquired path=${request.path} waitMs=" +
                        (nowEpochMs() - queuedAtEpochMs).coerceAtLeast(0L)
                )
            }
            var activeAuthorization = if (request.requiresAuthentication) {
                authorization()?.takeIf { it.accessToken.isNotBlank() }
                    ?.also { current ->
                        if (expectedAuthScope != null && current.scope != expectedAuthScope) {
                            throw SimklApiException(
                                409,
                                "auth_scope_changed",
                                "Simkl authentication profile changed"
                            )
                        }
                    }
                    ?: throw SimklApiException(401, "authentication_required", "Simkl authentication is required")
            } else {
                null
            }
            val resolvedClientId = resolveClientId(request, activeAuthorization)
            var refreshedThisRequest = false
            if (activeAuthorization != null && shouldRefreshProactively(activeAuthorization, nowEpochMs())) {
                val now = nowEpochMs()
                val activeBackoff = activeRefreshBackoff(activeAuthorization.accessToken, now)
                if (activeBackoff != null) {
                    if (isAccessTokenExpired(activeAuthorization, now)) {
                        throw activeBackoff.lastError
                    }
                } else {
                    when (val outcome = performV2TokenRefresh(activeAuthorization, resolvedClientId)) {
                        is SimklTokenRefreshOutcome.Refreshed -> {
                            refreshBackoff = null
                            activeAuthorization = outcome.authorization
                            refreshedThisRequest = true
                        }
                        SimklTokenRefreshOutcome.ScopeChanged -> {
                            refreshBackoff = null
                            throw SimklApiException(
                                409,
                                "auth_scope_changed",
                                "Simkl authentication profile changed"
                            )
                        }
                        is SimklTokenRefreshOutcome.Revoked -> {
                            refreshBackoff = null
                            onUnauthorized(activeAuthorization)
                            throw outcome.exception
                        }
                        is SimklTokenRefreshOutcome.TransientFailure -> {
                            recordRefreshBackoff(activeAuthorization.accessToken, outcome.exception)
                            if (isAccessTokenExpired(activeAuthorization, nowEpochMs())) {
                                throw outcome.exception
                            }
                        }
                    }
                }
            }

            val maxAttempts = if (request.retryPolicy == SimklRetryPolicy.NEVER) 1 else MAX_ATTEMPTS
            var attempt = 0
            var syncWriteLockRetried = false
            while (true) {
                val token = activeAuthorization?.accessToken
                val response = try {
                    executeRateLimited(request.method) {
                        engine.execute(
                            method = request.method.name,
                            url = buildSimklApiUrl(
                                configuration = configuration,
                                path = request.path,
                                query = request.query,
                                clientIdOverride = resolvedClientId
                            ),
                            headers = simklRequestHeaders(
                                configuration = configuration,
                                accessToken = token,
                                contentTypeJson = request.method != SimklHttpMethod.GET
                            ),
                            body = request.body
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    if (attempt >= maxAttempts - 1) {
                        throw SimklApiException(null, "transport_failure", "Simkl request failed", error)
                    }
                    sleep(retryDelayMs(attempt, null, retryJitterMs()))
                    attempt += 1
                    continue
                }

                logSyncResponse(request, response, attempt + 1)
                if (request.path.startsWith("/scrobble/")) {
                    Log.d(
                        TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
                        "simkl client response path=${request.path} status=${response.status} attempt=${attempt + 1}"
                    )
                }
                if (
                    request.retryPolicy == SimklRetryPolicy.SYNC_WRITE &&
                    response.status == 400 &&
                    !syncWriteLockRetried &&
                    response.errorCode(json) == "rate_limit" &&
                    attempt < maxAttempts - 1
                ) {
                    syncWriteLockRetried = true
                    sleep(SYNC_WRITE_LOCK_RETRY_DELAY_MS)
                    attempt += 1
                    continue
                }

                when (classifySimklResponse(response.status, request.scrobbleStopConflictIsSuccess)) {
                    SimklResponseAction.SUCCESS -> return@withLock response.toApiResponse()
                    SimklResponseAction.SOFT_SUCCESS -> return@withLock response.toApiResponse(true)
                    SimklResponseAction.REAUTHENTICATE -> {
                        val errorCode = response.errorCode(json)
                        val currentAuth = activeAuthorization
                        val isV2UserTokenRequired = currentAuth?.authVersion == SimklAuthVersion.V2 &&
                            errorCode == USER_TOKEN_REQUIRED_ERROR
                        if (
                            !refreshedThisRequest &&
                            currentAuth != null &&
                            canRefreshV2(currentAuth) &&
                            !isV2UserTokenRequired
                        ) {
                            refreshedThisRequest = true
                            val activeBackoff = activeRefreshBackoff(currentAuth.accessToken, nowEpochMs())
                            if (activeBackoff != null) {
                                throw activeBackoff.lastError
                            }
                            when (val outcome = performV2TokenRefresh(currentAuth, resolvedClientId)) {
                                is SimklTokenRefreshOutcome.Refreshed -> {
                                    refreshBackoff = null
                                    activeAuthorization = outcome.authorization
                                    continue
                                }
                                SimklTokenRefreshOutcome.ScopeChanged -> {
                                    refreshBackoff = null
                                    throw SimklApiException(
                                        409,
                                        "auth_scope_changed",
                                        "Simkl authentication profile changed"
                                    )
                                }
                                is SimklTokenRefreshOutcome.Revoked -> {
                                    refreshBackoff = null
                                    onUnauthorized(currentAuth)
                                    throw outcome.exception
                                }
                                is SimklTokenRefreshOutcome.TransientFailure -> {
                                    recordRefreshBackoff(currentAuth.accessToken, outcome.exception)
                                    throw outcome.exception
                                }
                            }
                        }
                        if (!isV2UserTokenRequired) {
                            currentAuth?.let(onUnauthorized)
                        }
                        throw response.toApiException(json)
                    }
                    SimklResponseAction.FAIL -> throw response.toApiException(json)
                    SimklResponseAction.RETRY -> {
                        // A 429 that names the daily allowance is not a burst that clears in a second:
                        // retrying spends the attempts and hides the reset the user should see.
                        if (attempt >= maxAttempts - 1 || response.isDailyQuotaExceeded(json)) {
                            throw response.toApiException(json)
                        }
                        sleep(
                            retryDelayMs(
                                attempt,
                                response.headers.headerValue("retry-after"),
                                retryJitterMs()
                            )
                        )
                        attempt += 1
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Simkl request loop completed without a response")
        }
    }

    private fun resolveClientId(
        request: SimklApiRequest,
        authorization: SimklAuthorization?
    ): String {
        val explicitVersion = request.authVersionOverride ?: authorization?.authVersion
        if (explicitVersion != null) {
            val clientId = configuration.clientIdFor(explicitVersion).trim()
            if (clientId.isBlank()) {
                throw SimklApiException(
                    401,
                    "missing_client_id",
                    "Simkl ${explicitVersion.name} client ID is not configured"
                )
            }
            return clientId
        }
        return configuration.publicClientId().trim()
    }

    private fun canRefreshV2(authorization: SimklAuthorization): Boolean =
        authorization.authVersion == SimklAuthVersion.V2 &&
            !authorization.refreshToken.isNullOrBlank()

    private fun shouldRefreshProactively(authorization: SimklAuthorization, nowEpochMs: Long): Boolean {
        if (!canRefreshV2(authorization)) return false
        val expiresAt = authorization.accessTokenExpiresAtEpochMs ?: return false
        val leadMs = proactiveRefreshLeadMs(authorization.accessTokenLifetimeMs)
        return nowEpochMs >= expiresAt - leadMs
    }

    private fun proactiveRefreshLeadMs(accessTokenLifetimeMs: Long?): Long {
        val lifetime = accessTokenLifetimeMs?.takeIf { it > 0L } ?: return PROACTIVE_REFRESH_LEAD_MS
        return minOf(PROACTIVE_REFRESH_LEAD_MS, lifetime / 2L)
    }

    private fun isAccessTokenExpired(authorization: SimklAuthorization, nowEpochMs: Long): Boolean {
        val expiresAt = authorization.accessTokenExpiresAtEpochMs ?: return false
        return nowEpochMs >= expiresAt
    }

    private fun activeRefreshBackoff(accessToken: String, nowEpochMs: Long): SimklRefreshBackoff? =
        refreshBackoff?.takeIf { state ->
            state.accessToken == accessToken && nowEpochMs < state.nextAttemptAtEpochMs
        }

    private fun recordRefreshBackoff(accessToken: String, exception: SimklApiException) {
        val previous = refreshBackoff
        val failures = if (previous != null && previous.accessToken == accessToken) {
            previous.consecutiveFailures + 1
        } else {
            1
        }
        val delayMs = (REFRESH_BACKOFF_INITIAL_MS shl (failures - 1).coerceAtMost(4))
            .coerceAtMost(REFRESH_BACKOFF_MAX_MS)
        refreshBackoff = SimklRefreshBackoff(
            accessToken = accessToken,
            nextAttemptAtEpochMs = nowEpochMs() + delayMs,
            consecutiveFailures = failures,
            lastError = exception
        )
    }

    private suspend fun performV2TokenRefresh(
        current: SimklAuthorization,
        v2ClientId: String
    ): SimklTokenRefreshOutcome {
        val refreshToken = current.refreshToken?.trim()?.takeIf(String::isNotBlank)
            ?: return SimklTokenRefreshOutcome.Revoked(
                SimklApiException(401, "missing_refresh_token", "Simkl refresh token is missing")
            )
        val body = json.encodeToString(
            SimklOAuth2RefreshTokenRequest(
                grantType = REFRESH_TOKEN_GRANT_TYPE,
                clientId = v2ClientId,
                refreshToken = refreshToken
            )
        )
        val response = try {
            executeRateLimited(SimklHttpMethod.POST) {
                engine.execute(
                    method = SimklHttpMethod.POST.name,
                    url = buildSimklApiUrl(
                        configuration = configuration,
                        path = "/oauth2/token",
                        clientIdOverride = v2ClientId
                    ),
                    headers = simklRequestHeaders(
                        configuration = configuration,
                        accessToken = null,
                        contentTypeJson = true
                    ),
                    body = body
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return SimklTokenRefreshOutcome.TransientFailure(
                SimklApiException(null, "transport_failure", "Simkl token refresh failed", error)
            )
        }

        if (response.status in 200..299) {
            val payload = runCatching { json.decodeFromString<SimklOAuth2TokenResponse>(response.body) }
                .getOrNull()
                ?: return SimklTokenRefreshOutcome.TransientFailure(
                    SimklApiException(response.status, "invalid_token_response", "Invalid Simkl token refresh response")
                )
            val newAccessToken = payload.accessToken?.trim()?.takeIf(String::isNotBlank)
            val validTokenType = payload.tokenType == null || payload.tokenType.equals("bearer", ignoreCase = true)
            val expiresIn = payload.expiresIn?.takeIf { it > 0L }
            val returnedRefreshToken = payload.refreshToken?.trim()?.takeIf(String::isNotBlank) ?: refreshToken
            if (newAccessToken == null || !validTokenType || expiresIn == null) {
                return SimklTokenRefreshOutcome.TransientFailure(
                    SimklApiException(response.status, "invalid_token_response", "Incomplete Simkl token refresh response")
                )
            }
            if (payload.scope != null && !simklScopeIncludesWrite(payload.scope)) {
                return SimklTokenRefreshOutcome.Revoked(
                    SimklApiException(403, "insufficient_scope", "Simkl token does not include write scope")
                )
            }
            val now = nowEpochMs()
            val lifetimeMs = expiresIn * 1_000L
            val refreshedTokens = SimklRefreshedTokens(
                accessToken = newAccessToken,
                refreshToken = returnedRefreshToken,
                accessTokenExpiresAtEpochMs = now + lifetimeMs,
                refreshTokenExpiresAtEpochMs = now + SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS,
                accessTokenLifetimeMs = lifetimeMs,
                grantedScope = payload.scope?.trim()?.takeIf(String::isNotBlank)
            )
            if (!onTokensRefreshed(current, refreshedTokens)) {
                return SimklTokenRefreshOutcome.ScopeChanged
            }
            return SimklTokenRefreshOutcome.Refreshed(
                current.copy(
                    accessToken = refreshedTokens.accessToken,
                    refreshToken = refreshedTokens.refreshToken,
                    accessTokenExpiresAtEpochMs = refreshedTokens.accessTokenExpiresAtEpochMs,
                    accessTokenLifetimeMs = refreshedTokens.accessTokenLifetimeMs,
                    refreshTokenExpiresAtEpochMs = refreshedTokens.refreshTokenExpiresAtEpochMs,
                    authVersion = detectSimklAuthVersion(refreshedTokens.accessToken)
                )
            )
        }

        val exception = response.toApiException(json)
        if (response.status == 400 && exception.errorCode in PermanentRefreshGrantErrorCodes) {
            return SimklTokenRefreshOutcome.Revoked(exception)
        }
        return SimklTokenRefreshOutcome.TransientFailure(exception)
    }

    private suspend fun <T> executeRateLimited(
        method: SimklHttpMethod,
        block: suspend () -> T
    ): T {
        awaitRateLimit(method)
        return try {
            block()
        } finally {
            recordRateLimitCompletion(method)
        }
    }

    private suspend fun awaitRateLimit(method: SimklHttpMethod) {
        val now = nowEpochMs()
        val scheduledAt = when (method) {
            SimklHttpMethod.GET -> nextGetAtEpochMs
            SimklHttpMethod.POST, SimklHttpMethod.DELETE -> nextPostAtEpochMs
        }
        if (scheduledAt > now) sleep(scheduledAt - now)
    }

    private fun recordRateLimitCompletion(method: SimklHttpMethod) {
        val completedAt = nowEpochMs()
        when (method) {
            SimklHttpMethod.GET -> {
                nextGetAtEpochMs = max(nextGetAtEpochMs, completedAt + GET_INTERVAL_MS)
            }
            SimklHttpMethod.POST, SimklHttpMethod.DELETE -> {
                nextPostAtEpochMs = max(nextPostAtEpochMs, completedAt + POST_INTERVAL_MS)
            }
        }
    }

    private fun logSyncResponse(request: SimklApiRequest, response: SimklRawHttpResponse, attempt: Int) {
        if (request.path.startsWith("/sync/")) {
            Log.d("SimklSync", simklSyncResponseLogMessage(request, response, attempt))
        }
    }

    private data class SimklRefreshBackoff(
        val accessToken: String,
        val nextAttemptAtEpochMs: Long,
        val consecutiveFailures: Int,
        val lastError: SimklApiException
    )

    private sealed interface SimklTokenRefreshOutcome {
        data class Refreshed(val authorization: SimklAuthorization) : SimklTokenRefreshOutcome
        data object ScopeChanged : SimklTokenRefreshOutcome
        data class Revoked(val exception: SimklApiException) : SimklTokenRefreshOutcome
        data class TransientFailure(val exception: SimklApiException) : SimklTokenRefreshOutcome
    }

    private companion object {
        const val GET_INTERVAL_MS = 100L
        const val POST_INTERVAL_MS = 1_000L
        const val MAX_ATTEMPTS = 5
        const val SYNC_WRITE_LOCK_RETRY_DELAY_MS = 3_000L
        const val RETRY_JITTER_BOUND_MS = 1_000L
        const val PROACTIVE_REFRESH_LEAD_MS = 24L * 60L * 60L * 1_000L
        const val REFRESH_BACKOFF_INITIAL_MS = 60_000L
        const val REFRESH_BACKOFF_MAX_MS = 15L * 60L * 1_000L
        const val REFRESH_TOKEN_GRANT_TYPE = "refresh_token"
        const val USER_TOKEN_REQUIRED_ERROR = "user_token_required"
        val PermanentRefreshGrantErrorCodes = setOf("invalid_grant", "invalid_scope")
    }
}

enum class SimklResponseAction {
    SUCCESS,
    SOFT_SUCCESS,
    REAUTHENTICATE,
    RETRY,
    FAIL
}

fun classifySimklResponse(
    status: Int,
    scrobbleStopConflictIsSuccess: Boolean = false
): SimklResponseAction = when {
    status in 200..299 -> SimklResponseAction.SUCCESS
    status == 409 && scrobbleStopConflictIsSuccess -> SimklResponseAction.SOFT_SUCCESS
    status == 401 -> SimklResponseAction.REAUTHENTICATE
    status == 429 || status == 500 || status == 502 || status == 503 -> SimklResponseAction.RETRY
    else -> SimklResponseAction.FAIL
}

fun retryDelayMs(attempt: Int, retryAfterHeader: String?, jitterMs: Long): Long {
    require(attempt in 0..4)
    val exponentialDelayMs = 1_000L shl attempt
    val retryAfterMs = retryAfterHeader
        ?.substringBefore(',')
        ?.trim()
        ?.toLongOrNull()
        ?.coerceAtLeast(0L)
        ?.times(1_000L)
        ?: 0L
    return (max(exponentialDelayMs, retryAfterMs) + jitterMs.coerceIn(0L, 1_000L)).coerceAtMost(60_000L)
}

fun simklSyncResponseLogMessage(
    request: SimklApiRequest,
    response: SimklRawHttpResponse,
    attempt: Int
): String {
    val queryKeys = request.query.keys.sorted().joinToString(prefix = "[", postfix = "]")
    val contentType = response.headers.headerValue("content-type") ?: "<missing>"
    return "Simkl HTTP response: method=${request.method} path=${request.path} " +
        "queryKeys=$queryKeys status=${response.status} attempt=$attempt " +
        "contentType=$contentType bodyChars=${response.body.length}"
}

private fun SimklRawHttpResponse.toApiResponse(isSoftSuccess: Boolean = false): SimklApiResponse =
    SimklApiResponse(status, body, headers, isSoftSuccess)

private fun SimklRawHttpResponse.toApiException(json: Json): SimklApiException {
    val envelope = errorEnvelope(json)
    return SimklApiException(
        status = status,
        errorCode = envelope?.error,
        message = envelope?.message?.takeIf(String::isNotBlank)
            ?: envelope?.errorDescription?.takeIf(String::isNotBlank)
            ?: envelope?.error?.takeIf(String::isNotBlank)
            ?: "Simkl request failed with HTTP $status"
    )
}

private fun SimklRawHttpResponse.errorCode(json: Json): String? = errorEnvelope(json)?.error

/** The two 429 bodies that mean the daily quota is spent rather than a burst that clears at once. */
private fun SimklRawHttpResponse.isDailyQuotaExceeded(json: Json): Boolean =
    status == 429 && errorCode(json) in DailyQuotaExceededErrorCodes

private val DailyQuotaExceededErrorCodes = setOf("user_limit_exceeded", "app_limit_exceeded")

private fun SimklRawHttpResponse.errorEnvelope(json: Json): SimklErrorEnvelope? = body
    .takeIf(String::isNotBlank)
    ?.let { runCatching { json.decodeFromString<SimklErrorEnvelope>(it) }.getOrNull() }

private fun Map<String, String>.headerValue(name: String): String? =
    entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value

@Serializable
private data class SimklErrorEnvelope(
    val error: String? = null,
    val code: Int? = null,
    val message: String? = null,
    @SerialName("error_description") val errorDescription: String? = null
)
