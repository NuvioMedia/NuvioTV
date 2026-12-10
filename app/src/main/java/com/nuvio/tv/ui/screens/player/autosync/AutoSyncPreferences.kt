package com.nuvio.tv.ui.screens.player.autosync

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * AutoSync-owned preferences.
 *
 * Kept outside PlayerSettingsDataStore on purpose: upstream NuvioTV settings architecture does not
 * need new fields, migrations, or constructor wiring just for this fork feature.
 */
internal object AutoSyncPreferences {
    private const val PREFS_NAME = "nuvio_tv_autosync"
    private const val KEY_ENABLED = "automatic_subtitle_sync_enabled"
    private const val KEY_AGGRESSIVE_MODE = "automatic_subtitle_sync_aggressive_mode"
    private const val KEY_SYNC_TOLERANCE_MS = "automatic_subtitle_sync_tolerance_ms"
    private const val KEY_OSD_ENABLED = "automatic_subtitle_sync_osd_enabled"
    private const val KEY_OSD_TRANSPARENCY = "automatic_subtitle_sync_osd_transparency"
    private const val KEY_OSD_DOT_ONLY = "automatic_subtitle_sync_osd_dot_only"

    private val lock = Any()
    @Volatile private var initialized = false
    private var lastStartupSessionKey: Int? = null
    private var lastStartupPlaybackKey: String? = null

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** [enabled] as Compose state, so the settings list can show the dependent rows only when on. */
    private val _enabledState = mutableStateOf(true)
    val enabledState: State<Boolean> get() = _enabledState

    /** Thorough search: stop only on a stronger match; the applied match is gated the same. */
    private val _aggressiveMode = MutableStateFlow(true)
    val aggressiveMode: StateFlow<Boolean> = _aggressiveMode.asStateFlow()

    /** Keep the original timing when the needed correction is at most this; 0 disables it. */
    val syncToleranceOptionsMs = listOf(0, 100, 200, 300, 400, 500)
    private const val DEFAULT_SYNC_TOLERANCE_MS = 300
    private val _syncToleranceMs = MutableStateFlow(DEFAULT_SYNC_TOLERANCE_MS)
    val syncToleranceMs: StateFlow<Int> = _syncToleranceMs.asStateFlow()

    /** Show the AutoSync status on the video while playing, not only in the subtitle panel. */
    private val _osdEnabled = MutableStateFlow(false)
    val osdEnabled: StateFlow<Boolean> = _osdEnabled.asStateFlow()

    /** Transparency of the on-video status in percent; capped below 100 so it never vanishes. */
    const val OSD_TRANSPARENCY_MAX = 90
    const val OSD_TRANSPARENCY_STEP = 10
    private val _osdTransparency = MutableStateFlow(0)
    val osdTransparency: StateFlow<Int> = _osdTransparency.asStateFlow()

    /** Show the on-video status as a coloured dot instead of icon and text. */
    private val _osdDotOnly = MutableStateFlow(false)
    val osdDotOnly: StateFlow<Boolean> = _osdDotOnly.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _enabled.value = prefs.getBoolean(KEY_ENABLED, true)
            _enabledState.value = _enabled.value
            _aggressiveMode.value = prefs.getBoolean(KEY_AGGRESSIVE_MODE, true)
            _syncToleranceMs.value = prefs.getInt(KEY_SYNC_TOLERANCE_MS, DEFAULT_SYNC_TOLERANCE_MS)
                .takeIf { it in syncToleranceOptionsMs } ?: DEFAULT_SYNC_TOLERANCE_MS
            _osdEnabled.value = prefs.getBoolean(KEY_OSD_ENABLED, false)
            _osdTransparency.value = prefs.getInt(KEY_OSD_TRANSPARENCY, 0).coerceIn(0, OSD_TRANSPARENCY_MAX)
            _osdDotOnly.value = prefs.getBoolean(KEY_OSD_DOT_ONLY, false)
            initialized = true
        }
    }

    fun isEnabled(context: Context): Boolean {
        ensureLoaded(context)
        return _enabled.value
    }

    fun setAggressiveMode(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        if (_aggressiveMode.value == enabled) return
        _aggressiveMode.value = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AGGRESSIVE_MODE, enabled)
            .apply()
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        if (_enabled.value == enabled) return
        _enabled.value = enabled
        _enabledState.value = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun setSyncToleranceMs(context: Context, toleranceMs: Int) {
        ensureLoaded(context)
        if (toleranceMs !in syncToleranceOptionsMs || _syncToleranceMs.value == toleranceMs) return
        _syncToleranceMs.value = toleranceMs
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SYNC_TOLERANCE_MS, toleranceMs)
            .apply()
    }

    fun setOsdEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        if (_osdEnabled.value == enabled) return
        _osdEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_OSD_ENABLED, enabled).apply()
    }

    fun setOsdTransparency(context: Context, percent: Int) {
        ensureLoaded(context)
        val value = percent.coerceIn(0, OSD_TRANSPARENCY_MAX)
        if (_osdTransparency.value == value) return
        _osdTransparency.value = value
        prefs(context).edit().putInt(KEY_OSD_TRANSPARENCY, value).apply()
    }

    fun setOsdDotOnly(context: Context, dotOnly: Boolean) {
        ensureLoaded(context)
        if (_osdDotOnly.value == dotOnly) return
        _osdDotOnly.value = dotOnly
        prefs(context).edit().putBoolean(KEY_OSD_DOT_ONLY, dotOnly).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun claimStartupRun(sessionKey: Int, playbackKey: String): Boolean {
        synchronized(lock) {
            if (!_enabled.value) return false
            if (
                lastStartupSessionKey == sessionKey &&
                lastStartupPlaybackKey == playbackKey
            ) {
                return false
            }
            lastStartupSessionKey = sessionKey
            lastStartupPlaybackKey = playbackKey
            return true
        }
    }
}
