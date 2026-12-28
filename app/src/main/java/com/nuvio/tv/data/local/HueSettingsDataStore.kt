package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.domain.model.HueArea
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerAction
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
            if (trigger == HueTrigger.PLAY) preferences.migrateLegacyHueStartTrigger()
            preferences[hueTriggerEnabledKey(trigger)] = true
            preferences[hueTriggerActionKey(trigger)] = HueTriggerAction.SCENE.storageKey
            preferences[hueTriggerSceneIdKey(trigger)] = scene.id
            preferences[hueTriggerSceneNameKey(trigger)] = scene.name
            preferences.remove(hueTriggerGroupIdKey(trigger))
            preferences.remove(hueTriggerGroupNameKey(trigger))
        }
    }

    suspend fun selectTriggerTurnOff(trigger: HueTrigger, area: HueArea) {
        val groupedLightId = area.groupedLightId?.takeIf { it.isNotBlank() } ?: return
        store.edit { preferences ->
            if (trigger == HueTrigger.PLAY) preferences.migrateLegacyHueStartTrigger()
            preferences[hueTriggerEnabledKey(trigger)] = true
            preferences[hueTriggerActionKey(trigger)] = HueTriggerAction.TURN_OFF.storageKey
            preferences[hueTriggerGroupIdKey(trigger)] = groupedLightId
            preferences[hueTriggerGroupNameKey(trigger)] = area.name
            preferences.remove(hueTriggerSceneIdKey(trigger))
            preferences.remove(hueTriggerSceneNameKey(trigger))
        }
    }

    suspend fun disableTrigger(trigger: HueTrigger) {
        store.edit { preferences ->
            if (trigger == HueTrigger.PLAY) preferences.migrateLegacyHueStartTrigger()
            preferences[hueTriggerEnabledKey(trigger)] = false
        }
    }

    suspend fun setTriggerTransitionMs(trigger: HueTrigger, transitionMs: Int) {
        store.edit { preferences ->
            if (trigger == HueTrigger.PLAY) preferences.migrateLegacyHueStartTrigger()
            preferences[hueTriggerTransitionKey(trigger)] =
                transitionMs.coerceIn(HueSettings.MIN_TRANSITION_MS, HueSettings.MAX_TRANSITION_MS)
        }
    }

    suspend fun updateSchedule(transform: (HueScheduleSettings) -> HueScheduleSettings) {
        store.edit { preferences ->
            val updated = transform(hueSettingsFromPreferences(preferences).schedule).normalized()
            preferences[hueScheduleModeKey] = updated.mode.storageKey
            preferences[hueScheduleStartMinutesKey] = updated.startMinutes
            preferences[hueScheduleEndMinutesKey] = updated.endMinutes
            preferences[hueScheduleMorningMinutesKey] = updated.morningMinutes
            preferences[hueScheduleSunsetOffsetMinutesKey] = updated.sunsetOffsetMinutes
            preferences[hueScheduleActivateDuringPlaybackKey] = updated.activateDuringPlayback
            preferences[hueScheduleSkipWindowWhenLightOnKey] = updated.skipWindowWhenLightOn
        }
    }

    suspend fun updateMediaSettings(transform: (HueMediaSettings) -> HueMediaSettings) {
        store.edit { preferences ->
            val updated = transform(hueSettingsFromPreferences(preferences).media).normalized()
            preferences[hueMediaMoviesEnabledKey] = updated.moviesEnabled
            preferences[hueMediaShowsEnabledKey] = updated.showsEnabled
            preferences[hueMediaOtherEnabledKey] = updated.otherEnabled
            preferences[hueMediaMinDurationMinutesKey] = updated.minDurationMinutes
        }
    }
}

internal fun hueSettingsFromPreferences(preferences: Preferences): HueSettings {
    val triggers = HueTrigger.entries.associateWith { trigger ->
        val configured = hueTriggerSettingsFromPreferences(
            preferences = preferences,
            trigger = trigger,
            storageKey = trigger.storageKey
        )
        if (trigger == HueTrigger.PLAY && !configured.enabled) {
            val legacyStart = hueTriggerSettingsFromPreferences(
                preferences = preferences,
                trigger = trigger,
                storageKey = LEGACY_START_TRIGGER_KEY
            )
            if (legacyStart.enabled) legacyStart else configured
        } else {
            configured
        }
    }
    return HueSettings(
        bridgeIp = preferences[hueBridgeIpKey]?.trim().orEmpty(),
        appKey = preferences[hueAppKeyKey]?.trim().orEmpty(),
        triggers = triggers,
        schedule = HueScheduleSettings(
            mode = HueScheduleMode.fromStorage(preferences[hueScheduleModeKey]),
            startMinutes = preferences[hueScheduleStartMinutesKey]
                ?: HueScheduleSettings.DEFAULT_START_MINUTES,
            endMinutes = preferences[hueScheduleEndMinutesKey]
                ?: HueScheduleSettings.DEFAULT_END_MINUTES,
            morningMinutes = preferences[hueScheduleMorningMinutesKey]
                ?: HueScheduleSettings.DEFAULT_MORNING_MINUTES,
            sunsetOffsetMinutes = preferences[hueScheduleSunsetOffsetMinutesKey]
                ?: HueScheduleSettings.DEFAULT_SUNSET_OFFSET_MINUTES,
            activateDuringPlayback = preferences[hueScheduleActivateDuringPlaybackKey] ?: true,
            skipWindowWhenLightOn = preferences[hueScheduleSkipWindowWhenLightOnKey] ?: false
        ).normalized(),
        media = HueMediaSettings(
            moviesEnabled = preferences[hueMediaMoviesEnabledKey] ?: true,
            showsEnabled = preferences[hueMediaShowsEnabledKey] ?: true,
            otherEnabled = preferences[hueMediaOtherEnabledKey] ?: true,
            minDurationMinutes = preferences[hueMediaMinDurationMinutesKey] ?: 0
        ).normalized()
    )
}

private fun hueTriggerSettingsFromPreferences(
    preferences: Preferences,
    trigger: HueTrigger,
    storageKey: String
): HueTriggerSettings {
    val action = HueTriggerAction.fromStorage(preferences[hueTriggerActionKey(storageKey)])
    val sceneId = preferences[hueTriggerSceneIdKey(storageKey)]?.takeIf { it.isNotBlank() }
    val groupId = preferences[hueTriggerGroupIdKey(storageKey)]?.takeIf { it.isNotBlank() }
    val hasTarget = when (action) {
        HueTriggerAction.SCENE -> sceneId != null
        HueTriggerAction.TURN_OFF -> groupId != null
    }
    return HueTriggerSettings(
        enabled = (preferences[hueTriggerEnabledKey(storageKey)] ?: false) && hasTarget,
        action = action,
        sceneId = sceneId,
        sceneName = preferences[hueTriggerSceneNameKey(storageKey)]?.takeIf { it.isNotBlank() },
        targetGroupId = groupId,
        targetGroupName = preferences[hueTriggerGroupNameKey(storageKey)]?.takeIf { it.isNotBlank() },
        transitionMs = (preferences[hueTriggerTransitionKey(storageKey)]
            ?: HueSettings.defaultTransitionMs(trigger))
            .coerceIn(HueSettings.MIN_TRANSITION_MS, HueSettings.MAX_TRANSITION_MS)
    )
}

/**
 * Older prototypes stored the first-play trigger under a separate `start` key. The merged Play
 * trigger keeps using `play`; the first write to Play copies an active legacy Start action across
 * (unless Play is already enabled) and removes the stale Start keys.
 */
internal fun MutablePreferences.migrateLegacyHueStartTrigger() {
    val play = hueTriggerSettingsFromPreferences(
        preferences = this,
        trigger = HueTrigger.PLAY,
        storageKey = HueTrigger.PLAY.storageKey
    )
    if (!play.enabled) {
        val legacyStart = hueTriggerSettingsFromPreferences(
            preferences = this,
            trigger = HueTrigger.PLAY,
            storageKey = LEGACY_START_TRIGGER_KEY
        )
        if (legacyStart.enabled) {
            this[hueTriggerEnabledKey(HueTrigger.PLAY)] = true
            this[hueTriggerActionKey(HueTrigger.PLAY)] = legacyStart.action.storageKey
            putOrRemove(hueTriggerSceneIdKey(HueTrigger.PLAY), legacyStart.sceneId)
            putOrRemove(hueTriggerSceneNameKey(HueTrigger.PLAY), legacyStart.sceneName)
            putOrRemove(hueTriggerGroupIdKey(HueTrigger.PLAY), legacyStart.targetGroupId)
            putOrRemove(hueTriggerGroupNameKey(HueTrigger.PLAY), legacyStart.targetGroupName)
            this[hueTriggerTransitionKey(HueTrigger.PLAY)] = legacyStart.transitionMs
        }
    }
    val legacy = LEGACY_START_TRIGGER_KEY
    remove(hueTriggerEnabledKey(legacy))
    remove(hueTriggerActionKey(legacy))
    remove(hueTriggerSceneIdKey(legacy))
    remove(hueTriggerSceneNameKey(legacy))
    remove(hueTriggerGroupIdKey(legacy))
    remove(hueTriggerGroupNameKey(legacy))
    remove(hueTriggerTransitionKey(legacy))
}

private fun <T> MutablePreferences.putOrRemove(key: Preferences.Key<T>, value: T?) {
    if (value == null) remove(key) else this[key] = value
}

private const val FILE_NAME = "hue_settings"
private const val KEY_PREFIX = "hue_"
private const val TRIGGER_PREFIX = "hue_trigger_"
private const val LEGACY_START_TRIGGER_KEY = "start"

internal val hueBridgeIpKey = stringPreferencesKey("${KEY_PREFIX}bridge_ip")
internal val hueAppKeyKey = stringPreferencesKey("${KEY_PREFIX}app_key")
internal fun hueTriggerEnabledKey(trigger: HueTrigger) = hueTriggerEnabledKey(trigger.storageKey)
internal fun hueTriggerEnabledKey(storageKey: String) =
    booleanPreferencesKey("${TRIGGER_PREFIX}${storageKey}_enabled")
internal fun hueTriggerActionKey(trigger: HueTrigger) = hueTriggerActionKey(trigger.storageKey)
internal fun hueTriggerActionKey(storageKey: String) =
    stringPreferencesKey("${TRIGGER_PREFIX}${storageKey}_action")
internal fun hueTriggerSceneIdKey(trigger: HueTrigger) = hueTriggerSceneIdKey(trigger.storageKey)
internal fun hueTriggerSceneIdKey(storageKey: String) =
    stringPreferencesKey("${TRIGGER_PREFIX}${storageKey}_scene_id")
internal fun hueTriggerSceneNameKey(trigger: HueTrigger) = hueTriggerSceneNameKey(trigger.storageKey)
internal fun hueTriggerSceneNameKey(storageKey: String) =
    stringPreferencesKey("${TRIGGER_PREFIX}${storageKey}_scene_name")
internal fun hueTriggerGroupIdKey(trigger: HueTrigger) = hueTriggerGroupIdKey(trigger.storageKey)
internal fun hueTriggerGroupIdKey(storageKey: String) =
    stringPreferencesKey("${TRIGGER_PREFIX}${storageKey}_group_id")
internal fun hueTriggerGroupNameKey(trigger: HueTrigger) = hueTriggerGroupNameKey(trigger.storageKey)
internal fun hueTriggerGroupNameKey(storageKey: String) =
    stringPreferencesKey("${TRIGGER_PREFIX}${storageKey}_group_name")
internal fun hueTriggerTransitionKey(trigger: HueTrigger) = hueTriggerTransitionKey(trigger.storageKey)
internal fun hueTriggerTransitionKey(storageKey: String) =
    intPreferencesKey("${TRIGGER_PREFIX}${storageKey}_transition_ms")

internal val hueScheduleModeKey = stringPreferencesKey("${KEY_PREFIX}schedule_mode")
internal val hueScheduleStartMinutesKey = intPreferencesKey("${KEY_PREFIX}schedule_start_minutes")
internal val hueScheduleEndMinutesKey = intPreferencesKey("${KEY_PREFIX}schedule_end_minutes")
internal val hueScheduleMorningMinutesKey = intPreferencesKey("${KEY_PREFIX}schedule_morning_minutes")
internal val hueScheduleSunsetOffsetMinutesKey =
    intPreferencesKey("${KEY_PREFIX}schedule_sunset_offset_minutes")
internal val hueScheduleActivateDuringPlaybackKey =
    booleanPreferencesKey("${KEY_PREFIX}schedule_activate_during_playback")
internal val hueScheduleSkipWindowWhenLightOnKey =
    booleanPreferencesKey("${KEY_PREFIX}schedule_skip_when_light_on")

internal val hueMediaMoviesEnabledKey = booleanPreferencesKey("${KEY_PREFIX}media_movies_enabled")
internal val hueMediaShowsEnabledKey = booleanPreferencesKey("${KEY_PREFIX}media_shows_enabled")
internal val hueMediaOtherEnabledKey = booleanPreferencesKey("${KEY_PREFIX}media_other_enabled")
internal val hueMediaMinDurationMinutesKey = intPreferencesKey("${KEY_PREFIX}media_min_duration_minutes")
