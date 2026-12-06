package com.nuvio.tv.core.sync.androidtv

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** The catalogs each profile publishes as Android TV launcher channels. */
@Singleton
class LauncherCatalogChannelStore @Inject constructor(
    private val factory: ProfileDataStoreFactory
) {
    private val selectedKey = stringSetPreferencesKey("selected_catalog_channels")

    fun selectedCatalogKeys(profileId: Int): Flow<Set<String>> =
        factory.get(profileId, FEATURE).data.map { it[selectedKey].orEmpty() }

    suspend fun setSelected(profileId: Int, catalogKey: String, selected: Boolean) {
        factory.get(profileId, FEATURE).edit { prefs ->
            val current = prefs[selectedKey].orEmpty()
            prefs[selectedKey] = if (selected) current + catalogKey else current - catalogKey
        }
    }

    private companion object {
        const val FEATURE = "launcher_catalog_channels"
    }
}
