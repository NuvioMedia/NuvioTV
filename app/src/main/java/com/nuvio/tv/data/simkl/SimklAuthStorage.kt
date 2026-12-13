package com.nuvio.tv.data.simkl

import kotlinx.coroutines.flow.StateFlow

data class SimklAuthScope(
    val profileId: Int,
    val generation: Long
)

data class SimklAuthorization(
    val scope: SimklAuthScope,
    val accessToken: String,
    val refreshToken: String? = null,
    val accessTokenExpiresAtEpochMs: Long? = null,
    val accessTokenLifetimeMs: Long? = null,
    val refreshTokenExpiresAtEpochMs: Long? = null,
    val authVersion: SimklAuthVersion = detectSimklAuthVersion(accessToken)
)

interface SimklAuthStorage {
    val state: StateFlow<SimklAuthState>

    fun currentScope(): SimklAuthScope
    fun isCurrent(scope: SimklAuthScope): Boolean
    fun authorization(): SimklAuthorization?
    fun accessToken(): String? = authorization()?.accessToken
    fun savePinSession(session: SimklPinSession, scope: SimklAuthScope = currentScope()): Boolean
    fun clearPinSession(
        error: SimklAuthError? = null,
        scope: SimklAuthScope = currentScope()
    ): Boolean
    fun completePinAuthorization(
        token: String,
        scope: SimklAuthScope,
        refreshToken: String? = null,
        accessTokenExpiresAtEpochMs: Long? = null,
        accessTokenLifetimeMs: Long? = null,
        refreshTokenExpiresAtEpochMs: Long? = null,
        grantedScope: String? = null
    ): Boolean
    fun updateRefreshedTokens(
        tokens: SimklRefreshedTokens,
        scope: SimklAuthScope,
        expectedAccessToken: String? = null
    ): Boolean
    fun saveIdentity(
        username: String?,
        accountId: Long?,
        accountType: String? = null,
        settingsActivityWatermark: String? = null,
        scope: SimklAuthScope = currentScope()
    ): Boolean
    fun recordSettingsActivityWatermark(
        watermark: String,
        scope: SimklAuthScope = currentScope()
    ): Boolean
    fun clearPendingReconnectAccount(
        scope: SimklAuthScope = currentScope()
    ): Boolean
    fun clearAuth(
        error: SimklAuthError? = null,
        scope: SimklAuthScope = currentScope(),
        expectedAccessToken: String? = null
    ): Boolean
    fun removeProfile(profileId: Int)
    fun clearAllProfiles()
}
