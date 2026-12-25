package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Device-local Philips Hue configuration shared by every profile on this TV.
 *
 * The bridge application key stays on the device and is intentionally kept out of profile sync.
 */
@Singleton
class HueSettingsDataStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
    ) {
        context.preferencesDataStoreFile(FILE_NAME)
    }

    val settings: Flow<HueSettings> = store.data.map(::hueSettingsFromPreferences)

    suspend fun saveBridge(bridgeIp: String, appKey: String) {
        store.edit { preferences ->
            preferences[hueBridgeIpKey] = bridgeIp.trim()
            preferences[hueAppKeyKey] = appKey.trim()
        }
    }

    suspend fun clearAll() {
        store.edit { it.clear() }
    }

    suspend fun selectTriggerScene(trigger: HueTrigger, scene: HueScene) {
        store.edit { preferences ->
            preferences[hueTriggerEnabledKey(trigger)] = true
            preferences[hueTriggerSceneIdKey(trigger)] = scene.id
            preferences[hueTriggerSceneNameKey(trigger)] = scene.name
        }
    }

    suspend fun disableTrigger(trigger: HueTrigger) {
        store.edit { preferences ->
            preferences[hueTriggerEnabledKey(trigger)] = false
        }
    }

    suspend fun setTriggerTransitionMs(trigger: HueTrigger, transitionMs: Int) {
        store.edit { preferences ->
            preferences[hueTriggerTransitionKey(trigger)] =
                transitionMs.coerceIn(HueSettings.MIN_TRANSITION_MS, HueSettings.MAX_TRANSITION_MS)
        }
    }
}

internal fun hueSettingsFromPreferences(preferences: Preferences): HueSettings {
    val triggers = HueTrigger.entries.associateWith { trigger ->
        val sceneId = preferences[hueTriggerSceneIdKey(trigger)]?.takeIf { it.isNotBlank() }
        HueTriggerSettings(
            enabled = (preferences[hueTriggerEnabledKey(trigger)] ?: false) && sceneId != null,
            sceneId = sceneId,
            sceneName = preferences[hueTriggerSceneNameKey(trigger)]?.takeIf { it.isNotBlank() },
            transitionMs = (preferences[hueTriggerTransitionKey(trigger)]
                ?: HueSettings.defaultTransitionMs(trigger))
                .coerceIn(HueSettings.MIN_TRANSITION_MS, HueSettings.MAX_TRANSITION_MS)
        )
    }
    return HueSettings(
        bridgeIp = preferences[hueBridgeIpKey]?.trim().orEmpty(),
        appKey = preferences[hueAppKeyKey]?.trim().orEmpty(),
        triggers = triggers
    )
}

private const val FILE_NAME = "hue_settings"
private const val KEY_PREFIX = "hue_"
private const val TRIGGER_PREFIX = "hue_trigger_"

internal val hueBridgeIpKey = stringPreferencesKey("${KEY_PREFIX}bridge_ip")
internal val hueAppKeyKey = stringPreferencesKey("${KEY_PREFIX}app_key")
internal fun hueTriggerEnabledKey(trigger: HueTrigger) =
    booleanPreferencesKey("${TRIGGER_PREFIX}${trigger.storageKey}_enabled")
internal fun hueTriggerSceneIdKey(trigger: HueTrigger) =
    stringPreferencesKey("${TRIGGER_PREFIX}${trigger.storageKey}_scene_id")
internal fun hueTriggerSceneNameKey(trigger: HueTrigger) =
    stringPreferencesKey("${TRIGGER_PREFIX}${trigger.storageKey}_scene_name")
internal fun hueTriggerTransitionKey(trigger: HueTrigger) =
    intPreferencesKey("${TRIGGER_PREFIX}${trigger.storageKey}_transition_ms")
