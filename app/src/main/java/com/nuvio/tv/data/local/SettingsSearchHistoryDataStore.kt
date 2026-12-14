package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists recently opened Settings Search entry keys per profile.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsSearchHistoryDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        internal const val FEATURE = "settings_search_history"
        internal const val DEFAULT_MAX_RECENT_ENTRIES = 8
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val gson = Gson()
    private val recentEntryKeysKey = stringPreferencesKey("recent_entry_keys")

    val recentEntryKeys: Flow<List<String>> = profileManager.activeProfileId.flatMapLatest { profileId ->
        factory.get(profileId, FEATURE).data.map { prefs ->
            parseRecentEntryKeys(prefs[recentEntryKeysKey])
        }
    }

    suspend fun recordOpenedEntry(
        entryKey: String,
        maxItems: Int = DEFAULT_MAX_RECENT_ENTRIES
    ) {
        val normalized = entryKey.trim()
        if (normalized.isEmpty()) return

        val clampedMax = maxItems.coerceAtLeast(1)
        store().edit { prefs ->
            val current = parseRecentEntryKeys(prefs[recentEntryKeysKey])
            val updated = buildList {
                add(normalized)
                addAll(current.filterNot { existing -> existing == normalized })
            }.take(clampedMax)
            prefs[recentEntryKeysKey] = gson.toJson(updated)
        }
    }

    suspend fun clearRecentEntries() {
        store().edit { prefs ->
            prefs.remove(recentEntryKeysKey)
        }
    }

    private fun parseRecentEntryKeys(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<String>>() {}.type
            val parsed = gson.fromJson<List<String>>(raw, type).orEmpty()
            normalizeRecentEntryKeys(parsed)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun normalizeRecentEntryKeys(items: List<String>): List<String> {
        val seen = linkedSetOf<String>()
        return items.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { key -> seen.add(key) }
            .toList()
    }
}
