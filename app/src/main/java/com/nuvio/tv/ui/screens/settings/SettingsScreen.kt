@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.util.isRtlLayout
import com.nuvio.tv.ui.components.rememberVoiceSearch
import com.nuvio.tv.ui.screens.party.PartySettingsContent
import com.nuvio.tv.ui.screens.party.PartyViewModel
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.domain.model.ExperienceMode
import com.nuvio.tv.domain.model.SettingsUiStyle
import com.nuvio.tv.ui.util.ImeTeardownKeyBypass
import com.nuvio.tv.ui.util.imeTeardownKeyBypass
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

internal enum class IntegrationSettingsSection {
    Hub,
    Debrid,
    Usenet,
    Tmdb,
    MdbList,
    AnimeSkip
}

private sealed interface SettingsPaneSelection {
    data object Search : SettingsPaneSelection
    data class Category(val category: SettingsCategory) : SettingsPaneSelection
}

private const val SETTINGS_DEEP_LINK_TIMEOUT_MS = 750L
private const val SETTINGS_HIGHLIGHT_DURATION_MS = 1_600L

internal enum class SettingsSectionDestination {
    Inline,
    External
}

internal data class SettingsSectionSpec(
    val category: SettingsCategory,
    val title: String,
    val icon: ImageVector? = null,
    @param:RawRes val rawIconRes: Int? = null,
    val destination: SettingsSectionDestination
)

private const val SETTINGS_DETAIL_FOCUS_DELAY_MS = 120L
// The rail gets the same treatment as the options pane: bring the item into view, then keep
// asking for a short while as it settles.
private const val SETTINGS_RAIL_FOCUS_RETRY_WINDOW_MS = 200L

/**
 * Stands for "no attempt handed focus to the rail container". Attempts are numbered from one, so
 * this has to sit outside that range: at zero it matches the number the counter starts on, and the
 * first time the rail takes focus the mark reads as set and the restoration is skipped.
 */
private const val NO_RAIL_FALLBACK = -1L
private const val SETTINGS_TAB_FOCUS_SELECT_DELAY_MS = 140L
private const val SETTINGS_DETAIL_ANIM_IN_DURATION_MS = 200
private const val SETTINGS_DETAIL_ANIM_OUT_DURATION_MS = 180

// The focus window has two parts: SETTINGS_DETAIL_FOCUS_DELAY_MS before the first request, then
// this long retrying once per frame, so a category has both added together before focus falls
// back to a directional move. This part is taken from the enter animation so the two cannot
// drift apart, and is timed rather than counted in frames since a frame count assumes a
// refresh rate. The worst case wait before the fallback is SETTINGS_DETAIL_FOCUS_DELAY_MS plus
// this window, not this window alone.
private const val SETTINGS_DETAIL_FOCUS_RETRY_WINDOW_MS = SETTINGS_DETAIL_ANIM_IN_DURATION_MS

private sealed interface ExperienceModeLoadState {
    data object Loading : ExperienceModeLoadState
    data class Loaded(val mode: ExperienceMode?) : ExperienceModeLoadState
}

@Composable
private fun settingsSectionSpec(category: SettingsCategory): SettingsSectionSpec = when (category) {
    SettingsCategory.ACCOUNT -> SettingsSectionSpec(category, stringResource(R.string.settings_account), Icons.Default.Person, destination = SettingsSectionDestination.Inline)
    SettingsCategory.PROFILES -> SettingsSectionSpec(category, stringResource(R.string.settings_profiles), Icons.Default.People, destination = SettingsSectionDestination.Inline)
    SettingsCategory.WATCH_PARTY -> SettingsSectionSpec(category, stringResource(R.string.party_title), Icons.Rounded.Groups, destination = SettingsSectionDestination.Inline)
    SettingsCategory.APPEARANCE -> SettingsSectionSpec(category, stringResource(R.string.appearance_title), Icons.Default.Palette, destination = SettingsSectionDestination.Inline)
    SettingsCategory.LAYOUT -> SettingsSectionSpec(category, stringResource(R.string.settings_layout), Icons.Default.GridView, destination = SettingsSectionDestination.Inline)
    SettingsCategory.CONTENT_DISCOVERY -> SettingsSectionSpec(category, stringResource(R.string.settings_content_discovery), Icons.Default.Explore, destination = SettingsSectionDestination.Inline)
    SettingsCategory.PLAYBACK -> SettingsSectionSpec(category, stringResource(R.string.settings_playback), Icons.Rounded.PlayArrow, destination = SettingsSectionDestination.Inline)
    SettingsCategory.INTEGRATION -> SettingsSectionSpec(category, stringResource(R.string.settings_integration), Icons.Default.Link, destination = SettingsSectionDestination.Inline)
    SettingsCategory.TRACKING -> SettingsSectionSpec(category, stringResource(R.string.settings_tracking_title), Icons.Default.Sync, destination = SettingsSectionDestination.Inline)
    SettingsCategory.ADVANCED -> SettingsSectionSpec(category, stringResource(R.string.settings_advanced), Icons.Default.Build, destination = SettingsSectionDestination.Inline)
    SettingsCategory.ABOUT -> SettingsSectionSpec(category, stringResource(R.string.about_title), Icons.Default.Info, destination = SettingsSectionDestination.Inline)
    SettingsCategory.DEBUG -> SettingsSectionSpec(category, stringResource(R.string.settings_debug), Icons.Default.BugReport, destination = SettingsSectionDestination.Inline)
    SettingsCategory.EXPERIENCE -> SettingsSectionSpec(category, stringResource(R.string.settings_experience), Icons.Default.Tune, destination = SettingsSectionDestination.Inline)
}

@Composable
fun SettingsScreen(
    showBuiltInHeader: Boolean = true,
    onNavigateToAddons: () -> Unit = {},
    onNavigateToPlugins: () -> Unit = {},
    onNavigateToCatalogOrder: () -> Unit = {},
    onNavigateToCollections: () -> Unit = {},
    onNavigateToAuthQrSignIn: () -> Unit = {},
    onNavigateToManageProfiles: () -> Unit = {},
    onNavigateToSupportersContributors: () -> Unit = {},
    onNavigateToLicensesAttributions: () -> Unit = {},
    onNavigateToWatchParty: () -> Unit = {},
    profileViewModel: ProfileSettingsViewModel = hiltViewModel(),
    experienceModeViewModel: ExperienceModeSettingsViewModel = hiltViewModel(),
    partyViewModel: PartyViewModel = hiltViewModel()
) {
    val isPrimaryProfileActive by profileViewModel.isPrimaryProfileActive.collectAsStateWithLifecycle()
    val isAddonManagementReadOnly by profileViewModel.isAddonManagementReadOnly.collectAsStateWithLifecycle()
    val isWatchPartyAvailable by partyViewModel.party.available.collectAsStateWithLifecycle()
    val experienceModeState by remember(experienceModeViewModel) {
        experienceModeViewModel.mode.map<ExperienceMode?, ExperienceModeLoadState> {
            ExperienceModeLoadState.Loaded(it)
        }
    }.collectAsStateWithLifecycle(initialValue = ExperienceModeLoadState.Loading)
    val loadedExperienceMode = (experienceModeState as? ExperienceModeLoadState.Loaded)?.mode
    val experienceModeLoaded = experienceModeState is ExperienceModeLoadState.Loaded

    if (!experienceModeLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NuvioTheme.colors.Background)
        )
        return
    }

    val isEssentialMode = loadedExperienceMode == ExperienceMode.ESSENTIAL

    val visibleCategories = remember(isPrimaryProfileActive, isEssentialMode, isWatchPartyAvailable) {
        visibleSettingsCategories(
            isPrimaryProfile = isPrimaryProfileActive,
            isEssentialMode = isEssentialMode,
            isDebugBuild = BuildConfig.IS_DEBUG_BUILD,
            isWatchPartyAvailable = isWatchPartyAvailable
        )
    }
    val visibleSections = visibleCategories.map { category -> settingsSectionSpec(category) }

    val isRtl = isRtlLayout()
    val isHorizonStyle = NuvioTheme.settingsUiStyle == SettingsUiStyle.HORIZON
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeTeardownKeyBypass = remember { ImeTeardownKeyBypass() }
    val deepLinkController = remember { SettingsSearchDeepLinkController() }
    var isSearchSelected by rememberSaveable { mutableStateOf(false) }
    var railFocusOnSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchEditing by remember { mutableStateOf(false) }
    var pendingReturnFocusToSearchBox by remember { mutableStateOf(false) }
    var isSearchVoiceFocusedInMenu by remember { mutableStateOf(false) }
    var isSearchBoxFocusedInMenu by remember { mutableStateOf(false) }
    var hasSearchPaneTargets by remember { mutableStateOf(false) }
    var returnToSearchEntryKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSearchResultFocusKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSearchResultFocusRequestId by remember { mutableLongStateOf(0L) }
    var pendingSearchFirstResultFocusRequestId by remember { mutableLongStateOf(0L) }
    var selectedCategory by rememberSaveable {
        mutableStateOf(
            visibleSections.firstOrNull()?.category ?: SettingsCategory.APPEARANCE
        )
    }
    val searchVoiceFocusRequester = remember { FocusRequester() }
    val searchBoxFocusRequester = remember { FocusRequester() }
    val searchTextInputFocusRequester = remember { FocusRequester() }
    val railFocusRequesters = remember(visibleSections) {
        visibleSections.associate { it.category to FocusRequester() }
    }
    val contentFocusRequesters = remember {
        mapOf(
            SettingsCategory.APPEARANCE to FocusRequester(),
            SettingsCategory.EXPERIENCE to FocusRequester(),
            SettingsCategory.PROFILES to FocusRequester(),
            SettingsCategory.WATCH_PARTY to FocusRequester(),
            SettingsCategory.LAYOUT to FocusRequester(),
            SettingsCategory.CONTENT_DISCOVERY to FocusRequester(),
            SettingsCategory.INTEGRATION to FocusRequester(),
            SettingsCategory.TRACKING to FocusRequester(),
            SettingsCategory.PLAYBACK to FocusRequester(),
            SettingsCategory.ADVANCED to FocusRequester(),
            SettingsCategory.ABOUT to FocusRequester(),
            SettingsCategory.ACCOUNT to FocusRequester()
        )
    }
    val railContainerFocusRequester = remember { FocusRequester() }
    val integrationHubFocusRequester = remember { FocusRequester() }
    val integrationDebridFocusRequester = remember { FocusRequester() }
    val integrationUsenetFocusRequester = remember { FocusRequester() }
    val integrationTmdbFocusRequester = remember { FocusRequester() }
    val integrationMdbListFocusRequester = remember { FocusRequester() }
    val integrationAnimeSkipFocusRequester = remember { FocusRequester() }
    var integrationSection by remember { mutableStateOf(IntegrationSettingsSection.Hub) }
    var integrationHubReturnSection by remember { mutableStateOf(IntegrationSettingsSection.Hub) }
    var pendingContentFocusCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    var pendingContentFocusRequestId by remember { mutableLongStateOf(0L) }
    // Saveable so it survives a trip out to one of the screens a category opens. The pane bounces
    // focus back to the rail whenever it gains focus while this is false, so a plain remember made
    // every return from those screens land on the rail rather than where the user had been.
    var allowDetailAutofocus by rememberSaveable { mutableStateOf(false) }
    var detailHasFocus by remember { mutableStateOf(false) }
    // The rail item that last had focus. Not the same as the selected category: an external
    // category such as tracking never becomes the selected one, and moving along the rail without
    // opening anything does not change it either. Saveable so returning from the sidebar, or from
    // a screen a category opened, comes back to the item the user left from.
    var railFocusCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val railFocusCategory = railFocusCategoryName
        ?.let { name -> SettingsCategory.entries.firstOrNull { it.name == name } }
        // The name surviving is not enough. Which categories the rail shows depends on the profile
        // and on essential mode, so the one that was left can be gone by the time it is returned
        // to. Restoring to it would spend the whole retry window on an item that is not there.
        ?.takeIf { category -> visibleSections.any { it.category == category } }
        ?: selectedCategory
    val railListState = rememberLazyListState()
    val railScope = rememberCoroutineScope()

    // The rail is a lazy list, so an item that has scrolled out of view has no attached requester
    // and cannot take focus. Bring it back into view first, then ask, retrying while it composes.
    // Without this, restoring to a scrolled out item silently failed and focus was left to the
    // geometric search, which is how coming back from the sidebar landed on the wrong item.
    var railHadFocus by remember { mutableStateOf(false) }
    var railFocusJob by remember { mutableStateOf<Job?>(null) }
    // The attempt whose fallback handed focus to the rail container, or 0. The container gaining
    // focus is what triggers a restoration, so without this the fallback asks for the same
    // unavailable item again instead of ending the attempt. Numbered rather than a flag so a
    // newer attempt cannot inherit an older one's mark.
    var railFallbackAttempt by remember { mutableLongStateOf(NO_RAIL_FALLBACK) }
    // The pane an attempt is currently working towards, so that item can end the attempt when
    // it takes focus by any route. Only that item: cancelling on any other is how an earlier
    // version let the rail's own choice of child kill a restoration and drift away from the user.
    var railRestoringTarget by remember { mutableStateOf<SettingsPaneSelection?>(null) }
    // Identifies an attempt. Cancellation is cooperative, so a stopped attempt can still run as
    // far as its next suspension point, and without this its cleanup would clear state belonging
    // to the attempt that replaced it.
    var railFocusAttempt by remember { mutableLongStateOf(0L) }
    val focusRailItem: (SettingsPaneSelection, FocusRequester?, Int) -> Unit = { target, requester, listIndex ->
        railFocusJob?.cancel()
        railFocusJob = null
        // Cleared here, not only by the attempt that set it. A cancelled attempt is forbidden from
        // clearing it once the number has moved on, and an attempt that lands straight away never
        // sets one, so without this a target could outlive every attempt behind it.
        railRestoringTarget = null
        railFocusAttempt += 1L
        val attempt = railFocusAttempt
        // Try straight away first, without a coroutine: a suspension point before the request
        // leaves a gap for the rail to settle on a child of its own, and that child then records
        // itself as the item to come back to.
        val landed = requester
            ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
        if (!landed) {
            // Set before launching, so the attempt advertises its target from the start.
            railRestoringTarget = target
            railFocusJob = railScope.launch {
                try {
                    if (listIndex >= 0 && !railListState.isItemVisible(listIndex)) {
                        runCatching { railListState.scrollToItem(listIndex) }
                    }
                    val deadline =
                        System.nanoTime() + SETTINGS_RAIL_FOCUS_RETRY_WINDOW_MS * 1_000_000L
                    var focused = false
                    while (!focused && attempt == railFocusAttempt && System.nanoTime() < deadline) {
                        focused = requester
                            ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                        if (!focused) withFrameNanos { }
                    }
                    if (!focused && !railHadFocus && attempt == railFocusAttempt) {
                        val handedOver = runCatching {
                            railContainerFocusRequester.requestFocus()
                        }.getOrDefault(false)
                        if (handedOver) railFallbackAttempt = attempt
                    }
                } finally {
                    if (attempt == railFocusAttempt) {
                        railRestoringTarget = null
                        railFocusJob = null
                    }
                }
            }
        }
    }
    val moveToSearchResults: () -> Unit = {
        isSearchEditing = false
        pendingReturnFocusToSearchBox = false
        keyboardController?.hide()
        returnToSearchEntryKey = null
        deepLinkController.clearAll()
        isSearchSelected = true
        railFocusOnSearch = true
        allowDetailAutofocus = true
        pendingSearchFirstResultFocusRequestId += 1L
    }
    val voiceSearch = rememberVoiceSearch(
        onQueryRecognized = { recognized ->
            searchQuery = recognized
            moveToSearchResults()
        }
    )
    val focusRailSearch: () -> Unit = {
        focusRailItem(SettingsPaneSelection.Search, searchBoxFocusRequester, 0)
    }
    val focusRailCategory: (SettingsCategory) -> Unit = { category ->
        val categoryIndex = visibleSections.indexOfFirst { it.category == category }
        val listIndex = if (categoryIndex >= 0) categoryIndex + 1 else -1
        focusRailItem(SettingsPaneSelection.Category(category), railFocusRequesters[category], listIndex)
    }
    val returnToSearch: () -> Unit = {
        val savedKey = returnToSearchEntryKey
        returnToSearchEntryKey = null
        deepLinkController.clearAll()
        isSearchSelected = true
        railFocusOnSearch = true
        allowDetailAutofocus = true
        pendingSearchResultFocusKey = savedKey
        pendingSearchResultFocusRequestId += 1L
    }

    // Back inside the options pane returns to the category rail before it leaves settings, the
    // way back inside a row returns to the start of that row. Anything the pane declares itself,
    // such as the integrations sub sections, composes later and so is asked first.
    BackHandler(enabled = detailHasFocus) {
        if (!isSearchSelected && returnToSearchEntryKey != null) {
            returnToSearch()
        } else {
            // Cleared up front rather than after the request. The rail reports its own focus a frame
            // later, and until it does a second quick press would be consumed here again instead of
            // leaving settings. The result of the request is deliberately not read: either way this
            // press was the step back, and with the flag already cleared the next one carries on out.
            detailHasFocus = false
            if (isSearchSelected) focusRailSearch() else focusRailCategory(railFocusCategory)
        }
    }

    BackHandler(enabled = isSearchEditing) {
        isSearchEditing = false
        keyboardController?.hide()
        pendingReturnFocusToSearchBox = true
    }

    LaunchedEffect(isSearchEditing) {
        if (isSearchEditing) {
            pendingReturnFocusToSearchBox = false
            val deadline = System.nanoTime() + 350_000_000L
            var focused = false
            while (!focused && System.nanoTime() < deadline) {
                withFrameNanos { }
                focused = runCatching { searchTextInputFocusRequester.requestFocus() }.getOrDefault(false)
            }
            if (focused) {
                keyboardController?.show()
            } else {
                isSearchEditing = false
            }
        } else if (pendingReturnFocusToSearchBox) {
            pendingReturnFocusToSearchBox = false
            val deadline = System.nanoTime() + 350_000_000L
            var focused = false
            while (!focused && System.nanoTime() < deadline) {
                withFrameNanos { }
                focused = runCatching { searchBoxFocusRequester.requestFocus() }.getOrDefault(false)
            }
        }
    }

    val focusManager = LocalFocusManager.current

    LaunchedEffect(visibleSections) {
        if (visibleSections.none { it.category == selectedCategory }) {
            selectedCategory = visibleSections.firstOrNull()?.category ?: SettingsCategory.APPEARANCE
        }
    }

    LaunchedEffect(Unit) {
        // Categories such as plugins and addons open a destination of their own, so Settings leaves
        // composition and comes back with nothing asking for the options pane: the rail is simply
        // the first thing able to take focus. Landing there loses the user's place for a trip they
        // did not take through the rail. The saved flag says the pane was where they were, so aim
        // for it and leave the rail to the case where it really was the last thing focused.
        if (allowDetailAutofocus) {
            if (isSearchSelected) {
                if (pendingSearchResultFocusKey != null) {
                    pendingSearchResultFocusRequestId += 1L
                } else {
                    pendingSearchFirstResultFocusRequestId += 1L
                }
            } else {
                pendingContentFocusCategory = selectedCategory
                pendingContentFocusRequestId += 1L
            }
        } else {
            runCatching { railContainerFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(deepLinkController.pendingRequest?.requestId) {
        val req = deepLinkController.pendingRequest ?: return@LaunchedEffect
        delay(SETTINGS_DEEP_LINK_TIMEOUT_MS)
        if (deepLinkController.pendingRequest?.requestId == req.requestId) {
            deepLinkController.clearPending(req.requestId)
            contentFocusRequesters[selectedCategory]?.let { requester ->
                runCatching { requester.requestFocus() }
            }
        }
    }

    LaunchedEffect(deepLinkController.highlightToken) {
        val token = deepLinkController.highlightToken
        if (deepLinkController.highlightedKey == null || token == 0L) return@LaunchedEffect
        delay(SETTINGS_HIGHLIGHT_DURATION_MS)
        deepLinkController.clearHighlight(token)
    }

    LaunchedEffect(pendingContentFocusRequestId) {
        val category = pendingContentFocusCategory ?: return@LaunchedEffect
        delay(SETTINGS_DETAIL_FOCUS_DELAY_MS)
        // Asked once per frame until the pane takes focus or the window closes, rather than
        // betting on one fixed delay. The pane is not always laid out when the delay expires,
        // and the fallback below moves by direction, which lands wherever is nearest the rail
        // row the user came from, usually the middle of the options.
        var requested = false
        val deadline = System.nanoTime() + SETTINGS_DETAIL_FOCUS_RETRY_WINDOW_MS * 1_000_000L
        while (!requested && System.nanoTime() < deadline) {
            requested = contentFocusRequesters[category]
                ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
            if (!requested) withFrameNanos { }
        }
        if (!requested) {
            // The detail pane sits at the END of the rail: to its right in LTR, to its left in RTL.
            focusManager.moveFocus(
                when {
                    isHorizonStyle -> FocusDirection.Down
                    isRtl -> FocusDirection.Left
                    else -> FocusDirection.Right
                }
            )
        }
        pendingContentFocusCategory = null
    }

    val openSearchResult: (SettingsSearchEntry) -> Unit = { entry ->
        when (val target = entry.target) {
            SettingsSearchTarget.Addons -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToAddons()
            }
            SettingsSearchTarget.Plugins -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToPlugins()
            }
            SettingsSearchTarget.CatalogOrder -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToCatalogOrder()
            }
            SettingsSearchTarget.Collections -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToCollections()
            }
            SettingsSearchTarget.ManageProfiles -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToManageProfiles()
            }
            SettingsSearchTarget.AuthQrSignIn -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToAuthQrSignIn()
            }
            SettingsSearchTarget.SupportersContributors -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToSupportersContributors()
            }
            SettingsSearchTarget.LicensesAttributions -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToLicensesAttributions()
            }
            SettingsSearchTarget.WatchParty -> {
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = true
                pendingSearchResultFocusKey = entry.key
                pendingSearchResultFocusRequestId += 1L
                onNavigateToWatchParty()
            }
            is SettingsSearchTarget.CategoryItem -> {
                returnToSearchEntryKey = entry.key
                isSearchSelected = false
                selectedCategory = target.category
                railFocusCategoryName = target.category.name
                railFocusOnSearch = false
                allowDetailAutofocus = true

                if (target.integrationSection != null) {
                    integrationSection = target.integrationSection
                    integrationHubReturnSection = target.integrationSection
                } else if (target.category == SettingsCategory.INTEGRATION) {
                    integrationSection = IntegrationSettingsSection.Hub
                    integrationHubReturnSection = IntegrationSettingsSection.Hub
                }

                val needsDeepLink = target.targetKey != null ||
                    target.layoutSection != null ||
                    target.playbackSection != null ||
                    target.usenetSection != null ||
                    target.openMediaServers ||
                    target.lazyItemKey != null
                if (needsDeepLink) {
                    deepLinkController.dispatch(
                        SettingsDeepLinkRequest(
                            targetKey = target.targetKey,
                            fallbackTargetKey = target.fallbackTargetKey,
                            layoutSection = target.layoutSection,
                            playbackSection = target.playbackSection,
                            integrationSection = target.integrationSection,
                            usenetSection = target.usenetSection,
                            openMediaServers = target.openMediaServers,
                            lazyItemKey = target.lazyItemKey
                        )
                    )
                } else {
                    deepLinkController.clearAll()
                    pendingContentFocusCategory = target.category
                    pendingContentFocusRequestId += 1L
                }
            }
        }
    }

    val openSearchViaShortcut: () -> Unit = {
        isSearchEditing = false
        pendingReturnFocusToSearchBox = false
        keyboardController?.hide()
        returnToSearchEntryKey = null
        deepLinkController.clearAll()
        isSearchSelected = true
        railFocusOnSearch = true
        allowDetailAutofocus = false
        focusRailItem(SettingsPaneSelection.Search, searchBoxFocusRequester, 0)
    }

    CompositionLocalProvider(LocalSettingsDeepLinkController provides deepLinkController) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .imeTeardownKeyBypass(imeTeardownKeyBypass)
            .background(NuvioTheme.colors.Background)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    event.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_SEARCH
                ) {
                    openSearchViaShortcut()
                    true
                } else {
                    false
                }
            }
            .padding(
                start = NuvioTheme.spacing.xxl,
                end = NuvioTheme.spacing.xxl,
                top = if (showBuiltInHeader) NuvioTheme.spacing.xl else 68.dp,
                bottom = NuvioTheme.spacing.xl
            )
    ) {
        SettingsWorkspaceSurface(
            modifier = Modifier
                .fillMaxSize()
        ) {
            val startSearchEditing: () -> Unit = {
                returnToSearchEntryKey = null
                deepLinkController.clearAll()
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = false
                pendingReturnFocusToSearchBox = false
                isSearchEditing = true
            }

            val stopSearchEditing: (moveToResults: Boolean, returnFocusToBox: Boolean) -> Unit = { moveToResults, returnFocusToBox ->
                isSearchEditing = false
                keyboardController?.hide()
                if (moveToResults) {
                    if (hasSearchPaneTargets || searchQuery.isNotBlank()) {
                        pendingReturnFocusToSearchBox = false
                        moveToSearchResults()
                    } else {
                        pendingReturnFocusToSearchBox = true
                    }
                } else {
                    pendingReturnFocusToSearchBox = returnFocusToBox
                }
            }

            val launchMenuVoiceSearch: () -> Unit = {
                isSearchEditing = false
                pendingReturnFocusToSearchBox = false
                keyboardController?.hide()
                returnToSearchEntryKey = null
                deepLinkController.clearAll()
                isSearchSelected = true
                railFocusOnSearch = true
                allowDetailAutofocus = false
                voiceSearch.launch()
            }

            val returnFocusToSearchInput: () -> Unit = {
                isSearchEditing = false
                pendingReturnFocusToSearchBox = false
                keyboardController?.hide()
                allowDetailAutofocus = false
                detailHasFocus = false
                focusRailItem(SettingsPaneSelection.Search, searchBoxFocusRequester, 0)
            }

            val clearSearchQueryAndFocusInput: () -> Unit = {
                searchQuery = ""
                returnFocusToSearchInput()
            }

            val onSectionClick: (SettingsSectionSpec) -> Unit = { section ->
                isSearchEditing = false
                pendingReturnFocusToSearchBox = false
                keyboardController?.hide()
                returnToSearchEntryKey = null
                deepLinkController.clearAll()
                isSearchSelected = false
                railFocusOnSearch = false
                if (section.destination == SettingsSectionDestination.External) {
                    // These have no options of their own to come back to: the rail row is the
                    // whole category, and it is the rail the user is leaving from. Without this
                    // the flag keeps whatever an earlier visit to the pane left in it, and the
                    // return aims at the options of a category that was never opened.
                    allowDetailAutofocus = false
                    when (section.category) {
                        SettingsCategory.ACCOUNT -> onNavigateToAuthQrSignIn()
                        else -> Unit
                    }
                } else {
                    if (section.category == SettingsCategory.INTEGRATION) {
                        integrationSection = IntegrationSettingsSection.Hub
                        integrationHubReturnSection = IntegrationSettingsSection.Hub
                    }
                    allowDetailAutofocus = true
                    selectedCategory = section.category
                    pendingContentFocusCategory = section.category
                    pendingContentFocusRequestId += 1L
                }
            }

            var focusedRailPane by remember { mutableStateOf<SettingsPaneSelection?>(null) }
            val onSearchMenuItemFocused: () -> Unit = {
                val restoringTo = railRestoringTarget
                if (restoringTo is SettingsPaneSelection.Search) {
                    railRestoringTarget = null
                    railFocusOnSearch = true
                } else if (restoringTo == null) {
                    railFocusOnSearch = true
                }
                focusedRailPane = SettingsPaneSelection.Search
            }
            var lastRailFocusChangeMs by remember { mutableLongStateOf(0L) }
            val selectFocusedPane: (SettingsPaneSelection) -> Unit = { pane ->
                when (pane) {
                    SettingsPaneSelection.Search -> {
                        if (!isSearchSelected) {
                            returnToSearchEntryKey = null
                            deepLinkController.clearAll()
                            allowDetailAutofocus = false
                            isSearchSelected = true
                        }
                    }
                    is SettingsPaneSelection.Category -> {
                        isSearchEditing = false
                        pendingReturnFocusToSearchBox = false
                        keyboardController?.hide()
                        val category = pane.category
                        if (isSearchSelected || selectedCategory != category) {
                            if (category == SettingsCategory.INTEGRATION) {
                                integrationSection = IntegrationSettingsSection.Hub
                                integrationHubReturnSection = IntegrationSettingsSection.Hub
                            }
                            returnToSearchEntryKey = null
                            deepLinkController.clearAll()
                            allowDetailAutofocus = false
                            isSearchSelected = false
                            selectedCategory = category
                        }
                    }
                }
            }

            LaunchedEffect(focusedRailPane) {
                val pane = focusedRailPane ?: return@LaunchedEffect
                val now = android.os.SystemClock.uptimeMillis()
                val msSinceLast = now - lastRailFocusChangeMs
                lastRailFocusChangeMs = now
                if (msSinceLast > SETTINGS_TAB_FOCUS_SELECT_DELAY_MS) {
                    selectFocusedPane(pane)
                } else {
                    delay(SETTINGS_TAB_FOCUS_SELECT_DELAY_MS)
                    selectFocusedPane(pane)
                }
            }

            val currentPaneSelection: SettingsPaneSelection =
                if (isSearchSelected) SettingsPaneSelection.Search
                else SettingsPaneSelection.Category(selectedCategory)

            if (isHorizonStyle) {
                var topBarCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                var focusedTabBounds by remember { mutableStateOf<Rect?>(null) }
                val density = LocalDensity.current

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { topBarCoordinates = it }
                    ) {
                        focusedTabBounds?.let { bounds ->
                            val glideSpec = tween<Float>(durationMillis = 250, easing = FastOutSlowInEasing)
                            val pillLeft by animateFloatAsState(bounds.left, glideSpec, label = "pillLeft")
                            val pillTop by animateFloatAsState(bounds.top, glideSpec, label = "pillTop")
                            val pillWidth by animateFloatAsState(bounds.width, glideSpec, label = "pillWidth")
                            val pillHeight by animateFloatAsState(bounds.height, glideSpec, label = "pillHeight")
                            val pillAlpha by animateFloatAsState(
                                targetValue = if (railHadFocus && !isSearchEditing) 1f else 0f,
                                animationSpec = tween(durationMillis = 200),
                                label = "pillAlpha"
                            )
                            Box(
                                modifier = Modifier
                                    .align(AbsoluteAlignment.TopLeft)
                                    .absoluteOffset { IntOffset(pillLeft.roundToInt(), pillTop.roundToInt()) }
                                    .size(
                                        width = with(density) { pillWidth.toDp() },
                                        height = with(density) { pillHeight.toDp() }
                                    )
                                    .graphicsLayer { alpha = pillAlpha }
                                    .clip(RoundedCornerShape(SettingsPillRadius))
                                    .background(NuvioTheme.colors.Secondary)
                            )
                        }
                        LazyRow(
                            state = railListState,
                            modifier = Modifier
                                .focusRequester(railContainerFocusRequester)
                                .focusRestorer()
                                .fillMaxWidth()
                                .onFocusChanged { state ->
                                    val justGainedFocus = !railHadFocus && state.hasFocus
                                    railHadFocus = state.hasFocus
                                    if (justGainedFocus && !isSearchEditing) {
                                        if (railFallbackAttempt == railFocusAttempt) {
                                            railFallbackAttempt = NO_RAIL_FALLBACK
                                        } else if (railFocusOnSearch) {
                                            focusRailSearch()
                                        } else {
                                            focusRailCategory(railFocusCategory)
                                        }
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                    if (isSearchEditing) {
                                        return@onPreviewKeyEvent false
                                    }
                                    if (event.type == KeyEventType.KeyDown && event.key.isDirection()) {
                                        railFocusAttempt += 1L
                                        railFocusJob?.cancel()
                                        railFocusJob = null
                                        railRestoringTarget = null
                                    }
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                        val pane = focusedRailPane
                                        val enteringSearch = pane is SettingsPaneSelection.Search ||
                                            isSearchVoiceFocusedInMenu ||
                                            isSearchBoxFocusedInMenu ||
                                            (pane == null && isSearchSelected)
                                        if (enteringSearch) {
                                            if (hasSearchPaneTargets || searchQuery.isNotBlank()) {
                                                moveToSearchResults()
                                            }
                                            true
                                        } else {
                                            pane?.let(selectFocusedPane)
                                            allowDetailAutofocus = true
                                            false
                                        }
                                    } else {
                                        false
                                    }
                                },
                            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm, Alignment.CenterHorizontally),
                            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.md, vertical = NuvioTheme.spacing.xs)
                        ) {
                            item(key = "settings_search_rail_item") {
                                SettingsMenuSearchItem(
                                    query = searchQuery,
                                    isEditing = isSearchEditing,
                                    isSelected = isSearchSelected,
                                    isHorizon = true,
                                    suppressSelectedVisual = railHadFocus
                                        && focusedRailPane != null
                                        && focusedRailPane !is SettingsPaneSelection.Search,
                                    voiceSearch = voiceSearch,
                                    voiceFocusRequester = searchVoiceFocusRequester,
                                    searchBoxFocusRequester = searchBoxFocusRequester,
                                    textInputFocusRequester = searchTextInputFocusRequester,
                                    onVoiceFocused = onSearchMenuItemFocused,
                                    onVoiceFocusChanged = { focused ->
                                        isSearchVoiceFocusedInMenu = focused
                                    },
                                    onSearchBoxFocused = onSearchMenuItemFocused,
                                    onSearchBoxFocusChanged = { focused ->
                                        isSearchBoxFocusedInMenu = focused
                                    },
                                    onVoiceClick = launchMenuVoiceSearch,
                                    onStartEditing = startSearchEditing,
                                    onStopEditing = stopSearchEditing,
                                    onQueryChange = { newQuery ->
                                        searchQuery = newQuery
                                        if (!isSearchSelected) {
                                            selectFocusedPane(SettingsPaneSelection.Search)
                                        }
                                    },
                                    onTextFieldFocusChanged = imeTeardownKeyBypass::onTextFieldFocusChanged,
                                    onFocusedTabPositioned = { tabCoordinates ->
                                        topBarCoordinates?.let { container ->
                                            focusedTabBounds = container.localBoundingBoxOf(tabCoordinates, clipBounds = false)
                                        }
                                    }
                                )
                            }
                            itemsIndexed(
                                items = visibleSections,
                                key = { _, section -> section.category }
                            ) { index, section ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (index == 0 || visibleCategories.startsNewGroup(index)) {
                                        SettingsTopBarDivider()
                                    }
                                    SettingsTopBarTab(
                                        title = section.title,
                                        icon = section.icon,
                                        rawIconRes = section.rawIconRes,
                                        isSelected = !isSearchSelected && selectedCategory == section.category,
                                        focusRequester = railFocusRequesters[section.category],
                                        onClick = { onSectionClick(section) },
                                        onFocused = {
                                            val restoringTo = railRestoringTarget
                                            if (restoringTo == SettingsPaneSelection.Category(section.category)) {
                                                railRestoringTarget = null
                                                railFocusOnSearch = false
                                                railFocusCategoryName = section.category.name
                                            } else if (restoringTo == null) {
                                                railFocusOnSearch = false
                                                railFocusCategoryName = section.category.name
                                            }
                                            if (section.destination == SettingsSectionDestination.Inline) {
                                                focusedRailPane = SettingsPaneSelection.Category(section.category)
                                            }
                                        },
                                        onFocusedTabPositioned = { tabCoordinates ->
                                            topBarCoordinates?.let { container ->
                                                focusedTabBounds = container.localBoundingBoxOf(tabCoordinates, clipBounds = false)
                                            }
                                        },
                                        suppressSelectedVisual = railHadFocus
                                            && focusedRailPane != null
                                            && focusedRailPane != SettingsPaneSelection.Category(section.category)
                                    )
                                }
                            }
                        }
                        SettingsHorizontalScrollIndicators(state = railListState)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                detailHasFocus = state.hasFocus
                                if (state.hasFocus && !allowDetailAutofocus) {
                                    if (railFocusOnSearch) focusRailSearch() else focusRailCategory(railFocusCategory)
                                }
                            }
                    ) {
                        AnimatedContent(
                            targetState = currentPaneSelection,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxHeight()
                                .widthIn(max = 880.dp)
                                .fillMaxWidth(),
                            transitionSpec = {
                                fun paneIndex(pane: SettingsPaneSelection): Int = when (pane) {
                                    SettingsPaneSelection.Search -> 0
                                    is SettingsPaneSelection.Category -> {
                                        val idx = visibleSections.indexOfFirst { it.category == pane.category }
                                        if (idx >= 0) idx + 1 else 1
                                    }
                                }
                                val forward = paneIndex(targetState) >= paneIndex(initialState)
                                val toStart = forward != isRtl
                                (slideInHorizontally(
                                    animationSpec = tween(SETTINGS_DETAIL_ANIM_IN_DURATION_MS, easing = FastOutSlowInEasing)
                                ) { fullWidth -> if (toStart) fullWidth / 4 else -fullWidth / 4 } +
                                    fadeIn(tween(SETTINGS_DETAIL_ANIM_IN_DURATION_MS)))
                                    .togetherWith(
                                        slideOutHorizontally(
                                            animationSpec = tween(SETTINGS_DETAIL_ANIM_OUT_DURATION_MS, easing = FastOutSlowInEasing)
                                        ) { fullWidth -> if (toStart) -fullWidth / 4 else fullWidth / 4 } +
                                            fadeOut(tween(SETTINGS_DETAIL_ANIM_OUT_DURATION_MS))
                                    )
                            },
                            label = "settingsDetailTransition"
                        ) { animatedPane ->
                            SettingsMainPane(
                                pane = animatedPane,
                                searchQuery = searchQuery,
                                isVoiceListening = voiceSearch.isListening,
                                onClearSearchQuery = clearSearchQueryAndFocusInput,
                                onOpenSearchResult = openSearchResult,
                                isPrimaryProfile = isPrimaryProfileActive,
                                isEssentialMode = isEssentialMode,
                                isDebugBuild = BuildConfig.IS_DEBUG_BUILD,
                                isWatchPartyAvailable = isWatchPartyAvailable,
                                isAddonManagementReadOnly = isAddonManagementReadOnly,
                                focusFirstSearchResultRequestId = pendingSearchFirstResultFocusRequestId,
                                onFocusFirstSearchResultConsumed = { pendingSearchFirstResultFocusRequestId = 0L },
                                restoreSearchResultKey = pendingSearchResultFocusKey,
                                restoreSearchResultRequestId = pendingSearchResultFocusRequestId,
                                onRestoreSearchResultFocusConsumed = { pendingSearchResultFocusKey = null },
                                onReturnToSearchInput = returnFocusToSearchInput,
                                onHasSearchPaneTargetsChanged = { hasSearchPaneTargets = it },
                                allowDetailAutofocus = allowDetailAutofocus,
                                contentFocusRequesters = contentFocusRequesters,
                                experienceModeViewModel = experienceModeViewModel,
                                integrationSection = integrationSection,
                                onSelectIntegrationSection = { section ->
                                    if (section != IntegrationSettingsSection.Hub) {
                                        integrationHubReturnSection = section
                                    }
                                    integrationSection = section
                                },
                                integrationHubReturnSection = integrationHubReturnSection,
                                integrationHubFocusRequester = integrationHubFocusRequester,
                                integrationDebridFocusRequester = integrationDebridFocusRequester,
                                integrationUsenetFocusRequester = integrationUsenetFocusRequester,
                                integrationTmdbFocusRequester = integrationTmdbFocusRequester,
                                integrationMdbListFocusRequester = integrationMdbListFocusRequester,
                                integrationAnimeSkipFocusRequester = integrationAnimeSkipFocusRequester,
                                onInterceptBackToSearch = if (returnToSearchEntryKey != null) returnToSearch else null,
                                onNavigateToManageProfiles = onNavigateToManageProfiles,
                                onNavigateToAddons = onNavigateToAddons,
                                onNavigateToPlugins = onNavigateToPlugins,
                                onNavigateToCatalogOrder = onNavigateToCatalogOrder,
                                onNavigateToCollections = onNavigateToCollections,
                                onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
                                onNavigateToSupportersContributors = onNavigateToSupportersContributors,
                                onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
                                onNavigateToWatchParty = onNavigateToWatchParty
                            )
                        }
                    }
                }
            } else {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
            ) {
                Box(
                    modifier = Modifier
                        .width(220.dp)
                        .fillMaxHeight()
                ) {
                    LazyColumn(
                        state = railListState,
                        modifier = Modifier
                            .focusRequester(railContainerFocusRequester)
                            .focusRestorer()
                            .fillMaxSize()
                            .onFocusChanged { state ->
                                val justGainedFocus = !railHadFocus && state.hasFocus
                                railHadFocus = state.hasFocus
                                if (justGainedFocus && !isSearchEditing) {
                                    if (railFallbackAttempt == railFocusAttempt) {
                                        railFallbackAttempt = NO_RAIL_FALLBACK
                                    } else if (railFocusOnSearch) {
                                        focusRailSearch()
                                    } else {
                                        focusRailCategory(railFocusCategory)
                                    }
                                }
                            }
                            .onPreviewKeyEvent { event ->
                                if (isSearchEditing) {
                                    return@onPreviewKeyEvent false
                                }
                                if (event.type == KeyEventType.KeyDown && event.key.isDirection()) {
                                    railFocusAttempt += 1L
                                    railFocusJob?.cancel()
                                    railFocusJob = null
                                    railRestoringTarget = null
                                }
                                val toDetailKey = if (isRtl) Key.DirectionLeft else Key.DirectionRight
                                if (event.type == KeyEventType.KeyDown && event.key == toDetailKey) {
                                    val pendingPane = focusedRailPane
                                    val onSearchItem = pendingPane is SettingsPaneSelection.Search ||
                                        isSearchVoiceFocusedInMenu ||
                                        isSearchBoxFocusedInMenu
                                    if (onSearchItem) {
                                        if (isSearchVoiceFocusedInMenu) {
                                            // Move from Mic -> Search text field inside the rail first
                                            false
                                        } else {
                                            if (hasSearchPaneTargets || searchQuery.isNotBlank()) {
                                                moveToSearchResults()
                                            }
                                            true
                                        }
                                    } else {
                                        val pendingCategory = (pendingPane as? SettingsPaneSelection.Category)?.category
                                        val pendingSection = pendingCategory
                                            ?.takeIf { isSearchSelected || it != selectedCategory || !allowDetailAutofocus }
                                            ?.let { category -> visibleSections.firstOrNull { it.category == category } }
                                        if (pendingSection != null) {
                                            onSectionClick(pendingSection)
                                            true
                                        } else {
                                            allowDetailAutofocus = true
                                            false
                                        }
                                    }
                                } else {
                                    false
                                }
                            },
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
                    ) {
                        item(key = "settings_search_rail_item") {
                            SettingsMenuSearchItem(
                                query = searchQuery,
                                isEditing = isSearchEditing,
                                isSelected = isSearchSelected,
                                isHorizon = false,
                                suppressSelectedVisual = railHadFocus
                                    && focusedRailPane != null
                                    && focusedRailPane !is SettingsPaneSelection.Search,
                                voiceSearch = voiceSearch,
                                voiceFocusRequester = searchVoiceFocusRequester,
                                searchBoxFocusRequester = searchBoxFocusRequester,
                                textInputFocusRequester = searchTextInputFocusRequester,
                                onVoiceFocused = onSearchMenuItemFocused,
                                onVoiceFocusChanged = { focused ->
                                    isSearchVoiceFocusedInMenu = focused
                                },
                                onSearchBoxFocused = onSearchMenuItemFocused,
                                onSearchBoxFocusChanged = { focused ->
                                    isSearchBoxFocusedInMenu = focused
                                },
                                onVoiceClick = launchMenuVoiceSearch,
                                onStartEditing = startSearchEditing,
                                onStopEditing = stopSearchEditing,
                                onQueryChange = { newQuery ->
                                    searchQuery = newQuery
                                    if (!isSearchSelected) {
                                        selectFocusedPane(SettingsPaneSelection.Search)
                                    }
                                },
                                onTextFieldFocusChanged = imeTeardownKeyBypass::onTextFieldFocusChanged
                            )
                        }
                        itemsIndexed(
                            items = visibleSections,
                            key = { _, section -> section.category }
                        ) { index, section ->
                            Column {
                                if (index == 0 || visibleCategories.startsNewGroup(index)) {
                                    SettingsRailDivider()
                                }
                                SettingsRailButton(
                                    onFocused = {
                                        val restoringTo = railRestoringTarget
                                        if (restoringTo == SettingsPaneSelection.Category(section.category)) {
                                            railRestoringTarget = null
                                            railFocusOnSearch = false
                                            railFocusCategoryName = section.category.name
                                        } else if (restoringTo == null) {
                                            railFocusOnSearch = false
                                            railFocusCategoryName = section.category.name
                                        }
                                        if (section.destination == SettingsSectionDestination.Inline) {
                                            focusedRailPane = SettingsPaneSelection.Category(section.category)
                                        }
                                    },
                                    title = section.title,
                                    icon = section.icon,
                                    rawIconRes = section.rawIconRes,
                                    isSelected = !isSearchSelected && selectedCategory == section.category,
                                    focusRequester = railFocusRequesters[section.category],
                                    onClick = { onSectionClick(section) },
                                    suppressSelectedVisual = railHadFocus
                                        && focusedRailPane != null
                                        && focusedRailPane != SettingsPaneSelection.Category(section.category)
                                )
                            }
                        }
                    }
                    SettingsVerticalScrollIndicators(state = railListState)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onKeyEvent { event ->
                            val toRailKey = if (isRtl) Key.DirectionRight else Key.DirectionLeft
                            if (event.type == KeyEventType.KeyDown && event.key == toRailKey) {
                                val movedLeft = focusManager.moveFocus(if (isRtl) FocusDirection.Right else FocusDirection.Left)
                                if (!movedLeft) {
                                    if (!isSearchSelected && returnToSearchEntryKey != null) {
                                        returnToSearch()
                                    } else {
                                        allowDetailAutofocus = false
                                        if (isSearchSelected) focusRailSearch() else focusRailCategory(railFocusCategory)
                                    }
                                }
                                true
                            } else {
                                false
                            }
                        }
                        .onFocusChanged { state ->
                            detailHasFocus = state.hasFocus
                            if (state.hasFocus && !allowDetailAutofocus) {
                                if (railFocusOnSearch) focusRailSearch() else focusRailCategory(railFocusCategory)
                            }
                        }
                ) {
                    SettingsMainPane(
                        pane = currentPaneSelection,
                        searchQuery = searchQuery,
                        isVoiceListening = voiceSearch.isListening,
                        onClearSearchQuery = clearSearchQueryAndFocusInput,
                        onOpenSearchResult = openSearchResult,
                        isPrimaryProfile = isPrimaryProfileActive,
                        isEssentialMode = isEssentialMode,
                        isDebugBuild = BuildConfig.IS_DEBUG_BUILD,
                        isWatchPartyAvailable = isWatchPartyAvailable,
                        isAddonManagementReadOnly = isAddonManagementReadOnly,
                        focusFirstSearchResultRequestId = pendingSearchFirstResultFocusRequestId,
                        onFocusFirstSearchResultConsumed = { pendingSearchFirstResultFocusRequestId = 0L },
                        restoreSearchResultKey = pendingSearchResultFocusKey,
                        restoreSearchResultRequestId = pendingSearchResultFocusRequestId,
                        onRestoreSearchResultFocusConsumed = { pendingSearchResultFocusKey = null },
                        onReturnToSearchInput = returnFocusToSearchInput,
                        onHasSearchPaneTargetsChanged = { hasSearchPaneTargets = it },
                        allowDetailAutofocus = allowDetailAutofocus,
                        contentFocusRequesters = contentFocusRequesters,
                        experienceModeViewModel = experienceModeViewModel,
                        integrationSection = integrationSection,
                        onSelectIntegrationSection = { section ->
                            if (section != IntegrationSettingsSection.Hub) {
                                integrationHubReturnSection = section
                            }
                            integrationSection = section
                        },
                        integrationHubReturnSection = integrationHubReturnSection,
                        integrationHubFocusRequester = integrationHubFocusRequester,
                        integrationDebridFocusRequester = integrationDebridFocusRequester,
                        integrationUsenetFocusRequester = integrationUsenetFocusRequester,
                        integrationTmdbFocusRequester = integrationTmdbFocusRequester,
                        integrationMdbListFocusRequester = integrationMdbListFocusRequester,
                        integrationAnimeSkipFocusRequester = integrationAnimeSkipFocusRequester,
                        onInterceptBackToSearch = if (returnToSearchEntryKey != null) returnToSearch else null,
                        onNavigateToManageProfiles = onNavigateToManageProfiles,
                        onNavigateToAddons = onNavigateToAddons,
                        onNavigateToPlugins = onNavigateToPlugins,
                        onNavigateToCatalogOrder = onNavigateToCatalogOrder,
                        onNavigateToCollections = onNavigateToCollections,
                        onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
                        onNavigateToSupportersContributors = onNavigateToSupportersContributors,
                        onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
                        onNavigateToWatchParty = onNavigateToWatchParty
                    )
                }
            }
            }
        }
    }
    }
}

@Composable
private fun SettingsMainPane(
    pane: SettingsPaneSelection,
    searchQuery: String,
    isVoiceListening: Boolean,
    onClearSearchQuery: () -> Unit,
    onOpenSearchResult: (SettingsSearchEntry) -> Unit,
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isWatchPartyAvailable: Boolean,
    isAddonManagementReadOnly: Boolean,
    focusFirstSearchResultRequestId: Long,
    onFocusFirstSearchResultConsumed: () -> Unit,
    restoreSearchResultKey: String?,
    restoreSearchResultRequestId: Long,
    onRestoreSearchResultFocusConsumed: () -> Unit,
    onReturnToSearchInput: () -> Unit,
    onHasSearchPaneTargetsChanged: (Boolean) -> Unit,
    allowDetailAutofocus: Boolean,
    contentFocusRequesters: Map<SettingsCategory, FocusRequester>,
    experienceModeViewModel: ExperienceModeSettingsViewModel,
    integrationSection: IntegrationSettingsSection,
    onSelectIntegrationSection: (IntegrationSettingsSection) -> Unit,
    integrationHubReturnSection: IntegrationSettingsSection,
    integrationHubFocusRequester: FocusRequester,
    integrationDebridFocusRequester: FocusRequester,
    integrationUsenetFocusRequester: FocusRequester,
    integrationTmdbFocusRequester: FocusRequester,
    integrationMdbListFocusRequester: FocusRequester,
    integrationAnimeSkipFocusRequester: FocusRequester,
    onInterceptBackToSearch: (() -> Unit)?,
    onNavigateToManageProfiles: () -> Unit,
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToCatalogOrder: () -> Unit,
    onNavigateToCollections: () -> Unit,
    onNavigateToAuthQrSignIn: () -> Unit,
    onNavigateToSupportersContributors: () -> Unit,
    onNavigateToLicensesAttributions: () -> Unit,
    onNavigateToWatchParty: () -> Unit
) {
    when (pane) {
        SettingsPaneSelection.Search -> SettingsSearchContent(
            query = searchQuery,
            isVoiceListening = isVoiceListening,
            onClearQuery = onClearSearchQuery,
            onOpenResult = onOpenSearchResult,
            isPrimaryProfile = isPrimaryProfile,
            isEssentialMode = isEssentialMode,
            isDebugBuild = isDebugBuild,
            isWatchPartyAvailable = isWatchPartyAvailable,
            isAddonManagementReadOnly = isAddonManagementReadOnly,
            focusFirstResultRequestId = focusFirstSearchResultRequestId,
            onFocusFirstResultConsumed = onFocusFirstSearchResultConsumed,
            restoreResultKey = restoreSearchResultKey,
            restoreResultRequestId = restoreSearchResultRequestId,
            onRestoreResultFocusConsumed = onRestoreSearchResultFocusConsumed,
            onReturnToSearchInput = onReturnToSearchInput,
            onHasFocusableContentChanged = onHasSearchPaneTargetsChanged
        )
        is SettingsPaneSelection.Category -> SettingsDetailPane(
            selectedCategory = pane.category,
            isEssentialMode = isEssentialMode,
            isAddonManagementReadOnly = isAddonManagementReadOnly,
            allowDetailAutofocus = allowDetailAutofocus,
            contentFocusRequesters = contentFocusRequesters,
            experienceModeViewModel = experienceModeViewModel,
            integrationSection = integrationSection,
            onSelectIntegrationSection = onSelectIntegrationSection,
            integrationHubReturnSection = integrationHubReturnSection,
            integrationHubFocusRequester = integrationHubFocusRequester,
            integrationDebridFocusRequester = integrationDebridFocusRequester,
            integrationUsenetFocusRequester = integrationUsenetFocusRequester,
            integrationTmdbFocusRequester = integrationTmdbFocusRequester,
            integrationMdbListFocusRequester = integrationMdbListFocusRequester,
            integrationAnimeSkipFocusRequester = integrationAnimeSkipFocusRequester,
            onInterceptBackToSearch = onInterceptBackToSearch,
            onNavigateToManageProfiles = onNavigateToManageProfiles,
            onNavigateToAddons = onNavigateToAddons,
            onNavigateToPlugins = onNavigateToPlugins,
            onNavigateToCatalogOrder = onNavigateToCatalogOrder,
            onNavigateToCollections = onNavigateToCollections,
            onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
            onNavigateToSupportersContributors = onNavigateToSupportersContributors,
            onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
            onNavigateToWatchParty = onNavigateToWatchParty
        )
    }
}

@Composable
private fun SettingsDetailPane(
    selectedCategory: SettingsCategory,
    isEssentialMode: Boolean,
    isAddonManagementReadOnly: Boolean,
    allowDetailAutofocus: Boolean,
    contentFocusRequesters: Map<SettingsCategory, FocusRequester>,
    experienceModeViewModel: ExperienceModeSettingsViewModel,
    integrationSection: IntegrationSettingsSection,
    onSelectIntegrationSection: (IntegrationSettingsSection) -> Unit,
    integrationHubReturnSection: IntegrationSettingsSection,
    integrationHubFocusRequester: FocusRequester,
    integrationDebridFocusRequester: FocusRequester,
    integrationUsenetFocusRequester: FocusRequester,
    integrationTmdbFocusRequester: FocusRequester,
    integrationMdbListFocusRequester: FocusRequester,
    integrationAnimeSkipFocusRequester: FocusRequester,
    onInterceptBackToSearch: (() -> Unit)?,
    onNavigateToManageProfiles: () -> Unit,
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToCatalogOrder: () -> Unit,
    onNavigateToCollections: () -> Unit,
    onNavigateToAuthQrSignIn: () -> Unit,
    onNavigateToSupportersContributors: () -> Unit,
    onNavigateToLicensesAttributions: () -> Unit,
    onNavigateToWatchParty: () -> Unit
) {
    when (selectedCategory) {
        SettingsCategory.EXPERIENCE -> EssentialAdvancedSettingsContent(
            experienceModeViewModel = experienceModeViewModel,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.EXPERIENCE]
            } else {
                null
            }
        )
        SettingsCategory.PROFILES -> ProfileSettingsContent(
            onManageProfiles = onNavigateToManageProfiles,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.PROFILES]
            } else {
                null
            }
        )
        SettingsCategory.WATCH_PARTY -> PartySettingsContent(
            onOpen = onNavigateToWatchParty,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.WATCH_PARTY]
            } else {
                null
            }
        )
        SettingsCategory.APPEARANCE -> ThemeSettingsContent(
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.APPEARANCE]
            } else {
                null
            }
        )
        SettingsCategory.LAYOUT -> LayoutSettingsContent(
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.LAYOUT]
            } else {
                null
            },
            essentialMode = isEssentialMode
        )
        SettingsCategory.PLAYBACK -> if (isEssentialMode) {
            EssentialPlaybackSettingsContent(
                initialFocusRequester = if (allowDetailAutofocus) {
                    contentFocusRequesters[SettingsCategory.PLAYBACK]
                } else {
                    null
                }
            )
        } else {
            PlaybackSettingsContent(
                initialFocusRequester = if (allowDetailAutofocus) {
                    contentFocusRequesters[SettingsCategory.PLAYBACK]
                } else {
                    null
                }
            )
        }
        SettingsCategory.ADVANCED -> if (isEssentialMode) {
            EssentialAdvancedSettingsContent(
                experienceModeViewModel = experienceModeViewModel,
                initialFocusRequester = if (allowDetailAutofocus) {
                    contentFocusRequesters[SettingsCategory.ADVANCED]
                } else {
                    null
                }
            )
        } else {
            AdvancedSettingsContent(
                initialFocusRequester = if (allowDetailAutofocus) {
                    contentFocusRequesters[SettingsCategory.ADVANCED]
                } else {
                    null
                },
                experienceModeViewModel = experienceModeViewModel
            )
        }
        SettingsCategory.INTEGRATION -> IntegrationSettingsContent(
            selectedSection = integrationSection,
            onSelectSection = onSelectIntegrationSection,
            hubReturnSection = integrationHubReturnSection,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.INTEGRATION]
            } else {
                null
            },
            hubFocusRequester = integrationHubFocusRequester,
            debridFocusRequester = integrationDebridFocusRequester,
            usenetFocusRequester = integrationUsenetFocusRequester,
            tmdbFocusRequester = integrationTmdbFocusRequester,
            mdbListFocusRequester = integrationMdbListFocusRequester,
            animeSkipFocusRequester = integrationAnimeSkipFocusRequester,
            autoFocusEnabled = allowDetailAutofocus,
            onInterceptBackToSearch = onInterceptBackToSearch
        )
        SettingsCategory.ABOUT -> AboutSettingsContent(
            onNavigateToSupportersContributors = onNavigateToSupportersContributors,
            onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.ABOUT]
            } else {
                null
            }
        )
        SettingsCategory.CONTENT_DISCOVERY -> ContentDiscoverySettingsContent(
            onNavigateToAddons = onNavigateToAddons,
            onNavigateToPlugins = onNavigateToPlugins,
            onNavigateToCatalogOrder = onNavigateToCatalogOrder,
            onNavigateToCollections = onNavigateToCollections,
            showPlugins = AppFeaturePolicy.pluginsEnabled && !isEssentialMode,
            showCatalogOrder = !isAddonManagementReadOnly && !isEssentialMode,
            showCollections = !isEssentialMode,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.CONTENT_DISCOVERY]
            } else {
                null
            },
            onInterceptBackToSearch = onInterceptBackToSearch
        )
        SettingsCategory.ACCOUNT -> AccountSettingsInline(
            onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.ACCOUNT]
            } else {
                null
            }
        )
        SettingsCategory.TRACKING -> TrackingSettingsContent(
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.TRACKING]
            } else {
                null
            }
        )
        SettingsCategory.DEBUG -> DebugSettingsContent()
    }
}

@Composable
private fun EssentialAdvancedSettingsContent(
    experienceModeViewModel: ExperienceModeSettingsViewModel,
    initialFocusRequester: FocusRequester?
) {
    var showConfirmation by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.settings_advanced),
            subtitle = stringResource(R.string.experience_mode_switch_to_advanced_header_subtitle)
        )
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                title = stringResource(R.string.experience_mode_switch_to_advanced),
                subtitle = stringResource(R.string.experience_mode_switch_to_advanced_subtitle),
                value = stringResource(R.string.experience_mode_essential),
                onClick = { showConfirmation = true },
                searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.ADVANCED_SWITCH_TO_ADVANCED),
                modifier = Modifier
                    .then(
                        if (initialFocusRequester != null) {
                            Modifier.focusRequester(initialFocusRequester)
                        } else {
                            Modifier
                        }
                    )
            )
        }
    }

    if (showConfirmation) {
        ExperienceModeConfirmationDialog(
            targetMode = ExperienceMode.ADVANCED,
            onConfirm = { experienceModeViewModel.setMode(ExperienceMode.ADVANCED) },
            onDismiss = { showConfirmation = false }
        )
    }
}

@Composable
private fun AccountSettingsInline(
    onNavigateToAuthQrSignIn: () -> Unit,
    initialFocusRequester: FocusRequester?
) {
    val accountViewModel: com.nuvio.tv.ui.screens.account.AccountViewModel = hiltViewModel()
    val accountUiState by accountViewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.settings_account),
            subtitle = stringResource(R.string.settings_account_section_subtitle)
        )
        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            com.nuvio.tv.ui.screens.account.AccountSettingsContent(
                uiState = accountUiState,
                viewModel = accountViewModel,
                onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
                initialFocusRequester = initialFocusRequester
            )
        }
    }
}

@Composable
private fun IntegrationSettingsContent(
    selectedSection: IntegrationSettingsSection,
    onSelectSection: (IntegrationSettingsSection) -> Unit,
    hubReturnSection: IntegrationSettingsSection,
    initialFocusRequester: FocusRequester?,
    hubFocusRequester: FocusRequester,
    debridFocusRequester: FocusRequester,
    usenetFocusRequester: FocusRequester,
    tmdbFocusRequester: FocusRequester,
    mdbListFocusRequester: FocusRequester,
    animeSkipFocusRequester: FocusRequester,
    autoFocusEnabled: Boolean,
    onInterceptBackToSearch: (() -> Unit)? = null
) {
    BackHandler(enabled = selectedSection != IntegrationSettingsSection.Hub) {
        if (onInterceptBackToSearch != null) {
            onInterceptBackToSearch()
        } else {
            onSelectSection(IntegrationSettingsSection.Hub)
        }
    }
    val deepLinkController = LocalSettingsDeepLinkController.current
    val hubEntryFocusRequester = when (hubReturnSection) {
        IntegrationSettingsSection.Hub ->
            initialFocusRequester ?: hubFocusRequester
        IntegrationSettingsSection.Debrid -> debridFocusRequester
        IntegrationSettingsSection.Usenet -> usenetFocusRequester
        IntegrationSettingsSection.Tmdb -> tmdbFocusRequester
        IntegrationSettingsSection.MdbList -> mdbListFocusRequester
        IntegrationSettingsSection.AnimeSkip -> animeSkipFocusRequester
    }
    val hubEntryTargetSection = hubReturnSection.takeIf {
        it != IntegrationSettingsSection.Hub
    } ?: IntegrationSettingsSection.Debrid

    LaunchedEffect(selectedSection, autoFocusEnabled) {
        if (!autoFocusEnabled) return@LaunchedEffect
        if (deepLinkController?.pendingRequest != null) return@LaunchedEffect
        val requester = when (selectedSection) {
            IntegrationSettingsSection.Hub -> hubEntryFocusRequester
            IntegrationSettingsSection.Debrid -> debridFocusRequester
            IntegrationSettingsSection.Usenet -> usenetFocusRequester
            IntegrationSettingsSection.Tmdb -> tmdbFocusRequester
            IntegrationSettingsSection.MdbList -> mdbListFocusRequester
            IntegrationSettingsSection.AnimeSkip -> animeSkipFocusRequester
        }
        runCatching { requester.requestFocus() }
    }

    when (selectedSection) {
        IntegrationSettingsSection.Hub -> {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingsDetailHeader(
                    title = stringResource(R.string.settings_integrations_section),
                    subtitle = stringResource(R.string.settings_integrations_section_subtitle)
                )

                SettingsGroupCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val integrationHubState = rememberLazyListState()
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = integrationHubState,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            item(key = "integration_hub_debrid") {
                                SettingsActionRow(
                                    title = stringResource(R.string.debrid_title),
                                    subtitle = stringResource(R.string.settings_debrid_subtitle),
                                    leadingIcon = Icons.Default.CloudDownload,
                                    onClick = { onSelectSection(IntegrationSettingsSection.Debrid) },
                                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.INTEGRATION_HUB_DEBRID),
                                    modifier = if (hubEntryTargetSection == IntegrationSettingsSection.Debrid) {
                                        Modifier.focusRequester(hubEntryFocusRequester)
                                    } else {
                                        Modifier
                                    }
                                )
                            }
                            item(key = "integration_hub_usenet") {
                                SettingsActionRow(
                                    title = stringResource(R.string.usenet_title),
                                    subtitle = stringResource(R.string.settings_usenet_subtitle),
                                    leadingIcon = Icons.Default.Dns,
                                    onClick = { onSelectSection(IntegrationSettingsSection.Usenet) },
                                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.INTEGRATION_HUB_USENET),
                                    modifier = if (hubEntryTargetSection == IntegrationSettingsSection.Usenet) {
                                        Modifier.focusRequester(hubEntryFocusRequester)
                                    } else {
                                        Modifier
                                    }
                                )
                            }
                            item(key = "integration_hub_tmdb") {
                                SettingsActionRow(
                                    title = "TMDB",
                                    subtitle = stringResource(R.string.settings_tmdb_subtitle),
                                    leadingRawIconRes = R.raw.mdblist_tmdb,
                                    onClick = { onSelectSection(IntegrationSettingsSection.Tmdb) },
                                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.INTEGRATION_HUB_TMDB),
                                    modifier = if (hubEntryTargetSection == IntegrationSettingsSection.Tmdb) {
                                        Modifier.focusRequester(hubEntryFocusRequester)
                                    } else {
                                        Modifier
                                    }
                                )
                            }
                            item(key = "integration_hub_mdblist") {
                                SettingsActionRow(
                                    title = stringResource(R.string.mdblist_title),
                                    subtitle = stringResource(R.string.settings_mdblist_subtitle),
                                    leadingRawIconRes = R.raw.mdblist_logo,
                                    onClick = { onSelectSection(IntegrationSettingsSection.MdbList) },
                                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.INTEGRATION_HUB_MDBLIST),
                                    modifier = if (hubEntryTargetSection == IntegrationSettingsSection.MdbList) {
                                        Modifier.focusRequester(hubEntryFocusRequester)
                                    } else {
                                        Modifier
                                    }
                                )
                            }
                            item(key = "integration_hub_animeskip") {
                                SettingsActionRow(
                                    title = "Anime-Skip",
                                    subtitle = stringResource(R.string.settings_animeskip_subtitle),
                                    leadingIcon = Icons.Default.FastForward,
                                    onClick = { onSelectSection(IntegrationSettingsSection.AnimeSkip) },
                                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.INTEGRATION_HUB_ANIMESKIP),
                                    modifier = if (hubEntryTargetSection == IntegrationSettingsSection.AnimeSkip) {
                                        Modifier.focusRequester(hubEntryFocusRequester)
                                    } else {
                                        Modifier
                                    }
                                )
                            }
                        }
                        SettingsVerticalScrollIndicators(state = integrationHubState)
                    }
                }
            }
        }

        IntegrationSettingsSection.Debrid -> {
            DebridSettingsContent(
                initialFocusRequester = debridFocusRequester
            )
        }

        IntegrationSettingsSection.Usenet -> {
            UsenetSettingsContent(initialFocusRequester = usenetFocusRequester)
        }

        IntegrationSettingsSection.Tmdb -> {
            TmdbSettingsContent(
                initialFocusRequester = tmdbFocusRequester
            )
        }

        IntegrationSettingsSection.MdbList -> {
            MDBListSettingsContent(
                initialFocusRequester = mdbListFocusRequester
            )
        }

        IntegrationSettingsSection.AnimeSkip -> {
            AnimeSkipSettingsContent(
                initialFocusRequester = animeSkipFocusRequester
            )
        }
    }
}

/**
 * Whether the item at [index] is on screen at all. Used to decide whether the rail has to be
 * scrolled before an item can be reached, not whether the item can take focus: being listed here
 * does not promise an attached requester, which is what the retry after the scroll is for.
 */
private fun LazyListState.isItemVisible(index: Int): Boolean =
    layoutInfo.visibleItemsInfo.any { it.index == index }

/** Whether [this] is one of the directional keys, so a press of it means the user is moving. */
private fun Key.isDirection(): Boolean =
    this == Key.DirectionUp ||
        this == Key.DirectionDown ||
        this == Key.DirectionLeft ||
        this == Key.DirectionRight
