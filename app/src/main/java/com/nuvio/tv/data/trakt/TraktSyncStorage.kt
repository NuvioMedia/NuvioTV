package com.nuvio.tv.data.trakt

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

interface TraktSyncStorage {
    suspend fun load(profileId: Int): String?
    suspend fun save(profileId: Int, payload: String)
    suspend fun remove(profileId: Int)
    suspend fun loadPlayback(profileId: Int): String? = null
    suspend fun savePlayback(profileId: Int, payload: String) {}
}

@Singleton
class AndroidTraktSyncStorage @Inject constructor(
    private val factory: ProfileDataStoreFactory
) : TraktSyncStorage {
    override suspend fun load(profileId: Int): String? =
        factory.get(profileId, FEATURE_NAME).data.first()[SNAPSHOT_KEY]

    override suspend fun save(profileId: Int, payload: String) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences[SNAPSHOT_KEY] = payload
        }
        clearPlayback(profileId)
    }

    override suspend fun remove(profileId: Int) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences.remove(SNAPSHOT_KEY)
        }
        clearPlayback(profileId)
    }

    override suspend fun loadPlayback(profileId: Int): String? =
        factory.get(profileId, PLAYBACK_FEATURE_NAME).data.first()[PLAYBACK_KEY]?.ifEmpty { null }

    override suspend fun savePlayback(profileId: Int, payload: String) {
        factory.get(profileId, PLAYBACK_FEATURE_NAME).edit { preferences ->
            preferences[PLAYBACK_KEY] = payload
        }
    }

    private suspend fun clearPlayback(profileId: Int) {
        try {
            factory.get(profileId, PLAYBACK_FEATURE_NAME).edit { preferences ->
                preferences.remove(PLAYBACK_KEY)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val FEATURE_NAME = "trakt_sync"
        const val PLAYBACK_FEATURE_NAME = "trakt_sync_playback"
        val SNAPSHOT_KEY = stringPreferencesKey("snapshot")
        val PLAYBACK_KEY = stringPreferencesKey("playback")
    }
}
