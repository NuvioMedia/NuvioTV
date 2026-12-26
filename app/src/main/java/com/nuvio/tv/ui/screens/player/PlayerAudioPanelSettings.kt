package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.data.local.PerFileAudioSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Identity of the single file the audio panel settings belong to: the video/episode id when
 * there is one, otherwise the content id (with season/episode when known, so episodes of a
 * series never share a snapshot). Null means there is no stable id and the panel values live
 * only for this playback session.
 */
internal fun audioPanelSettingsKey(
    videoId: String?,
    contentId: String?,
    season: Int?,
    episode: Int?
): String? {
    videoId?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
    val content = contentId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return if (season != null && episode != null) "$content:$season:$episode" else content
}

/**
 * Values a file starts with: its own snapshot when it has one, otherwise the global defaults.
 * Amplification and center mix defaults only apply while the legacy global persist flag is on,
 * night mode always comes from the general settings, and keep-across-sessions always starts
 * off on a file that has no snapshot of its own.
 */
internal fun resolvePerFileAudioSettings(
    snapshot: PerFileAudioSettings?,
    globalNightMode: NightMode,
    globalAudioAmplificationDb: Int,
    globalCenterMixLevelDb: Int,
    globalPersistAudioAmplification: Boolean
): PerFileAudioSettings = snapshot ?: PerFileAudioSettings(
    audioDelayFileAdjustMs = 0,
    audioDelayStreamAdjustMs = 0,
    audioAmplificationDb = if (globalPersistAudioAmplification) {
        globalAudioAmplificationDb.coerceIn(
            AUDIO_AMPLIFICATION_MIN_DB,
            AUDIO_AMPLIFICATION_MAX_DB
        )
    } else {
        AUDIO_AMPLIFICATION_MIN_DB
    },
    centerMixLevelDb = if (globalPersistAudioAmplification) {
        globalCenterMixLevelDb.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    } else {
        0
    },
    nightMode = globalNightMode,
    persistAcrossSessions = false
)

/** Only a file whose keep-across-sessions toggle is on also writes the global defaults. */
internal fun PerFileAudioSettings.shouldWriteGlobalDefaults(): Boolean = persistAcrossSessions

internal fun PlayerRuntimeController.currentAudioPanelSettingsKey(): String? =
    audioPanelSettingsKey(currentVideoId, contentId, currentSeason, currentEpisode)

/**
 * Change detection for the file now playing. This is the snapshot key when there is one;
 * without a stable id nothing is saved, but a different file in the same player session must
 * still not inherit the previous file's panel values, so fall back to what identifies the
 * playback in memory.
 */
internal fun PlayerRuntimeController.currentAudioPanelIdentity(): String =
    currentAudioPanelSettingsKey()
        ?: "session|$contentId|$currentSeason|$currentEpisode|$currentEpisodeTitle|$title"

/** True once the snapshot/defaults for the file now playing have been applied. */
internal fun PlayerRuntimeController.isAudioPanelSettingsActiveForCurrentFile(): Boolean =
    audioPanelSettingsResolved &&
        audioPanelSettingsResolvedIdentity == currentAudioPanelIdentity()

private fun PlayerRuntimeController.currentPerFileAudioSettings(): PerFileAudioSettings {
    val state = _uiState.value
    return PerFileAudioSettings(
        audioDelayFileAdjustMs = audioDelayParts.fileAdjustMs,
        audioDelayStreamAdjustMs = audioDelayParts.streamAdjustMs,
        audioAmplificationDb = state.audioAmplificationDb,
        centerMixLevelDb = state.centerMixLevelDb,
        nightMode = state.nightMode,
        persistAcrossSessions = state.persistAudioAmplification
    )
}

private fun PlayerRuntimeController.applyAudioPanelSettings(settings: PerFileAudioSettings) {
    audioDelayParts = audioDelayParts.withAdjustments(
        fileAdjustMs = settings.audioDelayFileAdjustMs,
        streamAdjustMs = settings.audioDelayStreamAdjustMs
    )
    applyEffectiveAudioDelay()
    _uiState.update { it.copy(persistAudioAmplification = settings.persistAcrossSessions) }
    applyAudioAmplification(settings.audioAmplificationDb)
    applyCenterMixLevel(settings.centerMixLevelDb)
    applyNightMode(settings.nightMode)
}

/**
 * A different file is about to play: drop the previous file's panel values right away and show
 * the defaults until [loadAudioPanelSettingsForCurrentFile] resolves the new file's snapshot.
 */
internal fun PlayerRuntimeController.resetAudioPanelSettingsIfFileChanged() {
    val identity = currentAudioPanelIdentity()
    if (audioPanelSettingsResolvedIdentity == identity) return
    audioPanelSettingsResolved = false
    audioPanelSettingsResolvedKey = currentAudioPanelSettingsKey()
    audioPanelSettingsResolvedIdentity = identity
    audioPanelSettingsUserModified = false
    val globals = currentPlayerSettingsForReport
    applyAudioPanelSettings(
        resolvePerFileAudioSettings(
            snapshot = null,
            globalNightMode = globals.nightMode,
            globalAudioAmplificationDb = globals.audioAmplificationDb,
            globalCenterMixLevelDb = globals.centerMixLevelDb,
            globalPersistAudioAmplification = globals.persistAudioAmplification
        )
    )
}

/**
 * Loads the current file's snapshot (or the defaults) and applies it. Called from
 * preparePlaybackBeforeStart, so the initial file, next-episode autoplay, an episode picked
 * from the panel and a stream switch to another episode all resolve their own values before
 * the player is built, and none of them inherits the previous file's.
 */
internal suspend fun PlayerRuntimeController.loadAudioPanelSettingsForCurrentFile() {
    val key = currentAudioPanelSettingsKey()
    val identity = currentAudioPanelIdentity()
    if (audioPanelSettingsResolved && audioPanelSettingsResolvedIdentity == identity) return
    val snapshot = key?.let { trackPreferenceDataStore.loadPerFileAudioSettings(profileId, it) }
    val globals = playerSettingsDataStore.playerSettings.first()
    // The file changed again, or the user already adjusted the panel, while loading.
    if (currentAudioPanelIdentity() != identity) return
    if (audioPanelSettingsUserModified && audioPanelSettingsResolvedIdentity == identity) return
    audioPanelSettingsResolved = true
    audioPanelSettingsResolvedKey = key
    audioPanelSettingsResolvedIdentity = identity
    audioPanelSettingsUserModified = false
    applyAudioPanelSettings(
        resolvePerFileAudioSettings(
            snapshot = snapshot,
            globalNightMode = globals.nightMode,
            globalAudioAmplificationDb = globals.audioAmplificationDb,
            globalCenterMixLevelDb = globals.centerMixLevelDb,
            globalPersistAudioAmplification = globals.persistAudioAmplification
        )
    )
}

/**
 * Saves the whole panel as the current file's snapshot after any panel change. The global
 * defaults are written only when [writeGlobalDefaults] is set and this file's
 * keep-across-sessions toggle is on; with the toggle off nothing global is touched.
 */
internal fun PlayerRuntimeController.persistAudioPanelSettings(writeGlobalDefaults: Boolean) {
    val key = currentAudioPanelSettingsKey()
    val settings = currentPerFileAudioSettings()
    audioPanelSettingsResolved = true
    audioPanelSettingsResolvedKey = key
    audioPanelSettingsResolvedIdentity = currentAudioPanelIdentity()
    audioPanelSettingsUserModified = true
    scope.launch {
        key?.let { trackPreferenceDataStore.savePerFileAudioSettings(profileId, it, settings) }
        if (writeGlobalDefaults && settings.shouldWriteGlobalDefaults()) {
            playerSettingsDataStore.setGlobalAudioPanelDefaults(
                profileId = profileId,
                audioAmplificationDb = settings.audioAmplificationDb,
                centerMixLevelDb = settings.centerMixLevelDb,
                nightMode = settings.nightMode
            )
        }
    }
}
