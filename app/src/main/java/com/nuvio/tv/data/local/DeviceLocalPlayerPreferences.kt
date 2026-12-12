package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.ui.screens.player.AspectMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class Dv7FelFallbackMode {
    /** Follow the active Dolby Vision Handling mode for both Profile 7 MEL and FEL streams. */
    OFF,
    /** Fall back Profile 7 FEL MKV streams to their HEVC base layer only when HDR10+ metadata is present. */
    HDR10_PLUS_ONLY,
    /** Fall back all Profile 7 FEL MKV streams to their HEVC base layer (preserving HDR10+ if present, otherwise HDR10). */
    ALL_FEL
}

enum class Hdr10PlusToDv81Mode {
    /** Play HDR10+ streams natively without conversion. */
    OFF,
    /** Convert HDR10+ MKV streams to Dolby Vision 8.1 only on Dolby Vision displays without HDR10+ (API 29+). */
    AUTO,
    /** Convert HDR10+ MKV streams to Dolby Vision 8.1 whenever the device and display support Profile 8. */
    ON
}

/**
 * Device-local player preferences that are NOT tied to any profile.
 * These values stay on the device and are never synced across devices or profiles.
 *
 * Currently stores:
 *  - aspectMode  (player aspect ratio mode)
 *  - transparentLetterbox  (true-black bars; device compositor behavior)
 *  - zeroDoviLevel5  (ignore Dolby Vision L5 letterbox offsets; TV/device DV pipeline workaround)
 *  - dv7FelFallbackMode  (device-local DV Profile 7 FEL MKV fallback policy: OFF, HDR10_PLUS_ONLY, ALL_FEL)
 *  - hdr10PlusToDv81Mode  (device-local HDR10+ MKV to Dolby Vision 8.1 conversion: OFF, AUTO, ON)
 *  - tunneledSurfaceFill  (ExoPlayer surface fill while tunneling; does not affect aspectMode)
 *  - playerStatsHudButtonEnabled  (whether stats overlay button is available in stream info)
 *  - playerStatsHudActive  (whether playback stats HUD is turned on by the user)
 *  - releaseDecoderOnBackground  (free the hardware decoder when the app leaves the foreground)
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
    private val dv7FelFallbackModeKey = stringPreferencesKey("dv7_fel_fallback_mode")
    private val hdr10PlusToDv81ModeKey = stringPreferencesKey("hdr10_plus_to_dv81_mode")
    private val tunneledSurfaceFillKey = booleanPreferencesKey("tunneled_surface_fill")
    private val playerStatsHudButtonEnabledKey = booleanPreferencesKey("player_stats_hud_enabled")
    private val playerStatsHudActiveKey = booleanPreferencesKey("player_stats_hud_active")
    private val releaseDecoderOnBackgroundKey = booleanPreferencesKey("release_decoder_on_background")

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

    val dv7FelFallbackMode: Flow<Dv7FelFallbackMode> = store.data.map { prefs ->
        prefs[dv7FelFallbackModeKey]?.let {
            runCatching { Dv7FelFallbackMode.valueOf(it) }.getOrDefault(Dv7FelFallbackMode.OFF)
        } ?: Dv7FelFallbackMode.OFF
    }

    suspend fun setDv7FelFallbackMode(mode: Dv7FelFallbackMode) {
        store.edit { prefs ->
            prefs[dv7FelFallbackModeKey] = mode.name
        }
    }

    val hdr10PlusToDv81Mode: Flow<Hdr10PlusToDv81Mode> = store.data.map { prefs ->
        prefs[hdr10PlusToDv81ModeKey]?.let {
            runCatching { Hdr10PlusToDv81Mode.valueOf(it) }.getOrDefault(Hdr10PlusToDv81Mode.OFF)
        } ?: Hdr10PlusToDv81Mode.OFF
    }

    suspend fun setHdr10PlusToDv81Mode(mode: Hdr10PlusToDv81Mode) {
        store.edit { prefs ->
            prefs[hdr10PlusToDv81ModeKey] = mode.name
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
}
