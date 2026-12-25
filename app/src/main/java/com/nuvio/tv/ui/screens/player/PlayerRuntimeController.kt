package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.repository.AddonEventDispatcher
import com.nuvio.tv.data.repository.AddonPlayerAction
import com.nuvio.tv.data.repository.AddonPlayerEventTarget
import android.app.Activity
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import com.nuvio.tv.core.player.BitrateAwareLoadControl
import com.nuvio.tv.core.player.LastPlaybackDiagnostics
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackContext
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackProgressStore
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackSessionStore
import com.nuvio.tv.core.cloud.CloudLibraryRepository
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleCoordinator
import com.nuvio.tv.core.torrent.TorrentService
import com.nuvio.tv.data.local.AutoSkipSegmentType
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.MpvHardwareDecodeMode
import com.nuvio.tv.data.local.NextEpisodeThresholdMode
import com.nuvio.tv.data.local.AudioDelayRouteDataStore
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.core.streams.StreamBadgeMatcher
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.BingeGroupCacheDataStore
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.mediaserver.ServerPlayback
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.repository.ParentalGuideRepository
import com.nuvio.tv.data.repository.PlaybackIssueErrorInput
import com.nuvio.tv.data.repository.PlaybackIssueReportRepository
import com.nuvio.tv.data.repository.SkipIntroRepository
import com.nuvio.tv.data.repository.SkipInterval
import com.nuvio.tv.data.repository.EpisodeMappingEntry
import com.nuvio.tv.data.repository.TraktEpisodeMappingService
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.nuvio.tv.core.util.withAppLocale
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class PlayerRuntimeController(
    context: Context,
    internal val watchProgressRepository: WatchProgressRepository,
    internal val metaRepository: MetaRepository,
    internal val streamRepository: StreamRepository,
    internal val addonRepository: AddonRepository,
    internal val pluginManager: PluginManager,
    internal val subtitleRepository: com.nuvio.tv.domain.repository.SubtitleRepository,
    internal val parentalGuideRepository: ParentalGuideRepository,
    internal val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    internal val addonEventDispatcher: AddonEventDispatcher,
    internal val traktEpisodeMappingService: TraktEpisodeMappingService,
    internal val skipIntroRepository: SkipIntroRepository,
    internal val playerSettingsDataStore: PlayerSettingsDataStore,
    internal val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    internal val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    internal val streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    internal val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    internal val layoutPreferenceDataStore: com.nuvio.tv.data.local.LayoutPreferenceDataStore,
    internal val episodeShufflePlayback: com.nuvio.tv.core.player.EpisodeShufflePlayback,
    internal val watchedItemsPreferences: com.nuvio.tv.data.local.WatchedItemsPreferences,
    internal val trackPreferenceDataStore: com.nuvio.tv.data.local.TrackPreferenceDataStore,
    internal val audioDelayRouteDataStore: AudioDelayRouteDataStore,
    internal val torrentService: TorrentService,
    internal val torrentSettings: com.nuvio.tv.core.torrent.TorrentSettings,
    internal val tmdbService: com.nuvio.tv.core.tmdb.TmdbService,
    internal val tmdbMetadataService: com.nuvio.tv.core.tmdb.TmdbMetadataService,
    internal val tmdbSettingsDataStore: com.nuvio.tv.data.local.TmdbSettingsDataStore,
    internal val directDebridResolver: DirectDebridResolver,
    internal val youTubeStreamResolver: com.nuvio.tv.core.streams.YouTubeStreamResolver,
    internal val directDebridStreamPreparer: DirectDebridStreamPreparer,
    internal val cloudLibraryRepository: CloudLibraryRepository,
    internal val cloudPlaybackProgressStore: CloudLibraryPlaybackProgressStore,
    internal val cloudPlaybackSessionStore: CloudLibraryPlaybackSessionStore,
    internal val streamBadgePresentation: com.nuvio.tv.core.streams.StreamBadgePresentation,
    internal val playbackIssueReportRepository: PlaybackIssueReportRepository,
    internal val tvRecommendationManager: com.nuvio.tv.core.recommendations.TvRecommendationManager,
    internal val serverPlayback: ServerPlayback,
    internal val serverStreams: ServerStreams,
    internal val usenetSourceSettings: com.nuvio.tv.core.usenet.UsenetSourceSettings,
    internal val party: com.nuvio.tv.core.party.PartyRepository,
    internal val profileId: Int,
    internal val savedStateHandle: SavedStateHandle,
    internal val scope: CoroutineScope
) {

    /** Resolved once so every `context.getString(...)` here follows the app language. */
    internal val context: Context = context.withAppLocale()

    companion object {
        private val CONVERTIBLE_DV_PROFILES = setOf("5", "7")
        internal const val TAG = "PlayerViewModel"
        internal const val SWITCH_TRACE_TAG = "SwitchTrace"
        internal const val SWITCH_TRACE_ENABLED = false
        internal const val TRACK_FRAME_RATE_GRACE_MS = 1500L
        internal const val FIRST_FRAME_TIMEOUT_MS = 12_000L
        internal const val TUNNEL_AV_SYNC_CHECK_MS = 1_000L
        internal const val TUNNEL_AV_SYNC_STALL_MS = 5_000L
        internal const val TUNNEL_AV_SYNC_NO_FRAME_MS = 8_000L
        // Stall watchdog: re-seeks past the buffered edge if bufferedPosition stops
        // advancing during STATE_BUFFERING, or rebuilds the player if the buffer is
        // already full. Fires before OkHttp's readTimeout.
        internal const val STALL_WATCHDOG_THRESHOLD_MS = 15_000L
        internal const val STALL_WATCHDOG_POLL_INTERVAL_MS = 1_000L
        internal const val MAX_TIMEOUT_RECOVERY_ATTEMPTS = 2
        internal const val ADDON_SUBTITLE_TRACK_ID_PREFIX = "nuvio-addon-sub:"
    }

    internal data class PendingAudioSelection(
        val language: String?,
        val name: String?,
        val streamUrl: String
    )

    internal data class RememberedTrackSelection(
        val language: String?,
        val name: String?,
        val trackId: String? = null,
        val indexHint: Int? = null,
        val languageIndexHint: Int? = null,
        val isForcedHint: Boolean? = null
    )

    internal sealed class RememberedSubtitleSelection {
        data object Disabled : RememberedSubtitleSelection()
        data class Internal(
            val track: RememberedTrackSelection
        ) : RememberedSubtitleSelection()
        data class Addon(
            val id: String,
            val url: String,
            val language: String,
            val addonName: String
        ) : RememberedSubtitleSelection()
    }

    internal data class TrackPreference(
        val audio: RememberedTrackSelection? = null,
        val subtitle: RememberedSubtitleSelection? = null
    )

    internal data class PendingEngineSwitchTrackPreference(
        val streamUrl: String,
        val preference: TrackPreference,
        val sourceEngine: InternalPlayerEngine
    )

    internal data class ExplicitSubtitleSelectionForEngineSwitch(
        val streamUrl: String,
        val selection: RememberedSubtitleSelection
    )

    internal val navigationArgs = PlayerNavigationArgs.from(savedStateHandle)
    internal val initialStreamUrl: String = navigationArgs.streamUrl
    internal val title: String = navigationArgs.title
    internal val streamName: String? = navigationArgs.streamName
    internal val year: String? = navigationArgs.year
    internal val headersJson: String? = navigationArgs.headersJson
    internal val contentId: String? = navigationArgs.contentId
    internal val contentType: String? = navigationArgs.contentType
    internal val contentName: String? = navigationArgs.contentName
    internal val poster: String? = navigationArgs.poster
    internal val backdrop: String? = navigationArgs.backdrop
    internal val logo: String? = navigationArgs.logo
    internal val videoId: String? = navigationArgs.videoId
    internal val initialSeason: Int? = navigationArgs.initialSeason
    internal val initialEpisode: Int? = navigationArgs.initialEpisode
    internal val initialEpisodeTitle: String? = navigationArgs.initialEpisodeTitle
    internal val launchStartedAtElapsedMs: Long? = navigationArgs.launchStartedAtMs
    internal val rememberedAudioLanguage: String? = navigationArgs.rememberedAudioLanguage
    internal val rememberedAudioName: String? = navigationArgs.rememberedAudioName
    internal val cloudSessionToken: String? = navigationArgs.cloudSessionToken
    internal val mediaSourceFactory = PlayerMediaSourceFactory(context.applicationContext).apply {
        onStreamRedirected = { requestedUrl, resolvedUrl -> handleStreamRedirect(requestedUrl, resolvedUrl) }
    }

    // The file rate is the only one every container reports, so the playhead is placed in the
    // file by how far through it is rather than by any declared bitrate.
    private val vodCachePlayheadBytesProvider: () -> Long = {
        val timeline = playbackTimeline.value
        val sizeBytes = currentVideoSize ?: 0L
        if (timeline.duration > 0L && sizeBytes > 0L && timeline.currentPosition > 0L) {
            (sizeBytes.toDouble() * timeline.currentPosition / timeline.duration).toLong()
        } else {
            0L
        }
    }

    init {
        PlayerMediaSourceFactory.vodCachePlayheadBytesProvider = vodCachePlayheadBytesProvider
    }

    // Closed on exit (stopAndRelease) or when the ViewModel is cleared, whichever comes first.
    private val playerSession = com.nuvio.tv.core.player.PlayerSessionTracker.open()

    internal var currentVideoHash: String? = navigationArgs.videoHash
    internal var currentVideoSize: Long? = navigationArgs.videoSize
    internal var currentFilename: String? = navigationArgs.filename
        ?: streamFilenameFromUrl(initialStreamUrl)
    internal var currentAddonName: String? = navigationArgs.addonName
    internal var currentAddonLogo: String? = navigationArgs.addonLogo
    internal var currentStreamDescription: String? = navigationArgs.streamDescription
    internal var contentLanguage: String? = navigationArgs.contentLanguage
    internal var currentVideoCodec: String? = null
    internal var currentVideoWidth: Int? = null
    internal var currentVideoHeight: Int? = null
    internal var currentVideoBitrate: Int? = null
    @Volatile
    internal var currentStreamUrl: String
    internal var reportedServerUrl: String? = null
    internal var serverAudioChosenByUser = false
    internal var currentStreamResponseHeaders: Map<String, String> = emptyMap()
    internal var currentStreamCacheKey: String? = null
    internal var currentStreamMimeType: String?
    internal var currentHeaders: Map<String, String>
    // ClearKey DRM pairs of the current stream (`kid:key,kid:key`, hex).
    internal var currentClearKeys: String? = navigationArgs.clearKeys

    // libmpv decrypts ClearKey DASH and MP4 through FFmpeg, but FFmpeg's HLS demuxer takes no keys.
    internal val clearKeysNeedExoPlayer: Boolean
        get() = currentClearKeys != null && currentStreamMimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8
    internal var streamSubtitles: List<Subtitle> = emptyList()

    init {
        val initialPlaybackRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(
            initialStreamUrl,
            PlayerMediaSourceFactory.parseHeaders(headersJson)
        )
        currentStreamUrl = initialPlaybackRequest.url
        currentStreamMimeType = PlayerMediaSourceFactory.inferMimeType(
            url = initialPlaybackRequest.url,
            filename = currentFilename,
            responseHeaders = currentStreamResponseHeaders,
            declaredType = navigationArgs.streamType
        )
        currentHeaders = initialPlaybackRequest.headers
        streamSubtitles = StreamSidecarSubtitles.forUrl(initialStreamUrl)
            .ifEmpty { StreamSidecarSubtitles.forUrl(currentStreamUrl) }
    }

    /** URL opened from the reuse-last-link cache; it is refetched after a playback error even without a token. */
    internal var linkCacheSourceUrl: String? = currentStreamUrl.takeIf {
        navigationArgs.fromLinkCache && it.isNotBlank() && !it.startsWith("torrent://")
    }

    /** Last URL refetched after a playback error, so a link is refreshed at most once. */
    internal var linkRefreshAttemptedUrl: String? = null

    /** URL picked by auto source selection; only this source falls back to the next match on failure. */
    internal var autoSelectedSourceUrl: String? = currentStreamUrl.takeIf {
        navigationArgs.autoPlayNav && it.isNotBlank() && !it.startsWith("torrent://")
    }

    /** The sources the stream screen tried before this one, so the fallback goes on from them. */
    private val sourcesTriedBeforePlayback = SourceFallbackHandoff.take(initialStreamUrl, currentStreamUrl)
        ?.takeIf { autoSelectedSourceUrl != null }
    internal var sourceFallbackAttempts = sourcesTriedBeforePlayback?.attempts ?: 0
    internal val sourceFallbackTriedKeys = sourcesTriedBeforePlayback?.keys.orEmpty().toMutableSet()
    internal var sourceFallbackJob: Job? = null
    internal var sourceStartupTimeoutJob: Job? = null

    fun getCurrentStreamUrl(): String = currentStreamUrl
    fun getCurrentHeaders(): Map<String, String> = currentHeaders

    fun stopAndRelease() {
        leavePartyPlayback()
        // Cache counters only reach the card on a natural finish, so capture them when the user exits too.
        val diagnostics = lastPlaybackDiagnosticsForReport
        if (diagnostics.timestampMs > 0L) {
            // Only a profile 5 or 7 source that actually converted counts; every other playback
            // still runs the bridge self-test and would otherwise stamp a conversion that never ran.
            val converted = diagnostics.dv7DoviSuccess > 0 &&
                diagnostics.dvSourceProfile in CONVERTIBLE_DV_PROFILES
            val updated = diagnostics.copy(
                vodCacheStats = mediaSourceFactory.vodCacheStatsLabel(context),
                dvConvertEndedAtMs = if (converted) {
                    System.currentTimeMillis()
                } else {
                    diagnostics.dvConvertEndedAtMs
                }
            )
            lastPlaybackDiagnosticsForReport = updated
            scope.launch {
                runCatching { playerSettingsDataStore.setLastPlaybackDiagnostics(updated) }
            }
        }
        mediaSourceFactory.logVodCacheStats()
        releaseProcessWideReferences()
        mediaSourceFactory.evictCachedSession()
        releasePlayer()
        playerSession.close()
    }

    // These are process wide, so without this the exited player stays reachable until the next one
    // replaces them; the identity checks keep a player that has already started from losing its own.
    private fun releaseProcessWideReferences() {
        if (PlayerMediaSourceFactory.vodCachePlayheadBytesProvider === vodCachePlayheadBytesProvider) {
            PlayerMediaSourceFactory.vodCachePlayheadBytesProvider = null
        }
        val ownAllocator = _loadControl?.allocator
        if (ownAllocator != null && NuvioExoPlayerPerformanceHelper.liveAllocator === ownAllocator) {
            NuvioExoPlayerPerformanceHelper.liveAllocator = null
        }
    }

    internal var currentVideoId: String? = videoId
    internal var currentSeason: Int? = initialSeason
    internal var currentEpisode: Int? = initialEpisode
    internal var currentEpisodeTitle: String? = initialEpisodeTitle

    internal val _uiState = MutableStateFlow(
        PlayerUiState(
            title = title,
            contentName = contentName,
            currentStreamName = streamName,
            currentStreamUrl = currentStreamUrl,
            currentStreamInfoHash = navigationArgs.infoHash,
            currentStreamFileIdx = navigationArgs.fileIdx,
            currentStreamAddonName = navigationArgs.addonName,
            currentStreamDescription = navigationArgs.streamDescription,
            releaseYear = year,
            contentType = contentType,
            backdrop = backdrop,
            logo = logo,
            showLoadingOverlay = true,
            currentSeason = currentSeason,
            currentEpisode = currentEpisode,
            currentVideoId = currentVideoId,
            currentEpisodeTitle = currentEpisodeTitle
        )
    )
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            _uiState
                .map { it.isPlaying }
                .distinctUntilChanged()
                .collect { isPlaying ->
                    com.nuvio.tv.core.recommendations.TvRecommendationManager.isPlaybackActive.value = isPlaying
                }
        }
    }

    internal fun consumePendingExitReason() {
        _uiState.update { it.copy(pendingExitReason = null) }
    }

    internal val _playbackTimeline = MutableStateFlow(PlaybackTimelineState())
    val playbackTimeline: StateFlow<PlaybackTimelineState> = _playbackTimeline.asStateFlow()

    internal val liveWatchClock = LivePlaybackWatchClock()
    internal var livePlaybackLatched: Boolean = false
    internal var mpvDurationGrowth = LivePlaybackUiPolicy.DurationGrowth()

    internal fun updatePlaybackTimeline(
        currentPosition: Long = _playbackTimeline.value.currentPosition,
        duration: Long = _playbackTimeline.value.duration,
        bufferedPosition: Long = _playbackTimeline.value.bufferedPosition,
        isLive: Boolean = _playbackTimeline.value.isLive,
        watchedDurationMs: Long = _playbackTimeline.value.watchedDurationMs
    ) {
        if (_uiState.value.isLive != isLive) {
            _uiState.update { it.copy(isLive = isLive) }
        }
        _playbackTimeline.update {
            it.copy(
                currentPosition = currentPosition.coerceAtLeast(0L),
                duration = duration.coerceAtLeast(0L),
                bufferedPosition = bufferedPosition.coerceAtLeast(0L),
                isLive = isLive,
                watchedDurationMs = watchedDurationMs.coerceAtLeast(0L)
            )
        }
    }

    internal fun publishPlaybackTimeline(
        currentPosition: Long,
        duration: Long,
        bufferedPosition: Long,
        playerReportsLive: Boolean,
        isPlaying: Boolean
    ) {
        livePlaybackLatched = LivePlaybackUiPolicy.nextLiveLatch(
            playerReportsLive = playerReportsLive,
            previouslyLatched = livePlaybackLatched
        )
        val isLive = LivePlaybackUiPolicy.isLivePlayback(
            playerReportsLive = playerReportsLive,
            contentType = contentType,
            latchedLive = livePlaybackLatched
        )
        val watched = liveWatchClock.watchedDurationMs(
            isLive = isLive,
            isPlaying = isPlaying,
            nowElapsedMs = android.os.SystemClock.elapsedRealtime()
        )
        updatePlaybackTimeline(
            currentPosition = currentPosition,
            duration = duration,
            bufferedPosition = bufferedPosition,
            isLive = isLive,
            watchedDurationMs = watched
        )
    }

    internal fun resetPlaybackTimeline() {
        livePlaybackLatched = false
        mpvDurationGrowth = LivePlaybackUiPolicy.DurationGrowth()
        liveWatchClock.reset()
        pendingPreviewSeekPosition = null
        if (_uiState.value.isLive) {
            _uiState.update { it.copy(isLive = false) }
        }
        _playbackTimeline.value = PlaybackTimelineState()
    }

    @Volatile
    internal var _exoPlayer: ExoPlayer? = null
    val exoPlayer: ExoPlayer?
        get() = _exoPlayer
    @Volatile var videoAspectRatio: Float = 0f
    @Volatile var exoPlayerView: androidx.media3.ui.PlayerView? = null
    internal var _loadControl: DefaultLoadControl? = null
    @Volatile internal var debugAudioTrack: DebugAudioTrackBinding? = null
    internal var playbackSpeedAwareAudioSink: PlaybackSpeedAwareAudioSink? = null

    internal var progressJob: Job? = null
    internal var vodTelemetryJob: Job? = null
    internal var firstFrameWatchdogJob: Job? = null
    internal var tunnelAvSyncWatchdogJob: Job? = null
    internal var stallWatchdogJob: Job? = null
    internal var stallRebuildStreamUrl: String? = null
    internal var stallRebuildPositionMs: Long = 0L
    internal var seekSourceLogJob: Job? = null
    internal var hideControlsJob: Job? = null
    internal var hideSeekOverlayJob: Job? = null
    internal var watchProgressSaveJob: Job? = null
    internal var seekProgressSyncJob: Job? = null
    internal var frameRateProbeJob: Job? = null
    internal var frameRateProbeToken: Long = 0L
    internal val afrPreflightGate = AfrPreflightGate()
    internal var hideAspectRatioIndicatorJob: Job? = null
    internal var hideStreamSourceIndicatorJob: Job? = null
    internal var partyRateNudge: Float? = null
    internal var partyPreviousKey: String? = null
    internal var hidePlayerEngineSwitchInfoJob: Job? = null
    internal var hideSubtitleDelayOverlayJob: Job? = null
    internal var subtitleAutoSyncLoadJob: Job? = null
    internal var automaticSubtitleSyncJob: Job? = null // AutoSync hook
    internal var autoSyncRunIdCounter: Long = 0L // AutoSync hook
    @Volatile
    internal var autoSyncPlaybackGeneration: Long = 0L // AutoSync hook
    @Volatile
    internal var autoSyncUserIntentGeneration: Long = 0L // AutoSync hook
    internal var activeMpvAutoSyncTrackId: Int? = null // AutoSync hook
    internal var activeLibassAutoSyncTrackId: String? = null // AutoSync hook
    /** mpv: the add-on subtitle download and sub-add in flight, which AutoSync lets land first. */
    internal var mpvAddonSubtitleSelectionJob: Job? = null // AutoSync hook
    /** ExoPlayer sidecar path: external addon cues without setMediaSource (preserves buffer). */
    internal var sidecarSubtitleJob: Job? = null
    @Volatile
    internal var libassAddonSubtitleJob: Job? = null
    /** ExoPlayer libass external-track path: active add-on ASS/SSA URL loaded via AssHandler.setExternalTrack. */
    @Volatile
    internal var activeLibassExternalSubtitleKey: String? = null
    internal var sidecarGenerationCounter: Long = 0L // AutoSync hook
    internal var activeSidecarGeneration: Long = 0L // AutoSync hook
    @Volatile
    internal var activeSidecarSubtitleKey: String? = null
    /** Original un-retimed cues for the active sidecar URL so repeated upgrades never double-retime. */
    internal var sidecarOriginalTimedCues: List<androidx.media3.extractor.text.CuesWithTiming> = emptyList() // AutoSync hook
    internal var sidecarOriginalSubtitleKey: String? = null // AutoSync hook
    internal var sidecarTimedCues: List<androidx.media3.extractor.text.CuesWithTiming> = emptyList()
        set(value) {
            field = value
            subtitleCueTracker.setPrescannedTexts(
                value.flatMap { it.cues }.mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
            )
        }
    internal var lastSidecarCueSignature: Long? = null
    internal var exoSubtitleViewRef: WeakReference<androidx.media3.ui.SubtitleView>? = null
    /** Cancels previous TEXT-track bounce jobs when subtitle delay is adjusted repeatedly. */
    internal var subtitleTimingRefreshJob: Job? = null
    internal var nextEpisodeAutoPlayJob: Job? = null
    internal var debridResolveJob: Job? = null
    internal var stillWatchingPromptJob: Job? = null
    internal var startupLoadingReportJob: Job? = null
    internal var sourceStreamsJob: Job? = null
    internal var streamFallbackSession: com.nuvio.tv.core.player.StreamFallbackSession? = null
    internal var streamFallbackJob: Job? = null
    internal var streamFallbackResumePosition: Long? = null
    internal var streamFallbackStartPaused: Boolean = false
    internal var streamFallbackError: String? = null
    internal var sourceBadgeJob: Job? = null
    internal var sourceFilterFullList: List<com.nuvio.tv.domain.model.Stream> = emptyList()
    internal var sourceBadgedAddonNames: Set<String> = emptySet()
    internal var sourceStreamsScope: kotlinx.coroutines.CoroutineScope? = null
    internal var episodeStreamsScope: kotlinx.coroutines.CoroutineScope? = null
    internal var episodeBadgeJob: Job? = null
    internal var sourceChipErrorDismissJob: Job? = null
    internal var sourceStreamsCacheRequestKey: String? = null
    internal var sourceStreamsFetchCompleted: Boolean = false
    internal var hostActivityRef: WeakReference<Activity>? = null
    internal var initialPlaybackStarted: Boolean = false
    internal var lastPlaybackDiagnosticsForReport: LastPlaybackDiagnostics =
        LastPlaybackDiagnostics.EMPTY
    internal var lastPlaybackIssueError: PlaybackIssueErrorInput? = null
    internal val playbackIssueReportRequestVersion = AtomicLong(0L)
    internal val playbackAnalyticsDiagnostics = PlayerPlaybackAnalyticsDiagnostics()
    internal val loadingDiagnosticEvents: ArrayDeque<PlayerLoadingDiagnosticEvent> = ArrayDeque()
    internal val loadingDiagnosticRawEventLines: ArrayDeque<String> = ArrayDeque()
    internal val pendingPlaybackRawEventLines: ArrayDeque<String> = ArrayDeque()
    internal var loadingDiagnosticsStartedAtMs: Long = 0L
    internal var currentLoadingPhase: String = "idle"
    internal var currentLoadingPhaseStartedAtMs: Long = 0L
    internal var currentLoadingMessageForReport: String? = null
    internal var currentLoadingProgressForReport: Float? = null
    internal var lastLoadingDiagnosticSignature: String = ""
    internal var startupPhaseSequence: Int = 0

    internal var lastSavedPosition: Long = 0L
    internal val saveThresholdMs = 5000L
    internal var hasMarkedCurrentEpisodeCompleted: Boolean = false
    internal var lastKnownDuration: Long = 0L

    internal var playbackStartedForParentalGuide = false
    internal var hasRenderedFirstFrame = false
    // Tunneled playback sets hasRenderedFirstFrame on READY before any frame is decoded.
    internal var tunneledFirstFrameAssumed = false
    // Prevent the previous stream's end from completing the new stream.
    internal var endDetectionArmed = false
    // Ignore EOF until MPV has reported a non-EOF state for this stream.
    internal var mpvEofSeenClear = false
    // Set once the Exo progress loop forced a natural end for a position past duration.
    internal var exoEndOverrunHandled = false
    internal var shouldEnforceAutoplayOnFirstReady = true

    internal var rebufferCount: Int = 0
    internal var rebufferTotalMs: Long = 0L
    internal var rebufferStartedAtMs: Long = 0L
    /** Back buffer (ms) currently in force, after the first-frame DV7/low-RAM resolution. */
    internal var effectiveBackBufferDurationMs: Int = 0
    /** Custom LoadControl for this playback (null when using stock); used to resolve the back buffer at first frame. */
    internal var currentBitrateAwareLoadControl: BitrateAwareLoadControl? = null
    /** Parallel chunk buffer overhead (MB) currently deducted from the target buffer size. */
    internal var currentParallelChunkOverheadMb: Int = 0
    /** Back buffer (ms) the user configured, captured at build to restore once DV7 status is known. */
    internal var configuredBackBufferMs: Int = 0
    internal var metaVideos: List<Video> = emptyList()
    internal var playbackShuffleState: com.nuvio.tv.core.player.PlaybackShuffleState? = null
    internal var cloudPlaybackContext: CloudLibraryPlaybackContext? =
        cloudPlaybackSessionStore.load(cloudSessionToken)
    internal var metaGenres: List<String> = emptyList()
    internal var metaCountry: String? = null
    internal var metaFetchJob: Job? = null
    internal var nextEpisodeVideo: Video? = null
    internal var nextEpisodePreloadJob: Job? = null
    internal var nextEpisodePreloadTriggered: Boolean = false
    internal var userPausedManually = false

    @Volatile
    internal var isInBackground: Boolean = false
    internal var releaseDecoderOnBackground: Boolean = false
    internal var pendingBackgroundCrashRecovery: Boolean = false
    internal var backgroundCrashSavedPositionMs: Long = 0L

    internal var skipIntervals: List<SkipInterval> = emptyList()
    internal var chapterSkipIntervals: List<SkipInterval> = emptyList()
    internal var apiSkipIntervals: List<SkipInterval> = emptyList()
    internal var skipDetectionChapters: List<PlayerChapter> = emptyList()
    internal var skipChaptersComputedForDuration: Long = 0L
    internal var skipIntroEnabled: Boolean = true
    internal var parentalGuideEnabled: Boolean = false
    internal var autoSkipSegmentTypes: Set<AutoSkipSegmentType> = emptySet()
    internal var playerSettingsInitialized: Boolean = false
    internal var skipIntroFetchedKey: String? = null
    internal val autoSkippedIntervalKeys: MutableSet<String> = mutableSetOf()
    internal var lastActiveSkipType: String? = null
    internal var autoSubtitleSelected: Boolean = false
    internal var isUserExplicitSubtitleSelection: Boolean = false
    internal var lastSubtitlePreferredLanguage: String? = null
    internal var lastSubtitleSecondaryLanguage: String? = null
    internal var lastUseForcedSubtitles: Boolean? = null
    internal var pendingAddonSubtitleLanguage: String? = null
    internal var pendingAddonSubtitleTrackId: String? = null
    internal var pendingAudioSelectionAfterSubtitleRefresh: PendingAudioSelection? = null
    internal var rememberedTrackPreference: TrackPreference? = null
    internal var persistedTrackPreference: TrackPreference? = null
    // Snapshot of what was loaded from storage. persistedTrackPreference is consumed as tracks
    // get restored, so it cannot serve as the base when something else is saved later.
    internal var loadedTrackPreference: TrackPreference? = null
    internal var pendingEngineSwitchTrackPreference: PendingEngineSwitchTrackPreference? = null
    internal var explicitSubtitleSelectionForEngineSwitch: ExplicitSubtitleSelectionForEngineSwitch? = null
    internal var effectiveSubtitleSelectionForEngineSwitch: ExplicitSubtitleSelectionForEngineSwitch? = null
    internal var switchTraceSessionId: Long = 0L
    internal var switchTraceSequence: Long = 0L
    internal var subtitleDisabledByPersistedPreference: Boolean = false
    internal var subtitleAddonRestoredByPersistedPreference: Boolean = false
    internal var pendingRestoredAddonSubtitle: com.nuvio.tv.domain.model.Subtitle? = null
    internal var attachedAddonSubtitleKeys: Set<String> = emptySet()
    internal var hasScannedTextTracksOnce: Boolean = false
    internal var streamReuseLastLinkEnabled: Boolean = false
    internal var autoSwitchInternalPlayerOnErrorEnabled: Boolean = false
    internal var startupEngineFailoverTriggered: Boolean = false
    internal var runtimeInternalPlayerEngineOverride: InternalPlayerEngine? = null
    internal var resolvedAutoPlayerEngine: InternalPlayerEngine? = null
    @Volatile
    internal var currentInternalPlayerEngine: InternalPlayerEngine = InternalPlayerEngine.EXOPLAYER
    internal var streamAutoPlayModeSetting: StreamAutoPlayMode = StreamAutoPlayMode.MANUAL
    internal var streamAutoPlayFallbackActive: Boolean = false
    internal var streamAutoPlayFallbackMaxSources: Int = PlayerSettings.DEFAULT_SOURCE_FALLBACK_MAX_SOURCES
    internal var streamAutoPlayFallbackStartupTimeoutSeconds: Int =
        PlayerSettings.DEFAULT_SOURCE_STARTUP_TIMEOUT_SECONDS
    internal var streamAutoPlayNextEpisodeEnabledSetting: Boolean = false
    internal var streamAutoPlayPreferBingeGroupForNextEpisodeSetting: Boolean = false
    internal var streamAutoPlayTimeoutSecondsSetting: Int = 10
    internal var preloadNextEpisodeSourcesSetting: Boolean = false
    internal var nextEpisodeThresholdModeSetting: NextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE
    internal var nextEpisodeThresholdPercentSetting: Float = 98f
    internal var nextEpisodeThresholdMinutesBeforeEndSetting: Float = 2f
    internal var stillWatchingEnabledSetting: Boolean = false
    internal var stillWatchingEpisodeThresholdSetting: Int =
        PlayerSettings.DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD
    internal var mpvHi10pGnextSoftwareFallbackEnabledSetting: Boolean = false
    internal var mpvHardwareDecodeModeSetting: MpvHardwareDecodeMode = MpvHardwareDecodeMode.AUTO_SAFE
    internal var mpvPreferredAudioLanguages: List<String> = emptyList()
    internal var currentStreamBingeGroup: String? = navigationArgs.bingeGroup
    internal var recordedPluginPlayIdentity: String? = null
    // Per-device delay + current stream's behaviorHints.audioDelayMs + the user's tweak on that stream.
    internal var audioDelayParts: AudioDelayParts = AudioDelayParts().withStream(navigationArgs.audioDelayMs ?: 0, navigationArgs.audioDelayLanguage)
    internal var hasAppliedRememberedAudioSelection: Boolean = false
    internal var hasInitializedAudioAmplificationForSession: Boolean = false
    internal var hasInitializedCenterMixForSession: Boolean = false
    internal var rememberAudioDelayPerDeviceEnabled: Boolean = false
    internal var currentAudioOutputRoute: AudioOutputRoute? = null
    /** USB audio has no hardware A/V sync output, so tunneled playback is skipped while it plays. */
    internal var tunnelingBlockedByUsbAudio: Boolean = false
    internal var tunnelingSettingOn: Boolean = false
    internal var tunnelLosslessSettingOn: Boolean = false
    internal var audioOutputRouteCallback: AudioDeviceCallback? = null
    internal var tunnelDeadClockSignature: String? = null
    internal var audioRouteChangeJob: Job? = null
    internal var audioChainEventPending: Boolean = false

    internal var lastBufferLogTimeMs: Long = 0L
    internal var pendingSeekFlush: Boolean = false
    internal var suppressBufferingUiForSeek: Boolean = false
    internal var isScrubbingModeActive: Boolean = false
    internal var seekBufferingUiJob: Job? = null
    internal var seekBufferingUiDeferred: Boolean = false
    internal val seekBufferingUiDelayMs = 1000L

    internal var lastVodTelemetryRefreshTimeMs: Long = 0L
    internal var cachedVodCacheLogState: String = "vod=warming"
    internal var bufferLogsEnabled: Boolean = false
    internal var lastProgressUiUpdateUptimeMs: Long = 0L
    internal var lastSkipIntervalEvaluationUptimeMs: Long = 0L
    internal var lastNextEpisodeEvaluationUptimeMs: Long = 0L
    internal var bufferLogJob: Job? = null
    internal val gainAudioProcessor = GainAudioProcessor()
    internal val nightModeAudioProcessor = NightModeAudioProcessor()
    internal var loudnessEnhancer: LoudnessEnhancer? = null
    internal var trackSelector: DefaultTrackSelector? = null
    internal var currentMediaSession: MediaSession? = null
    internal var mpvMediaSessionPlayer: MpvMediaSessionPlayer? = null
    internal var ffmpegAudioRenderer: FfmpegAudioRenderer? = null
    internal var mpvView: NuvioMpvSurfaceView? = null
    internal val subtitleCueTracker = SubtitleCueTracker()
    internal val styledSubtitles = StyledSubtitlePresenter()
    internal var mpvInitializationInProgress: Boolean = false
    internal var mpvMediaLoadPrepared: Boolean = false
    internal var mpvTrackRefreshJob: Job? = null
    internal var mpvTrackRefreshInProgress: Boolean = false
    /** The stream whose chapters [PlayerUiState.chapters] holds. */
    internal var mpvChaptersStreamUrl: String? = null
    internal var exoChapterLoadJob: Job? = null
    internal val mpvTrackRefreshGate = MpvTrackRefreshGate()
    internal val mpvChapterRefreshGate = MpvTrackRefreshGate()
    internal var pendingMpvHardRestartOnNextAttach: Boolean = false
    internal var mpvEventRelay: MpvEventRelay? = null
    internal var mpvEventRelayEpoch: Long = 0
    internal var mpvSurfaceWaitTicks: Int = 0
    internal var mpvIdleActiveTicks: Int = 0
    internal var mpvStartupStallTicks: Int = 0
    internal var mpvStartupAbsoluteTicks: Int = 0
    internal var mpvLastDemuxerCacheSec: Double = 0.0
    internal var mpvActivePlaylistEntryId: Long? = null
    internal var mpvLastFileError: String? = null
    internal var mpvErrorRecoveryArmed: Boolean = false
    internal var mpvFallbackUserAgentRetried: Boolean = false
    internal var mpvLastRequestedStartPositionMs: Long = 0L
    internal var mpvLastRequestedStartPercent: Float? = null
    internal var mpvStableProgressResetJob: Job? = null
    @Volatile internal var mpvLastErrorLogLine: String? = null
    internal val mpvErrorHandlingInProgress = AtomicBoolean(false)
    internal var delayMpvResumeSeekUntilVideoTrack: Boolean = false
    internal var mpvDelayStartAfterAfrSwitch: Boolean = false
    internal var fieldRateSwitchJob: Job? = null
    internal var pauseOverlayJob: Job? = null
    internal val pauseOverlayDelayMs = 5000L
    internal val seekProgressSyncDebounceMs = 700L
    internal val audioDelayUs = AtomicLong(0L)
    internal val subtitleDelayUs = AtomicLong(0L)
    // Offset for embedded subtitles from the stream's audio source; never persisted.
    internal val streamSubtitleDelayUs = AtomicLong(0L)
    internal var pendingPreviewSeekPosition: Long?
        get() = _uiState.value.pendingPreviewSeekPosition
        set(value) {
            _uiState.update { state ->
                if (state.pendingPreviewSeekPosition == value) {
                    state
                } else {
                    state.copy(pendingPreviewSeekPosition = value)
                }
            }
        }
    internal var pendingResumeProgress: WatchProgress? = null
    internal var heldPercentResumeFrameRelease: (() -> Unit)? = null
    internal val autoSyncOverrides = mutableMapOf<String, AutoSyncOverride>()
    internal var subtitleBeforeToggleOff: SubtitleBeforeToggleOff? = null
    internal var hasRetriedCurrentStreamAfter416: Boolean = false
    internal var isReleasingPlayer: Boolean = false
    internal var cachedDecoderPriority: Int = 1
    internal var hasTriedAudioPcmFallback: Boolean = false
    internal var pendingAudioPcmFallbackRebuild: Boolean = false
    internal var hasTriedDv7HevcFallback: Boolean = false
    internal var forceDv7ToHevc: Boolean = false
    internal var startupRetryCount: Int = 0
    internal var parsingErrorProbeAttempted: Boolean = false
    /** A Blu-ray found behind the current stream after it failed to parse. */
    internal var currentStreamBluray: BlurayPlaylistResolver.RemoteLayout? = null
    internal var clipPlaylistProbedUrl: String? = null
    /** The disc's titles by playlist name, from the clip probe. */
    internal var discTitlePlaylists: Map<String, BlurayPlaylistResolver.RemoteLayout.Playlist> = emptyMap()
    internal var discFeatureTitle: String? = null
    /** Where the feature was left for another title of its disc. */
    internal var discFeaturePositionMs: Long = 0L
    internal var discTitleLanguagesJob: Job? = null
    internal var hasRetriedCurrentStreamAfterUnexpectedNpe: Boolean = false
    internal var hasRetriedCurrentStreamAfterMediaPeriodHolderCrash: Boolean = false
    internal var timeoutRecoveryAttempts: Int = 0
    internal var errorRetryCount: Int = 0
    internal var consecutiveAutoPlayCount: Int = 0
    internal var errorRetryJob: Job? = null
    internal var stableProgressResetJob: Job? = null
    @Volatile internal var currentPlayerSettingsForReport: PlayerSettings = PlayerSettings()
    @Volatile internal var hasObservedPlayerSettings: Boolean = false

    internal val dv7ToHevcForcedStreamUrls: MutableSet<String> = mutableSetOf()
    // Streams where manual Convert-to-DV8.1 mode 2 failed to play, so the next
    // attempt is forced to libdovi mode 1 before falling back to HDR10 base layer.
    internal val dv7Mode1ForcedStreamUrls: MutableSet<String> = mutableSetOf()
    internal val vc1TrackSelectionBypassStreamUrls: MutableSet<String> = mutableSetOf()
    internal val safeAudioForcedStreamUrls: MutableSet<String> = mutableSetOf()
    internal val audioDisabledForcedStreamUrls: MutableSet<String> = mutableSetOf()
    internal val preferFfmpegAudioStreamUrls: MutableSet<String> = mutableSetOf()
    internal val tunnelingDisabledStreamUrls: MutableSet<String> = mutableSetOf()
    internal val passthroughOpenRetry = PassthroughOpenRetryPolicy()
    internal val eac3Retry = Eac3RetryPolicy()
    internal var currentAudioPassthroughPolicy: com.nuvio.tv.core.player.AudioPassthroughPolicy? = null
    internal var surroundResolveInputs: SurroundResolveInputs? = null
    internal var lastAppliedSurroundResolve: SurroundResolveResult? = null
    internal var isMapDv7ToHevcActiveForCurrentPlayback: Boolean = false
    internal var isManualDv81Mode2ActiveForCurrentPlayback: Boolean = false
    internal var isExperimentalDv7ToDv81ActiveForCurrentPlayback: Boolean = false
    internal var isVc1TrackSelectionBypassActiveForCurrentPlayback: Boolean = false
    internal var isSafeAudioModeActiveForCurrentPlayback: Boolean = false
    internal var isTunnelingActiveForCurrentPlayback: Boolean = false
    internal var isAudioDisabledForCurrentPlayback: Boolean = false
    internal var hasAttemptedDv7ToDv81ForCurrentPlayback: Boolean = false
    internal var dv7ToDv81BridgeVersionForCurrentPlayback: String? = null
    internal var dv7ToDv81LastProbeReasonForCurrentPlayback: String? = null

    internal var playerInitializationStartedAtMs: Long = 0L
    internal var pendingSeekTelemetryRequestedAtMs: Long = 0L
    internal var pendingSeekTelemetryTargetMs: Long = -1L
    internal var pendingSeekTelemetryReadyAtMs: Long = 0L
    internal var pendingSeekTelemetryReadyLatencyMs: Long = -1L
    internal var pendingSeekTelemetryAwaitingFirstFrame: Boolean = false
    internal var pendingSeekTelemetryReadyAssumed: Boolean = false

    internal var currentScrobbleItem: TrackingMediaReference? = null
    internal var activeAddonPlayerEventTarget: AddonPlayerEventTarget? = null
    internal var lastAddonPlayerAction: AddonPlayerAction? = null
    internal var currentTraktEpisodeMapping: EpisodeMappingEntry? = null
    internal var currentTraktEpisodeMappingKey: String? = null
    internal var hasSentScrobbleStartForCurrentItem: Boolean = false
    internal var hasRequestedScrobbleStartForCurrentItem: Boolean = false

    /** A start was sent for this item while the playback was already past the completion bar. */
    internal var hasSentStartAboveCompletionBarForCurrentItem: Boolean = false
    internal var scrobbleStartRequestGeneration: Long = 0L
    internal var playbackPreparationJob: Job? = null
    internal var traktMappingJob: Job? = null
    internal var hasSentCompletionScrobbleForCurrentItem: Boolean = false

    /** A start was sent below the bar for this item, so the account owns its playback. */
    internal var hasOpenedScrobbleSessionForCurrentItem: Boolean = false

    /** Where the last start of this playback began, for a stop that ends above the bar. */
    internal var scrobbleStartProgressPercent: Double? = null

    /** Identifies this run of the player, so trackers collapse a completion they already wrote. */
    internal var scrobblePlaybackId: Long = 0L

    internal var requestedUseLibassByUser: Boolean = false
    internal var libassPipelineOverrideForCurrentStream: Boolean? = null
    internal var activePlayerUsesLibass: Boolean = false
    internal var activeAssVideoEffect: com.nuvio.tv.libass.media.effect.AssVideoEffectAsync? = null
    internal var libassPipelineSwitchInFlight: Boolean = false
    internal var hasDetectedAssSsaTrackForCurrentStream: Boolean = false
    internal var libassPipelineDecisionStreamUrl: String? = null
    internal var torrentStreamJob: Job? = null
    internal var torrentStateObserverJob: Job? = null
    internal var isTorrentStream: Boolean = navigationArgs.infoHash != null && !initialStreamUrl.startsWith("http")
    internal var currentInfoHash: String? = navigationArgs.infoHash
    internal var currentFileIdx: Int? = navigationArgs.fileIdx
    internal var currentTorrentSources: List<String>? =
        navigationArgs.sourcesJson?.let { raw ->
            runCatching {
                val arr = org.json.JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).takeIf { s -> s.isNotEmpty() }
                }
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }

    internal var currentStreamHasVideoTrack: Boolean = false
    internal var currentVideoTrackIsLikelyVc1: Boolean = false
    internal var currentVideoTrackMimeType: String? = null
    internal var currentVideoTrackCodecs: String? = null
    internal var currentVideoDecoderName: String? = null
    internal var currentVideoTrackWidth: Int = 0
    internal var currentVideoTrackHeight: Int = 0
    internal var currentVideoTrackBitrate: Int = -1
    internal var currentVideoTrackColorTransfer: Int? = null
    internal var currentVideoTrackSelected: Boolean = false
    internal var currentVideoTrackBestSupport: Int = C.FORMAT_UNSUPPORTED_TYPE
    internal var lastLoggedVideoTrackSignature: String? = null

    internal var episodeStreamsJob: Job? = null
    internal var episodeStreamsCacheRequestKey: String? = null
    internal val streamCacheKey: String?
        get() {
            val type = contentType?.lowercase()
            val vid = currentVideoId
            return if (type.isNullOrBlank() || vid.isNullOrBlank()) null else "$type|$vid"
        }

    init {
        // NOTE: Saved watch progress is loaded inside preparePlaybackBeforeStart()
        // via loadSavedProgressSuspend() — NOT here.  Loading it in the init block
        // was a fire-and-forget coroutine that raced against initializePlayer(),
        // causing the resume seek to be silently lost when ExoPlayer's STATE_READY
        // fired before the DB read completed.
        observeSubtitleSettings()
        if (contentType.equals("cloud", ignoreCase = true)) {
            initializeCloudPlaybackSequence()
        } else {
            fetchMetaDetails(contentId, contentType)
        }
        observeBlurUnwatchedEpisodes()
        observeEpisodeOptionsOverlayStyle()
        observeEpisodeWatchProgress()
        observeTorrentSettings()
        observeStreamBadgeSettings()
        observeDeviceLocalAspectMode()
        observeDeviceLocalTransparentLetterbox()
        observeDeviceLocalTunneledSurfaceFill()
        observeDeviceLocalReleaseDecoderOnBackground()
        observePlayerStatsHud()
        observeStreamDelayTrackSelection()
    }

    // The stream delay hint can be scoped to a language: re-apply it whenever the selected tracks change.
    private fun observeStreamDelayTrackSelection() {
        scope.launch {
            _uiState
                .map { state ->
                    val audio = state.audioTracks.getOrNull(state.selectedAudioTrackIndex)
                    val subtitle = state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)
                    listOf(
                        audio != null, audio?.language,
                        subtitle != null, subtitle?.language,
                        state.selectedAddonSubtitle != null
                    )
                }
                .distinctUntilChanged()
                .collect { syncStreamDelayWithSelectedTracks() }
        }
    }

    private fun observeTorrentSettings() {
        scope.launch {
            torrentSettings.settings.collect { settings ->
                _uiState.update { it.copy(hideTorrentStats = settings.hideTorrentStats) }
            }
        }
    }

    private fun observeStreamBadgeSettings() {
        scope.launch {
            streamBadgeSettingsDataStore.settings.collect { settings ->
                _uiState.update {
                    it.copy(
                        showFileSizeBadges = settings.showFileSizeBadges,
                        showAddonLogo = settings.showAddonLogo,
                        streamBadgePlacement = settings.badgePlacement,
                        playerBadgeFilters = if (settings.showInPlayer) {
                            StreamBadgeMatcher.compile(settings.rules.forPlayer(settings.playerBadgeSource))
                        } else {
                            emptyList()
                        }
                    )
                }
            }
        }
    }

    fun onCleared() {
        playerSession.close()
        stopServerPlayback()
        cancelStreamFallback()
        com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.release(currentStreamUrl)
        releasePlayer()
        stopTorrentStream()
        torrentService.shutdown()
        startupLoadingReportJob?.cancel()
        vodTelemetryJob?.cancel()
        mediaSourceFactory.shutdown()
        sourceChipErrorDismissJob?.cancel()
        sourceStreamsScope?.cancel()
        sourceStreamsScope = null
        episodeStreamsScope?.cancel()
        episodeStreamsScope = null
    }

}

internal fun PlayerRuntimeController.beginSwitchTraceSession(
    reason: String,
    targetEngine: InternalPlayerEngine?
) {
    switchTraceSessionId = System.currentTimeMillis()
    switchTraceSequence = 0L
    logSwitchTrace(
        stage = "session-begin",
        message = "reason=$reason sourceEngine=$currentInternalPlayerEngine targetEngine=$targetEngine"
    )
}

internal fun PlayerRuntimeController.logSwitchTrace(
    stage: String,
    message: String
) {
    if (!PlayerRuntimeController.SWITCH_TRACE_ENABLED) return
    if (switchTraceSessionId == 0L) {
        switchTraceSessionId = System.currentTimeMillis()
        switchTraceSequence = 0L
    }
    val sequence = ++switchTraceSequence
    val streamToken = currentStreamUrl.hashCode().toUInt().toString(16)
    Log.w(
        PlayerRuntimeController.SWITCH_TRACE_TAG,
        "sid=$switchTraceSessionId seq=$sequence stage=$stage engine=$currentInternalPlayerEngine streamToken=$streamToken $message"
    )
}
