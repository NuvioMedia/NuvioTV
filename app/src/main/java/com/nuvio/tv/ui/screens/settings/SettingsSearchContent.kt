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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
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
import com.nuvio.tv.ui.util.ImeTeardownKeyBypass
import com.nuvio.tv.ui.util.imeTeardownKeyBypass
import com.nuvio.tv.updater.UpdateUiState
import com.nuvio.tv.updater.UpdateViewModel
import kotlinx.coroutines.launch

@Composable
internal fun SettingsSearchContent(
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenResult: (SettingsSearchEntry) -> Unit,
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isWatchPartyAvailable: Boolean,
    isAddonManagementReadOnly: Boolean,
    initialFocusRequester: FocusRequester? = null,
    focusInputRequestId: Long = 0L,
    onFocusInputConsumed: () -> Unit = {},
    restoreResultKey: String? = null,
    restoreResultRequestId: Long = 0L,
    onRestoreResultFocusConsumed: () -> Unit = {},
    searchViewModel: SettingsSearchViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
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
    val normalizedQuery = remember(query) { normalizeForSearch(query) }
    val results = remember(query, entries) { searchSettings(query = query, entries = entries) }
    val suggestions = remember(entries) { quickSuggestionEntries(entries) }
    val showingQueryResults = query.isNotBlank()
    val displayedEntries = if (showingQueryResults) results else suggestions

    val isVoiceSearchAvailable = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    val internalSearchBoxFocusRequester = remember { FocusRequester() }
    val internalVoiceFocusRequester = remember { FocusRequester() }
    val voiceFocusRequester = if (isVoiceSearchAvailable) {
        initialFocusRequester ?: internalVoiceFocusRequester
    } else {
        internalVoiceFocusRequester
    }
    val searchBoxFocusRequester = if (!isVoiceSearchAvailable) {
        initialFocusRequester ?: internalSearchBoxFocusRequester
    } else {
        internalSearchBoxFocusRequester
    }
    val primaryInputFocusRequester = if (isVoiceSearchAvailable) {
        voiceFocusRequester
    } else {
        searchBoxFocusRequester
    }
    val textInputFocusRequester = remember { FocusRequester() }
    val imeTeardownKeyBypass = remember { ImeTeardownKeyBypass() }
    val listState = remember(normalizedQuery) { LazyListState() }
    val coroutineScope = rememberCoroutineScope()
    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }

    var isEditing by remember { mutableStateOf(false) }
    var pendingVoiceResultFocus by remember { mutableStateOf(false) }

    // Voice recognition setup (reuses existing SearchScreen permission & SpeechRecognizer patterns)
    val strVoiceNoSpeech = stringResource(R.string.search_voice_no_speech)
    val strVoiceMicPermission = stringResource(R.string.search_voice_mic_permission)
    val strVoiceFailed = stringResource(R.string.search_voice_failed)
    val strVoiceUnavailable = stringResource(R.string.search_voice_unavailable)

    var isVoiceListening by remember { mutableStateOf(false) }
    var voiceRmsLevel by remember { mutableFloatStateOf(0f) }
    val onVoiceQueryResultState = rememberUpdatedState<(String) -> Unit> { recognized ->
        if (recognized.isNotBlank()) {
            onQueryChange(recognized)
            pendingVoiceResultFocus = true
        } else {
            Toast.makeText(context, strVoiceNoSpeech, Toast.LENGTH_SHORT).show()
        }
    }

    val speechRecognizer = remember(context, isVoiceSearchAvailable) {
        if (isVoiceSearchAvailable) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        } else {
            null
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
            isVoiceListening = true
            runCatching {
                speechRecognizer?.cancel()
                speechRecognizer?.startListening(buildRecognizeIntent())
            }.onFailure {
                isVoiceListening = false
                Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, strVoiceMicPermission, Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(speechRecognizer) {
        val listener = object : RecognitionListener {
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
                        Toast.makeText(context, strVoiceNoSpeech, Toast.LENGTH_SHORT).show()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> Unit
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        Toast.makeText(context, strVoiceMicPermission, Toast.LENGTH_SHORT).show()
                    else ->
                        Toast.makeText(context, strVoiceFailed, Toast.LENGTH_SHORT).show()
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
        speechRecognizer?.setRecognitionListener(listener)
        onDispose {
            speechRecognizer?.setRecognitionListener(null)
            speechRecognizer?.destroy()
        }
    }

    val launchVoiceSearch: () -> Unit = {
        if (!isVoiceSearchAvailable || speechRecognizer == null) {
            Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
        } else if (!recordAudioPermissionGranted) {
            requestAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            isVoiceListening = true
            runCatching {
                speechRecognizer.cancel()
                speechRecognizer.startListening(buildRecognizeIntent())
            }.onFailure {
                isVoiceListening = false
                Toast.makeText(context, strVoiceUnavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Focus primary input (voice mic when available, otherwise text box) when entering Search
    LaunchedEffect(focusInputRequestId, restoreResultKey) {
        if (focusInputRequestId == 0L) return@LaunchedEffect
        if (restoreResultKey != null) {
            onFocusInputConsumed()
            return@LaunchedEffect
        }
        isEditing = false
        val deadline = System.nanoTime() + 350_000_000L
        var focused = false
        while (!focused && System.nanoTime() < deadline) {
            withFrameNanos { }
            focused = runCatching { primaryInputFocusRequester.requestFocus() }.getOrDefault(false)
        }
        onFocusInputConsumed()
    }

    // Restore focus to the exact clicked result row when returning via Back
    LaunchedEffect(restoreResultRequestId, restoreResultKey, displayedEntries, listState) {
        val targetKey = restoreResultKey ?: return@LaunchedEffect
        if (restoreResultRequestId == 0L) return@LaunchedEffect
        isEditing = false
        val index = displayedEntries.indexOfFirst { it.key == targetKey }
        if (index >= 0) {
            runCatching { listState.scrollToItem(index) }
            withFrameNanos { }
            val requester = rowFocusRequesters[targetKey]
            if (requester != null) {
                val deadline = System.nanoTime() + 350_000_000L
                var focused = false
                while (!focused && System.nanoTime() < deadline) {
                    focused = runCatching { requester.requestFocus() }.getOrDefault(false)
                    if (!focused) withFrameNanos { }
                }
            }
        } else {
            runCatching { searchBoxFocusRequester.requestFocus() }
        }
        onRestoreResultFocusConsumed()
    }

    // Hand focus to first result after voice search fills in a query
    LaunchedEffect(pendingVoiceResultFocus, displayedEntries, listState) {
        if (!pendingVoiceResultFocus) return@LaunchedEffect
        pendingVoiceResultFocus = false
        val firstKey = displayedEntries.firstOrNull()?.key ?: return@LaunchedEffect
        runCatching { listState.scrollToItem(0) }
        withFrameNanos { }
        rowFocusRequesters[firstKey]?.let { runCatching { it.requestFocus() } }
    }

    // Exit text editing cleanly on Back without bouncing out of the Search pane
    BackHandler(enabled = isEditing) {
        isEditing = false
        keyboardController?.hide()
        runCatching { searchBoxFocusRequester.requestFocus() }
    }

    LaunchedEffect(isEditing) {
        if (isEditing) {
            withFrameNanos { }
            runCatching { textInputFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    val moveToFirstResult: () -> Unit = {
        val firstKey = displayedEntries.firstOrNull()?.key
        if (firstKey != null) {
            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                val focused = rowFocusRequesters[firstKey]
                    ?.let { runCatching { it.requestFocus() }.getOrDefault(false) }
                    ?: false
                if (!focused) {
                    coroutineScope.launch {
                        withFrameNanos { }
                        rowFocusRequesters[firstKey]?.let { runCatching { it.requestFocus() } }
                    }
                }
            } else {
                coroutineScope.launch {
                    runCatching { listState.scrollToItem(0, 0) }
                    withFrameNanos { }
                    rowFocusRequesters[firstKey]?.let { runCatching { it.requestFocus() } }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imeTeardownKeyBypass(imeTeardownKeyBypass),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.settings_search_title),
            subtitle = stringResource(R.string.settings_search_header_subtitle)
        )

        SettingsSearchInputBar(
            query = query,
            isEditing = isEditing,
            isVoiceSearchAvailable = isVoiceSearchAvailable,
            isVoiceListening = isVoiceListening,
            voiceRmsLevel = voiceRmsLevel,
            hasListItems = displayedEntries.isNotEmpty(),
            searchBoxFocusRequester = searchBoxFocusRequester,
            textInputFocusRequester = textInputFocusRequester,
            voiceFocusRequester = voiceFocusRequester,
            onStartEditing = { isEditing = true },
            onStopEditing = { moveToResults ->
                isEditing = false
                keyboardController?.hide()
                if (moveToResults && displayedEntries.isNotEmpty()) {
                    moveToFirstResult()
                } else {
                    runCatching { searchBoxFocusRequester.requestFocus() }
                }
            },
            onQueryChange = onQueryChange,
            onTextFieldFocusChanged = imeTeardownKeyBypass::onTextFieldFocusChanged,
            onVoiceSearch = launchVoiceSearch,
            onMoveToResults = moveToFirstResult
        )

        if (!showingQueryResults) {
            Text(
                text = if (isVoiceListening) stringResource(R.string.settings_search_voice_hint)
                else stringResource(R.string.settings_search_hint),
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextTertiary,
                modifier = Modifier.padding(horizontal = settingsHeaderInset())
            )
        }

        if (showingQueryResults && results.isEmpty()) {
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
                        imageVector = Icons.Default.SearchOff,
                        contentDescription = null,
                        tint = NuvioTheme.colors.TextTertiary,
                        modifier = Modifier.size(28.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)) {
                        Text(
                            text = stringResource(R.string.settings_search_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = NuvioTheme.colors.TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.settings_search_empty_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextSecondary
                        )
                    }
                }
            }
        } else {
            val sectionTitle = if (showingQueryResults) {
                stringResource(R.string.settings_search_results_header, results.size)
            } else {
                stringResource(R.string.settings_search_suggestions_header)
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
                                    isEditing = false
                                    keyboardController?.hide()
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
private fun SettingsSearchInputBar(
    query: String,
    isEditing: Boolean,
    isVoiceSearchAvailable: Boolean,
    isVoiceListening: Boolean,
    voiceRmsLevel: Float,
    hasListItems: Boolean,
    searchBoxFocusRequester: FocusRequester,
    textInputFocusRequester: FocusRequester,
    voiceFocusRequester: FocusRequester,
    onStartEditing: () -> Unit,
    onStopEditing: (moveToResults: Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onTextFieldFocusChanged: (Boolean) -> Unit,
    onVoiceSearch: () -> Unit,
    onMoveToResults: () -> Unit
) {
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(text = query, selection = TextRange(query.length)))
    }
    if (fieldValue.text != query) {
        fieldValue = TextFieldValue(text = query, selection = TextRange(query.length))
    }

    var isBoxFocused by remember { mutableStateOf(false) }
    var isInputFocused by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        if (isVoiceSearchAvailable) {
            SettingsSearchVoiceButton(
                isListening = isVoiceListening,
                rmsLevel = voiceRmsLevel,
                focusRequester = voiceFocusRequester,
                onClick = onVoiceSearch,
                onMoveDown = if (hasListItems) onMoveToResults else null
            )
        }

        Card(
            onClick = { if (!isEditing) onStartEditing() },
            modifier = Modifier
                .weight(1f)
                .focusRequester(searchBoxFocusRequester)
                .focusProperties { canFocus = !isEditing || !isInputFocused }
                .onFocusChanged { isBoxFocused = it.isFocused }
                .onPreviewKeyEvent { keyEvent ->
                    if (
                        !isEditing &&
                        hasListItems &&
                        keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    ) {
                        onMoveToResults()
                        true
                    } else {
                        false
                    }
                },
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                focusedContainerColor = NuvioTheme.colors.BackgroundCard
            ),
            border = CardDefaults.border(
                border = Border(
                    border = if (isEditing || isInputFocused) {
                        NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs)
                    } else {
                        BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border)
                    },
                    shape = RoundedCornerShape(NuvioTheme.radii.md)
                ),
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = RoundedCornerShape(NuvioTheme.radii.md)
                )
            ),
            shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
            scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = if (isBoxFocused || isEditing || isInputFocused) {
                        NuvioTheme.colors.TextPrimary
                    } else {
                        NuvioTheme.colors.TextTertiary
                    },
                    modifier = Modifier.size(20.dp)
                )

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
                            .focusProperties { canFocus = isEditing }
                            .onFocusChanged { state ->
                                isInputFocused = state.isFocused
                                onTextFieldFocusChanged(state.isFocused)
                                if (!state.isFocused && isEditing) {
                                    onStopEditing(false)
                                }
                            }
                            .onPreviewKeyEvent { keyEvent ->
                                if (keyEvent.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) {
                                    return@onPreviewKeyEvent false
                                }
                                when (keyEvent.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                        onStopEditing(hasListItems)
                                        true
                                    }
                                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                                        if (hasListItems) {
                                            onStopEditing(true)
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    KeyEvent.KEYCODE_BACK -> {
                                        onStopEditing(false)
                                        true
                                    }
                                    else -> false
                                }
                            },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Search,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(
                            onSearch = { onStopEditing(hasListItems) },
                            onDone = { onStopEditing(hasListItems) }
                        ),
                        textStyle = MaterialTheme.typography.bodyLarge.merge(
                            TextStyle(
                                color = NuvioTheme.colors.TextPrimary,
                                textDirection = TextDirection.Content
                            )
                        ),
                        cursorBrush = SolidColor(
                            if (isInputFocused) NuvioTheme.colors.FocusRing
                            else Color.Transparent
                        ),
                        decorationBox = { innerTextField ->
                            if (fieldValue.text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.settings_search_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = NuvioTheme.colors.TextTertiary,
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

        if (query.isNotEmpty()) {
            SettingsSearchActionButton(
                icon = Icons.Default.Close,
                contentDescription = stringResource(R.string.settings_search_clear),
                onClick = {
                    runCatching { searchBoxFocusRequester.requestFocus() }
                    onQueryChange("")
                },
                onMoveDown = if (hasListItems) onMoveToResults else null
            )
        }
    }
}

@Composable
private fun SettingsSearchVoiceButton(
    isListening: Boolean,
    rmsLevel: Float,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
    onMoveDown: (() -> Unit)? = null
) {
    val themeAccent = NuvioTheme.colors.Secondary

    val pulseTransition = rememberInfiniteTransition(label = "settingsSearchVoicePulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "settingsSearchPulseScale"
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "settingsSearchPulseAlpha"
    )
    val animatedRms by animateFloatAsState(
        targetValue = if (isListening) rmsLevel else 0f,
        animationSpec = tween(100),
        label = "settingsSearchRms"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(58.dp)
    ) {
        if (isListening) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val radius = (size.minDimension / 2f) * pulseScale
                drawCircle(
                    color = themeAccent.copy(alpha = pulseAlpha * 0.4f),
                    radius = radius
                )
            }
        }
        if (isListening && animatedRms > 0.01f) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val rmsRadius = (size.minDimension / 2f) * (1f + animatedRms * 0.35f)
                drawCircle(
                    color = themeAccent.copy(alpha = 0.25f + animatedRms * 0.25f),
                    radius = rmsRadius,
                    style = Stroke(width = 2.5f + animatedRms * 3f)
                )
            }
        }

        SettingsSearchActionButton(
            icon = Icons.Default.Mic,
            contentDescription = stringResource(R.string.cd_voice_search),
            onClick = onClick,
            modifier = Modifier.focusRequester(focusRequester),
            containerColor = if (isListening) themeAccent.copy(alpha = 0.15f) else NuvioTheme.colors.BackgroundCard,
            iconTint = if (isListening) themeAccent else NuvioTheme.colors.TextPrimary,
            accentBorderColor = if (isListening) themeAccent else null,
            onMoveDown = onMoveDown
        )
    }
}

@Composable
private fun SettingsSearchActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = NuvioTheme.colors.BackgroundCard,
    iconTint: Color = NuvioTheme.colors.TextPrimary,
    accentBorderColor: Color? = null,
    onMoveDown: (() -> Unit)? = null
) {
    val buttonShape = RoundedCornerShape(NuvioTheme.radii.md)
    val unfocusedBorder = BorderStroke(
        width = if (accentBorderColor != null) NuvioTheme.spacing.xxs else NuvioTheme.spacing.hairline,
        color = accentBorderColor ?: NuvioTheme.colors.Border
    )
    val focusedBorder = if (accentBorderColor != null) {
        BorderStroke(NuvioTheme.spacing.xxs, accentBorderColor)
    } else {
        NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs)
    }

    Card(
        onClick = onClick,
        modifier = modifier
            .size(54.dp)
            .let { baseModifier ->
                if (onMoveDown != null) {
                    baseModifier.onPreviewKeyEvent { keyEvent ->
                        if (
                            keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        ) {
                            onMoveDown()
                            true
                        } else {
                            false
                        }
                    }
                } else {
                    baseModifier
                }
            },
        colors = CardDefaults.colors(
            containerColor = containerColor,
            focusedContainerColor = containerColor
        ),
        border = CardDefaults.border(
            border = Border(border = unfocusedBorder, shape = buttonShape),
            focusedBorder = Border(border = focusedBorder, shape = buttonShape)
        ),
        shape = CardDefaults.shape(buttonShape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint
            )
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
