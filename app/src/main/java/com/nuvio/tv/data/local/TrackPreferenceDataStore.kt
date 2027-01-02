package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrackPreferenceDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "track_preference"
        private const val SUB_TYPE = "sub_type"
        private const val SUB_LANG = "sub_lang"
        private const val SUB_NAME = "sub_name"
        private const val SUB_TRACK_ID = "sub_track_id"
        private const val SUB_IS_FORCED = "sub_is_forced"
        private const val SUB_ADDON_ID = "sub_addon_id"
        private const val SUB_ADDON_URL = "sub_addon_url"
        private const val SUB_ADDON_NAME = "sub_addon_name"
        private const val AUDIO_LANG = "audio_lang"
        private const val AUDIO_NAME = "audio_name"
        private const val AUDIO_TRACK_ID = "audio_track_id"
        // Keyed per-videoId (not per-contentId) so that a delay calibrated for
        // one episode is not blindly reapplied to the next episode where it is
        // almost certainly wrong.
        private const val SUB_DELAY_MS = "sub_delay_ms"
        private const val PLAYBACK_SPEED = "playback_speed"
        // Audio panel snapshot, keyed by the single video/episode it belongs to.
        private const val AUDIO_PANEL_DELAY_FILE_ADJUST_MS = "audio_panel_delay_file_adjust_ms"
        private const val AUDIO_PANEL_DELAY_STREAM_ADJUST_MS = "audio_panel_delay_stream_adjust_ms"
        private const val AUDIO_PANEL_AMPLIFICATION_DB = "audio_panel_amplification_db"
        private const val AUDIO_PANEL_CENTER_MIX_DB = "audio_panel_center_mix_db"
        private const val AUDIO_PANEL_NIGHT_MODE = "audio_panel_night_mode"
        private const val AUDIO_PANEL_PERSIST = "audio_panel_persist_across_sessions"
    }

    private fun store() = factory.get(profileManager.activeProfileId.value, FEATURE)

    private fun store(profileId: Int) = factory.get(profileId, FEATURE)

    private fun key(field: String, contentId: String) =
        stringPreferencesKey("$field|$contentId")

    private fun intKey(field: String, id: String) =
        intPreferencesKey("$field|$id")

    private fun floatKey(field: String, id: String) =
        floatPreferencesKey("$field|$id")

    private fun booleanKey(field: String, id: String) =
        booleanPreferencesKey("$field|$id")

    suspend fun save(contentId: String, pref: PersistedTrackPreference) {
        store().edit { prefs ->
            fun set(field: String, value: String?) {
                val k = key(field, contentId)
                if (value != null) prefs[k] = value else prefs.remove(k)
            }
            set(SUB_TYPE, pref.subtitleType)
            set(SUB_LANG, pref.subtitleLanguage)
            set(SUB_NAME, pref.subtitleName)
            set(SUB_TRACK_ID, pref.subtitleTrackId)
            set(SUB_IS_FORCED, pref.subtitleIsForced?.toString())
            set(SUB_ADDON_ID, pref.addonSubtitleId)
            set(SUB_ADDON_URL, pref.addonSubtitleUrl)
            set(SUB_ADDON_NAME, pref.addonSubtitleAddonName)
            set(AUDIO_LANG, pref.audioLanguage)
            set(AUDIO_NAME, pref.audioName)
            set(AUDIO_TRACK_ID, pref.audioTrackId)
        }
    }

    suspend fun load(contentId: String): PersistedTrackPreference? {
        val prefs = store().data.first()
        val subType = prefs[key(SUB_TYPE, contentId)]
        val audioLang = prefs[key(AUDIO_LANG, contentId)]
        val audioName = prefs[key(AUDIO_NAME, contentId)]
        val audioTrackId = prefs[key(AUDIO_TRACK_ID, contentId)]
        if (
            subType == null &&
            audioLang == null &&
            audioName == null &&
            audioTrackId == null
        ) return null
        return PersistedTrackPreference(
            subtitleType = subType,
            subtitleLanguage = prefs[key(SUB_LANG, contentId)],
            subtitleName = prefs[key(SUB_NAME, contentId)],
            subtitleTrackId = prefs[key(SUB_TRACK_ID, contentId)],
            subtitleIsForced = prefs[key(SUB_IS_FORCED, contentId)]?.toBooleanStrictOrNull(),
            addonSubtitleId = prefs[key(SUB_ADDON_ID, contentId)],
            addonSubtitleUrl = prefs[key(SUB_ADDON_URL, contentId)],
            addonSubtitleAddonName = prefs[key(SUB_ADDON_NAME, contentId)],
            audioLanguage = audioLang,
            audioName = audioName,
            audioTrackId = audioTrackId
        )
    }

    /**
     * Subtitle delay is persisted separately from audio/subtitle track selection
     * because it has different locality: tracks sensibly apply to every episode
     * of a series (same preferred language), but a delay calibrated against one
     * release/encode rarely transfers to the next episode. Keying by videoId
     * scopes the delay to exactly the video it was synced against. See #1063.
     */
    suspend fun saveSubtitleDelayMs(videoId: String, delayMs: Int?) {
        store().edit { prefs ->
            val k = intKey(SUB_DELAY_MS, videoId)
            if (delayMs != null && delayMs != 0) prefs[k] = delayMs else prefs.remove(k)
        }
    }

    suspend fun loadSubtitleDelayMs(videoId: String): Int? {
        return store().data.first()[intKey(SUB_DELAY_MS, videoId)]
    }

    suspend fun savePlaybackSpeed(contentId: String, speed: Float?) {
        store().edit { prefs ->
            val k = floatKey(PLAYBACK_SPEED, contentId)
            if (speed != null && speed != 1f) prefs[k] = speed else prefs.remove(k)
        }
    }

    suspend fun loadPlaybackSpeed(contentId: String): Float? {
        return (store().data.first().asMap()[floatKey(PLAYBACK_SPEED, contentId)] as? Number)?.toFloat()
    }

    /**
     * The whole audio panel (delay adjustment, amplification, center mix, night mode and the
     * keep-across-sessions toggle) saved for one video/episode of one profile. Written in a
     * single edit so a snapshot is never half-updated; the night-mode entry marks its presence.
     */
    suspend fun savePerFileAudioSettings(
        profileId: Int,
        videoKey: String,
        settings: PerFileAudioSettings
    ) {
        store(profileId).edit { prefs ->
            prefs[intKey(AUDIO_PANEL_DELAY_FILE_ADJUST_MS, videoKey)] =
                settings.audioDelayFileAdjustMs
            prefs[intKey(AUDIO_PANEL_DELAY_STREAM_ADJUST_MS, videoKey)] =
                settings.audioDelayStreamAdjustMs
            prefs[intKey(AUDIO_PANEL_AMPLIFICATION_DB, videoKey)] =
                settings.audioAmplificationDb.coerceIn(0, 10)
            prefs[intKey(AUDIO_PANEL_CENTER_MIX_DB, videoKey)] =
                settings.centerMixLevelDb.coerceIn(-10, 30)
            prefs[key(AUDIO_PANEL_NIGHT_MODE, videoKey)] = settings.nightMode.settingValue
            prefs[booleanKey(AUDIO_PANEL_PERSIST, videoKey)] = settings.persistAcrossSessions
        }
    }

    suspend fun loadPerFileAudioSettings(profileId: Int, videoKey: String): PerFileAudioSettings? {
        val prefs = store(profileId).data.first()
        val nightMode = prefs[key(AUDIO_PANEL_NIGHT_MODE, videoKey)] ?: return null
        return PerFileAudioSettings(
            audioDelayFileAdjustMs = prefs[intKey(AUDIO_PANEL_DELAY_FILE_ADJUST_MS, videoKey)] ?: 0,
            audioDelayStreamAdjustMs =
                prefs[intKey(AUDIO_PANEL_DELAY_STREAM_ADJUST_MS, videoKey)] ?: 0,
            audioAmplificationDb =
                (prefs[intKey(AUDIO_PANEL_AMPLIFICATION_DB, videoKey)] ?: 0).coerceIn(0, 10),
            centerMixLevelDb =
                (prefs[intKey(AUDIO_PANEL_CENTER_MIX_DB, videoKey)] ?: 0).coerceIn(-10, 30),
            nightMode = NightMode.fromSettingValue(nightMode),
            persistAcrossSessions = prefs[booleanKey(AUDIO_PANEL_PERSIST, videoKey)] ?: false
        )
    }
}

/**
 * Audio panel values belonging to a single file. The delay is stored as the user's adjustment
 * on top of the per-route device delay and the stream hint, never as an absolute total, so a
 * route or hint change still shifts the total by that component alone.
 */
data class PerFileAudioSettings(
    val audioDelayFileAdjustMs: Int = 0,
    val audioDelayStreamAdjustMs: Int = 0,
    val audioAmplificationDb: Int = 0,
    val centerMixLevelDb: Int = 0,
    val nightMode: NightMode = NightMode.OFF,
    val persistAcrossSessions: Boolean = false
)

data class PersistedTrackPreference(
    val subtitleType: String?,
    val subtitleLanguage: String?,
    val subtitleName: String?,
    val subtitleTrackId: String?,
    val subtitleIsForced: Boolean? = null,
    val addonSubtitleId: String?,
    val addonSubtitleUrl: String?,
    val addonSubtitleAddonName: String?,
    val audioLanguage: String?,
    val audioName: String?,
    val audioTrackId: String?
)

internal fun PersistedTrackPreference.toTrackPreference(): com.nuvio.tv.ui.screens.player.PlayerRuntimeController.TrackPreference? {
    val audio = if (audioLanguage != null || audioName != null || audioTrackId != null) {
        com.nuvio.tv.ui.screens.player.PlayerRuntimeController.RememberedTrackSelection(
            language = audioLanguage,
            name = audioName,
            trackId = audioTrackId
        )
    } else null

    val subtitle = when (subtitleType) {
        "INTERNAL" -> com.nuvio.tv.ui.screens.player.PlayerRuntimeController.RememberedSubtitleSelection.Internal(
            track = com.nuvio.tv.ui.screens.player.PlayerRuntimeController.RememberedTrackSelection(
                language = subtitleLanguage,
                name = subtitleName,
                trackId = subtitleTrackId,
                isForcedHint = subtitleIsForced
            )
        )
        "ADDON" -> com.nuvio.tv.ui.screens.player.PlayerRuntimeController.RememberedSubtitleSelection.Addon(
            id = addonSubtitleId ?: "",
            url = addonSubtitleUrl ?: "",
            language = subtitleLanguage ?: "",
            addonName = addonSubtitleAddonName ?: ""
        )
        "DISABLED" -> com.nuvio.tv.ui.screens.player.PlayerRuntimeController.RememberedSubtitleSelection.Disabled
        else -> null
    }

    if (audio == null && subtitle == null) return null
    return com.nuvio.tv.ui.screens.player.PlayerRuntimeController.TrackPreference(
        audio = audio,
        subtitle = subtitle
    )
}
