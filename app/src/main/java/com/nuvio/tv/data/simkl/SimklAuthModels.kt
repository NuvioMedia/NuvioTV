package com.nuvio.tv.data.simkl

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

enum class SimklConnectionMode {
    DISCONNECTED,
    AWAITING_APPROVAL,
    CONNECTED
}

enum class SimklAuthError {
    MISSING_CLIENT_ID,
    INVALID_CLIENT,
    INSUFFICIENT_SCOPE,
    INVALID_PIN_RESPONSE,
    PIN_EXPIRED,
    PIN_INVALIDATED,
    AUTHORIZATION_REVOKED,
    NETWORK
}

@Serializable
data class SimklPinSession(
    val userCode: String,
    val verificationUri: String,
    val expiresAtEpochMs: Long,
    val intervalSeconds: Int,
    @Transient val deviceCode: String? = null,
    val verificationUriComplete: String? = null,
    val authVersion: SimklAuthVersion = SimklAuthVersion.V1
) {
    val qrUri: String
        get() = verificationUriComplete?.takeIf(String::isNotBlank) ?: verificationUri
}

data class SimklAuthState(
    val isAuthenticated: Boolean = false,
    val authVersion: SimklAuthVersion? = null,
    val username: String? = null,
    val accountId: Long? = null,
    val accountType: String? = null,
    val hasFetchedUserSettings: Boolean = false,
    val settingsActivityWatermark: String? = null,
    val pendingReconnectPreviousAccountId: Long? = null,
    val pinSession: SimklPinSession? = null,
    val error: SimklAuthError? = null
) {
    val mode: SimklConnectionMode
        get() = when {
            isAuthenticated -> SimklConnectionMode.CONNECTED
            pinSession != null -> SimklConnectionMode.AWAITING_APPROVAL
            else -> SimklConnectionMode.DISCONNECTED
        }

    val isLegacyAuth: Boolean
        get() = isAuthenticated && authVersion == SimklAuthVersion.V1

    val isReconnecting: Boolean
        get() = isAuthenticated && pinSession != null
}

data class SimklRefreshedTokens(
    val accessToken: String,
    val refreshToken: String,
    val accessTokenExpiresAtEpochMs: Long,
    val refreshTokenExpiresAtEpochMs: Long,
    val accessTokenLifetimeMs: Long? = null,
    val grantedScope: String? = null
)

sealed interface SimklPinPollResult {
    data object Pending : SimklPinPollResult
    data object Authorized : SimklPinPollResult
    data object Expired : SimklPinPollResult
    data object Invalidated : SimklPinPollResult
}

class SimklAuthException(val error: SimklAuthError, cause: Throwable? = null) : Exception(error.name, cause)

@Serializable
internal data class SimklStoredAuthMetadata(
    val username: String? = null,
    val accountId: Long? = null,
    val accountType: String? = null,
    val hasFetchedUserSettings: Boolean = false,
    val settingsActivityWatermark: String? = null,
    val pendingReconnectPreviousAccountId: Long? = null,
    val pinSession: SimklPinSession? = null,
    val accessTokenExpiresAtEpochMs: Long? = null,
    val accessTokenLifetimeMs: Long? = null,
    val refreshTokenExpiresAtEpochMs: Long? = null,
    val grantedScope: String? = null
)

internal enum class SimklSettingsRefreshAction {
    NONE,
    RECORD_WATERMARK,
    FETCH
}

internal fun simklSettingsRefreshAction(
    state: SimklAuthState,
    activityWatermark: String?
): SimklSettingsRefreshAction = when {
    activityWatermark.isNullOrBlank() -> SimklSettingsRefreshAction.NONE
    activityWatermark == state.settingsActivityWatermark -> SimklSettingsRefreshAction.NONE
    state.settingsActivityWatermark == null && state.hasFetchedUserSettings -> {
        SimklSettingsRefreshAction.RECORD_WATERMARK
    }
    else -> SimklSettingsRefreshAction.FETCH
}

@Serializable
internal data class SimklPinResponse(
    val result: String? = null,
    val message: String? = null,
    @SerialName("device_code") val deviceCode: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("verification_url") val verificationUrl: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    val interval: Int? = null,
    @SerialName("access_token") val accessToken: String? = null
)

@Serializable
internal data class SimklOAuth2DeviceRequest(
    @SerialName("client_id") val clientId: String,
    val scope: String
)

@Serializable
internal data class SimklOAuth2DeviceResponse(
    @SerialName("device_code") val deviceCode: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("verification_uri_complete") val verificationUriComplete: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    val interval: Int? = null
)

@Serializable
internal data class SimklOAuth2DeviceTokenRequest(
    @SerialName("grant_type") val grantType: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("device_code") val deviceCode: String
)

@Serializable
internal data class SimklOAuth2RefreshTokenRequest(
    @SerialName("grant_type") val grantType: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("refresh_token") val refreshToken: String
)

@Serializable
internal data class SimklOAuth2RevokeRequest(
    @SerialName("client_id") val clientId: String,
    val token: String
)

@Serializable
internal data class SimklOAuth2TokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("token_type") val tokenType: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val scope: String? = null
)

@Serializable
internal data class SimklUserSettingsResponse(
    val user: SimklUser? = null,
    val account: SimklAccount? = null
)

@Serializable
internal data class SimklUser(val name: String? = null)

@Serializable
internal data class SimklAccount(val id: Long? = null, val type: String? = null)
