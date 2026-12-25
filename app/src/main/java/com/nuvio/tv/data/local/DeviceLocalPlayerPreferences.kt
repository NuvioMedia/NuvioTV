package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.ui.screens.player.AspectMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Device-local player preferences that are NOT tied to any profile.
 * These values stay on the device and are never synced across devices or profiles.
 *
 * Currently stores:
 *  - aspectMode  (player aspect ratio mode)
 *  - transparentLetterbox  (true-black bars; device compositor behavior)
 *  - zeroDoviLevel5  (ignore Dolby Vision L5 letterbox offsets; TV/device DV pipeline workaround)
 *  - tunneledSurfaceFill  (ExoPlayer surface fill while tunneling; does not affect aspectMode)
 *  - playerStatsHudButtonEnabled  (whether stats overlay button is available in stream info)
 *  - playerStatsHudActive  (whether playback stats HUD is turned on by the user)
 *  - releaseDecoderOnBackground  (free the hardware decoder when the app leaves the foreground)
 *  - playbackExpandedSections  (which Playback settings sections the user left expanded)
 */
@Singleton
class DeviceLocalPlayerPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
            androidx.datastore.preferences.core.emptyPreferences()
        }
    ) {
        context.preferencesDataStoreFile("device_local_player_prefs")
    }

    private val aspectModeKey = stringPreferencesKey("aspect_mode")
    private val transparentLetterboxKey = booleanPreferencesKey("transparent_letterbox")
    private val zeroDoviLevel5Key = booleanPreferencesKey("zero_dovi_level5")
    private val tunneledSurfaceFillKey = booleanPreferencesKey("tunneled_surface_fill")
    private val playerStatsHudButtonEnabledKey = booleanPreferencesKey("player_stats_hud_enabled")
    private val playerStatsHudActiveKey = booleanPreferencesKey("player_stats_hud_active")
    private val releaseDecoderOnBackgroundKey = booleanPreferencesKey("release_decoder_on_background")
    private val playbackExpandedSectionsKey = stringSetPreferencesKey("playback_expanded_sections")

    val aspectMode: Flow<AspectMode> = store.data.map { prefs ->
        prefs[aspectModeKey]?.let {
            runCatching { AspectMode.valueOf(it) }.getOrDefault(AspectMode.ORIGINAL)
        } ?: AspectMode.ORIGINAL
    }

    suspend fun setAspectMode(mode: AspectMode) {
        store.edit { prefs ->
            prefs[aspectModeKey] = mode.name
        }
    }

    val transparentLetterbox: Flow<Boolean> = store.data.map { prefs ->
        prefs[transparentLetterboxKey] ?: false
    }

    suspend fun setTransparentLetterbox(enabled: Boolean) {
        store.edit { prefs ->
            prefs[transparentLetterboxKey] = enabled
        }
    }

    val zeroDoviLevel5: Flow<Boolean> = store.data.map { prefs ->
        prefs[zeroDoviLevel5Key] ?: false
    }

    suspend fun setZeroDoviLevel5(enabled: Boolean) {
        store.edit { prefs ->
            prefs[zeroDoviLevel5Key] = enabled
        }
    }

    val tunneledSurfaceFill: Flow<Boolean> = store.data.map { prefs ->
        prefs[tunneledSurfaceFillKey] ?: false
    }

    suspend fun setTunneledSurfaceFill(fill: Boolean) {
        store.edit { prefs ->
            prefs[tunneledSurfaceFillKey] = fill
        }
    }

    val playerStatsHudButtonEnabled: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudButtonEnabledKey] ?: false
    }

    /**
     * Alias for [playerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    val playerStatsHudEnabled: Flow<Boolean> = playerStatsHudButtonEnabled

    val playerStatsHudActive: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudActiveKey] ?: false
    }

    suspend fun setPlayerStatsHudButtonEnabled(enabled: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudButtonEnabledKey] = enabled
            if (!enabled) {
                // Disabling advanced setting option will disable HUD regardless of previous state
                prefs[playerStatsHudActiveKey] = false
            }
        }
    }

    /**
     * Alias for [setPlayerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    suspend fun setPlayerStatsHudEnabled(enabled: Boolean) {
        setPlayerStatsHudButtonEnabled(enabled)
    }

    suspend fun setPlayerStatsHudActive(active: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudActiveKey] = active
        }
    }

    val releaseDecoderOnBackground: Flow<Boolean> = store.data.map { prefs ->
        prefs[releaseDecoderOnBackgroundKey] ?: false
    }

    suspend fun setReleaseDecoderOnBackground(enabled: Boolean) {
        store.edit { prefs ->
            prefs[releaseDecoderOnBackgroundKey] = enabled
        }
    }

    val playbackExpandedSections: Flow<Set<String>> = store.data.map { prefs ->
        prefs[playbackExpandedSectionsKey] ?: emptySet()
    }

    suspend fun togglePlaybackExpandedSection(section: String) {
        store.edit { prefs ->
            val current = prefs[playbackExpandedSectionsKey] ?: emptySet()
            val updated = if (section in current) current - section else current + section
            if (updated.isEmpty()) {
                prefs.remove(playbackExpandedSectionsKey)
            } else {
                prefs[playbackExpandedSectionsKey] = updated
            }
        }
    }
}
