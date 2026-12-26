package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.intPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-output-route audio delay calibration, read as the default component of the total delay.
 * The audio panel no longer writes it: panel changes are saved per file instead, so a delay
 * picked for one file cannot become the calibration of every other file on this route.
 */
@Singleton
class AudioDelayRouteDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "audio_delay_route_preference"
        private const val DELAY_MS = "delay_ms"
    }

    private fun store() = factory.get(profileManager.activeProfileId.value, FEATURE)

    private fun key(routeKey: String) = intPreferencesKey("$DELAY_MS|$routeKey")

    suspend fun loadDelayMs(routeKey: String): Int? {
        return store().data.first()[key(routeKey)]
    }
}
