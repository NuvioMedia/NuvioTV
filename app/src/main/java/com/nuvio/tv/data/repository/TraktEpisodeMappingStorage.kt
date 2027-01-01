package com.nuvio.tv.data.repository

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

interface TraktEpisodeMappingStorage {
    suspend fun load(profileId: Int): String?
    suspend fun save(profileId: Int, payload: String)
}

@Singleton
class AndroidTraktEpisodeMappingStorage @Inject constructor(
    private val factory: ProfileDataStoreFactory
) : TraktEpisodeMappingStorage {
    override suspend fun load(profileId: Int): String? =
        factory.get(profileId, FEATURE_NAME).data.first()[MAPPINGS_KEY]

    override suspend fun save(profileId: Int, payload: String) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences[MAPPINGS_KEY] = payload
        }
    }

    private companion object {
        const val FEATURE_NAME = "trakt_episode_mappings"
        val MAPPINGS_KEY = stringPreferencesKey("mappings")
    }
}
