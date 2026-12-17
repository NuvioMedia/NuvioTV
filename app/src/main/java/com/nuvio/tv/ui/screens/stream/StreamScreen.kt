@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.ui.util.towardEnd
import com.nuvio.tv.ui.util.isRtlLayout
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.nuvio.tv.core.party.PartySource
import com.nuvio.tv.core.party.matches
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.toAbsoluteAlignment
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.P2pConsentDialog
import com.nuvio.tv.ui.components.RewatchPromptOverlay
import com.nuvio.tv.ui.components.StreamBadgeChips
import com.nuvio.tv.ui.components.StreamsSkeletonList
import com.nuvio.tv.ui.screens.player.LoadingOverlay
import com.nuvio.tv.ui.screens.player.AddonFilterChips
import com.nuvio.tv.ui.screens.player.focusChip
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.navigation.sourceSelectionRestoreTarget
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay as coroutineDelay
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import android.util.Log
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource


@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun StreamScreen(
    viewModel: StreamScreenViewModel = hiltViewModel(),
    startFromBeginning: Boolean = false,
    restoreSourceSelection: Boolean = false,
    onSourceSelectionRestoreHandled: () -> Unit = {},
    onBackPress: () -> Unit,
    onStreamSelected: (StreamPlaybackInfo) -> Unit,
    onAutoPlayResolved: (StreamPlaybackInfo) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val watchProgress by viewModel.watchProgress.collectAsStateWithLifecycle()
    val resumeProgress = streamResumeProgress(watchProgress, startFromBeginning)
    val resumePositionMs = resumeProgress?.position?.takeIf { it > 0L }
    val resumePercent = resumeProgress?.progressPercentage?.takeIf { it > 0f }
    val resumeText = when {
        resumePositionMs != null -> stringResource(
            R.string.stream_resume_from_time,
            com.nuvio.tv.ui.screens.detail.formatPlaybackTime(resumePositionMs)
        )
        resumePercent != null -> stringResource(R.string.stream_resume_from_percent, (resumePercent * 100).toInt())
        else -> null
    }
    val sharedStream by viewModel.sharedStream.collectAsStateWithLifecycle()
    val partySource by viewModel.partySource.collectAsStateWithLifecycle()
    val playerPreference by viewModel.playerPreference.collectAsStateWithLifecycle(
        initialValue = null
    )
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    var focusedStreamIndex by rememberSaveable { mutableStateOf(0) }
    var restoreFocusedStream by rememberSaveable { mutableStateOf(false) }
    var pendingRestoreOnResume by rememberSaveable { mutableStateOf(false) }
    var showPlayerChoiceDialog by remember { mutableStateOf(false) }
    var pendingPlaybackInfo by remember { mutableStateOf<StreamPlaybackInfo?>(null) }
    var showP2pConsentDialog by remember { mutableStateOf(false) }
    var pendingTorrentPlaybackInfo by remember { mutableStateOf<StreamPlaybackInfo?>(null) }
    val p2pEnabled by viewModel.p2pEnabled.collectAsStateWithLifecycle(initialValue = false)
    val streamBadgeSettings by viewModel.streamBadgeSettings.collectAsStateWithLifecycle(
        initialValue = StreamBadgeSettings()
    )
    val scope = rememberCoroutineScope()

    /*
     * Host the question in this screen, beside the P2P consent dialog, instead of the activity
     * level overlay. The local host is what makes the dialog appear over the source list before the
     * player is navigated to; the activity host remains only as a fallback for questions raised
     * after this screen is gone.
     */
    DisposableEffect(viewModel.rewatchConsentRepository) {
        viewModel.rewatchConsentRepository.setLocalHostActive(true)
        onDispose {
            viewModel.rewatchConsentRepository.setLocalHostActive(false)
            if (viewModel.rewatchConsentRepository.question.value != null) {
                viewModel.rewatchConsentRepository.dismiss()
            }
        }
    }

    val streamHazeState = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) HazeState() else null
    }

    LaunchedEffect(restoreSourceSelection) {
        if (restoreSourceSelection) {
            pendingRestoreOnResume = false
            restoreFocusedStream = true
        }
    }

    fun launchExternalPlayer(playbackInfo: StreamPlaybackInfo) {
        val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else return
        scope.coroutineLaunch {
            viewModel.launchExternalPlayer(
                playbackInfo = playbackInfo,
                url = url,
                startFromBeginning = startFromBeginning,
                context = context
            )
        }
    }

    fun openExternalInBrowser(playbackInfo: StreamPlaybackInfo): Boolean {
        if (!playbackInfo.isExternal) return false
        val url = playbackInfo.url?.takeIf { it.isNotBlank() } ?: return false
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val openedInBrowser = runCatching {
            context.startActivity(browserIntent)
        }.isSuccess
        if (!openedInBrowser) {
            // The external player records the provider after its own launch succeeds.
            launchExternalPlayer(playbackInfo)
            return true
        }
        viewModel.rememberPlayedPlugin(playbackInfo.bingeGroup)
        return true
    }

    fun launchInternalPlayer(playbackInfo: StreamPlaybackInfo) {
        scope.coroutineLaunch {
            viewModel.onInternalPlayerLaunching(playbackInfo)
            onStreamSelected(playbackInfo)
        }
    }

    fun routePlayback(playbackInfo: StreamPlaybackInfo) {
        if (openExternalInBrowser(playbackInfo)) {
            return
        }
        val preference = if (playbackInfo.forcesInternalPlayer) PlayerPreference.INTERNAL else playerPreference ?: return
        if (playbackInfo.isTorrent && !p2pEnabled) {
            pendingTorrentPlaybackInfo = playbackInfo
            showP2pConsentDialog = true
            return
        }
        when (preference) {
            PlayerPreference.INTERNAL -> {
                launchInternalPlayer(playbackInfo = playbackInfo)
            }
            PlayerPreference.EXTERNAL -> {
                if (playbackInfo.url != null || playbackInfo.isTorrent) {
                    launchExternalPlayer(playbackInfo)
                }
            }
            PlayerPreference.ASK_EVERY_TIME -> {
                pendingPlaybackInfo = playbackInfo
                showPlayerChoiceDialog = true
            }
        }
    }

    fun routeAutoPlay(playbackInfo: StreamPlaybackInfo) {
        if (openExternalInBrowser(playbackInfo)) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return
        }
        // Always check P2P consent for torrents, even in direct auto-play flow
        if (playbackInfo.isTorrent && !p2pEnabled) {
            pendingTorrentPlaybackInfo = playbackInfo
            showP2pConsentDialog = true
            return
        }
        val preference = if (playbackInfo.forcesInternalPlayer) PlayerPreference.INTERNAL else playerPreference ?: return
        if (uiState.isDirectAutoPlayFlow) {
            // Respect player preference even in direct autoplay flow
            when (preference) {
                PlayerPreference.EXTERNAL -> {
                    val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    url?.let { urlString ->
                        scope.coroutineLaunch {
                            viewModel.launchExternalPlayer(
                                playbackInfo = playbackInfo,
                                url = urlString,
                                startFromBeginning = startFromBeginning,
                                autoLaunch = true,
                                context = context
                            )
                            // Delay pop so external player appears on top
                            coroutineDelay(1000)
                            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            onBackPress()
                        }
                    }
                }
                PlayerPreference.ASK_EVERY_TIME -> {
                    pendingPlaybackInfo = playbackInfo
                    showPlayerChoiceDialog = true
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
                else -> {
                    scope.coroutineLaunch {
                        viewModel.onInternalPlayerLaunching(playbackInfo)
                        onAutoPlayResolved(playbackInfo)
                    }
                }
            }
            return
        } else {
            pendingRestoreOnResume = true
            routePlayback(playbackInfo)
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
        }
    }

    BackHandler {
        onBackPress()
    }

    LaunchedEffect(uiState.autoPlayStream) {
        val stream = uiState.autoPlayStream ?: return@LaunchedEffect
        // User aborted the auto-next chain that navigated here — don't auto-launch; show the list.
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        val playbackInfo = viewModel.resolveAutoPlayStreamForPlayback(
            stream = stream,
            progressPercent = (resumePercent?.toDouble() ?: 0.0) * 100.0
        )
        if (playbackInfo == null) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        // Torrent streams have url == null but carry an infoHash; navigation
        // builds a torrent:// sentinel URL downstream.
        if (playbackInfo.url != null || (playbackInfo.isTorrent && playbackInfo.infoHash != null)) {
            viewModel.awaitStreamLinkCacheSave()
            routeAutoPlay(playbackInfo)
        }
    }

    LaunchedEffect(uiState.playbackErrorMessage) {
        val message = uiState.playbackErrorMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.onPlaybackErrorShown()
    }

    // Once streams are resolved, release the MainActivity auto-next loader so it doesn't
    // mask this screen (whether it auto-launches a player or shows the manual list).
    LaunchedEffect(uiState.isLoading) {
        if (!uiState.isLoading) {
            viewModel.dismissExternalAutoNextOverlay(
                forceRelease = !uiState.isDirectAutoPlayFlow ||
                    playerPreference != PlayerPreference.EXTERNAL
            )
        }
    }

    LaunchedEffect(uiState.autoPlayPlaybackInfo) {
        val playbackInfo = uiState.autoPlayPlaybackInfo ?: return@LaunchedEffect
        // User aborted the auto-next chain that navigated here — don't auto-launch; show the list.
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        if (playbackInfo.url != null || (playbackInfo.isTorrent && playbackInfo.infoHash != null)) {
            // Torrent cached links still need P2P consent
            if (playbackInfo.isTorrent && !p2pEnabled) {
                pendingTorrentPlaybackInfo = playbackInfo
                showP2pConsentDialog = true
                return@LaunchedEffect
            }
            // Cached last links do not pass through resolveStreamForPlayback, so ask here too.
            viewModel.preparePlayback(
                playbackInfo,
                (resumePercent?.toDouble() ?: 0.0) * 100.0
            )
            // Respect player preference for cached links too
            when (if (playbackInfo.forcesInternalPlayer) PlayerPreference.INTERNAL else playerPreference ?: return@LaunchedEffect) {
                PlayerPreference.EXTERNAL -> {
                    val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    url?.let { urlString ->
                        Log.d("StreamScreen", "autoPlayPlaybackInfo EXTERNAL: launching player, will pop after 800ms")
                        viewModel.launchExternalPlayer(
                            playbackInfo = playbackInfo,
                            url = urlString,
                            startFromBeginning = startFromBeginning,
                            autoLaunch = true,
                            context = context
                        )
                    }
                    // Delay pop so external player appears on top, keep overlay visible
                    coroutineDelay(1000)
                    Log.d("StreamScreen", "autoPlayPlaybackInfo EXTERNAL: popping now")
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                    onBackPress()
                }
                PlayerPreference.ASK_EVERY_TIME -> {
                    pendingPlaybackInfo = playbackInfo
                    showPlayerChoiceDialog = true
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
                else -> {
                    viewModel.onInternalPlayerLaunching(playbackInfo)
                    onAutoPlayResolved(playbackInfo)
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Always dismiss overlay and stop tracking on resume
                // covers both ActivityResult path and fire-and-forget path.
                viewModel.stopExternalPlayerTracking()
                viewModel.onEvent(StreamScreenEvent.OnResume)
                if (pendingRestoreOnResume) {
                    restoreFocusedStream = true
                    pendingRestoreOnResume = false
                }
            } else if (event == Lifecycle.Event.ON_STOP) {
                // Backgrounded by the external player: playback behind it is healthy,
                // so the stuck-loader timeout must not treat it as stuck.
                viewModel.onHostStopped()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.abandonPendingUsenetPlayback()
        }
    }

    val showOverlay = uiState.showDirectAutoPlayOverlay || uiState.externalPlayerOverlayVisible

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        // Full screen backdrop
        StreamBackdrop(
            backdrop = uiState.backdrop ?: uiState.poster,
            isLoading = uiState.isLoading,
            modifier = if (streamHazeState != null && uiState.autoPlayDecided && !showOverlay) {
                Modifier.hazeSource(state = streamHazeState)
            } else {
                Modifier
            }
        )

        if (!uiState.autoPlayDecided) {
            LoadingOverlay(
                visible = true,
                backdropUrl = uiState.backdrop ?: uiState.poster,
                logoUrl = uiState.logo,
                title = uiState.title,
                message = stringResource(R.string.stream_finding_source),
                modifier = Modifier.fillMaxSize()
            )
        } else if (showOverlay) {
            LoadingOverlay(
                visible = true,
                backdropUrl = uiState.backdrop ?: uiState.poster,
                logoUrl = uiState.logo,
                title = uiState.title,
                message = if (uiState.directAutoPlayMessage != null) {
                    uiState.directAutoPlayMessage
                } else {
                    null
                },
                progress = uiState.directAutoPlayProgress,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Content overlay
            Row(
                modifier = Modifier.fillMaxSize()
            ) {
                // Left side - Title/Logo (centered vertically)
                LeftContentSection(
                    title = uiState.title,
                    logo = uiState.logo,
                    isEpisode = uiState.isEpisode,
                    season = uiState.season,
                    episode = uiState.episode,
                    episodeName = uiState.episodeName,
                    runtime = uiState.runtime,
                    genres = uiState.genres,
                    year = uiState.year,
                    modifier = Modifier
                        .weight(0.4f)
                        .fillMaxHeight()
                )

                // Right side - Streams container
                RightStreamSection(
                    isLoading = uiState.isLoading,
                    resumeText = resumeText,
                    error = uiState.error,
                    streams = uiState.filteredStreams,
                    availableAddons = uiState.availableAddons,
                    sourceChips = uiState.sourceChips,
                    selectedAddonFilter = uiState.selectedAddonFilter,
                    showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                    showAddonLogo = streamBadgeSettings.showAddonLogo,
                    badgePlacement = streamBadgeSettings.badgePlacement,
                    hasBadgeRules = streamBadgeSettings.rules.hasImport,
                    onAddonFilterSelected = { viewModel.onEvent(StreamScreenEvent.OnAddonFilterSelected(it)) },
                    onRefresh = { viewModel.onEvent(StreamScreenEvent.OnRefresh) },
                    sharedStream = sharedStream,
                    partySource = partySource,
                    onSharedStreamSelected = { stream ->
                        scope.coroutineLaunch {
                            val playbackInfo = viewModel.resolveStreamForPlayback(
                                stream = stream,
                                saveLastLink = false,
                                progressPercent = (resumePercent?.toDouble() ?: 0.0) * 100.0
                            )
                            if (playbackInfo != null) {
                                pendingRestoreOnResume = true
                                routePlayback(playbackInfo)
                                viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            }
                        }
                    },
                    onStreamSelected = { stream ->
                        val currentIndex = uiState.filteredStreams.indexOfFirst {
                            it.url == stream.url &&
                                it.infoHash == stream.infoHash &&
                                it.ytId == stream.ytId &&
                                it.serverTarget == stream.serverTarget &&
                                it.addonName == stream.addonName
                        }
                        if (currentIndex >= 0) {
                            focusedStreamIndex = currentIndex
                        }
                        scope.coroutineLaunch {
                            val playbackInfo = viewModel.resolveStreamForPlayback(
                                stream = stream,
                                progressPercent = (resumePercent?.toDouble() ?: 0.0) * 100.0
                            )
                            if (playbackInfo != null) {
                                viewModel.persistBingeGroupForStream(stream)
                                pendingRestoreOnResume = true
                                routePlayback(playbackInfo)
                                viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            }
                        }
                    },
                    focusedStreamIndex = focusedStreamIndex,
                    shouldRestoreFocusedStream = restoreFocusedStream,
                    onRestoreFocusedStreamHandled = {
                        restoreFocusedStream = false
                        if (restoreSourceSelection) {
                            onSourceSelectionRestoreHandled()
                        }
                    },
                    onRetry = { viewModel.onEvent(StreamScreenEvent.OnRetry) },
                    onExpandStreams = { viewModel.expandFilteredStreamsIfNeeded() },
                    hazeState = streamHazeState,
                    modifier = Modifier
                        .weight(0.6f)
                        .fillMaxHeight()
                )
            }
        }

        RewatchPromptOverlay(
            repository = viewModel.rewatchConsentRepository,
            isLocalHost = true
        )

        // Player choice dialog for "Ask every time" preference
        if (showPlayerChoiceDialog && pendingPlaybackInfo != null) {
            PlayerChoiceDialog(
                onInternalSelected = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo?.let { launchInternalPlayer(it) }
                    pendingPlaybackInfo = null
                },
                onExternalSelected = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo?.let { info ->
                        if (info.url != null || info.isTorrent) {
                            launchExternalPlayer(info)
                        }
                    }
                    pendingPlaybackInfo = null
                },
                onDismiss = {
                    viewModel.abandonPendingUsenetPlayback()
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo = null
                }
            )
        }

        if (showP2pConsentDialog && pendingTorrentPlaybackInfo != null) {
            P2pConsentDialog(
                onEnableP2p = {
                    viewModel.enableP2p()
                    showP2pConsentDialog = false
                    val info = pendingTorrentPlaybackInfo!!
                    pendingTorrentPlaybackInfo = null
                    routePlayback(info)
                },
                onDismiss = {
                    showP2pConsentDialog = false
                    pendingTorrentPlaybackInfo = null
                    // Cancelled P2P consent — fall back to manual stream selection
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
            )
        }

    }
}

@Composable
internal fun StreamBackdrop(
    backdrop: String?,
    isLoading: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val backdropWidthPx = remember(configuration.screenWidthDp, density) {
        with(density) { configuration.screenWidthDp.dp.roundToPx() }
    }
    val backdropHeightPx = remember(configuration.screenHeightDp, density) {
        with(density) { configuration.screenHeightDp.dp.roundToPx() }
    }
    val backgroundColor = NuvioTheme.colors.Background
    val backdropModel = remember(context, backdrop, backdropWidthPx, backdropHeightPx) {
        backdrop?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .size(width = backdropWidthPx, height = backdropHeightPx)
                .crossfade(false)
                .build()
        }
    }
    val imageAlphaState = animateFloatAsState(
        targetValue = if (isLoading) 0.7f else 0.5f,
        animationSpec = tween(500),
        label = "backdrop_image_alpha"
    )

    Box(modifier = modifier.fillMaxSize()) {
        // Backdrop image
        if (backdropModel != null) {
            AsyncImage(
                model = backdropModel,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlphaState.value },
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopEnd
            )
        }

        StreamGradientLayer(
            bgColor = backgroundColor,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun StreamGradientLayer(
    bgColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .drawWithCache {
                val combinedGradient = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.0f to bgColor,
                        0.15f to bgColor.copy(alpha = 0.85f),
                        0.30f to bgColor.copy(alpha = 0.40f),
                        0.50f to bgColor.copy(alpha = 0.15f),
                        0.70f to bgColor.copy(alpha = 0.40f),
                        0.85f to bgColor.copy(alpha = 0.85f),
                        1.0f to bgColor
                    ),
                    startX = 0f,
                    endX = size.width
                )
                onDrawBehind {
                    drawRect(brush = combinedGradient)
                }
            }
    )
}

@Composable
private fun LeftContentSection(
    title: String,
    logo: String?,
    isEpisode: Boolean,
    season: Int?,
    episode: Int?,
    episodeName: String?,
    runtime: Int?,
    genres: String?,
    year: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    var logoLoadFailed by remember(logo) { mutableStateOf(false) }
    val density = LocalDensity.current
    val logoMaxWidthPx = remember(configuration.screenWidthDp, density) {
        with(density) { (configuration.screenWidthDp * 0.4f).dp.roundToPx() }
    }
    val logoHeightPx = remember(density) {
        with(density) { 120.dp.roundToPx() }
    }
    val logoModel = remember(context, logo, logoMaxWidthPx, logoHeightPx) {
        logo?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .size(width = logoMaxWidthPx, height = logoHeightPx)
                .crossfade(false)
                .build()
        }
    }
    val infoText = remember(genres, year) {
        listOfNotNull(genres, year).joinToString(" • ")
    }
    Box(
        modifier = modifier.padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xl),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(0.8f)
        ) {
            if (logoModel != null && !logoLoadFailed) {
                AsyncImage(
                    model = logoModel,
                    contentDescription = title,
                    onError = { logoLoadFailed = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.Center
                )
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.displaySmall,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }

            // Show episode info or movie info
            if (isEpisode && season != null && episode != null) {
                // Episode info
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                Text(
                    text = stringResource(R.string.stream_episode_label, season, episode),
                    style = MaterialTheme.typography.titleLarge,
                    color = NuvioTheme.extendedColors.textSecondary,
                    textAlign = TextAlign.Center
                )
                if (episodeName != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    Text(
                        text = episodeName.localizeEpisodeTitle(LocalContext.current),
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
                if (runtime != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    val runtimeText = if (runtime >= 60) {
                        val hours = runtime / 60
                        val mins = runtime % 60
                        if (mins > 0) "${hours}h ${mins}m" else "${hours}h"
                    } else {
                        "${runtime}m"
                    }
                    Text(
                        text = runtimeText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.extendedColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                // Movie info - genres and year
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                if (infoText.isNotEmpty()) {
                    Text(
                        text = infoText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.extendedColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RightStreamSection(
    isLoading: Boolean,
    resumeText: String?,
    error: String?,
    streams: List<Stream>,
    availableAddons: List<String>,
    sourceChips: List<SourceChipItem>,
    selectedAddonFilter: String?,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    hasBadgeRules: Boolean = false,
    onAddonFilterSelected: (String?) -> Unit,
    onRefresh: () -> Unit,
    sharedStream: SharedStream?,
    partySource: PartySource?,
    onSharedStreamSelected: (Stream) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    focusedStreamIndex: Int,
    shouldRestoreFocusedStream: Boolean,
    onRestoreFocusedStreamHandled: () -> Unit,
    onRetry: () -> Unit,
    onExpandStreams: () -> Unit = {},
    hazeState: HazeState?,
    modifier: Modifier = Modifier
) {
    val isRtl = isRtlLayout()
    var enter by remember { mutableStateOf(false) }
    var firstStreamFocusRequestId by remember { mutableStateOf(0) }
    var listHasFocus by remember { mutableStateOf(false) }
    val focusedStreamKeyInListRef = remember { AtomicReference<String?>(null) }
    var userMovedFromFirstResult by remember { mutableStateOf(shouldRestoreFocusedStream) }
    var firstResultFocusAssigned by remember { mutableStateOf(shouldRestoreFocusedStream) }
    val scope = rememberCoroutineScope()
    var focusJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val orderedAddonNames = remember(availableAddons, sourceChips) {
        buildList {
            addAll(availableAddons)
            sourceChips.forEach { if (it.name !in this) add(it.name) }
        }
    }
    val firstStreamKey = streams.firstOrNull()?.stableKey(0)
    val refreshFocusRequester = remember { FocusRequester() }
    val allFocusRequester = remember { FocusRequester() }
    val addonFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val chipFocusRequesters = remember(orderedAddonNames) {
        // Remove stale entries for addons that no longer exist
        addonFocusRequesters.keys.retainAll(orderedAddonNames.toSet())
        buildList {
            add(refreshFocusRequester)
            add(allFocusRequester)
            orderedAddonNames.forEach { addon ->
                add(addonFocusRequesters.getOrPut(addon) { FocusRequester() })
            }
        }
    }
    val chipListState = rememberLazyListState()
    fun onAddonFilterSelectedGuarded(addon: String?) {
        userMovedFromFirstResult = true
        val targetRequester = if (addon == null) {
            chipFocusRequesters.getOrNull(1)
        } else {
            addonFocusRequesters[addon]
        }
        focusJob?.cancel()
        // Focus the chip before the results change: once the focused card is gone,
        // Compose would otherwise park focus on another chip first.
        focusJob = scope.coroutineLaunch(start = CoroutineStart.UNDISPATCHED) {
            chipListState.focusChip(chipFocusRequesters.indexOf(targetRequester), chipFocusRequesters)
        }
        onAddonFilterSelected(addon)
    }

    LaunchedEffect(Unit) {
        enter = true
    }
    LaunchedEffect(shouldRestoreFocusedStream) {
        if (shouldRestoreFocusedStream) {
            userMovedFromFirstResult = true
        }
    }
    LaunchedEffect(isLoading, firstStreamKey, userMovedFromFirstResult, firstResultFocusAssigned) {
        if (!isLoading && firstStreamKey != null && !userMovedFromFirstResult && !firstResultFocusAssigned) {
            firstResultFocusAssigned = true
            firstStreamFocusRequestId += 1
        }
    }
    var trackedFirstStreamKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(firstStreamKey, selectedAddonFilter, listHasFocus) {
        if (selectedAddonFilter != null) {
            trackedFirstStreamKey = firstStreamKey
            return@LaunchedEffect
        }
        val focusWasOnFirst = trackedFirstStreamKey != null &&
            focusedStreamKeyInListRef.get() == trackedFirstStreamKey
        if (firstStreamKey != null && trackedFirstStreamKey != null &&
            firstStreamKey != trackedFirstStreamKey &&
            listHasFocus && focusWasOnFirst
        ) {
            firstStreamFocusRequestId += 1
        }
        trackedFirstStreamKey = firstStreamKey
    }
    fun requestChipFocus(index: Int) {
        if (index !in chipFocusRequesters.indices) return
        userMovedFromFirstResult = true
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos { }
            chipListState.focusChip(index, chipFocusRequesters)
        }
    }

    Column(
        modifier = modifier
            .padding(top = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.xxxl)
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = enter,
            enter = fadeIn(animationSpec = tween(260)) +
                slideInHorizontally(
                    animationSpec = tween(260),
                    initialOffsetX = { fullWidth -> (fullWidth * 0.06f).toInt().towardEnd(isRtl) }
                ),
            exit = fadeOut(animationSpec = tween(120))
        ) {
            // Content area – resume pill, addon chips and streams all inside one card
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(NuvioTheme.radii.xl))
                    .then(
                        if (hazeState != null) {
                            Modifier.hazeEffect(state = hazeState) {
                                blurRadius = NuvioTheme.effects.blurPanel
                                noiseFactor = 0.04f
                                inputScale = HazeInputScale.Fixed(0.66f)
                            }
                        } else {
                            Modifier
                        }
                    )
                    .background(
                        if (hazeState != null) {
                            Color(0xFF1C1C1E).copy(alpha = 0.65f)
                        } else {
                            NuvioTheme.colors.BackgroundCard.copy(alpha = 0.5f)
                        }
                    )
                    .padding(NuvioTheme.spacing.lg)
            ) {
                resumeText?.let { text ->
                    Box(
                        modifier = Modifier
                            .padding(bottom = NuvioTheme.spacing.sm)
                            .height(36.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(NuvioTheme.colors.BackgroundCard)
                            .border(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border, RoundedCornerShape(20.dp))
                            .padding(horizontal = NuvioTheme.spacing.lg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = NuvioTheme.colors.TextPrimary
                        )
                    }
                }

                // Addon filter chips
                Box(modifier = Modifier.height(NuvioTheme.spacing.huge)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = sourceChips.isNotEmpty() || (!isLoading && availableAddons.isNotEmpty()),
                        enter = fadeIn(animationSpec = tween(300)),
                        exit = fadeOut(animationSpec = tween(300))
                    ) {
                        AddonFilterChips(
                            addons = availableAddons,
                            sourceChips = sourceChips,
                            selectedAddon = selectedAddonFilter,
                            isStillFetching = sourceChips.any { it.status == SourceChipStatus.LOADING },
                            onRefresh = {
                                userMovedFromFirstResult = false
                                firstResultFocusAssigned = false
                                onRefresh()
                            },
                            onAddonSelected = { onAddonFilterSelected(it) },
                            externalFocusRequesters = chipFocusRequesters,
                            externalOrderedNames = orderedAddonNames,
                            chipListState = chipListState,
                            debugTag = "StreamScreen"
                        )
                    }
                }

                // Streams / loading / error / empty
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        sharedStream == null && isLoading -> {
                            LoadingState(showAddonLogo = showAddonLogo)
                        }
                        sharedStream == null && error != null -> {
                            ErrorState(
                                message = error,
                                onRetry = onRetry
                            )
                        }
                        sharedStream == null && streams.isEmpty() -> {
                            EmptyState()
                        }
                        else -> {
                            StreamsList(
                                streams = streams,
                                sharedStream = sharedStream,
                                partySource = partySource,
                                onSharedStreamSelected = onSharedStreamSelected,
                                onStreamSelected = onStreamSelected,
                                focusedStreamIndex = focusedStreamIndex,
                                shouldRestoreFocusedStream = shouldRestoreFocusedStream,
                                onRestoreFocusedStreamHandled = onRestoreFocusedStreamHandled,
                                firstStreamFocusRequestId = firstStreamFocusRequestId,
                                availableAddons = availableAddons,
                                selectedAddonFilter = selectedAddonFilter,
                                showFileSizeBadges = showFileSizeBadges,
                                showAddonLogo = showAddonLogo,
                                badgePlacement = badgePlacement,
                                hasBadgeRules = hasBadgeRules,
                                onAddonFilterSelected = { onAddonFilterSelectedGuarded(it) },
                                orderedAddonNames = orderedAddonNames,
                                onRequestChipFocus = { requestChipFocus(it) },
                                onUserNavigatedFromFirstResult = {
                                    userMovedFromFirstResult = true
                                },
                                onFocusedStreamKeyChanged = { focusedStreamKeyInListRef.set(it) },
                                onFocusChanged = { listHasFocus = it },
                                onExpandStreams = onExpandStreams
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LoadingState(showAddonLogo: Boolean = true) {
    StreamsSkeletonList(showAddonLogo = showAddonLogo)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(NuvioTheme.spacing.xxl)
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            modifier = Modifier.size(NuvioTheme.spacing.xxxl),
            tint = NuvioTheme.colors.Error
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

        var isFocused by remember { mutableStateOf(false) }
        Card(
            onClick = onRetry,
            modifier = Modifier.onFocusChanged { isFocused = it.isFocused },
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                focusedContainerColor = NuvioTheme.colors.Secondary
            ),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = RoundedCornerShape(NuvioTheme.radii.sm)
                )
            ),
            shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.sm)),
            scale = CardDefaults.scale(focusedScale = 1.02f)
        ) {
            Text(
                text = stringResource(R.string.stream_retry),
                style = MaterialTheme.typography.labelLarge,
                color = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(NuvioTheme.spacing.xxl)
    ) {
        Text(
            text = stringResource(R.string.stream_no_streams),
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))

        Text(
            text = stringResource(R.string.stream_no_streams_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StreamsList(
    streams: List<Stream>,
    sharedStream: SharedStream?,
    partySource: PartySource?,
    onSharedStreamSelected: (Stream) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    focusedStreamIndex: Int = 0,
    shouldRestoreFocusedStream: Boolean = false,
    onRestoreFocusedStreamHandled: () -> Unit = {},
    firstStreamFocusRequestId: Int = 0,
    availableAddons: List<String> = emptyList(),
    selectedAddonFilter: String? = null,
    showFileSizeBadges: Boolean = true,
    showAddonLogo: Boolean = true,
    badgePlacement: StreamBadgePlacement = StreamBadgePlacement.BOTTOM,
    hasBadgeRules: Boolean = false,
    onAddonFilterSelected: (String?) -> Unit = {},
    orderedAddonNames: List<String> = emptyList(),
    onRequestChipFocus: (Int) -> Unit = {},
    onUserNavigatedFromFirstResult: () -> Unit = {},
    onFocusedStreamKeyChanged: (String?) -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    onExpandStreams: () -> Unit = {}
) {
    val isRtl = isRtlLayout()
    val lastKeyRepeatDispatchRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    val restoreFocusRequester = remember { FocusRequester() }
    val streamListState = rememberLazyListState()
    val streamKeys = remember(streams) {
        val seen = mutableMapOf<String, Int>()
        streams.map { stream ->
            val base = stream.stableKey(0)
            val occurrence = seen.getOrDefault(base, 0)
            seen[base] = occurrence + 1
            stream.stableKey(occurrence)
        }
    }
    val firstStreamKey = streamKeys.firstOrNull()
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    remember(streamKeys) {
        val validKeys = streamKeys.toHashSet()
        streamFocusRequesters.keys.retainAll(validKeys)
    }
    val firstCardHasFocusRef = remember(firstStreamKey) { AtomicBoolean(false) }
    val sharedFocusRequester = remember { FocusRequester() }
    val sharedCardHasFocusRef = remember { AtomicBoolean(false) }
    val partySourceLabel = stringResource(R.string.party_source)

    val focusedStreamKeyRef = remember { AtomicReference<String?>(null) }
    val prevStreamKeysRef = remember { AtomicReference(streamKeys) }

    LaunchedEffect(streamKeys) {
        val prevKeys = prevStreamKeysRef.getAndSet(streamKeys)
        val key = focusedStreamKeyRef.get()
        if (key != null && prevKeys !== streamKeys) {
            val oldIndex = prevKeys.indexOf(key)
            val newIndex = streamKeys.indexOf(key)
            if (oldIndex >= 0 && newIndex >= 0 && oldIndex != newIndex && oldIndex > 0) {
                val shift = newIndex - oldIndex
                val correctedFirst = (streamListState.firstVisibleItemIndex + shift)
                    .coerceIn(0, (streamKeys.size - 1).coerceAtLeast(0))
                try {
                    streamListState.scrollToItem(correctedFirst, streamListState.firstVisibleItemScrollOffset)
                } catch (_: Exception) { }
                withFrameNanos { }
                runCatching { streamFocusRequesters[key]?.requestFocus() }
            }
        }
    }

    // Reset scroll position to the top when the addon filter changes (#2538).
    LaunchedEffect(selectedAddonFilter) {
        streamListState.scrollToItem(0)
    }

    LaunchedEffect(firstStreamFocusRequestId) {
        val requestedKey = firstStreamKey
        if (firstStreamFocusRequestId <= 0 || requestedKey == null) return@LaunchedEffect
        streamListState.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (firstCardHasFocusRef.get() || sharedCardHasFocusRef.get()) return@LaunchedEffect
            runCatching {
                if (sharedStream != null) sharedFocusRequester.requestFocus()
                else streamFocusRequesters.getValue(requestedKey).requestFocus()
            }
        }
    }

    val sharedStreamUrl = sharedStream?.stream?.url
    LaunchedEffect(sharedStreamUrl) {
        if (sharedStreamUrl == null || shouldRestoreFocusedStream) return@LaunchedEffect
        streamListState.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (sharedCardHasFocusRef.get()) return@LaunchedEffect
            runCatching { sharedFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(shouldRestoreFocusedStream, focusedStreamIndex, streams.size) {
        if (!shouldRestoreFocusedStream) return@LaunchedEffect
        val targetIndex = sourceSelectionRestoreTarget(focusedStreamIndex, streams.size)
        if (targetIndex == null) {
            onRestoreFocusedStreamHandled()
            return@LaunchedEffect
        }
        repeat(2) { withFrameNanos { } }
        try {
            streamListState.scrollToItem(targetIndex)
            withFrameNanos { }
            restoreFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
        onRestoreFocusedStreamHandled()
    }

    // Load more streams when scrolling near the bottom of the current page.
    val currentOnExpandStreams by rememberUpdatedState(onExpandStreams)
    LaunchedEffect(streamListState, streams.size) {
        snapshotFlow {
            streamListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= streams.size - 20) {
                    currentOnExpandStreams()
                }
            }
    }

    LazyColumn(
        state = streamListState,
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .onKeyEvent { event ->
                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false

                // Throttle rapid key repeats (long-press)
                if (event.nativeKeyEvent.repeatCount > 0) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastKeyRepeatDispatchRef.get() < 112L) return@onKeyEvent true
                    lastKeyRepeatDispatchRef.set(now)
                }
                if (event.key == Key.DirectionDown) {
                    onUserNavigatedFromFirstResult()
                }
                if (orderedAddonNames.isEmpty()) return@onKeyEvent false
                val allOptions = listOf<String?>(null) + orderedAddonNames
                val currentIdx = allOptions.indexOf(selectedAddonFilter)
                when (event.key) {
                    Key.DirectionLeft -> {
                        if (isRtl) {
                            if (currentIdx < allOptions.lastIndex) { onAddonFilterSelected(allOptions[currentIdx + 1]); true } else true
                        } else {
                            if (currentIdx > 0) { onAddonFilterSelected(allOptions[currentIdx - 1]); true }
                            else { true }
                        }
                    }
                    Key.DirectionRight -> {
                        if (isRtl) {
                            if (currentIdx > 0) { onAddonFilterSelected(allOptions[currentIdx - 1]); true }
                            else { true }
                        } else {
                            if (currentIdx < allOptions.lastIndex) { onAddonFilterSelected(allOptions[currentIdx + 1]); true } else true
                        }
                    }
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
        contentPadding = PaddingValues(start = NuvioTheme.spacing.sm, end = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.xxl)
    ) {
        sharedStream?.let { shared ->
            item(key = "party_shared_stream") {
                Column(
                    modifier = Modifier.padding(vertical = NuvioTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.party_shared_by, shared.hostName),
                        style = MaterialTheme.typography.labelLarge,
                        color = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.padding(start = NuvioTheme.spacing.xs)
                    )
                    StreamProviderHeader(streamProviderHeader(shared.stream))
                    StreamCard(
                        stream = shared.stream,
                        showFileSizeBadges = showFileSizeBadges,
                        showAddonLogo = showAddonLogo,
                        badgePlacement = badgePlacement,
                        onClick = { onSharedStreamSelected(shared.stream) },
                        focusRequester = sharedFocusRequester,
                        onFocusChanged = { focused -> sharedCardHasFocusRef.set(focused) },
                        onUpKey = {
                            val idx = if (selectedAddonFilter == null) 1
                                      else orderedAddonNames.indexOf(selectedAddonFilter) + 2
                            onRequestChipFocus(idx)
                        },
                        outlined = true
                    )
                }
            }
        }
        itemsIndexed(streams, key = { index, _ ->
            streamKeys[index]
        }) { index, stream ->
            Column(
                modifier = Modifier.padding(vertical = NuvioTheme.spacing.xs),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
            ) {
                StreamProviderHeader(streamProviderHeader(stream, streams.getOrNull(index - 1)))
                val isPartySource = partySource?.matches(stream) == true
                StreamCard(
                    stream = stream,
                    showFileSizeBadges = showFileSizeBadges,
                    showAddonLogo = showAddonLogo,
                    badgePlacement = badgePlacement,
                    reserveBadgeSpace = hasBadgeRules && stream.badges.isEmpty(),
                    label = partySourceLabel.takeIf { isPartySource },
                    onClick = { onStreamSelected(stream) },
                    focusRequester = when {
                        shouldRestoreFocusedStream && index == focusedStreamIndex.coerceIn(0, (streams.lastIndex).coerceAtLeast(0)) -> restoreFocusRequester
                        else -> streamFocusRequesters.getOrPut(streamKeys[index]) { FocusRequester() }
                    },
                    onFocusChanged = { focused ->
                        if (focused) {
                            val key = streamKeys.getOrNull(index)
                            focusedStreamKeyRef.set(key)
                            onFocusedStreamKeyChanged(key)
                        }
                        if (index == 0) {
                            firstCardHasFocusRef.set(focused)
                        }
                    },
                    onUpKey = if (index == 0 && sharedStream == null) {{
                        val idx = if (selectedAddonFilter == null) 1
                                  else orderedAddonNames.indexOf(selectedAddonFilter) + 2
                        onRequestChipFocus(idx)
                    }} else null
                )
            }
        }
    }
}

@Composable
private fun StreamProviderHeader(sourceName: String?) {
    sourceName?.let { sourceName ->
        Text(
            text = sourceName,
            modifier = Modifier.padding(start = NuvioTheme.spacing.lg),
            style = MaterialTheme.typography.labelSmall.copy(
                textDirection = sourceName.contentTextDirection()
            ),
            color = NuvioTheme.extendedColors.textSecondary
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StreamCard(
    stream: Stream,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    reserveBadgeSpace: Boolean = false,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    onUpKey: (() -> Unit)? = null,
    outlined: Boolean = false,
    label: String? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val unknownStreamLabel = stringResource(R.string.stream_unknown)
    val streamName = remember(stream, unknownStreamLabel) { stream.getDisplayNameOrNull() ?: unknownStreamLabel }
    val streamDescription = remember(stream) { stream.getDisplayDescription() }
    val hasBadges = stream.badges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null) || reserveBadgeSpace
    val cardShape = RoundedCornerShape(NuvioTheme.radii.md)
    val hasGradientFocusRing = NuvioTheme.palette.focusRingGradient.size > 1

    var isFocused by remember { mutableStateOf(false) }

    // Track whether badges transitioned from empty to non-empty while this
    // card was composed. If they did, we animate. If the card enters
    // composition with badges already present (tab switch), no animation.
    val hadBadgesOnFirstComposition = remember { stream.badges.isNotEmpty() }
    val shouldAnimateBadges = stream.badges.isNotEmpty() && !hadBadgesOnFirstComposition
    // Pre-upscale: decode at 2× target pixels so the hardware compositor
    // has enough pixel data for smooth edges inside Card RenderNodes.
    val logoDecodeSize = remember(density) {
        with(density) { NuvioTheme.spacing.xxl.roundToPx() } * 2
    }
    val addonLogoModel = remember(context, stream.addonLogo, logoDecodeSize) {
        stream.addonLogo?.let { logo ->
            ImageRequest.Builder(context)
                .data(logo)
                .size(width = logoDecodeSize, height = logoDecodeSize)
                .memoryCacheKey("${logo}_${logoDecodeSize}x${logoDecodeSize}")
                .crossfade(false)
                .build()
        }
    }

    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                isFocused = it.isFocused
                onFocusChanged?.invoke(it.isFocused)
            }
            .then(if (onUpKey != null) Modifier.onKeyEvent { event ->
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && event.key == Key.DirectionUp) {
                    onUpKey(); true
                } else false
            } else Modifier),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundElevated,
            focusedContainerColor = NuvioTheme.colors.BackgroundElevated
        ),
        shape = CardDefaults.shape(shape = cardShape),
        border = if (hasGradientFocusRing) {
            CardDefaults.border(
                border = outlineBorder(outlined, cardShape),
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = cardShape
                )
            )
        } else {
            CardDefaults.border(border = outlineBorder(outlined, cardShape))
        },
        scale = CardDefaults.scale(focusedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NuvioTheme.spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
            ) {
                if (hasBadges && badgePlacement == StreamBadgePlacement.TOP) {
                    if (stream.badges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null)) {
                        StreamBadgeChips(
                            badges = stream.badges,
                            fileSizeBytes = stream.behaviorHints?.videoSize,
                            showFileSizeBadge = showFileSizeBadges,
                            animate = shouldAnimateBadges,
                            focused = isFocused
                        )
                    } else {
                        Spacer(modifier = Modifier.height(20.dp))
                    }
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))
                }

                Row(
                    modifier = Modifier.align(streamName.contentTextDirection().toAbsoluteAlignment()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                ) {
                    Text(
                        text = streamName,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium.copy(
                            textDirection = streamName.contentTextDirection()
                        ),
                        color = NuvioTheme.colors.TextPrimary
                    )
                    if (label != null) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = NuvioTheme.colors.Secondary,
                            maxLines = 1
                        )
                    }
                }

                streamDescription?.let { description ->
                    if (description.isNotBlank() && description != streamName) {
                        Text(
                            text = description,
                            modifier = Modifier.align(description.contentTextDirection().toAbsoluteAlignment()),
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDirection = description.contentTextDirection()
                            ),
                            color = NuvioTheme.extendedColors.textSecondary
                        )
                    }
                }

                if (hasBadges && badgePlacement == StreamBadgePlacement.BOTTOM) {
                    if (stream.badges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null)) {
                        StreamBadgeChips(
                            badges = stream.badges,
                            fileSizeBytes = stream.behaviorHints?.videoSize,
                            showFileSizeBadge = showFileSizeBadges,
                            animate = shouldAnimateBadges,
                            focused = isFocused,
                            modifier = Modifier.padding(top = NuvioTheme.spacing.xxs)
                        )
                    } else {
                        Spacer(modifier = Modifier.height(22.dp))
                    }
                }
            }

            if (showAddonLogo) {
                Column(
                    horizontalAlignment = Alignment.End
                ) {
                    if (addonLogoModel != null) {
                        AsyncImage(
                            model = addonLogoModel,
                            // Decorative: the addon name is announced by the sibling Text below,
                            // so naming the logo too would duplicate it in the merged card.
                            contentDescription = null,
                            modifier = Modifier
                                .size(NuvioTheme.spacing.xxl)
                                .clip(RoundedCornerShape(NuvioTheme.radii.xs)),
                            contentScale = ContentScale.Fit
                        )
                    }

                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))

                    Text(
                        text = stream.addonName,
                        style = MaterialTheme.typography.labelSmall.copy(
                            textDirection = stream.addonName.contentTextDirection()
                        ),
                        color = NuvioTheme.extendedColors.textTertiary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun outlineBorder(outlined: Boolean, shape: RoundedCornerShape): Border =
    if (outlined) {
        Border(
            border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Primary.copy(alpha = 0.65f)),
            shape = shape
        )
    } else {
        Border.None
    }

@Composable
internal fun PlayerChoiceDialog(
    onInternalSelected: () -> Unit,
    onExternalSelected: () -> Unit,
    onDismiss: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(NuvioTheme.radii.xl))
                .background(NuvioTheme.colors.BackgroundCard)
        ) {
            Column(
                modifier = Modifier
                    .width(400.dp)
                    .padding(NuvioTheme.spacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.stream_player_picker_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    var internalFocused by remember { mutableStateOf(false) }
                    Card(
                        onClick = onInternalSelected,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .onFocusChanged { internalFocused = it.isFocused },
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundElevated,
                            focusedContainerColor = NuvioTheme.colors.Secondary
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                shape = RoundedCornerShape(NuvioTheme.radii.md)
                            )
                        ),
                        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
                        scale = CardDefaults.scale(focusedScale = 1.05f)
                    ) {
                        Text(
                            text = stringResource(R.string.stream_player_internal),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (internalFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                            modifier = Modifier
                                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 14.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }

                    var externalFocused by remember { mutableStateOf(false) }
                    Card(
                        onClick = onExternalSelected,
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { externalFocused = it.isFocused },
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundElevated,
                            focusedContainerColor = NuvioTheme.colors.Secondary
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                shape = RoundedCornerShape(NuvioTheme.radii.md)
                            )
                        ),
                        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
                        scale = CardDefaults.scale(focusedScale = 1.05f)
                    ) {
                        Text(
                            text = stringResource(R.string.stream_player_external),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (externalFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                            modifier = Modifier
                                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 14.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
