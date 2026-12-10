package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Device-local: not profile-scoped, not synced, and kept across sign-out. */
@Singleton
class AddonUserAgentPreferences @Inject constructor(
    @param:ApplicationContext context: Context
) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val _suffix = MutableStateFlow(
        sanitizeAddonUserAgentSuffix(preferences.getString(KEY_SUFFIX, null).orEmpty())
    )
    val suffix: StateFlow<String> = _suffix.asStateFlow()

    fun setSuffix(suffix: String) {
        val sanitized = sanitizeAddonUserAgentSuffix(suffix)
        if (_suffix.value == sanitized) return
        _suffix.value = sanitized
        preferences.edit().putString(KEY_SUFFIX, sanitized).apply()
    }

    /** Null when no suffix is set, leaving the client's default User-Agent in place. */
    fun userAgentOverride(): String? =
        addonUserAgentWithSuffix(appVersion = BuildConfig.VERSION_NAME, suffix = _suffix.value)

    private companion object {
        const val PREFERENCES_NAME = "nuvio_addon_request_settings"
        const val KEY_SUFFIX = "user_agent_suffix"
    }
}

internal const val MAX_ADDON_USER_AGENT_SUFFIX_LENGTH = 200

/** Must match the default User-Agent set in [com.nuvio.tv.core.di.NetworkModule]. */
internal fun nuvioUserAgent(appVersion: String = BuildConfig.VERSION_NAME): String =
    "Nuvio/${appVersion.ifBlank { "dev" }}"

internal fun addonUserAgentWithSuffix(appVersion: String, suffix: String): String? {
    val trimmed = suffix.trim()
    return if (trimmed.isEmpty()) null else "${nuvioUserAgent(appVersion)}/$trimmed"
}

/** Printable ASCII only: OkHttp rejects other characters in header values. */
internal fun sanitizeAddonUserAgentSuffix(suffix: String): String =
    suffix.filter { it in ' '..'~' }.take(MAX_ADDON_USER_AGENT_SUFFIX_LENGTH)
