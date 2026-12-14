@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardBorder
import androidx.tv.material3.CardColors
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncSettings
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncStatus
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.updater.UpdateUiState
import com.nuvio.tv.updater.UpdateViewModel

@Immutable
internal data class SettingsVoiceSearchState(
    val isAvailable: Boolean,
    val isListening: Boolean,
    val rmsLevel: Float,
    val launch: () -> Unit
)

@Composable
internal fun rememberSettingsVoiceSearch(
    onQueryRecognized: (String) -> Unit
): SettingsVoiceSearchState {
    val context = LocalContext.current
    val strVoiceNoSpeechState = rememberUpdatedState(stringResource(R.string.search_voice_no_speech))
    val strVoiceMicPermissionState = rememberUpdatedState(stringResource(R.string.search_voice_mic_permission))
    val strVoiceFailedState = rememberUpdatedState(stringResource(R.string.search_voice_failed))
    val strVoiceUnavailable = stringResource(R.string.search_voice_unavailable)

    var isVoiceListening by remember { mutableStateOf(false) }
    var voiceRmsLevel by remember { mutableFloatStateOf(0f) }
    val onVoiceQueryResultState = rememberUpdatedState<(String) -> Unit> { recognized ->
        if (recognized.isNotBlank()) {
            onQueryRecognized(recognized)
        } else {
            Toast.makeText(context, strVoiceNoSpeechState.value, Toast.LENGTH_SHORT).show()
        }
    }

    val isVoiceSearchAvailable = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    val recognizerHolder = remember(context, isVoiceSearchAvailable) {
        object {
            var instance: SpeechRecognizer? = null
        }
    }
    val recognitionListener = remember(recognizerHolder, context) {
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                voiceRmsLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                isVoiceListening = false
                voiceRmsLevel = 0f
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        Toast.makeText(context, strVoiceNoSpeechState.value, Toast.LENGTH_SHORT).show()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> Unit
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        Toast.makeText(context, strVoiceMicPermissionState.value, Toast.LENGTH_SHORT).show()
                    else ->
                        Toast.makeText(context, strVoiceFailedState.value, Toast.LENGTH_SHORT).show()
                }
            }

            override fun onResults(resultsBundle: Bundle?) {
                isVoiceListening = false
                voiceRmsLevel = 0f
                val recognized = resultsBundle
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .trim()
                onVoiceQueryResultState.value(recognized)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
        }
    }
    val buildRecognizeIntent: () -> Intent = {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
    }
    val startVoiceListening: () -> Unit = {
        val recognizer = recognizerHolder.instance
            ?: if (isVoiceSearchAvailable) {
                runCatching {
                    SpeechRecognizer.createSpeechRecognizer(context).apply {
                        setRecognitionListener(recognitionListener)
                    }
                }.getOrNull()?.also { recognizerHolder.instance = it }
            } else {
                null
            }
        if (recognizer == null) {
            isVoiceListening = false
            Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
        } else {
            isVoiceListening = true
            runCatching {
                recognizer.cancel()
                recognizer.startListening(buildRecognizeIntent())
            }.onFailure {
                isVoiceListening = false
                Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }
    var recordAudioPermissionGranted by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val requestAudioPermission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        recordAudioPermissionGranted = granted
        if (granted) {
            startVoiceListening()
        } else {
            Toast.makeText(context, strVoiceMicPermissionState.value, Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(recognizerHolder) {
        onDispose {
            recognizerHolder.instance?.setRecognitionListener(null)
            recognizerHolder.instance?.destroy()
            recognizerHolder.instance = null
        }
    }

    val launchVoiceSearch: () -> Unit = {
        if (!isVoiceSearchAvailable) {
            Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
        } else if (!recordAudioPermissionGranted) {
            requestAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            startVoiceListening()
        }
    }

    return remember(
        isVoiceSearchAvailable,
        isVoiceListening,
        voiceRmsLevel,
        recognizerHolder,
        recordAudioPermissionGranted
    ) {
        SettingsVoiceSearchState(
            isAvailable = isVoiceSearchAvailable,
            isListening = isVoiceListening,
            rmsLevel = voiceRmsLevel,
            launch = launchVoiceSearch
        )
    }
}

@Composable
internal fun SettingsRailSearchItem(
    query: String,
    isEditing: Boolean,
    isSelected: Boolean,
    suppressSelectedVisual: Boolean,
    voiceSearch: SettingsVoiceSearchState,
    voiceFocusRequester: FocusRequester,
    searchBoxFocusRequester: FocusRequester,
    textInputFocusRequester: FocusRequester,
    onVoiceFocused: () -> Unit,
    onVoiceFocusChanged: (Boolean) -> Unit,
    onSearchBoxFocused: () -> Unit,
    onSearchBoxFocusChanged: (Boolean) -> Unit,
    onVoiceClick: () -> Unit,
    onStartEditing: () -> Unit,
    onStopEditing: (moveToResults: Boolean, returnFocusToBox: Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onTextFieldFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var isVoiceFocused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.xxs, bottom = NuvioTheme.spacing.xxs)
            .settingsOptionRow(searchBoxFocusRequester),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        if (voiceSearch.isAvailable) {
            SettingsMenuVoiceButton(
                isListening = voiceSearch.isListening,
                rmsLevel = voiceSearch.rmsLevel,
                isHorizon = false,
                focusRequester = voiceFocusRequester,
                onFocused = onVoiceFocused,
                onFocusChanged = { focused ->
                    isVoiceFocused = focused
                    onVoiceFocusChanged(focused)
                },
                onClick = onVoiceClick
            )
        }

        SettingsMenuSearchField(
            query = query,
            isEditing = isEditing,
            isSelected = isSelected,
            suppressSelectedVisual = suppressSelectedVisual || isVoiceFocused || voiceSearch.isListening,
            isHorizon = false,
            placeholder = stringResource(R.string.settings_search_title),
            boxFocusRequester = searchBoxFocusRequester,
            textInputFocusRequester = textInputFocusRequester,
            onFocused = onSearchBoxFocused,
            onFocusChanged = onSearchBoxFocusChanged,
            onStartEditing = onStartEditing,
            onStopEditing = onStopEditing,
            onQueryChange = onQueryChange,
            onTextFieldFocusChanged = onTextFieldFocusChanged,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
internal fun SettingsTopBarSearchItem(
    query: String,
    isEditing: Boolean,
    isSelected: Boolean,
    suppressSelectedVisual: Boolean,
    voiceSearch: SettingsVoiceSearchState,
    voiceFocusRequester: FocusRequester,
    searchBoxFocusRequester: FocusRequester,
    textInputFocusRequester: FocusRequester,
    onVoiceFocused: () -> Unit,
    onVoiceFocusChanged: (Boolean) -> Unit,
    onSearchBoxFocused: () -> Unit,
    onSearchBoxFocusChanged: (Boolean) -> Unit,
    onVoiceClick: () -> Unit,
    onStartEditing: () -> Unit,
    onStopEditing: (moveToResults: Boolean, returnFocusToBox: Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onTextFieldFocusChanged: (Boolean) -> Unit,
    onFocusedTabPositioned: ((LayoutCoordinates) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var isVoiceFocused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.settingsOptionRow(searchBoxFocusRequester),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        if (voiceSearch.isAvailable) {
            SettingsMenuVoiceButton(
                isListening = voiceSearch.isListening,
                rmsLevel = voiceSearch.rmsLevel,
                isHorizon = true,
                focusRequester = voiceFocusRequester,
                onFocused = onVoiceFocused,
                onFocusChanged = { focused ->
                    isVoiceFocused = focused
                    onVoiceFocusChanged(focused)
                },
                onClick = onVoiceClick,
                onFocusedTabPositioned = onFocusedTabPositioned
            )
        }

        SettingsMenuSearchField(
            query = query,
            isEditing = isEditing,
            isSelected = isSelected,
            suppressSelectedVisual = suppressSelectedVisual || isVoiceFocused || voiceSearch.isListening,
            isHorizon = true,
            placeholder = stringResource(R.string.settings_search_placeholder),
            boxFocusRequester = searchBoxFocusRequester,
            textInputFocusRequester = textInputFocusRequester,
            onFocused = onSearchBoxFocused,
            onFocusChanged = onSearchBoxFocusChanged,
            onStartEditing = onStartEditing,
            onStopEditing = onStopEditing,
            onQueryChange = onQueryChange,
            onTextFieldFocusChanged = onTextFieldFocusChanged,
            onFocusedTabPositioned = onFocusedTabPositioned,
            modifier = Modifier.width(196.dp)
        )
    }
}

@Composable
internal fun SettingsSearchContent(
    query: String,
    isVoiceListening: Boolean,
    onClearQuery: () -> Unit,
    onOpenResult: (SettingsSearchEntry) -> Unit,
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isWatchPartyAvailable: Boolean,
    isAddonManagementReadOnly: Boolean,
    focusFirstResultRequestId: Long = 0L,
    onFocusFirstResultConsumed: () -> Unit = {},
    restoreResultKey: String? = null,
    restoreResultRequestId: Long = 0L,
    onRestoreResultFocusConsumed: () -> Unit = {},
    onReturnToSearchInput: () -> Unit = {},
    onHasFocusableContentChanged: (Boolean) -> Unit = {},
    searchViewModel: SettingsSearchViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val dynamicState by searchViewModel.dynamicState.collectAsStateWithLifecycle()
    val updateState: UpdateUiState? = if (AppFeaturePolicy.inAppUpdatesEnabled && context is ComponentActivity) {
        hiltViewModel<UpdateViewModel>(context).uiState.collectAsStateWithLifecycle().value
    } else {
        null
    }

    LaunchedEffect(context) {
        AutoSyncPreferences.ensureLoaded(context)
        AudioSyncFallback.initialize(context)
    }
    val autoSyncEnabled by AutoSyncPreferences.enabled.collectAsStateWithLifecycle()
    val audioSyncFallbackEnabled by AudioSyncSettings.fallbackEnabled.collectAsStateWithLifecycle()
    val speechModelState by SubtitleSyncStatus.speechModel.collectAsStateWithLifecycle()

    val visibility = remember(
        dynamicState,
        updateState,
        isPrimaryProfile,
        isEssentialMode,
        isDebugBuild,
        isWatchPartyAvailable,
        isAddonManagementReadOnly,
        autoSyncEnabled,
        audioSyncFallbackEnabled,
        speechModelState.sizeMb,
        searchViewModel.usesEmailPasswordLogin
    ) {
        SettingsSearchVisibility(
            isPrimaryProfile = isPrimaryProfile,
            isEssentialMode = isEssentialMode,
            isDebugBuild = isDebugBuild,
            isWatchPartyAvailable = isWatchPartyAvailable,
            isAddonManagementReadOnly = isAddonManagementReadOnly,
            pluginsEnabled = AppFeaturePolicy.pluginsEnabled,
            inAppUpdatesEnabled = AppFeaturePolicy.inAppUpdatesEnabled,
            supportNuvioEnabled = AppFeaturePolicy.supportNuvioEnabled,
            inAppTrailerPlaybackEnabled = AppFeaturePolicy.inAppTrailerPlaybackEnabled,
            youTubeTrailerPlaybackEnabled = AppFeaturePolicy.youTubeTrailerPlaybackEnabled,
            isAndroidSPlus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            usesEmailPasswordLogin = searchViewModel.usesEmailPasswordLogin,
            isSignedIn = dynamicState.isSignedIn,
            amoledMode = dynamicState.amoledMode,
            ambientModeEnabled = dynamicState.ambientModeEnabled,
            selectedHomeLayout = dynamicState.selectedHomeLayout,
            heroSectionEnabled = dynamicState.heroSectionEnabled,
            modernSidebarEnabled = dynamicState.modernSidebarEnabled,
            discoverLocation = dynamicState.discoverLocation,
            continueWatchingEnabled = dynamicState.continueWatchingEnabled,
            useEpisodeThumbnailsInCw = dynamicState.useEpisodeThumbnailsInCw,
            focusedPosterBackdropExpandEnabled = dynamicState.focusedPosterBackdropExpandEnabled,
            focusedPosterBackdropTrailerEnabled = dynamicState.focusedPosterBackdropTrailerEnabled,
            modernLandscapePostersEnabled = dynamicState.modernLandscapePostersEnabled,
            cardDepthEnabled = dynamicState.cardDepthEnabled,
            customPosterActive = dynamicState.customPosterActive,
            detailPageTrailerAutoplayEnabled = dynamicState.detailPageTrailerAutoplayEnabled,
            detailPageTrailerPlayInBackground = dynamicState.detailPageTrailerPlayInBackground,
            streamBadgeShowInPlayer = dynamicState.streamBadgeShowInPlayer,
            streamBadgeHasImport = dynamicState.streamBadgeHasImport,
            playerSettings = dynamicState.playerSettings,
            autoSyncEnabled = autoSyncEnabled,
            audioSyncFallbackEnabled = audioSyncFallbackEnabled,
            audioSyncModelSizeMb = speechModelState.sizeMb,
            p2pEnabled = dynamicState.p2pEnabled,
            debridHasResolverProvider = dynamicState.debridHasResolverProvider,
            debridEnabled = dynamicState.debridEnabled,
            debridHasMultipleResolvers = dynamicState.debridHasMultipleResolvers,
            debridInstantPlaybackLimit = dynamicState.debridInstantPlaybackLimit,
            debridFirstVisibleProviderId = DebridProviders.visible().firstOrNull()?.id ?: DebridProviders.TORBOX_ID,
            usenetHoleFilling = dynamicState.usenetHoleFilling,
            tmdbEnabled = dynamicState.tmdbEnabled,
            mdbListEnabled = dynamicState.mdbListEnabled,
            mdbListRatingOrder = dynamicState.mdbListRatingOrder,
            animeSkipEnabled = dynamicState.animeSkipEnabled,
            traktConnected = dynamicState.traktConnected,
            simklConnected = dynamicState.simklConnected,
            mdbListConnected = dynamicState.mdbListConnected,
            traktWatchProgressActive = dynamicState.traktWatchProgressActive,
            hasAvailableRatingSources = dynamicState.hasAvailableRatingSources,
            optimizeDuringInstallSupported = updateState?.optimizeDuringInstallSupported ?: false,
            autoInstallSupported = updateState?.autoInstallSupported ?: false,
            autoInstallEnabled = updateState?.autoInstallEnabled ?: false
        )
    }

    val entries = rememberSettingsSearchEntries(visibility = visibility)
    val recentEntryKeys by searchViewModel.recentEntryKeys.collectAsStateWithLifecycle()
    val normalizedQuery = remember(query) { normalizeForSearch(query) }
    val results = remember(query, entries) { searchSettings(query = query, entries = entries) }
    val recentEntries = remember(recentEntryKeys, entries) {
        recentSettingsEntries(recentKeys = recentEntryKeys, entries = entries)
    }
    val showingQueryResults = query.isNotBlank()
    val showingRecentEntries = !showingQueryResults && recentEntries.isNotEmpty()
    val displayedEntries = when {
        showingQueryResults -> results
        showingRecentEntries -> recentEntries
        else -> emptyList()
    }
    val hasFocusableContent = displayedEntries.isNotEmpty() || query.isNotEmpty()

    LaunchedEffect(hasFocusableContent) {
        onHasFocusableContentChanged(hasFocusableContent)
    }

    val listState = remember(normalizedQuery, showingRecentEntries) { LazyListState() }
    val clearButtonFocusRequester = remember { FocusRequester() }
    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }

    // Focus first result (or Clear button when empty) when moving into Results pane
    LaunchedEffect(focusFirstResultRequestId, restoreResultKey, displayedEntries, listState) {
        if (focusFirstResultRequestId == 0L) return@LaunchedEffect
        if (restoreResultKey != null) {
            onFocusFirstResultConsumed()
            return@LaunchedEffect
        }
        val firstKey = displayedEntries.firstOrNull()?.key
        if (firstKey != null) {
            runCatching { listState.scrollToItem(0, 0) }
            rowFocusRequesters[firstKey]?.let { requestFocusWithRetry(it) }
        } else if (query.isNotEmpty()) {
            requestFocusWithRetry(clearButtonFocusRequester)
        } else {
            onReturnToSearchInput()
        }
        onFocusFirstResultConsumed()
    }

    // Restore focus to the exact clicked result row when returning via Back
    LaunchedEffect(restoreResultRequestId, restoreResultKey, displayedEntries, listState) {
        val targetKey = restoreResultKey ?: return@LaunchedEffect
        if (restoreResultRequestId == 0L) return@LaunchedEffect
        val index = displayedEntries.indexOfFirst { it.key == targetKey }
        if (index >= 0) {
            runCatching { listState.scrollToItem(index) }
            rowFocusRequesters[targetKey]?.let { requestFocusWithRetry(it) }
        } else {
            val fallbackRequester = if (query.isNotEmpty() && displayedEntries.isEmpty()) {
                clearButtonFocusRequester
            } else {
                displayedEntries.firstOrNull()?.key?.let { rowFocusRequesters[it] }
            }
            if (fallbackRequester != null) {
                runCatching { fallbackRequester.requestFocus() }
            } else {
                onReturnToSearchInput()
            }
        }
        onRestoreResultFocusConsumed()
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            val subtitleText = when {
                isVoiceListening -> stringResource(R.string.settings_search_voice_hint)
                !showingQueryResults -> stringResource(R.string.settings_search_hint)
                else -> stringResource(R.string.settings_search_header_subtitle)
            }
            SettingsDetailHeader(
                title = stringResource(R.string.settings_search_title),
                subtitle = subtitleText,
                modifier = Modifier.weight(1f)
            )

            if (query.isNotEmpty() || showingRecentEntries) {
                val clearShape = RoundedCornerShape(NuvioTheme.radii.md)
                val clearLabelRes = if (query.isNotEmpty()) {
                    R.string.settings_search_clear
                } else {
                    R.string.settings_search_clear_recent
                }
                Card(
                    onClick = {
                        if (query.isNotEmpty()) {
                            onClearQuery()
                        } else {
                            searchViewModel.clearRecentEntries()
                            onReturnToSearchInput()
                        }
                    },
                    modifier = Modifier.focusRequester(clearButtonFocusRequester),
                    colors = CardDefaults.colors(
                        containerColor = NuvioTheme.colors.BackgroundCard,
                        focusedContainerColor = NuvioTheme.colors.BackgroundCard
                    ),
                    border = CardDefaults.border(
                        border = Border(
                            border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border),
                            shape = clearShape
                        ),
                        focusedBorder = Border(
                            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                            shape = clearShape
                        )
                    ),
                    shape = CardDefaults.shape(clearShape),
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            tint = NuvioTheme.colors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(clearLabelRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = NuvioTheme.colors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (showingQueryResults && results.isEmpty()) {
            SettingsSearchEmptyStateCard(
                icon = Icons.Default.SearchOff,
                title = stringResource(R.string.settings_search_empty_title),
                subtitle = stringResource(R.string.settings_search_empty_subtitle)
            )
        } else if (!showingQueryResults && !showingRecentEntries) {
            SettingsSearchEmptyStateCard(
                icon = Icons.Default.Search,
                title = stringResource(R.string.settings_search_idle_title),
                subtitle = stringResource(R.string.settings_search_idle_subtitle)
            )
        } else {
            val sectionTitle = if (showingQueryResults) {
                stringResource(R.string.settings_search_results_header, results.size)
            } else {
                stringResource(R.string.settings_search_recent_header)
            }

            SettingsGroupCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                title = sectionTitle
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = NuvioTheme.spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)
                    ) {
                        itemsIndexed(
                            items = displayedEntries,
                            key = { _, entry -> entry.key }
                        ) { _, entry ->
                            val rowRequester = remember(entry.key) {
                                rowFocusRequesters.getOrPut(entry.key) { FocusRequester() }
                            }
                            SettingsSearchResultRow(
                                entry = entry,
                                focusRequester = rowRequester,
                                onClick = {
                                    searchViewModel.recordOpenedEntry(entry.key)
                                    onOpenResult(entry)
                                }
                            )
                        }
                    }
                    SettingsVerticalScrollIndicators(state = listState)
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchEmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    SettingsGroupCard(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = NuvioTheme.colors.TextTertiary,
                modifier = Modifier.size(28.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = NuvioTheme.colors.TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun SettingsMenuVoiceButton(
    isListening: Boolean,
    rmsLevel: Float,
    isHorizon: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
    onFocusedTabPositioned: ((LayoutCoordinates) -> Unit)? = null
) {
    val themeAccent = NuvioTheme.colors.Secondary
    val zen = !isHorizon && isFlatSettingsStyle()
    val buttonShape = if (zen) SettingsZenRowShape else RoundedCornerShape(SettingsPillRadius)
    val glideIndicator = isHorizon && onFocusedTabPositioned != null

    var isFocused by remember { mutableStateOf(false) }
    var buttonCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val horizonIconColor by animateColorAsState(
        targetValue = when {
            isListening -> themeAccent
            isFocused -> NuvioTheme.colors.OnSecondary
            else -> NuvioTheme.colors.TextSecondary
        },
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "horizonVoiceIconColor"
    )

    val cardColors = menuSearchCardColors(
        isActive = isListening,
        activeContainerColor = themeAccent.copy(alpha = 0.15f),
        isHorizon = isHorizon,
        zen = zen,
        showSelected = false,
        glideIndicator = glideIndicator
    )
    val cardBorder = menuSearchCardBorder(
        isActive = isListening,
        activeBorder = BorderStroke(NuvioTheme.spacing.xxs, themeAccent),
        isHorizon = isHorizon,
        zen = zen,
        showSelected = false,
        glideIndicator = glideIndicator,
        shape = buttonShape
    )
    val sizeModifier = if (isHorizon) {
        Modifier.size(40.dp)
    } else {
        Modifier
            .width(if (zen) 46.dp else SettingsRailItemHeight)
            .height(SettingsRailItemHeight)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = sizeModifier
    ) {
        if (isListening) {
            SettingsVoicePulseOverlay(
                rmsLevel = rmsLevel,
                accentColor = themeAccent,
                modifier = Modifier.matchParentSize()
            )
        }

        val voiceDescription = stringResource(R.string.cd_voice_search)
        Card(
            onClick = onClick,
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .onGloballyPositioned { coordinates ->
                    buttonCoordinates = coordinates
                    if (isFocused) onFocusedTabPositioned?.invoke(coordinates)
                }
                .onFocusChanged { state ->
                    val nowFocused = state.isFocused
                    if (isFocused != nowFocused) {
                        isFocused = nowFocused
                        onFocusChanged(nowFocused)
                        if (nowFocused) {
                            onFocused()
                            buttonCoordinates?.let { onFocusedTabPositioned?.invoke(it) }
                        }
                    }
                }
                .semantics {
                    contentDescription = voiceDescription
                    role = Role.Button
                },
            colors = cardColors,
            border = cardBorder,
            shape = CardDefaults.shape(buttonShape),
            scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = null,
                    tint = when {
                        isHorizon -> horizonIconColor
                        isListening -> themeAccent
                        isFocused -> NuvioTheme.colors.TextPrimary
                        else -> NuvioTheme.colors.TextSecondary
                    },
                    modifier = Modifier.size(if (isHorizon) 16.dp else 18.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsVoicePulseOverlay(
    rmsLevel: Float,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val pulseTransition = rememberInfiniteTransition(label = "settingsMenuVoicePulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "settingsMenuVoicePulseScale"
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "settingsMenuVoicePulseAlpha"
    )
    val animatedRms by animateFloatAsState(
        targetValue = rmsLevel,
        animationSpec = tween(100),
        label = "settingsMenuVoiceRms"
    )

    Canvas(modifier = modifier) {
        val baseRadius = size.minDimension / 2f
        drawCircle(
            color = accentColor.copy(alpha = pulseAlpha * 0.4f),
            radius = baseRadius * pulseScale
        )
        if (animatedRms > 0.01f) {
            drawCircle(
                color = accentColor.copy(alpha = 0.25f + animatedRms * 0.25f),
                radius = baseRadius * (1f + animatedRms * 0.35f),
                style = Stroke(width = 2.5f + animatedRms * 3f)
            )
        }
    }
}

@Composable
private fun SettingsMenuSearchField(
    query: String,
    isEditing: Boolean,
    isSelected: Boolean,
    suppressSelectedVisual: Boolean,
    isHorizon: Boolean,
    placeholder: String,
    boxFocusRequester: FocusRequester,
    textInputFocusRequester: FocusRequester,
    onFocused: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onStartEditing: () -> Unit,
    onStopEditing: (moveToResults: Boolean, returnFocusToBox: Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onTextFieldFocusChanged: (Boolean) -> Unit,
    onFocusedTabPositioned: ((LayoutCoordinates) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(text = query, selection = TextRange(query.length)))
    }
    if (fieldValue.text != query) {
        fieldValue = TextFieldValue(text = query, selection = TextRange(query.length))
    }

    val zen = !isHorizon && isFlatSettingsStyle()
    val fieldShape = if (zen) SettingsZenRowShape else RoundedCornerShape(SettingsPillRadius)
    val showSelected = isSelected && !suppressSelectedVisual
    val glideIndicator = isHorizon && onFocusedTabPositioned != null
    val keyboardController = LocalSoftwareKeyboardController.current

    var isBoxFocused by remember { mutableStateOf(false) }
    var isInputFocused by remember { mutableStateOf(false) }
    var hadInputFocus by remember { mutableStateOf(false) }
    var hasBoxOrInputFocus by remember { mutableStateOf(false) }
    var fieldCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val horizonContentColor by animateColorAsState(
        targetValue = when {
            isEditing || isInputFocused -> NuvioTheme.colors.TextPrimary
            isBoxFocused -> NuvioTheme.colors.OnSecondary
            showSelected -> NuvioTheme.colors.TextPrimary
            else -> NuvioTheme.colors.TextSecondary
        },
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "horizonSearchFieldContentColor"
    )

    val cardColors = menuSearchCardColors(
        isActive = isEditing || isInputFocused,
        activeContainerColor = NuvioTheme.colors.BackgroundCard,
        isHorizon = isHorizon,
        zen = zen,
        showSelected = showSelected,
        glideIndicator = glideIndicator
    )
    val cardBorder = menuSearchCardBorder(
        isActive = isEditing || isInputFocused,
        activeBorder = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
        isHorizon = isHorizon,
        zen = zen,
        showSelected = showSelected,
        glideIndicator = glideIndicator,
        shape = fieldShape
    )

    val searchLabel = stringResource(R.string.settings_search_title)
    Card(
        onClick = { if (!isEditing) onStartEditing() },
        modifier = modifier
            .then(
                if (isHorizon) Modifier.height(40.dp)
                else Modifier.heightIn(min = SettingsRailItemHeight)
            )
            .focusRequester(boxFocusRequester)
            .focusProperties { canFocus = !isEditing || !isInputFocused }
            .onGloballyPositioned { coordinates ->
                fieldCoordinates = coordinates
                if (isBoxFocused && !isEditing) {
                    onFocusedTabPositioned?.invoke(coordinates)
                }
            }
            .onFocusChanged { state ->
                val nowBoxFocused = state.isFocused
                val nowHasFocus = state.hasFocus
                if (isBoxFocused != nowBoxFocused) {
                    isBoxFocused = nowBoxFocused
                    if (nowBoxFocused) {
                        onFocused()
                        if (!isEditing) {
                            fieldCoordinates?.let { onFocusedTabPositioned?.invoke(it) }
                        }
                    }
                }
                if (hasBoxOrInputFocus != nowHasFocus) {
                    hasBoxOrInputFocus = nowHasFocus
                    onFocusChanged(nowHasFocus)
                }
            }
            .semantics {
                contentDescription = searchLabel
                role = Role.Tab
                this.selected = isSelected
            },
        colors = cardColors,
        border = cardBorder,
        shape = CardDefaults.shape(fieldShape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isHorizon) Modifier.height(40.dp).padding(horizontal = 14.dp)
                    else Modifier.heightIn(min = SettingsRailItemHeight).padding(horizontal = if (zen) 12.dp else 14.dp)
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val showSearchIcon = isHorizon || (!isEditing && fieldValue.text.isEmpty())
            if (showSearchIcon) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = if (isHorizon) {
                        horizonContentColor
                    } else if (showSelected || isBoxFocused || isEditing || isInputFocused) {
                        NuvioTheme.colors.TextPrimary
                    } else {
                        NuvioTheme.colors.TextSecondary
                    },
                    modifier = Modifier.size(if (isHorizon) 16.dp else 18.dp)
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                BasicTextField(
                    value = fieldValue,
                    onValueChange = { newValue ->
                        fieldValue = newValue
                        if (newValue.text != query) onQueryChange(newValue.text)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(textInputFocusRequester)
                        .focusProperties { canFocus = isEditing || isInputFocused }
                        .onFocusChanged { state ->
                            isInputFocused = state.isFocused
                            if (state.isFocused) {
                                hadInputFocus = true
                                if (isEditing) {
                                    keyboardController?.show()
                                }
                            }
                            onTextFieldFocusChanged(state.isFocused)
                            if (hadInputFocus && !state.isFocused) {
                                hadInputFocus = false
                                if (isEditing) {
                                    onStopEditing(false, false)
                                }
                            }
                        }
                        .onPreviewKeyEvent { keyEvent ->
                            if (!isEditing) {
                                return@onPreviewKeyEvent false
                            }
                            if (keyEvent.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) {
                                return@onPreviewKeyEvent false
                            }
                            when (keyEvent.nativeKeyEvent.keyCode) {
                                KeyEvent.KEYCODE_ENTER,
                                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                    onStopEditing(true, false)
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_DOWN -> {
                                    if (isHorizon) {
                                        onStopEditing(true, false)
                                        true
                                    } else {
                                        false
                                    }
                                }
                                KeyEvent.KEYCODE_BACK -> {
                                    onStopEditing(false, true)
                                    true
                                }
                                else -> false
                            }
                        },
                    readOnly = !isEditing,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Search,
                        autoCorrectEnabled = false
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { onStopEditing(true, false) },
                        onDone = { onStopEditing(true, false) }
                    ),
                    textStyle = (
                        if (isHorizon) MaterialTheme.typography.titleSmall
                        else MaterialTheme.typography.titleMedium
                        ).copy(
                            color = if (isHorizon) {
                                horizonContentColor
                            } else if (showSelected || isBoxFocused || isEditing || isInputFocused) {
                                NuvioTheme.colors.TextPrimary
                            } else {
                                NuvioTheme.colors.TextSecondary
                            },
                            fontWeight = if (showSelected || isBoxFocused || isEditing) FontWeight.SemiBold else FontWeight.Medium,
                            textDirection = TextDirection.Content
                        ),
                    cursorBrush = SolidColor(
                        if (isInputFocused) NuvioTheme.colors.FocusRing
                        else Color.Transparent
                    ),
                    decorationBox = { innerTextField ->
                        if (fieldValue.text.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = (
                                    if (isHorizon) MaterialTheme.typography.titleSmall
                                    else MaterialTheme.typography.titleMedium
                                    ).copy(
                                        fontWeight = if (showSelected || isBoxFocused || isEditing) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                color = if (isHorizon) {
                                    horizonContentColor.copy(alpha = if (isBoxFocused) 0.9f else 0.78f)
                                } else if (showSelected || isBoxFocused || isEditing) {
                                    NuvioTheme.colors.TextSecondary
                                } else {
                                    NuvioTheme.colors.TextTertiary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                )
            }
        }
    }
}

@Composable
private fun SettingsSearchResultRow(
    entry: SettingsSearchEntry,
    focusRequester: FocusRequester,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }

    Card(
        onClick = onClick,
        modifier = Modifier
            .padding(top = NuvioTheme.spacing.xxs, bottom = NuvioTheme.spacing.xxs)
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged { isFocused = it.isFocused },
        colors = settingsRowColors(),
        border = settingsRowBorder(),
        shape = CardDefaults.shape(settingsRowShape()),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 62.dp)
                .padding(horizontal = 18.dp, vertical = NuvioTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = entry.icon,
                contentDescription = null,
                tint = if (isFocused) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary,
                modifier = Modifier.size(NuvioTheme.spacing.xl)
            )
            Spacer(modifier = Modifier.width(NuvioTheme.spacing.lg))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (isFocused) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (entry.breadcrumb.isNotBlank()) {
                    Text(
                        text = entry.breadcrumb,
                        style = MaterialTheme.typography.labelSmall,
                        color = NuvioTheme.colors.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (entry.visibleSubtitle.isNotBlank()) {
                    Text(
                        text = entry.visibleSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))

            Icon(
                imageVector = if (entry.isExternalTarget) {
                    Icons.AutoMirrored.Filled.OpenInNew
                } else {
                    Icons.AutoMirrored.Filled.KeyboardArrowRight
                },
                contentDescription = null,
                tint = NuvioTheme.colors.TextTertiary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun menuSearchCardColors(
    isActive: Boolean,
    activeContainerColor: Color,
    isHorizon: Boolean,
    zen: Boolean,
    showSelected: Boolean,
    glideIndicator: Boolean
): CardColors {
    val containerColor = when {
        isActive -> activeContainerColor
        isHorizon -> if (showSelected) NuvioTheme.colors.Secondary.copy(alpha = 0.18f) else NuvioTheme.colors.BackgroundCard.copy(alpha = 0.35f)
        zen -> NuvioTheme.colors.BackgroundCard.copy(alpha = 0.55f)
        showSelected -> NuvioTheme.colors.BackgroundCard
        else -> NuvioTheme.colors.Background
    }
    val focusedContainerColor = when {
        isActive -> activeContainerColor
        glideIndicator -> Color.Transparent
        isHorizon -> NuvioTheme.colors.Secondary
        zen -> settingsFocusFillColor()
        else -> NuvioTheme.colors.BackgroundCard
    }
    return CardDefaults.colors(
        containerColor = containerColor,
        focusedContainerColor = focusedContainerColor
    )
}

@Composable
private fun menuSearchCardBorder(
    isActive: Boolean,
    activeBorder: BorderStroke,
    isHorizon: Boolean,
    zen: Boolean,
    showSelected: Boolean,
    glideIndicator: Boolean,
    shape: RoundedCornerShape
): CardBorder {
    val unfocusedBorder = when {
        isActive -> Border(border = activeBorder, shape = shape)
        isHorizon || zen -> Border(
            border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border),
            shape = shape
        )
        showSelected -> Border(
            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.hairline),
            shape = shape
        )
        else -> Border.None
    }
    val focusedBorder = when {
        isActive -> Border(border = activeBorder, shape = shape)
        glideIndicator -> Border.None
        else -> Border(
            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
            shape = shape
        )
    }
    return CardDefaults.border(
        border = unfocusedBorder,
        focusedBorder = focusedBorder
    )
}

private suspend fun requestFocusWithRetry(
    requester: FocusRequester,
    windowNs: Long = 350_000_000L
) {
    val deadline = System.nanoTime() + windowNs
    var focused = false
    while (!focused && System.nanoTime() < deadline) {
        withFrameNanos { }
        focused = runCatching { requester.requestFocus() }.getOrDefault(false)
    }
}
