package com.nuvio.tv.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Network preferences that belong to the device and its network, never to a
 * profile or the synced account. Stored in SharedPreferences so the app can
 * read them synchronously at startup, before any connection is opened.
 */
@Singleton
class NetworkPreferences @Inject constructor(
    @param:ApplicationContext context: Context
) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    val ipv4Only: Boolean
        get() = preferences.getBoolean(KEY_IPV4_ONLY, false)

    fun setIpv4Only(enabled: Boolean): Boolean {
        return preferences.edit()
            .putBoolean(KEY_IPV4_ONLY, enabled)
            .commit()
    }

    companion object {
        private const val PREFERENCES_NAME = "network_preferences"
        private const val KEY_IPV4_ONLY = "ipv4_only"

        fun readIpv4Only(context: Context): Boolean =
            context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_IPV4_ONLY, false)
    }
}
