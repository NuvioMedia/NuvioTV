package com.nuvio.tv.data.simkl

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SimklAuthRepository(
    private val apiClient: SimklApiClient,
    private val configuration: SimklApiConfiguration,
    private val storage: SimklAuthStorage,
    private val nowEpochMs: () -> Long = System::currentTimeMillis
) {
    @Inject
    constructor(
        apiClient: SimklApiClient,
        configuration: SimklApiConfiguration,
        storage: SimklAuthStorage
    ) : this(apiClient, configuration, storage, System::currentTimeMillis)

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    val state: StateFlow<SimklAuthState> = storage.state

    fun hasRequiredCredentials(): Boolean = configuration.hasAnyCredentials

    fun hasV2Credentials(): Boolean = configuration.hasV2Credentials

    suspend fun startPinAuth(forceV2: Boolean = false): SimklPinSession = mutex.withLock {
        val authScope = storage.currentScope()
        val targetVersion = if (forceV2) {
            SimklAuthVersion.V2.takeIf { configuration.hasV2Credentials }
        } else {
            configuration.preferredAuthVersionForNewSignIn()
        } ?: throw SimklAuthException(SimklAuthError.MISSING_CLIENT_ID)

        val session = when (targetVersion) {
            SimklAuthVersion.V2 -> startV2DeviceAuth()
            SimklAuthVersion.V1 -> startV1PinAuth()
        }
        if (!storage.savePinSession(session, authScope)) {
            throw SimklAuthException(SimklAuthError.PIN_INVALIDATED)
        }
        session
    }

    suspend fun pollPin(): SimklPinPollResult = mutex.withLock {
        val authScope = storage.currentScope()
        val session = storage.state.value.pinSession ?: return@withLock SimklPinPollResult.Invalidated
        if (nowEpochMs() >= session.expiresAtEpochMs) {
            storage.clearPinSession(SimklAuthError.PIN_EXPIRED, authScope)
            return@withLock SimklPinPollResult.Expired
        }
        when (session.authVersion) {
            SimklAuthVersion.V2 -> pollV2DeviceAuth(session, authScope)
            SimklAuthVersion.V1 -> pollV1PinAuth(session, authScope)
        }
    }

    private suspend fun startV2DeviceAuth(): SimklPinSession {
        val body = json.encodeToString(
            SimklOAuth2DeviceRequest(
                clientId = configuration.v2ClientId.trim(),
                scope = SIMKL_V2_REQUIRED_SCOPE
            )
        )
        val response = executeAuthRequest(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/oauth2/device",
                body = body,
                requiresAuthentication = false,
                authVersionOverride = SimklAuthVersion.V2
            )
        )
        val payload = decodeOAuth2DeviceResponse(response.body)
        val deviceCode = payload.deviceCode?.trim()?.takeIf(String::isNotBlank)
        val userCode = payload.userCode?.trim()?.takeIf(String::isNotBlank)
        val verificationUri = payload.verificationUri?.trim()?.takeIf(String::isNotBlank)
        val verificationUriComplete = payload.verificationUriComplete?.trim()?.takeIf(String::isNotBlank)
        val expiresIn = payload.expiresIn?.takeIf { it > 0L }
        val interval = (payload.interval ?: DEFAULT_POLL_INTERVAL_SECONDS).coerceAtLeast(1)
        if (deviceCode == null || userCode == null || verificationUri == null || expiresIn == null) {
            throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE)
        }
        return SimklPinSession(
            userCode = userCode,
            verificationUri = verificationUri,
            expiresAtEpochMs = nowEpochMs() + expiresIn * 1_000L,
            intervalSeconds = interval,
            deviceCode = deviceCode,
            verificationUriComplete = verificationUriComplete,
            authVersion = SimklAuthVersion.V2
        )
    }

    private suspend fun startV1PinAuth(): SimklPinSession {
        val response = executeAuthRequest(
            SimklApiRequest(
                method = SimklHttpMethod.GET,
                path = "/oauth/pin",
                requiresAuthentication = false,
                authVersionOverride = SimklAuthVersion.V1
            )
        )
        val payload = decodePinResponse(response.body)
        val userCode = payload.userCode?.trim()?.takeIf(String::isNotBlank)
        val verificationUri = (payload.verificationUri ?: payload.verificationUrl)
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val expiresIn = payload.expiresIn?.takeIf { it > 0L }
        val interval = payload.interval?.coerceAtLeast(1)
        if (payload.result != "OK" || userCode == null || verificationUri == null || expiresIn == null || interval == null) {
            throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE)
        }
        return SimklPinSession(
            userCode = userCode,
            verificationUri = verificationUri,
            expiresAtEpochMs = nowEpochMs() + expiresIn * 1_000L,
            intervalSeconds = interval,
            authVersion = SimklAuthVersion.V1
        )
    }

    private suspend fun pollV2DeviceAuth(
        session: SimklPinSession,
        authScope: SimklAuthScope
    ): SimklPinPollResult {
        val deviceCode = session.deviceCode?.trim()?.takeIf(String::isNotBlank)
        if (deviceCode == null) {
            storage.clearPinSession(SimklAuthError.PIN_INVALIDATED, authScope)
            return SimklPinPollResult.Invalidated
        }
        if (!configuration.hasV2Credentials) {
            throw SimklAuthException(SimklAuthError.MISSING_CLIENT_ID)
        }
        val body = json.encodeToString(
            SimklOAuth2DeviceTokenRequest(
                grantType = DEVICE_CODE_GRANT_TYPE,
                clientId = configuration.v2ClientId.trim(),
                deviceCode = deviceCode
            )
        )
        val response = try {
            apiClient.execute(
                SimklApiRequest(
                    method = SimklHttpMethod.POST,
                    path = "/oauth2/token",
                    body = body,
                    requiresAuthentication = false,
                    retryPolicy = SimklRetryPolicy.NEVER,
                    authVersionOverride = SimklAuthVersion.V2
                )
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: SimklApiException) {
            return handleV2DevicePollError(error, session, authScope)
        } catch (error: Throwable) {
            throw SimklAuthException(SimklAuthError.NETWORK, error)
        }

        val payload = decodeOAuth2TokenResponse(response.body)
        val accessToken = payload.accessToken?.trim()?.takeIf(String::isNotBlank)
        val refreshToken = payload.refreshToken?.trim()?.takeIf(String::isNotBlank)
        val validTokenType = payload.tokenType == null || payload.tokenType.equals("bearer", ignoreCase = true)
        val expiresIn = payload.expiresIn?.takeIf { it > 0L }
        if (accessToken == null || refreshToken == null || !validTokenType || expiresIn == null) {
            throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE)
        }
        if (!simklScopeIncludesWrite(payload.scope)) {
            storage.clearPinSession(SimklAuthError.INSUFFICIENT_SCOPE, authScope)
            throw SimklAuthException(SimklAuthError.INSUFFICIENT_SCOPE)
        }

        val now = nowEpochMs()
        val lifetimeMs = expiresIn * 1_000L
        if (
            !storage.completePinAuthorization(
                token = accessToken,
                scope = authScope,
                refreshToken = refreshToken,
                accessTokenExpiresAtEpochMs = now + lifetimeMs,
                accessTokenLifetimeMs = lifetimeMs,
                refreshTokenExpiresAtEpochMs = now + SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS,
                grantedScope = payload.scope
            )
        ) {
            return SimklPinPollResult.Invalidated
        }
        try {
            refreshUserSettings(scope = authScope)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            Unit
        }
        return SimklPinPollResult.Authorized
    }

    private fun handleV2DevicePollError(
        error: SimklApiException,
        session: SimklPinSession,
        authScope: SimklAuthScope
    ): SimklPinPollResult {
        if (error.status == 400) {
            when (error.errorCode) {
                "authorization_pending" -> return SimklPinPollResult.Pending
                "slow_down" -> {
                    val backedOff = session.copy(
                        intervalSeconds = session.intervalSeconds + SLOW_DOWN_INTERVAL_INCREMENT_SECONDS
                    )
                    storage.savePinSession(backedOff, authScope)
                    return SimklPinPollResult.Pending
                }
                "expired_token" -> {
                    storage.clearPinSession(SimklAuthError.PIN_EXPIRED, authScope)
                    return SimklPinPollResult.Expired
                }
                "access_denied",
                "invalid_grant" -> {
                    storage.clearPinSession(SimklAuthError.PIN_INVALIDATED, authScope)
                    return SimklPinPollResult.Invalidated
                }
                "invalid_client",
                "unauthorized_client" -> {
                    storage.clearPinSession(SimklAuthError.INVALID_CLIENT, authScope)
                    throw SimklAuthException(SimklAuthError.INVALID_CLIENT, error)
                }
            }
        }
        if (error.status == 401 && error.errorCode == "invalid_client") {
            storage.clearPinSession(SimklAuthError.INVALID_CLIENT, authScope)
            throw SimklAuthException(SimklAuthError.INVALID_CLIENT, error)
        }
        if (
            error.status == null ||
            error.errorCode == "transport_failure" ||
            error.status in TransientPollHttpStatuses
        ) {
            return SimklPinPollResult.Pending
        }
        throw SimklAuthException(SimklAuthError.NETWORK, error)
    }

    private suspend fun pollV1PinAuth(
        session: SimklPinSession,
        authScope: SimklAuthScope
    ): SimklPinPollResult {
        if (!PIN_PATTERN.matches(session.userCode)) {
            storage.clearPinSession(SimklAuthError.PIN_INVALIDATED, authScope)
            return SimklPinPollResult.Invalidated
        }
        val response = executeAuthRequest(
            SimklApiRequest(
                method = SimklHttpMethod.GET,
                path = "/oauth/pin/${session.userCode}",
                requiresAuthentication = false,
                authVersionOverride = SimklAuthVersion.V1
            )
        )
        val payload = decodePinResponse(response.body)
        if (!payload.deviceCode.isNullOrBlank()) {
            storage.clearPinSession(SimklAuthError.PIN_INVALIDATED, authScope)
            return SimklPinPollResult.Invalidated
        }
        val token = payload.accessToken?.trim()?.takeIf(String::isNotBlank)
        if (payload.result == "OK" && token != null) {
            if (!storage.completePinAuthorization(token, authScope)) {
                return SimklPinPollResult.Invalidated
            }
            try {
                refreshUserSettings(scope = authScope)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                Unit
            }
            return SimklPinPollResult.Authorized
        }
        if (payload.result == "KO") return SimklPinPollResult.Pending
        throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE)
    }

    suspend fun refreshUserSettings(
        activityWatermark: String? = null,
        scope: SimklAuthScope = storage.currentScope()
    ): String? {
        if (!storage.isCurrent(scope) || !storage.state.value.isAuthenticated) return null
        val response = apiClient.execute(
            request = SimklApiRequest(SimklHttpMethod.POST, "/users/settings"),
            expectedAuthScope = scope
        )
        val settings = runCatching { json.decodeFromString<SimklUserSettingsResponse>(response.body) }.getOrNull()
            ?: return null
        val username = settings.user?.name?.trim()?.takeIf(String::isNotBlank)
        val accountType = settings.account?.type?.trim()?.takeIf(String::isNotBlank)
        val saved = storage.saveIdentity(
            username = username,
            accountId = settings.account?.id,
            accountType = accountType,
            settingsActivityWatermark = activityWatermark,
            scope = scope
        )
        return username.takeIf { saved }
    }

    /**
     * The plan the account is on, read from `/users/settings` when the stored plan is unknown or does
     * not prove Pro or VIP.
     *
     * Used to check the rewatch setting at the moment the user enables it. A read that fails gives back
     * the stored plan instead of throwing, so a network hiccup cannot break the settings screen: the
     * caller only needs to know whether rewatches are selectable at all.
     */
    suspend fun ensurePlanLoaded(): String? {
        val authScope = storage.currentScope()
        val current = storage.state.value
        if (!storage.isCurrent(authScope) || !current.isAuthenticated) return current.accountType
        if (isSimklRewatchPlanEligible(current.accountType)) return current.accountType
        try {
            refreshUserSettings(scope = authScope)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            Unit
        }
        return storage.state.value.accountType
    }

    /**
     * Corrects the cached plan when the account says rewatches are not part of it.
     *
     * Simkl answers a stop with `rewatch_status: "pro_required"` when the account can no longer record
     * rewatches, and its guide names that answer as the moment to correct the cached plan. Without the
     * correction every rewatch decision would keep being made against a plan the account no longer has,
     * so the flag would keep going out and each rewatch would be dropped.
     *
     * Only the plan is written. The user's own setting and the sessions already on their account are
     * left alone, so an account that resubscribes finds everything as it was: a plan that does not
     * prove Pro or VIP is read again, which is where the upgrade is picked up.
     *
     * Answers whether the plan was corrected, so a caller can tell a real correction from an account
     * that was on a plan without rewatches already.
     *
     * The scope is read here rather than passed in, so the method stays a plain call for the caller
     * that only knows the answer it got.
     */
    suspend fun markPlanAsFree(): Boolean {
        val authScope = storage.currentScope()
        if (!storage.isCurrent(authScope) || !storage.state.value.isAuthenticated) return false
        val current = storage.state.value
        if (!isSimklRewatchPlanEligible(current.accountType)) return false
        return storage.saveIdentity(
            username = current.username,
            accountId = current.accountId,
            accountType = SIMKL_FREE_PLAN,
            scope = authScope
        )
    }

    suspend fun synchronizeUserSettings(activityWatermark: String?) {
        val authScope = storage.currentScope()
        if (!storage.state.value.isAuthenticated) return
        try {
            when (simklSettingsRefreshAction(storage.state.value, activityWatermark)) {
                SimklSettingsRefreshAction.NONE -> Unit
                SimklSettingsRefreshAction.RECORD_WATERMARK -> {
                    storage.recordSettingsActivityWatermark(requireNotNull(activityWatermark), authScope)
                }
                SimklSettingsRefreshAction.FETCH -> refreshUserSettings(activityWatermark, authScope)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            Unit
        }
    }

    fun cancelPinAuth() = storage.clearPinSession()

    suspend fun disconnect(onLocalCleared: (suspend () -> Unit)? = null) {
        val previousAuthorization = storage.authorization()
        withContext(NonCancellable) {
            storage.clearAuth()
            onLocalCleared?.invoke()
        }
        if (
            previousAuthorization != null &&
            previousAuthorization.authVersion == SimklAuthVersion.V2 &&
            configuration.hasV2Credentials
        ) {
            revokeV2GrantBestEffort(previousAuthorization)
        }
    }

    private suspend fun revokeV2GrantBestEffort(authorization: SimklAuthorization) {
        val tokenToRevoke = authorization.refreshToken?.trim()?.takeIf(String::isNotBlank)
            ?: authorization.accessToken.trim().takeIf(String::isNotBlank)
            ?: return
        val body = json.encodeToString(
            SimklOAuth2RevokeRequest(
                clientId = configuration.v2ClientId.trim(),
                token = tokenToRevoke
            )
        )
        try {
            withTimeoutOrNull(REVOKE_TIMEOUT_MS) {
                apiClient.execute(
                    SimklApiRequest(
                        method = SimklHttpMethod.POST,
                        path = "/oauth2/revoke",
                        body = body,
                        requiresAuthentication = false,
                        retryPolicy = SimklRetryPolicy.NEVER,
                        authVersionOverride = SimklAuthVersion.V2
                    )
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            Unit
        }
    }

    private suspend fun executeAuthRequest(request: SimklApiRequest): SimklApiResponse = try {
        apiClient.execute(request)
    } catch (error: CancellationException) {
        throw error
    } catch (error: SimklAuthException) {
        throw error
    } catch (error: SimklApiException) {
        if (error.status == 401 && error.errorCode == "invalid_client") {
            throw SimklAuthException(SimklAuthError.INVALID_CLIENT, error)
        }
        throw SimklAuthException(SimklAuthError.NETWORK, error)
    } catch (error: Throwable) {
        throw SimklAuthException(SimklAuthError.NETWORK, error)
    }

    private fun decodePinResponse(body: String): SimklPinResponse =
        runCatching { json.decodeFromString<SimklPinResponse>(body) }
            .getOrElse { throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE, it) }

    private fun decodeOAuth2DeviceResponse(body: String): SimklOAuth2DeviceResponse =
        runCatching { json.decodeFromString<SimklOAuth2DeviceResponse>(body) }
            .getOrElse { throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE, it) }

    private fun decodeOAuth2TokenResponse(body: String): SimklOAuth2TokenResponse =
        runCatching { json.decodeFromString<SimklOAuth2TokenResponse>(body) }
            .getOrElse { throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE, it) }

    private companion object {
        val PIN_PATTERN = Regex("[A-Za-z0-9]{4,12}")
        const val DEVICE_CODE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        const val DEFAULT_POLL_INTERVAL_SECONDS = 5
        const val SLOW_DOWN_INTERVAL_INCREMENT_SECONDS = 5
        const val REVOKE_TIMEOUT_MS = 3_000L
        val TransientPollHttpStatuses = setOf(429, 500, 502, 503, 504)
    }
}
