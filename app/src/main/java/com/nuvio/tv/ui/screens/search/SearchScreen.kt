package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.ui.util.isRtlLayout
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.screens.home.HeroBackdropState

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.focusGroup
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.util.recompositionHighlighter
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import com.nuvio.tv.ui.util.ImeTeardownKeyBypass
import com.nuvio.tv.ui.util.imeTeardownKeyBypass
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.nuvio.tv.ui.util.RtlKeyUtils
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.IconButton as TvIconButton
import androidx.tv.material3.IconButtonDefaults as TvIconButtonDefaults
import androidx.tv.material3.Text
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.ErrorState
import com.nuvio.tv.ui.components.PosterCardDefaults
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.domain.model.DiscoverLocation
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R

/** Skeleton rows shown while a search is pending, matching the two mobile renders. */
private const val SEARCH_SKELETON_ROW_COUNT = 2
private const val IME_FOCUS_RESET_WINDOW_MS = 500L

private val NAVIGATION_KEYS = setOf(
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String) -> Unit,
    onNavigateToSeeAll: (catalogId: String, addonId: String, type: String) -> Unit = { _, _, _ -> },
    onOpenDiscover: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val watchedMovieIds by viewModel.watchedMovieIds.collectAsState()
    val watchedSeriesIds by viewModel.watchedSeriesIds.collectAsState()
    val enrichingItemId = viewModel.enrichingItemId.collectAsStateWithLifecycle()
    val enrichedPreviews = viewModel.enrichedPreviews.collectAsStateWithLifecycle()
    val failedEnrichmentIds = viewModel.failedEnrichmentIds.collectAsStateWithLifecycle()
    val trailerPreviewUrls by viewModel.trailerPreviewUrls.collectAsStateWithLifecycle()
    val trailerPreviewAudioUrls by viewModel.trailerPreviewAudioUrls.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.ensureSearchLayoutLoaded()
    }

    val context = LocalContext.current
    val view = LocalView.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val strVoiceNoSpeech = stringResource(R.string.search_voice_no_speech)
    val strVoiceMicPermission = stringResource(R.string.search_voice_mic_permission)
    val strVoiceFailed = stringResource(R.string.search_voice_failed)
    val strVoiceUnavailable = stringResource(R.string.search_voice_unavailable)
    val voiceFocusRequester = remember { FocusRequester() }
    val searchFocusRequester = remember { FocusRequester() }
    val discoverFirstItemFocusRequester = remember { FocusRequester() }
    val recentClearHistoryFocusRequester = remember { FocusRequester() }
    val recentFirstSearchFocusRequester = remember { FocusRequester() }
    val discoverButtonFocusRequester = remember { FocusRequester() }
    // Track the whole input row, including voice and Discover.
    var inputRowHasFocus by remember { mutableStateOf(false) }
    var isRecentSearchSectionFocused by remember { mutableStateOf(false) }
    var focusResults by remember { mutableStateOf(false) }
    var focusResultsNonce by remember { mutableIntStateOf(0) }
    val triggerFocusResults: () -> Unit = {
        focusResults = true
        focusResultsNonce++
    }
    var pendingFocusMoveToResultsQuery by remember { mutableStateOf<String?>(null) }
    var pendingFocusMoveSawSearching by remember { mutableStateOf(false) }
    var pendingFocusMoveHadExistingSearchRows by remember { mutableStateOf(false) }
    var isVoiceListening by remember { mutableStateOf(false) }
    var voiceRmsLevel by remember { mutableStateOf(0f) }
    var discoverFocusedItemIndex by rememberSaveable { mutableStateOf(0) }
    var restoreDiscoverFocus by rememberSaveable { mutableStateOf(false) }
    var pendingDiscoverRestoreOnResume by rememberSaveable { mutableStateOf(false) }
    val restoringSearchFocus = remember {
        mutableStateOf(viewModel.hasSavedSearchFocus)
    }
    val didRestoreSearchFocus = remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    // Latches the Back-to-field step until the user navigates, types or submits. Focus alone cannot
    // lift it: closing the Fire TV keyboard moves focus into the recent searches with no key press,
    // which would otherwise re-enable this handler.
    var backToFieldLatched by remember { mutableStateOf(false) }
    val onVoiceQueryResultState = rememberUpdatedState<(String) -> Unit> { recognized ->
        if (recognized.isNotBlank()) {
            backToFieldLatched = false
            viewModel.onEvent(SearchEvent.QueryChanged(recognized))
            viewModel.onEvent(SearchEvent.SubmitSearch)
            focusResults = false
            pendingFocusMoveToResultsQuery = recognized
            pendingFocusMoveSawSearching = false
            pendingFocusMoveHadExistingSearchRows =
                uiState.submittedQuery.trim().length >= MIN_SEARCH_QUERY_LENGTH &&
                    uiState.catalogRows.any { row -> row.items.any { !it.id.startsWith("__placeholder_") } }
        } else {
            Toast.makeText(context, strVoiceNoSpeech, Toast.LENGTH_SHORT).show()
        }
    }
    val isVoiceSearchAvailable = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    val topInputFocusRequester = remember(isVoiceSearchAvailable) {
        if (isVoiceSearchAvailable) voiceFocusRequester else searchFocusRequester
    }
    // Whichever of voice/text field was focused last is where Up or Back from results returns to.
    var lastInputWasVoice by remember { mutableStateOf(isVoiceSearchAvailable) }
    val lastInputFocusRequester =
        if (isVoiceSearchAvailable && lastInputWasVoice) voiceFocusRequester else searchFocusRequester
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
    val hasRecordAudioPermission by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var recordAudioPermissionGranted by remember {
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
    LaunchedEffect(hasRecordAudioPermission) {
        recordAudioPermissionGranted = hasRecordAudioPermission
    }
    DisposableEffect(speechRecognizer) {
        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                // Normalize RMS dB to 0..1 range. Typical values: -2 (silence) to 10 (loud).
                voiceRmsLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                isVoiceListening = false
                voiceRmsLevel = 0f
                Log.w("SearchScreen", "Voice recognition error: $error")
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

            override fun onResults(results: Bundle?) {
                isVoiceListening = false
                voiceRmsLevel = 0f
                val recognized = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .replace("\u200E", "")
                    .replace("\u200F", "")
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

    val posterCardStyle = rememberSearchPosterCardStyle(
        widthDp = uiState.posterCardWidthDp,
        cornerRadiusDp = uiState.posterCardCornerRadiusDp
    )

    val trimmedQuery = remember(uiState.query) { uiState.query.trim() }
    val trimmedSubmittedQuery = remember(uiState.submittedQuery) { uiState.submittedQuery.trim() }

    val focusedResultItemIndex = remember { mutableIntStateOf(viewModel.savedFocusItemIndex.coerceAtLeast(0)) }
    var lastFocusedRowKey by remember { mutableStateOf(viewModel.savedFocusRowKey) }
    var lastRowScrollPositions by remember { mutableStateOf(viewModel.savedRowScrollPositions) }
    var lastVerticalScrollIndex by remember { mutableIntStateOf(viewModel.savedVerticalRowScrollIndex) }
    var lastVerticalScrollOffset by remember { mutableIntStateOf(viewModel.savedVerticalRowScrollOffset) }
    var posterOptionsRowKey by remember { mutableStateOf<String?>(null) }

    val saveSearchFocusForDetail: (
        String,
        Int,
        Map<String, Pair<Int, Int>>,
        Int,
        Int
    ) -> Unit = { rowKey, itemIndex, rowScrollPositions, verticalIdx, verticalOffset ->
        viewModel.savedFocusRowKey = rowKey
        viewModel.savedFocusItemIndex = itemIndex
        viewModel.savedRowScrollPositions = rowScrollPositions
        viewModel.savedVerticalRowScrollIndex = verticalIdx
        viewModel.savedVerticalRowScrollOffset = verticalOffset
        viewModel.hasSavedSearchFocus = true
    }

    val navigateToDetailWithSave: (
        String,
        String,
        String,
        String,
        Int,
        Map<String, Pair<Int, Int>>,
        Int,
        Int
    ) -> Unit = { id, type, addonBaseUrl, rowKey, itemIndex, rowScrollPositions, verticalIdx, verticalOffset ->
        lastFocusedRowKey = rowKey
        saveSearchFocusForDetail(rowKey, itemIndex, rowScrollPositions, verticalIdx, verticalOffset)
        viewModel.beginDiscoverTrailerHandoff(id)
        val clickedItem = uiState.catalogRows.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.id == id }
        val backdrop = viewModel.enrichedPreviews.value[id]?.backdropUrl
            ?: viewModel.getCachedBackdrop(id, type)
            ?: clickedItem?.backdropUrl
        HeroBackdropState.update(backdrop)
        onNavigateToDetail(id, type, addonBaseUrl)
    }

    // Stable list of non-empty catalog rows so result layouts keep identity cleanly.
    val visibleCatalogRows = remember(uiState.catalogRows) {
        uiState.catalogRows.filter { it.items.isNotEmpty() }
    }

    val isDiscoverMode = remember(uiState.discoverLocation, trimmedQuery, trimmedSubmittedQuery) {
        shouldShowDiscoverInSearch(
            discoverLocation = uiState.discoverLocation,
            query = trimmedQuery,
            submittedQuery = trimmedSubmittedQuery
        )
    }
    LaunchedEffect(isDiscoverMode) {
        if (isDiscoverMode) viewModel.ensureDiscoverLoaded()
    }
    val hasPendingUnsubmittedQuery = remember(isDiscoverMode, trimmedQuery, trimmedSubmittedQuery) {
        !isDiscoverMode &&
            trimmedQuery.length >= MIN_SEARCH_QUERY_LENGTH &&
            trimmedQuery != trimmedSubmittedQuery
    }
    val showRecentSearches = remember(trimmedQuery, uiState.recentSearches) {
        trimmedQuery.isEmpty() && uiState.recentSearches.isNotEmpty()
    }
    val canMoveToResults = remember(
        isDiscoverMode,
        uiState.discoverResults,
        trimmedSubmittedQuery,
        uiState.catalogRows
    ) {
        if (isDiscoverMode) {
            false
        } else {
            trimmedSubmittedQuery.length >= MIN_SEARCH_QUERY_LENGTH &&
                uiState.catalogRows.any { row -> row.items.any { !it.id.startsWith("__placeholder_") } }
        }
    }
    val submitCurrentQuery: (String) -> Unit = { submittedQuery ->
        viewModel.onEvent(SearchEvent.SubmitSearch)
        // Submitting moves focus into the results without a key event on an on-screen keyboard.
        backToFieldLatched = false
        focusResults = false
        if (submittedQuery.length >= MIN_SEARCH_QUERY_LENGTH) {
            pendingFocusMoveToResultsQuery = submittedQuery
            pendingFocusMoveSawSearching = false
            pendingFocusMoveHadExistingSearchRows =
                trimmedSubmittedQuery.length >= MIN_SEARCH_QUERY_LENGTH &&
                    uiState.catalogRows.any { row -> row.items.any { !it.id.startsWith("__placeholder_") } }
        } else {
            pendingFocusMoveToResultsQuery = null
            pendingFocusMoveSawSearching = false
            pendingFocusMoveHadExistingSearchRows = false
        }
    }
    val handleQueryChanged: (String) -> Unit = { nextQuery ->
        // A real edit is user intent. An IME that re-commits the same text on dismiss is not.
        if (nextQuery != uiState.query) backToFieldLatched = false
        val previousQuery = uiState.query.trim()
        val trimmedNextQuery = nextQuery.trim()
        val selectedSuggestion = trimmedNextQuery.length >= MIN_SEARCH_QUERY_LENGTH &&
            trimmedNextQuery != trimmedSubmittedQuery &&
            uiState.suggestions.any { it.equals(trimmedNextQuery, ignoreCase = true) } &&
            trimmedNextQuery.startsWith(previousQuery, ignoreCase = true) &&
            trimmedNextQuery.length - previousQuery.length > 1

        focusResults = false
        pendingFocusMoveToResultsQuery = null
        pendingFocusMoveSawSearching = false
        pendingFocusMoveHadExistingSearchRows = false
        viewModel.onEvent(SearchEvent.QueryChanged(nextQuery))
        if (selectedSuggestion) {
            submitCurrentQuery(trimmedNextQuery)
        }
    }
    val handleQueryCleared: () -> Unit = {
        backToFieldLatched = false
        focusResults = false
        pendingFocusMoveToResultsQuery = null
        pendingFocusMoveSawSearching = false
        pendingFocusMoveHadExistingSearchRows = false
        viewModel.onEvent(SearchEvent.ClearQuery)
    }
    val submitRecentSearch: (String) -> Unit = { recentQuery ->
        val trimmedRecentQuery = recentQuery.trim()
        if (trimmedRecentQuery.isNotEmpty()) {
            viewModel.onEvent(SearchEvent.QueryChanged(trimmedRecentQuery))
            submitCurrentQuery(trimmedRecentQuery)
        }
    }

    LaunchedEffect(focusResultsNonce, focusResults, isDiscoverMode, uiState.discoverResults.size) {
        if (focusResults && isDiscoverMode && uiState.discoverResults.isNotEmpty()) {
            delay(100)
            runCatching { discoverFirstItemFocusRequester.requestFocus() }
            focusResults = false
            pendingFocusMoveToResultsQuery = null
            pendingFocusMoveSawSearching = false
            pendingFocusMoveHadExistingSearchRows = false
        }
    }

    LaunchedEffect(
        pendingFocusMoveToResultsQuery,
        pendingFocusMoveSawSearching,
        pendingFocusMoveHadExistingSearchRows,
        uiState.isSearching,
        uiState.submittedQuery,
        canMoveToResults,
        isDiscoverMode
    ) {
        val pendingQuery = pendingFocusMoveToResultsQuery ?: return@LaunchedEffect
        val currentSubmittedQuery = uiState.submittedQuery.trim()
        if (currentSubmittedQuery != pendingQuery) return@LaunchedEffect

        if (uiState.isSearching) {
            pendingFocusMoveSawSearching = true
            return@LaunchedEffect
        }

        val shouldRequireSeenSearching = pendingFocusMoveHadExistingSearchRows
        if ((shouldRequireSeenSearching && !pendingFocusMoveSawSearching) || !canMoveToResults) {
            return@LaunchedEffect
        }

        if (isDiscoverMode) {
            triggerFocusResults()
        } else {
            // Use explicit first-item focus for deterministic landing on row 1 / column 1.
            delay(80)
            triggerFocusResults()
        }
        pendingFocusMoveToResultsQuery = null
        pendingFocusMoveSawSearching = false
        pendingFocusMoveHadExistingSearchRows = false
    }

    val initialFocusRequester = topInputFocusRequester
    var isScreenActive by remember { mutableStateOf(true) }

    val focusInitialInputReliably: suspend () -> Unit = {
        repeat(2) { withFrameNanos { } }
        runCatching { initialFocusRequester.requestFocus() }
        // Sidebar collapse animation & NavHost fade can delay attachment or reclaim focus; retry briefly.
        var attempts = 0
        while (!inputRowHasFocus && !isRecentSearchSectionFocused && attempts < 20) {
            withFrameNanos { }
            if (!inputRowHasFocus && !isRecentSearchSectionFocused && isScreenActive) {
                runCatching { initialFocusRequester.requestFocus() }
            }
            attempts++
        }
    }

    LaunchedEffect(Unit) {
        if (viewModel.hasSavedSearchFocus) return@LaunchedEffect
        if (pendingDiscoverRestoreOnResume || restoreDiscoverFocus) return@LaunchedEffect
        focusInitialInputReliably()
    }

    // Restore the Discover button after returning.
    LaunchedEffect(restoreDiscoverFocus) {
        if (!restoreDiscoverFocus) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        runCatching { discoverButtonFocusRequester.requestFocus() }
        restoreDiscoverFocus = false
    }

    // Push search suggestions to the native keyboard suggestion bar. Keyed on the query as well
    // as the list: the keyboard rebuilds its strip as the query changes, so completions have to
    // be pushed again even when the list is unchanged.
    LaunchedEffect(uiState.query, uiState.suggestions) {
        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return@LaunchedEffect
        val completions = uiState.suggestions.mapIndexed { index, name ->
            CompletionInfo(index.toLong(), index, name)
        }.toTypedArray()
        imm.displayCompletions(view, completions)
    }

    val latestPendingDiscoverRestore by rememberUpdatedState(pendingDiscoverRestoreOnResume)
    val latestInitialFocusRequester by rememberUpdatedState(initialFocusRequester)
    val latestInputRowHasFocus by rememberUpdatedState(inputRowHasFocus)
    val latestRecentSearchSectionFocused by rememberUpdatedState(isRecentSearchSectionFocused)
    val latestShouldKeepSearchFocus by rememberUpdatedState(
        focusResults || uiState.isSearching || isVoiceListening
    )
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isScreenActive = true
                if (latestPendingDiscoverRestore) {
                    restoreDiscoverFocus = true
                    pendingDiscoverRestoreOnResume = false
                } else if (viewModel.hasSavedSearchFocus || didRestoreSearchFocus.value) {
                    // Returning from details — don't steal focus, CatalogRowSection
                    // already restored it or will restore it via focusedItemIndex.
                    didRestoreSearchFocus.value = false
                } else if (!latestShouldKeepSearchFocus && !latestInputRowHasFocus && !latestRecentSearchSectionFocused) {
                    // Keep resume and entry consistent; ON_RESUME also fires after NavHost transitions.
                    coroutineScope.launch {
                        repeat(2) { withFrameNanos { } }
                        if (!latestInputRowHasFocus && !latestRecentSearchSectionFocused) {
                            runCatching { latestInitialFocusRequester.requestFocus() }
                        }
                    }
                }
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                isScreenActive = false
                keyboardController?.hide()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val imeTeardownKeyBypass = remember { ImeTeardownKeyBypass() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imeTeardownKeyBypass(imeTeardownKeyBypass)
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                    keyEvent.nativeKeyEvent.keyCode in NAVIGATION_KEYS
                ) {
                    backToFieldLatched = false
                }
                false
            }
            .background(NuvioTheme.colors.Background),
        contentAlignment = Alignment.TopCenter
    ) {
        val density = LocalDensity.current
        val emptyListState = rememberLazyListState()
        val initialSearchBarHeightPx = with(density) {
            (if (isVoiceSearchAvailable) 72.dp else 56.dp).roundToPx()
        }
        var searchBarHeightPx by remember { mutableIntStateOf(initialSearchBarHeightPx) }
        val searchBarHeightDp = with(density) { searchBarHeightPx.toDp() }
        var modernSearchBarRevealed by rememberSaveable {
            mutableStateOf(!restoringSearchFocus.value)
        }
        var verticalHeaderIndex by remember { mutableIntStateOf(0) }
        var verticalHeaderOffsetPx by remember { mutableIntStateOf(0) }

        val isWaitingFirstResults = remember(hasPendingUnsubmittedQuery, uiState.isSearching, visibleCatalogRows) {
            (hasPendingUnsubmittedQuery || uiState.isSearching) && visibleCatalogRows.isEmpty()
        }
        val showResultsLayout = remember(
            isDiscoverMode,
            trimmedSubmittedQuery,
            hasPendingUnsubmittedQuery,
            visibleCatalogRows,
            isWaitingFirstResults
        ) {
            !isDiscoverMode &&
                (trimmedSubmittedQuery.length >= MIN_SEARCH_QUERY_LENGTH || hasPendingUnsubmittedQuery) &&
                (visibleCatalogRows.isNotEmpty() || isWaitingFirstResults)
        }
        val initialSkeletonRows = remember { searchSkeletonCatalogRows(SEARCH_SKELETON_ROW_COUNT) }
        val appendSkeletonRows = remember { searchSkeletonCatalogRows(1, keyPrefix = "search_skeleton_more") }
        val effectiveCatalogRows = remember(
            visibleCatalogRows,
            isWaitingFirstResults,
            uiState.isSearching,
            hasPendingUnsubmittedQuery
        ) {
            when {
                isWaitingFirstResults -> initialSkeletonRows
                uiState.isSearching || hasPendingUnsubmittedQuery -> visibleCatalogRows + appendSkeletonRows
                else -> visibleCatalogRows
            }
        }

        LaunchedEffect(showResultsLayout) {
            if (!showResultsLayout) {
                modernSearchBarRevealed = true
            }
        }

        // Skip the initial composition; there is nothing stale to reset yet.
        var lastScrollResetQuery by remember { mutableStateOf(uiState.query) }
        LaunchedEffect(uiState.query) {
            if (uiState.query == lastScrollResetQuery) return@LaunchedEffect
            lastScrollResetQuery = uiState.query
            focusedResultItemIndex.intValue = 0
            lastFocusedRowKey = null
            lastRowScrollPositions = emptyMap()
            lastVerticalScrollIndex = 0
            lastVerticalScrollOffset = 0
            modernSearchBarRevealed = true
            verticalHeaderIndex = 0
            verticalHeaderOffsetPx = 0
            viewModel.savedFocusRowKey = null
            viewModel.savedFocusItemIndex = 0
            viewModel.savedRowScrollPositions = emptyMap()
            viewModel.savedVerticalRowScrollIndex = 0
            viewModel.savedVerticalRowScrollOffset = 0
            viewModel.hasSavedSearchFocus = false
            emptyListState.scrollToItem(0)
        }

        val handleActivePositionChanged: (
            String?,
            Int,
            Map<String, Pair<Int, Int>>,
            Int,
            Int
        ) -> Unit = { rowKey, itemIdx, rowPositions, vertIdx, vertOffset ->
            if (rowKey != null) {
                pendingFocusMoveToResultsQuery = null
            }
            lastFocusedRowKey = rowKey
            focusedResultItemIndex.intValue = itemIdx
            lastRowScrollPositions = rowPositions
            lastVerticalScrollIndex = vertIdx
            lastVerticalScrollOffset = vertOffset
        }

        val handleSearchFocusRestored: () -> Unit = {
            if (restoringSearchFocus.value) {
                restoringSearchFocus.value = false
                didRestoreSearchFocus.value = true
                viewModel.hasSavedSearchFocus = false
            }
        }

        val handleLongPress: (String, com.nuvio.tv.domain.model.MetaPreview, String) -> Unit =
            { rowKey, item, addonBaseUrl ->
                posterOptionsRowKey = rowKey
                viewModel.posterOptions.show(item, addonBaseUrl)
            }

        if (showResultsLayout) {
            when (uiState.searchLayout) {
                HomeLayout.MODERN -> ModernSearchResults(
                    uiState = uiState,
                    effectiveCatalogRows = effectiveCatalogRows,
                    watchedMovieIds = watchedMovieIds,
                    watchedSeriesIds = watchedSeriesIds,
                    enrichingItemId = enrichingItemId,
                    enrichedPreviews = enrichedPreviews,
                    failedEnrichmentIds = failedEnrichmentIds,
                    trailerPreviewUrls = trailerPreviewUrls,
                    trailerPreviewAudioUrls = trailerPreviewAudioUrls,
                    inputRowHasFocus = inputRowHasFocus,
                    backToFieldLatched = backToFieldLatched,
                    focusResults = focusResults,
                    focusResultsNonce = focusResultsNonce,
                    onFocusResultsHandled = { focusResults = false },
                    onBackToFieldLatchedChange = { backToFieldLatched = it },
                    lastInputFocusRequester = lastInputFocusRequester,
                    keyboardController = keyboardController,
                    restoringSearchFocus = restoringSearchFocus,
                    savedFocusRowKey = viewModel.savedFocusRowKey,
                    savedFocusItemIndex = viewModel.savedFocusItemIndex,
                    savedRowScrollPositions = viewModel.savedRowScrollPositions,
                    savedVerticalRowScrollIndex = viewModel.savedVerticalRowScrollIndex,
                    savedVerticalRowScrollOffset = viewModel.savedVerticalRowScrollOffset,
                    onSearchFocusRestored = handleSearchFocusRestored,
                    onNavigateToDetailWithSave = navigateToDetailWithSave,
                    onItemFocus = viewModel::onSearchItemFocus,
                    onPreloadAdjacentItem = viewModel::preloadAdjacentSearchItem,
                    onRequestTrailerPreview = { itemId, title, releaseInfo, apiType ->
                        viewModel.requestDiscoverTrailerPreview(itemId, title, releaseInfo, apiType)
                    },
                    onLoadMoreCatalog = { catalogId, addonId, type ->
                        viewModel.onEvent(SearchEvent.LoadMoreCatalog(catalogId, addonId, type))
                    },
                    onItemLongPress = handleLongPress,
                    onActivePositionChanged = handleActivePositionChanged,
                    searchBarRevealed = modernSearchBarRevealed,
                    onSearchBarRevealedChanged = { modernSearchBarRevealed = it }
                )

                HomeLayout.CLASSIC -> ClassicSearchResults(
                    uiState = uiState,
                    effectiveCatalogRows = effectiveCatalogRows,
                    posterCardStyle = posterCardStyle,
                    watchedMovieIds = watchedMovieIds,
                    watchedSeriesIds = watchedSeriesIds,
                    trailerPreviewUrls = trailerPreviewUrls,
                    trailerPreviewAudioUrls = trailerPreviewAudioUrls,
                    inputRowHasFocus = inputRowHasFocus,
                    backToFieldLatched = backToFieldLatched,
                    focusResults = focusResults,
                    focusResultsNonce = focusResultsNonce,
                    onFocusResultsHandled = { focusResults = false },
                    onBackToFieldLatchedChange = { backToFieldLatched = it },
                    lastInputFocusRequester = lastInputFocusRequester,
                    keyboardController = keyboardController,
                    restoringSearchFocus = restoringSearchFocus,
                    savedFocusRowKey = viewModel.savedFocusRowKey,
                    savedFocusItemIndex = viewModel.savedFocusItemIndex,
                    savedRowScrollPositions = viewModel.savedRowScrollPositions,
                    savedVerticalRowScrollIndex = viewModel.savedVerticalRowScrollIndex,
                    savedVerticalRowScrollOffset = viewModel.savedVerticalRowScrollOffset,
                    onSearchFocusRestored = handleSearchFocusRestored,
                    onNavigateToDetailWithSave = navigateToDetailWithSave,
                    onNavigateToSeeAll = onNavigateToSeeAll,
                    onItemFocus = viewModel::onSearchItemFocus,
                    onRequestTrailerPreview = { meta ->
                        viewModel.requestDiscoverTrailerPreview(
                            itemId = meta.id,
                            title = meta.name,
                            releaseInfo = meta.releaseInfo,
                            apiType = meta.apiType
                        )
                    },
                    onItemLongPress = handleLongPress,
                    onActivePositionChanged = handleActivePositionChanged,
                    searchHeaderSpacerHeight = searchBarHeightDp,
                    onVerticalScrollOffsetChanged = { idx, off ->
                        verticalHeaderIndex = idx
                        verticalHeaderOffsetPx = off
                    },
                    scrollToTopTrigger = 0
                )

                HomeLayout.GRID -> GridSearchResults(
                    uiState = uiState,
                    effectiveCatalogRows = effectiveCatalogRows,
                    posterCardStyle = posterCardStyle,
                    watchedMovieIds = watchedMovieIds,
                    watchedSeriesIds = watchedSeriesIds,
                    inputRowHasFocus = inputRowHasFocus,
                    backToFieldLatched = backToFieldLatched,
                    focusResults = focusResults,
                    focusResultsNonce = focusResultsNonce,
                    onFocusResultsHandled = { focusResults = false },
                    onBackToFieldLatchedChange = { backToFieldLatched = it },
                    lastInputFocusRequester = lastInputFocusRequester,
                    keyboardController = keyboardController,
                    restoringSearchFocus = restoringSearchFocus,
                    savedFocusRowKey = viewModel.savedFocusRowKey,
                    savedFocusItemIndex = viewModel.savedFocusItemIndex,
                    savedVerticalRowScrollIndex = viewModel.savedVerticalRowScrollIndex,
                    savedVerticalRowScrollOffset = viewModel.savedVerticalRowScrollOffset,
                    onSearchFocusRestored = handleSearchFocusRestored,
                    onNavigateToDetailWithSave = navigateToDetailWithSave,
                    onNavigateToSeeAll = onNavigateToSeeAll,
                    onItemFocus = viewModel::onSearchItemFocus,
                    onItemLongPress = handleLongPress,
                    onActivePositionChanged = handleActivePositionChanged,
                    searchHeaderSpacerHeight = searchBarHeightDp,
                    onVerticalScrollOffsetChanged = { idx, off ->
                        verticalHeaderIndex = idx
                        verticalHeaderOffsetPx = off
                    },
                    scrollToTopTrigger = 0
                )
            }
        } else {
            LaunchedEffect(emptyListState) {
                snapshotFlow { emptyListState.firstVisibleItemIndex to emptyListState.firstVisibleItemScrollOffset }
                    .collect { (idx, off) ->
                        verticalHeaderIndex = idx
                        verticalHeaderOffsetPx = off
                    }
            }

            val scrollToInputFromHistory: () -> Unit = {
                coroutineScope.launch {
                    emptyListState.scrollToItem(0)
                    repeat(2) { withFrameNanos { } }
                    runCatching { lastInputFocusRequester.requestFocus() }
                    keyboardController?.hide()
                }
            }

            BackHandler(
                enabled = !inputRowHasFocus && !backToFieldLatched && isRecentSearchSectionFocused
            ) {
                backToFieldLatched = true
                scrollToInputFromHistory()
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .recompositionHighlighter()
                    .dpadRepeatThrottle(),
                state = emptyListState,
                contentPadding = PaddingValues(
                    top = if (isDiscoverMode) 10.dp else NuvioTheme.spacing.lg,
                    bottom = NuvioTheme.spacing.lg
                ),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
            ) {
                item(key = "search_spacer") {
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(searchBarHeightDp)
                    )
                }

                if (isDiscoverMode) {
                    if (showRecentSearches) {
                        item(key = "recent_searches") {
                            RecentSearchesSection(
                                recentSearches = uiState.recentSearches,
                                onSearchSelected = submitRecentSearch,
                                onClearHistory = {
                                    viewModel.onEvent(SearchEvent.ClearRecentSearches)
                                },
                                onRemoveSearch = { query ->
                                    viewModel.onEvent(SearchEvent.RemoveRecentSearch(query))
                                },
                                onSectionFocusChanged = { focused -> isRecentSearchSectionFocused = focused },
                                clearHistoryFocusRequester = recentClearHistoryFocusRequester,
                                firstSearchFocusRequester = recentFirstSearchFocusRequester,
                                upFocusRequester = if (emptyListState.firstVisibleItemIndex == 0) {
                                    lastInputFocusRequester
                                } else {
                                    null
                                },
                                onNavigateUpToInput = scrollToInputFromHistory,
                                emptyHistoryFocusRequester = searchFocusRequester,
                                modifier = Modifier.padding(horizontal = 52.dp)
                            )
                        }
                    } else {
                        item(key = "search_start") {
                            EmptyScreenState(
                                title = stringResource(R.string.search_start_title),
                                subtitle = stringResource(R.string.search_start_subtitle),
                                icon = Icons.Default.Search
                            )
                        }
                    }
                } else {
                    when {
                        showRecentSearches -> {
                            item(key = "recent_searches") {
                                RecentSearchesSection(
                                    recentSearches = uiState.recentSearches,
                                    onSearchSelected = submitRecentSearch,
                                    onClearHistory = {
                                        viewModel.onEvent(SearchEvent.ClearRecentSearches)
                                    },
                                    onRemoveSearch = { query ->
                                        viewModel.onEvent(SearchEvent.RemoveRecentSearch(query))
                                    },
                                    onSectionFocusChanged = { focused ->
                                        isRecentSearchSectionFocused = focused
                                    },
                                    clearHistoryFocusRequester = recentClearHistoryFocusRequester,
                                    firstSearchFocusRequester = recentFirstSearchFocusRequester,
                                    upFocusRequester = if (emptyListState.firstVisibleItemIndex == 0) {
                                        lastInputFocusRequester
                                    } else {
                                        null
                                    },
                                    onNavigateUpToInput = scrollToInputFromHistory,
                                    emptyHistoryFocusRequester = searchFocusRequester,
                                    modifier = Modifier.padding(horizontal = 52.dp)
                                )
                            }
                        }

                        trimmedSubmittedQuery.length < MIN_SEARCH_QUERY_LENGTH && !hasPendingUnsubmittedQuery -> {
                            item {
                                EmptyScreenState(
                                    title = stringResource(R.string.search_start_title),
                                    subtitle = if (uiState.discoverLocation == DiscoverLocation.OFF) {
                                        stringResource(R.string.search_start_subtitle_no_discover)
                                    } else {
                                        stringResource(R.string.search_start_subtitle)
                                    },
                                    icon = Icons.Default.Search
                                )
                            }
                        }

                        uiState.error != null && uiState.catalogRows.isEmpty() -> {
                            item {
                                ErrorState(
                                    message = uiState.error ?: stringResource(R.string.search_error_failed),
                                    onRetry = { viewModel.onEvent(SearchEvent.Retry) }
                                )
                            }
                        }

                        else -> {
                            item {
                                EmptyScreenState(
                                    title = stringResource(R.string.search_no_results_title),
                                    subtitle = stringResource(R.string.search_no_results_subtitle),
                                    icon = Icons.Default.Search
                                )
                            }
                        }
                    }
                }
            }
        }

        // Keep SearchInputField in one permanent slot so IME input and focus survive result/layout swaps.
        val isModernResults = showResultsLayout && uiState.searchLayout == HomeLayout.MODERN
        val modernBarFraction by animateFloatAsState(
            targetValue = if (!isModernResults || modernSearchBarRevealed) 1f else 0f,
            animationSpec = tween(durationMillis = NuvioMotion.tokens.durations.fast),
            label = "modernSearchBarFraction"
        )
        val spacingLgPx = with(density) { NuvioTheme.spacing.lg.toPx() }
        val headerVisible = if (isModernResults) modernSearchBarRevealed else verticalHeaderIndex == 0
        val headerTranslationY = when {
            isModernResults -> -(1f - modernBarFraction) * with(density) { 72.dp.toPx() }
            verticalHeaderIndex == 0 -> -verticalHeaderOffsetPx.toFloat()
            else -> -(searchBarHeightPx.toFloat() + spacingLgPx)
        }
        val headerAlpha = when {
            isModernResults -> modernBarFraction
            verticalHeaderIndex == 0 -> 1f
            else -> 0f
        }
        val topHeaderPadding = if (!showResultsLayout && isDiscoverMode) 10.dp else NuvioTheme.spacing.lg

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = topHeaderPadding)
                .zIndex(2f)
                .graphicsLayer {
                    alpha = headerAlpha
                    translationY = headerTranslationY
                }
                .focusProperties {
                    onEnter = { if (!headerVisible) cancelFocusChange() }
                }
                .focusGroup()
        ) {
            SearchInputField(
                modifier = Modifier
                    .onSizeChanged { searchBarHeightPx = it.height }
                    .onFocusChanged { inputRowHasFocus = it.hasFocus },
                query = uiState.query,
                canMoveToResults = canMoveToResults,
                voiceFocusRequester = if (isVoiceSearchAvailable) voiceFocusRequester else null,
                searchFocusRequester = searchFocusRequester,
                onSearchFieldFocusChanged = { focused ->
                    imeTeardownKeyBypass.onTextFieldFocusChanged(focused)
                    if (focused) lastInputWasVoice = false
                },
                onVoiceFocusChanged = { focused -> if (focused) lastInputWasVoice = true },
                onQueryChanged = handleQueryChanged,
                onQueryCleared = handleQueryCleared,
                onSubmit = {
                    submitCurrentQuery(uiState.query.trim())
                },
                showVoiceSearch = isVoiceSearchAvailable,
                isVoiceListening = isVoiceListening,
                voiceRmsLevel = voiceRmsLevel,
                onVoiceSearch = launchVoiceSearch,
                onMoveToResults = {
                    // D-pad down from the text field confirms live-search usefulness.
                    viewModel.onEvent(SearchEvent.RememberSearchFromTextInput)
                    triggerFocusResults()
                },
                onOpenDiscover = {
                    pendingDiscoverRestoreOnResume = true
                    onOpenDiscover()
                },
                discoverFocusRequester = discoverButtonFocusRequester,
                showDiscoverButton = uiState.discoverLocation == DiscoverLocation.IN_SEARCH,
                keyboardController = keyboardController,
                clearHistoryFocusRequester = if (!showResultsLayout && showRecentSearches) {
                    recentClearHistoryFocusRequester
                } else {
                    null
                },
                downFocusRequester = if (!showResultsLayout && showRecentSearches) {
                    recentFirstSearchFocusRequester
                } else {
                    null
                },
                isScreenActive = isScreenActive
            )
        }
    }

    val posterOptionsState by viewModel.posterOptions.state.collectAsState()
    com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost(
        state = posterOptionsState,
        controller = viewModel.posterOptions,
        onNavigateToDetail = { id, type, addonBaseUrl ->
            val targetRowKey = lastFocusedRowKey ?: posterOptionsRowKey
            posterOptionsRowKey = null
            if (targetRowKey != null) {
                navigateToDetailWithSave(
                    id,
                    type,
                    addonBaseUrl,
                    targetRowKey,
                    focusedResultItemIndex.intValue,
                    lastRowScrollPositions,
                    lastVerticalScrollIndex,
                    lastVerticalScrollOffset
                )
            } else {
                val clickedItem = uiState.catalogRows
                    .flatMap { it.items }
                    .firstOrNull { it.id == id }
                    ?: uiState.discoverResults.firstOrNull { it.id == id }
                HeroBackdropState.update(clickedItem?.backdropUrl)
                onNavigateToDetail(id, type, addonBaseUrl)
            }
        }
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RecentSearchesSection(
    recentSearches: List<String>,
    onSearchSelected: (String) -> Unit,
    onClearHistory: () -> Unit,
    onRemoveSearch: (String) -> Unit,
    onSectionFocusChanged: (Boolean) -> Unit,
    clearHistoryFocusRequester: FocusRequester,
    firstSearchFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester?,
    onNavigateUpToInput: () -> Unit,
    emptyHistoryFocusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val isRtl = isRtlLayout()
    val searchFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val removeFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var pendingDownwardFocus by remember { mutableStateOf<Pair<String, String>?>(null) }
    val handleTopItemUp: Modifier = Modifier.onPreviewKeyEvent { keyEvent ->
        if (upFocusRequester == null &&
            keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP
        ) {
            onNavigateUpToInput()
            true
        } else {
            false
        }
    }
    // Downward focus enters the query column. The remove buttons are reached with right.
    LaunchedEffect(recentSearches, pendingDownwardFocus) {
        val visibleQueries = recentSearches.toSet()
        searchFocusRequesters.keys.retainAll(visibleQueries)
        removeFocusRequesters.keys.retainAll(visibleQueries)

        val (removedQuery, replacementQuery) = pendingDownwardFocus
            ?: return@LaunchedEffect
        if (removedQuery !in visibleQueries) {
            removeFocusRequesters[replacementQuery]?.let { requester ->
                runCatching { requester.requestFocus() }
            }
            pendingDownwardFocus = null
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .focusGroup()
            .onFocusChanged { state ->
                onSectionFocusChanged(state.hasFocus || state.isFocused)
            },
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.search_recent_title),
                style = androidx.tv.material3.MaterialTheme.typography.titleMedium,
                color = NuvioTheme.colors.TextPrimary
            )
            Button(
                onClick = onClearHistory,
                modifier = Modifier
                    .focusRequester(clearHistoryFocusRequester)
                    .then(handleTopItemUp)
                    .focusProperties {
                        down = firstSearchFocusRequester
                        upFocusRequester?.let { up = it }
                    },
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary,
                    focusedContainerColor = NuvioTheme.colors.FocusBackground,
                    focusedContentColor = NuvioTheme.colors.Primary
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md))
            ) {
                Text(text = stringResource(R.string.search_recent_clear))
            }
        }

        recentSearches.forEachIndexed { index, recentQuery ->
            key(recentQuery) {
                val searchFocusRequester = if (index == 0) {
                    firstSearchFocusRequester
                } else {
                    searchFocusRequesters.getOrPut(recentQuery) { FocusRequester() }
                }
                val removeFocusRequester = removeFocusRequesters.getOrPut(recentQuery) {
                    FocusRequester()
                }
                val previousRemoveFocusRequester = if (index == 0) {
                    clearHistoryFocusRequester
                } else {
                    removeFocusRequesters.getOrPut(recentSearches[index - 1]) { FocusRequester() }
                }
                val nextRemoveFocusRequester = recentSearches.getOrNull(index + 1)?.let {
                    removeFocusRequesters.getOrPut(it) { FocusRequester() }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    var isSearchFocused by remember(recentQuery) { mutableStateOf(false) }
                    val searchScale by animateFloatAsState(
                        targetValue = if (isSearchFocused) 1.02f else 1f,
                        animationSpec = tween(durationMillis = 140),
                        label = "recentSearchScale"
                    )
                    Button(
                        onClick = { onSearchSelected(recentQuery) },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(searchFocusRequester)
                            .then(if (index == 0) handleTopItemUp else Modifier)
                            .focusProperties {
                                if (index == 0 && upFocusRequester != null) {
                                    up = upFocusRequester
                                }
                                if (isRtl) {
                                    left = removeFocusRequester
                                } else {
                                    right = removeFocusRequester
                                }
                            }
                            .onFocusChanged { isSearchFocused = it.isFocused }
                            .graphicsLayer {
                                scaleX = searchScale
                                scaleY = searchScale
                                transformOrigin = TransformOrigin(
                                    pivotFractionX = if (isRtl) 1f else 0f,
                                    pivotFractionY = 0.5f
                                )
                            },
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            contentColor = NuvioTheme.colors.TextPrimary,
                            focusedContainerColor = NuvioTheme.colors.FocusBackground,
                            focusedContentColor = NuvioTheme.colors.Primary
                        ),
                        scale = ButtonDefaults.scale(focusedScale = 1f),
                        shape = ButtonDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md))
                    ) {
                        Text(
                            text = recentQuery,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    var isRemoveFocused by remember(recentQuery) { mutableStateOf(false) }
                    TvIconButton(
                        onClick = {
                            val nextQuery = recentSearches.getOrNull(index + 1)
                            val previousQuery = recentSearches.getOrNull(index - 1)
                            when {
                                nextQuery != null -> {
                                    pendingDownwardFocus = recentQuery to nextQuery
                                }
                                previousQuery != null -> {
                                    runCatching {
                                        removeFocusRequesters.getValue(previousQuery).requestFocus()
                                    }
                                }
                                else -> {
                                    runCatching { emptyHistoryFocusRequester.requestFocus() }
                                }
                            }
                            onRemoveSearch(recentQuery)
                        },
                        modifier = Modifier
                            .focusRequester(removeFocusRequester)
                            .focusProperties {
                                up = previousRemoveFocusRequester
                                down = nextRemoveFocusRequester ?: FocusRequester.Cancel
                                if (isRtl) {
                                    right = searchFocusRequester
                                } else {
                                    left = searchFocusRequester
                                }
                            }
                            .onFocusChanged { isRemoveFocused = it.isFocused }
                            .size(36.dp)
                            .then(
                                if (isRemoveFocused) {
                                    Modifier.border(
                                        width = NuvioTheme.spacing.xxs,
                                        color = NuvioTheme.colors.FocusRing,
                                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                                    )
                                } else {
                                    Modifier
                                }
                            ),
                        colors = TvIconButtonDefaults.colors(
                            containerColor = Color.Transparent,
                            focusedContainerColor = NuvioTheme.colors.FocusBackground,
                            contentColor = NuvioTheme.colors.TextPrimary,
                            focusedContentColor = NuvioTheme.colors.TextPrimary
                        ),
                        scale = TvIconButtonDefaults.scale(focusedScale = 1f),
                        shape = TvIconButtonDefaults.shape(
                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(
                                R.string.cd_remove_recent_search,
                                recentQuery
                            ),
                            modifier = Modifier.size(18.dp),
                            tint = NuvioTheme.colors.TextPrimary
                        )
                    }
                }
            }
        }
    }
}

private const val FOCUS_RECOMPOSITION_GUARD_WINDOW_MS = 1500L

/**
 * Filters spurious empty `onValueChange` callbacks emitted by `OutlinedTextField` / IME
 * during focus changes or unfocused recomposition so active search results are not wiped.
 * Explicit Clear button clicks bypass `OutlinedTextField.onValueChange` and backspace deletes
 * one character at a time (or fires `KEYCODE_DEL`), so user-initiated clears still succeed.
 */
internal fun shouldIgnoreFocusRecompositionEmptyQuery(
    currentQuery: String,
    incomingQuery: String,
    isTextFieldFocused: Boolean,
    lastFocusTransitionAtMs: Long,
    lastDeleteKeyAtMs: Long,
    nowMs: Long
): Boolean {
    if (incomingQuery.isNotEmpty()) return false
    if (currentQuery.trim().length < MIN_SEARCH_QUERY_LENGTH) return false
    val sawRecentDeleteKey =
        lastDeleteKeyAtMs > 0L && (nowMs - lastDeleteKeyAtMs) in 0L..FOCUS_RECOMPOSITION_GUARD_WINDOW_MS
    if (sawRecentDeleteKey) return false
    val focusChangedRecently =
        lastFocusTransitionAtMs > 0L && (nowMs - lastFocusTransitionAtMs) in 0L..FOCUS_RECOMPOSITION_GUARD_WINDOW_MS
    return !isTextFieldFocused || focusChangedRecently
}

@Composable
internal fun SearchInputField(
    modifier: Modifier = Modifier,
    query: String,
    canMoveToResults: Boolean,
    voiceFocusRequester: FocusRequester?,
    searchFocusRequester: FocusRequester,
    onSearchFieldFocusChanged: (Boolean) -> Unit,
    onVoiceFocusChanged: (Boolean) -> Unit,
    onQueryChanged: (String) -> Unit,
    onQueryCleared: () -> Unit,
    onSubmit: () -> Unit,
    showVoiceSearch: Boolean,
    isVoiceListening: Boolean,
    voiceRmsLevel: Float,
    onVoiceSearch: () -> Unit,
    onMoveToResults: () -> Unit,
    onOpenDiscover: () -> Unit,
    discoverFocusRequester: FocusRequester? = null,
    showDiscoverButton: Boolean,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?,
    clearHistoryFocusRequester: FocusRequester?,
    downFocusRequester: FocusRequester? = null,
    isScreenActive: Boolean = true
) {
    var isDiscoverButtonFocused by remember { mutableStateOf(false) }
    var isVoiceButtonFocused by remember { mutableStateOf(false) }
    var isTextFieldFocused by remember { mutableStateOf(false) }
    var lastTextFieldFocusTransitionAtMs by remember { mutableLongStateOf(0L) }
    var lastDeleteKeyAtMs by remember { mutableLongStateOf(0L) }
    val isRtl = isRtlLayout()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTheme.spacing.xxxl)
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    when {
                        canMoveToResults -> {
                            if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                keyboardController?.hide()
                                onMoveToResults()
                            }
                            return@onPreviewKeyEvent true
                        }

                        downFocusRequester != null -> {
                            if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                keyboardController?.hide()
                                runCatching { downFocusRequester.requestFocus() }
                            }
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                false
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showDiscoverButton) {
            IconButton(
                onClick = onOpenDiscover,
                modifier = Modifier
                    .then(
                        discoverFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier
                    )
                    .onFocusChanged { isDiscoverButtonFocused = it.isFocused }
                    .size(NuvioTheme.spacing.huge)
                    .border(
                        width = if (isDiscoverButtonFocused) NuvioTheme.spacing.xxs else NuvioTheme.spacing.hairline,
                        color = if (isDiscoverButtonFocused) NuvioTheme.colors.FocusRing else NuvioTheme.colors.Border,
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
                    .background(
                        color = NuvioTheme.colors.BackgroundCard,
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
            ) {
                Icon(
                    imageVector = Icons.Default.Explore,
                    contentDescription = stringResource(R.string.cd_open_discover),
                    tint = NuvioTheme.colors.TextPrimary
                )
            }

            Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
        }

        if (showVoiceSearch) {
            val themeAccent = NuvioTheme.colors.Secondary

            // Pulsating animation (constant rhythm while listening)
            val pulseTransition = rememberInfiniteTransition(label = "voicePulse")
            val pulseScale by pulseTransition.animateFloat(
                initialValue = 1f,
                targetValue = 1.35f,
                animationSpec = infiniteRepeatable(
                    animation = tween(800, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "pulseScale"
            )
            val pulseAlpha by pulseTransition.animateFloat(
                initialValue = 0.5f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(800, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "pulseAlpha"
            )

            // RMS-based ring — smoothly follows mic input level
            val animatedRms by animateFloatAsState(
                targetValue = if (isVoiceListening) voiceRmsLevel else 0f,
                animationSpec = tween(100),
                label = "rmsRing"
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(72.dp) // extra room for rings
            ) {
                // Layer 1: Pulsating ring (constant rhythm)
                if (isVoiceListening) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val radius = (size.minDimension / 2f) * pulseScale
                        drawCircle(
                            color = themeAccent.copy(alpha = pulseAlpha * 0.4f),
                            radius = radius
                        )
                    }
                }

                // Layer 2: RMS level ring (voice-reactive)
                if (isVoiceListening && animatedRms > 0.01f) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val rmsRadius = (size.minDimension / 2f) * (1f + animatedRms * 0.35f)
                        drawCircle(
                            color = themeAccent.copy(alpha = 0.25f + animatedRms * 0.25f),
                            radius = rmsRadius,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = 2.5f + animatedRms * 3f
                            )
                        )
                    }
                }

                // Layer 3: Actual button
                IconButton(
                    onClick = onVoiceSearch,
                    modifier = Modifier
                        .then(
                            if (voiceFocusRequester != null) {
                                Modifier.focusRequester(voiceFocusRequester)
                            } else {
                                Modifier
                            }
                        )
                        .onFocusChanged {
                            isVoiceButtonFocused = it.isFocused
                            onVoiceFocusChanged(it.isFocused)
                        }
                        .size(NuvioTheme.spacing.huge)
                        .border(
                            width = if (isVoiceButtonFocused || isVoiceListening) NuvioTheme.spacing.xxs else NuvioTheme.spacing.hairline,
                            color = if (isVoiceListening) themeAccent else if (isVoiceButtonFocused) NuvioTheme.colors.FocusRing else NuvioTheme.colors.Border,
                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                        )
                        .background(
                            color = if (isVoiceListening) themeAccent.copy(alpha = 0.15f) else NuvioTheme.colors.BackgroundCard,
                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                        )
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = stringResource(R.string.cd_voice_search),
                        tint = if (isVoiceListening) themeAccent else NuvioTheme.colors.TextPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
        }

        // The Leanback IME restarts its input session when the field regains focus or is selected
        // again, and within milliseconds reports an empty value that nobody typed. Such an edit
        // is dropped so the query survives.
        var focusGainedAtMs by remember { mutableLongStateOf(Long.MIN_VALUE) }

        // Hold the TextFieldValue here instead of using the String overload. That overload starts
        // its selection at 0 whenever the field is recreated, which happens each time this
        // LazyColumn item scrolls out and back in, so the cursor landed before the query.
        var fieldValue by remember {
            mutableStateOf(TextFieldValue(text = query, selection = TextRange(query.length)))
        }
        var awaitingQueryLayout by remember { mutableStateOf(false) }
        if (fieldValue.text != query) {
            // Removing a focused history row can return focus here before Compose measures
            // the new text. The IME would look up the end cursor in the old, empty layout.
            awaitingQueryLayout = fieldValue.text.isBlank() && query.isNotBlank()
            // External change (voice, recent search, clear): keep the cursor at the end.
            fieldValue = TextFieldValue(text = query, selection = TextRange(query.length))
        }

        OutlinedTextField(
            value = fieldValue,
            onValueChange = { newValue ->
                val nowMs = SystemClock.uptimeMillis()
                val isImeResetOnFocus = newValue.text.isEmpty() && fieldValue.text.isNotEmpty() &&
                    nowMs - focusGainedAtMs < IME_FOCUS_RESET_WINDOW_MS
                if (isImeResetOnFocus || shouldIgnoreFocusRecompositionEmptyQuery(
                        currentQuery = query,
                        incomingQuery = newValue.text,
                        isTextFieldFocused = isTextFieldFocused,
                        lastFocusTransitionAtMs = lastTextFieldFocusTransitionAtMs,
                        lastDeleteKeyAtMs = lastDeleteKeyAtMs,
                        nowMs = nowMs
                    )
                ) {
                    return@OutlinedTextField
                }
                fieldValue = newValue
                if (newValue.text != query) onQueryChanged(newValue.text)
            },
            modifier = Modifier
                .weight(1f)
                .focusRequester(searchFocusRequester)
                .focusProperties {
                    canFocus = isScreenActive && !awaitingQueryLayout
                }
                .then(
                    if (awaitingQueryLayout) {
                        Modifier.onGloballyPositioned { awaitingQueryLayout = false }
                    } else Modifier
                )
                .onFocusChanged { focusState ->
                    if (focusState.isFocused != isTextFieldFocused) {
                        isTextFieldFocused = focusState.isFocused
                        lastTextFieldFocusTransitionAtMs = SystemClock.uptimeMillis()
                    }
                    if (focusState.isFocused) focusGainedAtMs = SystemClock.uptimeMillis()
                    onSearchFieldFocusChanged(focusState.isFocused)
                }
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER &&
                        keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN
                    ) {
                        // Selecting the field reopens the keyboard, which resets the same way.
                        focusGainedAtMs = SystemClock.uptimeMillis()
                    }
                    when (keyEvent.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DEL,
                        KeyEvent.KEYCODE_FORWARD_DEL -> {
                            if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                lastDeleteKeyAtMs = SystemClock.uptimeMillis()
                            }
                            false
                        }

                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                onSubmit()
                            }
                            return@onPreviewKeyEvent true
                        }

                        else -> {
                            val clearHistoryKey = RtlKeyUtils.getClearHistoryDpadKey(isRtl)
                            if (keyEvent.nativeKeyEvent.keyCode == clearHistoryKey) {
                                if (clearHistoryFocusRequester != null) {
                                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                        keyboardController?.hide()
                                        runCatching { clearHistoryFocusRequester.requestFocus() }
                                    }
                                    return@onPreviewKeyEvent true
                                }
                            }
                        }
                    }
                    false
                },
            keyboardOptions = KeyboardOptions.Default.copy(
                 imeAction = ImeAction.Done,
                 autoCorrectEnabled = false
             ),
            keyboardActions = KeyboardActions(
                onDone = {
                    onSubmit()
                    keyboardController?.hide()
                }
            ),
            singleLine = true,
            shape = RoundedCornerShape(NuvioTheme.radii.md),
            placeholder = {
                Text(
                    text = stringResource(R.string.search_placeholder),
                    color = NuvioTheme.colors.TextTertiary
                )
            },
            textStyle = TextStyle(
                textDirection = TextDirection.Content
            ),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = NuvioTheme.colors.BackgroundCard,
                unfocusedContainerColor = NuvioTheme.colors.BackgroundCard,
                focusedIndicatorColor = NuvioTheme.colors.FocusRing,
                unfocusedIndicatorColor = NuvioTheme.colors.Border,
                focusedTextColor = NuvioTheme.colors.TextPrimary,
                unfocusedTextColor = NuvioTheme.colors.TextPrimary,
                cursorColor = NuvioTheme.colors.FocusRing
            )
        )

        // Clear button, requested in review. Placed beside the field rather than as a trailing
        // icon so it is reachable with the D-pad, matching the voice button's treatment.
        if (query.isNotEmpty()) {
            var isClearButtonFocused by remember { mutableStateOf(false) }
            Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
            IconButton(
                onClick = {
                    // Clearing drops this button from the row, so hand focus back first.
                    runCatching { searchFocusRequester.requestFocus() }
                    onQueryCleared()
                },
                modifier = Modifier
                    .onFocusChanged { isClearButtonFocused = it.isFocused }
                    .size(NuvioTheme.spacing.huge)
                    .border(
                        width = if (isClearButtonFocused) NuvioTheme.spacing.xxs else NuvioTheme.spacing.hairline,
                        color = if (isClearButtonFocused) NuvioTheme.colors.FocusRing else NuvioTheme.colors.Border,
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
                    .background(
                        color = NuvioTheme.colors.BackgroundCard,
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_clear_search),
                    tint = NuvioTheme.colors.TextPrimary
                )
            }
        }
    }
}
