package com.nuvio.tv.data.simkl

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import dagger.hilt.android.qualifiers.ApplicationContext
import com.nuvio.tv.data.local.ProfileDataStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class AndroidSimklAuthStorage @Inject constructor(
    @ApplicationContext context: Context,
    profileDataStore: ProfileDataStore
) : SimklAuthStorage, ProfileScopedCredentialStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(SimklAuthState())
    private val stateLock = Any()
    private var activeMetadata = SimklStoredAuthMetadata()
    @Volatile
    private var activeCredentials = ActiveCredentials(profileId = 1, generation = 0L, accessToken = null)

    override val state: StateFlow<SimklAuthState> = _state.asStateFlow()

    init {
        load(1)
        scope.launch {
            profileDataStore.activeProfileId
                .distinctUntilChanged()
                .collect { profileId ->
                    if (profileId != currentScope().profileId) load(profileId)
                }
        }
    }

    override fun currentScope(): SimklAuthScope = activeCredentials.scope()

    override fun isCurrent(scope: SimklAuthScope): Boolean = activeCredentials.scope() == scope

    override fun authorization(): SimklAuthorization? {
        val current = activeCredentials
        val token = current.accessToken?.takeIf(String::isNotBlank) ?: return null
        return SimklAuthorization(
            scope = current.scope(),
            accessToken = token,
            refreshToken = current.refreshToken?.takeIf(String::isNotBlank),
            accessTokenExpiresAtEpochMs = current.accessTokenExpiresAtEpochMs,
            accessTokenLifetimeMs = current.accessTokenLifetimeMs,
            refreshTokenExpiresAtEpochMs = current.refreshTokenExpiresAtEpochMs,
            authVersion = detectSimklAuthVersion(token)
        )
    }

    override fun savePinSession(session: SimklPinSession, scope: SimklAuthScope): Boolean =
        mutate(scope) { current ->
            val metadata = activeMetadata.copy(pinSession = session)
            activeMetadata = metadata
            saveEncrypted(DEVICE_CODE_KEY, session.deviceCode, current.profileId)
            saveMetadata(metadata, current.profileId)
            publish(metadata = metadata)
        }

    override fun clearPinSession(error: SimklAuthError?, scope: SimklAuthScope): Boolean =
        mutate(scope) { current ->
            val metadata = activeMetadata.copy(pinSession = null)
            activeMetadata = metadata
            saveEncrypted(DEVICE_CODE_KEY, null, current.profileId)
            saveMetadata(metadata, current.profileId)
            publish(metadata = metadata, error = error)
        }

    override fun completePinAuthorization(
        token: String,
        scope: SimklAuthScope,
        refreshToken: String?,
        accessTokenExpiresAtEpochMs: Long?,
        accessTokenLifetimeMs: Long?,
        refreshTokenExpiresAtEpochMs: Long?,
        grantedScope: String?
    ): Boolean {
        val normalized = token.trim().takeIf(String::isNotBlank) ?: return false
        val normalizedRefresh = refreshToken?.trim()?.takeIf(String::isNotBlank)
        val normalizedScope = grantedScope?.trim()?.takeIf(String::isNotBlank)
        return mutate(scope) { current ->
            val previousAccountId = if (!current.accessToken.isNullOrBlank()) {
                activeMetadata.accountId ?: activeMetadata.pendingReconnectPreviousAccountId
            } else {
                null
            }
            // Clear prior account identity/watermark until /users/settings confirms the newly
            // authorized grant, while persisting previousAccountId so SimklSyncRepository can
            // wipe stale cached data if the user reconnected with a different Simkl account.
            val metadata = SimklStoredAuthMetadata(
                pendingReconnectPreviousAccountId = previousAccountId,
                accessTokenExpiresAtEpochMs = accessTokenExpiresAtEpochMs,
                accessTokenLifetimeMs = accessTokenLifetimeMs,
                refreshTokenExpiresAtEpochMs = refreshTokenExpiresAtEpochMs,
                grantedScope = normalizedScope
            )
            activeMetadata = metadata
            activeCredentials = current.copy(
                accessToken = normalized,
                refreshToken = normalizedRefresh,
                accessTokenExpiresAtEpochMs = accessTokenExpiresAtEpochMs,
                accessTokenLifetimeMs = accessTokenLifetimeMs,
                refreshTokenExpiresAtEpochMs = refreshTokenExpiresAtEpochMs
            )
            saveEncrypted(TOKEN_KEY, normalized, current.profileId)
            saveEncrypted(REFRESH_TOKEN_KEY, normalizedRefresh, current.profileId)
            saveEncrypted(DEVICE_CODE_KEY, null, current.profileId)
            saveMetadata(metadata, current.profileId)
            publish(metadata = metadata)
        }
    }

    override fun updateRefreshedTokens(
        tokens: SimklRefreshedTokens,
        scope: SimklAuthScope,
        expectedAccessToken: String?
    ): Boolean {
        val normalizedAccess = tokens.accessToken.trim().takeIf(String::isNotBlank) ?: return false
        val normalizedRefresh = tokens.refreshToken.trim().takeIf(String::isNotBlank) ?: return false
        return synchronized(stateLock) {
            val current = activeCredentials
            if (current.scope() != scope) return@synchronized false
            if (expectedAccessToken != null && current.accessToken != expectedAccessToken) {
                return@synchronized false
            }
            val lifetimeMs = tokens.accessTokenLifetimeMs ?: activeMetadata.accessTokenLifetimeMs
            val metadata = activeMetadata.copy(
                accessTokenExpiresAtEpochMs = tokens.accessTokenExpiresAtEpochMs,
                accessTokenLifetimeMs = lifetimeMs,
                refreshTokenExpiresAtEpochMs = tokens.refreshTokenExpiresAtEpochMs,
                grantedScope = tokens.grantedScope?.trim()?.takeIf(String::isNotBlank)
                    ?: activeMetadata.grantedScope
            )
            activeMetadata = metadata
            activeCredentials = current.copy(
                accessToken = normalizedAccess,
                refreshToken = normalizedRefresh,
                accessTokenExpiresAtEpochMs = tokens.accessTokenExpiresAtEpochMs,
                accessTokenLifetimeMs = lifetimeMs,
                refreshTokenExpiresAtEpochMs = tokens.refreshTokenExpiresAtEpochMs
            )
            saveEncrypted(TOKEN_KEY, normalizedAccess, current.profileId)
            saveEncrypted(REFRESH_TOKEN_KEY, normalizedRefresh, current.profileId)
            saveMetadata(metadata, current.profileId)
            publish(metadata = metadata)
            true
        }
    }

    override fun saveIdentity(
        username: String?,
        accountId: Long?,
        accountType: String?,
        settingsActivityWatermark: String?,
        scope: SimklAuthScope
    ): Boolean = mutate(scope) { current ->
        val stored = activeMetadata
        val accountChanged = accountId != null && stored.accountId != null && accountId != stored.accountId
        val metadata = stored.copy(
            username = username,
            accountId = accountId,
            accountType = if (accountChanged) accountType else (accountType ?: stored.accountType),
            hasFetchedUserSettings = true,
            settingsActivityWatermark = if (accountChanged) {
                settingsActivityWatermark
            } else {
                settingsActivityWatermark ?: stored.settingsActivityWatermark
            }
        )
        activeMetadata = metadata
        saveMetadata(metadata, current.profileId)
        publish(metadata = metadata)
    }

    override fun recordSettingsActivityWatermark(
        watermark: String,
        scope: SimklAuthScope
    ): Boolean = mutate(scope) { current ->
        val metadata = activeMetadata.copy(settingsActivityWatermark = watermark)
        activeMetadata = metadata
        saveMetadata(metadata, current.profileId)
        publish(metadata = metadata)
    }

    override fun clearPendingReconnectAccount(scope: SimklAuthScope): Boolean =
        mutate(scope) { current ->
            if (activeMetadata.pendingReconnectPreviousAccountId == null) return@mutate
            val metadata = activeMetadata.copy(pendingReconnectPreviousAccountId = null)
            activeMetadata = metadata
            saveMetadata(metadata, current.profileId)
            publish(metadata = metadata)
        }

    override fun clearAuth(
        error: SimklAuthError?,
        scope: SimklAuthScope,
        expectedAccessToken: String?
    ): Boolean = synchronized(stateLock) {
        val current = activeCredentials
        if (current.scope() != scope) return@synchronized false
        if (expectedAccessToken != null && current.accessToken != expectedAccessToken) {
            return@synchronized false
        }
        val metadata = SimklStoredAuthMetadata()
        activeMetadata = metadata
        activeCredentials = ActiveCredentials(
            profileId = current.profileId,
            generation = current.generation + 1L,
            accessToken = null
        )
        saveEncrypted(TOKEN_KEY, null, current.profileId)
        saveEncrypted(REFRESH_TOKEN_KEY, null, current.profileId)
        saveEncrypted(DEVICE_CODE_KEY, null, current.profileId)
        saveMetadata(metadata, current.profileId)
        publish(metadata = metadata, error = error)
        true
    }

    override fun removeProfile(profileId: Int) {
        preferences.edit()
            .remove(profileKey(METADATA_KEY, profileId))
            .remove(profileKey(TOKEN_KEY, profileId))
            .remove(profileKey(REFRESH_TOKEN_KEY, profileId))
            .remove(profileKey(DEVICE_CODE_KEY, profileId))
            .apply()
        synchronized(stateLock) {
            val current = activeCredentials
            if (profileId == current.profileId) {
                val metadata = SimklStoredAuthMetadata()
                activeMetadata = metadata
                activeCredentials = ActiveCredentials(
                    profileId = current.profileId,
                    generation = current.generation + 1L,
                    accessToken = null
                )
                publish(metadata = metadata)
            }
        }
    }

    override fun clearAllProfiles() {
        preferences.edit().clear().apply()
        synchronized(stateLock) {
            val current = activeCredentials
            val metadata = SimklStoredAuthMetadata()
            activeMetadata = metadata
            activeCredentials = ActiveCredentials(
                profileId = current.profileId,
                generation = current.generation + 1L,
                accessToken = null
            )
            publish(metadata = metadata)
        }
    }

    private fun load(profileId: Int) {
        val rawMetadata = preferences.getString(profileKey(METADATA_KEY, profileId), null)
            ?.let { runCatching { json.decodeFromString<SimklStoredAuthMetadata>(it) }.getOrNull() }
            ?: SimklStoredAuthMetadata()
        val accessToken = loadEncrypted(TOKEN_KEY, profileId)
        val refreshToken = loadEncrypted(REFRESH_TOKEN_KEY, profileId)
        val deviceCode = loadEncrypted(DEVICE_CODE_KEY, profileId)
        val metadata = rawMetadata.pinSession?.let { pin ->
            if (deviceCode != null) rawMetadata.copy(pinSession = pin.copy(deviceCode = deviceCode)) else rawMetadata
        } ?: rawMetadata
        synchronized(stateLock) {
            val current = activeCredentials
            val generation = if (profileId == current.profileId) {
                current.generation
            } else {
                current.generation + 1L
            }
            activeMetadata = metadata
            activeCredentials = ActiveCredentials(
                profileId = profileId,
                generation = generation,
                accessToken = accessToken,
                refreshToken = refreshToken,
                accessTokenExpiresAtEpochMs = metadata.accessTokenExpiresAtEpochMs,
                accessTokenLifetimeMs = metadata.accessTokenLifetimeMs,
                refreshTokenExpiresAtEpochMs = metadata.refreshTokenExpiresAtEpochMs
            )
            publish(metadata = metadata)
        }
    }

    private fun publish(
        metadata: SimklStoredAuthMetadata = activeMetadata,
        error: SimklAuthError? = null
    ) {
        val token = activeCredentials.accessToken?.takeIf(String::isNotBlank)
        _state.value = SimklAuthState(
            isAuthenticated = token != null,
            authVersion = token?.let(::detectSimklAuthVersion),
            username = metadata.username,
            accountId = metadata.accountId,
            accountType = metadata.accountType,
            hasFetchedUserSettings = metadata.hasFetchedUserSettings,
            settingsActivityWatermark = metadata.settingsActivityWatermark,
            pendingReconnectPreviousAccountId = metadata.pendingReconnectPreviousAccountId,
            pinSession = metadata.pinSession,
            error = error
        )
    }

    private fun saveMetadata(metadata: SimklStoredAuthMetadata, profileId: Int) {
        preferences.edit()
            .putString(profileKey(METADATA_KEY, profileId), json.encodeToString(metadata))
            .apply()
    }

    private fun loadEncrypted(key: String, profileId: Int): String? {
        val scopedKey = profileKey(key, profileId)
        val stored = preferences.getString(scopedKey, null) ?: return null
        return runCatching { decrypt(stored) }
            .onFailure { preferences.edit().remove(scopedKey).apply() }
            .getOrNull()
    }

    private fun saveEncrypted(key: String, value: String?, profileId: Int) {
        val scopedKey = profileKey(key, profileId)
        val editor = preferences.edit()
        if (value.isNullOrBlank()) editor.remove(scopedKey) else editor.putString(scopedKey, encrypt(value))
        editor.apply()
    }

    private fun mutate(
        scope: SimklAuthScope,
        block: (ActiveCredentials) -> Unit
    ): Boolean = synchronized(stateLock) {
        val current = activeCredentials
        if (current.scope() != scope) return@synchronized false
        block(current)
        true
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        return "${cipher.iv.toBase64()}.${cipher.doFinal(value.toByteArray()).toBase64()}"
    }

    private fun decrypt(value: String): String {
        val separator = value.indexOf('.')
        require(separator > 0 && separator < value.lastIndex)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(GCM_TAG_BITS, value.substring(0, separator).fromBase64())
        )
        return cipher.doFinal(value.substring(separator + 1).fromBase64()).toString(Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private fun profileKey(key: String, profileId: Int): String = "$key.p$profileId"

    private fun ByteArray.toBase64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

    private fun String.fromBase64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)

    private data class ActiveCredentials(
        val profileId: Int,
        val generation: Long,
        val accessToken: String?,
        val refreshToken: String? = null,
        val accessTokenExpiresAtEpochMs: Long? = null,
        val accessTokenLifetimeMs: Long? = null,
        val refreshTokenExpiresAtEpochMs: Long? = null
    ) {
        fun scope() = SimklAuthScope(profileId = profileId, generation = generation)
    }

    private companion object {
        const val PREFERENCES_NAME = "nuvio_simkl_auth"
        const val METADATA_KEY = "metadata"
        const val TOKEN_KEY = "access_token"
        const val REFRESH_TOKEN_KEY = "refresh_token"
        const val DEVICE_CODE_KEY = "device_code"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "com.nuvio.tv.simkl.credentials.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
