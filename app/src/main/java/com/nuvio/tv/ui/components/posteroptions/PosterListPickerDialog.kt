package com.nuvio.tv.ui.components.posteroptions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Divider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.pointer.Button
import com.nuvio.tv.ui.pointer.pointerVerticalDragScroll
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.localizedTitle
import com.nuvio.tv.domain.model.trackingSourceTitle
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterListPickerDialog(
    title: String,
    tabs: List<LibraryListTab>,
    membership: Map<String, Boolean>,
    isPending: Boolean,
    error: String?,
    onToggle: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    preferredSourceId: String? = null
) {
    val sources = remember(tabs) { tabs.groupBy(LibraryListTab::trackingProviderId).toList() }
    val initialSourceId = remember(sources) {
        sources.firstOrNull { (sourceId, _) -> sourceId == preferredSourceId }?.first ?: sources.firstOrNull()?.first
    }
    var selectedSourceId by remember(sources) { mutableStateOf(initialSourceId) }
    var returnToList by remember(sources) { mutableStateOf(false) }
    val isSplit = sources.size > 1
    val sourceRequesters = remember(sources) { sources.associate { (sourceId, _) -> sourceId to FocusRequester() } }
    val firstItemRequester = remember { FocusRequester() }
    val listFocusRequester = remember { FocusRequester() }
    val saveRequester = remember { FocusRequester() }
    val initialFocusRequester = if (isSplit) sourceRequesters.getValue(initialSourceId) else firstItemRequester

    LaunchedEffect(initialFocusRequester) {
        repeat(INITIAL_FOCUS_ATTEMPTS) {
            if (initialFocusRequester.requestFocus(FocusDirection.Enter)) return@LaunchedEffect
            withFrameNanos { }
        }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.detail_lists_subtitle),
        width = if (isSplit) 820.dp else 500.dp,
        usePlatformDefaultWidth = !isSplit,
        contentPadding = if (isSplit) NuvioTheme.spacing.xxl else NuvioTheme.spacing.xl
    ) {
        if (!error.isNullOrBlank()) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFFB6B6)
            )
        }

        if (isSplit) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .weight(1f, fill = false),
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
            ) {
                Column(
                    modifier = Modifier
                        .width(240.dp)
                        .padding(vertical = NuvioTheme.spacing.xs)
                        .focusRestorer(sourceRequesters[selectedSourceId] ?: FocusRequester.Default),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    sources.forEach { (sourceId, sourceTabs) ->
                        SourceButton(
                            sourceId = sourceId,
                            tabs = sourceTabs,
                            membership = membership,
                            isSelected = sourceId == selectedSourceId,
                            onFocused = {
                                selectedSourceId = sourceId
                                returnToList = false
                            },
                            onClick = { listFocusRequester.requestFocus() },
                            modifier = Modifier.focusRequester(sourceRequesters.getValue(sourceId))
                        )
                    }
                }
                ListOptions(
                    tabs = sources.firstOrNull { (sourceId, _) -> sourceId == selectedSourceId }?.second.orEmpty(),
                    membership = membership,
                    isPending = isPending,
                    onToggle = onToggle,
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { state -> if (state.hasFocus) returnToList = true }
                        .focusRequester(listFocusRequester)
                        .focusRestorer(firstItemRequester),
                    firstItemModifier = Modifier.focusRequester(firstItemRequester),
                    startRequester = sourceRequesters[selectedSourceId] ?: FocusRequester.Default,
                    endRequester = saveRequester
                )
            }
        } else {
            ListOptions(
                tabs = tabs,
                membership = membership,
                isPending = isPending,
                onToggle = onToggle,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .weight(1f, fill = false),
                firstItemModifier = Modifier.focusRequester(firstItemRequester),
                endRequester = saveRequester
            )
        }

        Divider(color = NuvioTheme.colors.Border, thickness = NuvioTheme.spacing.hairline)

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Button(
                onClick = onSave,
                enabled = !isPending,
                modifier = Modifier
                    .focusRequester(saveRequester)
                    .focusProperties {
                        if (isSplit) {
                            up = if (returnToList) {
                                listFocusRequester
                            } else {
                                sourceRequesters[selectedSourceId] ?: FocusRequester.Default
                            }
                        }
                    },
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(if (isPending) stringResource(R.string.action_saving) else stringResource(R.string.action_save))
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SourceButton(
    sourceId: String?,
    tabs: List<LibraryListTab>,
    membership: Map<String, Boolean>,
    isSelected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val summary = tabs.filter { tab -> membership[tab.key] == true }
        .map { tab -> tab.localizedTitle() }
        .joinToString(", ")
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { state -> if (state.isFocused) onFocused() }
            .semantics {
                role = Role.Tab
                selected = isSelected
            },
        colors = ButtonDefaults.colors(
            containerColor = if (isSelected) NuvioTheme.colors.FocusBackground else NuvioTheme.colors.BackgroundCard,
            contentColor = NuvioTheme.colors.TextPrimary
        )
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = trackingSourceTitle(sourceId),
                fontWeight = if (isSelected) FontWeight.SemiBold else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (summary.isNotEmpty()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ListOptions(
    tabs: List<LibraryListTab>,
    membership: Map<String, Boolean>,
    isPending: Boolean,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    firstItemModifier: Modifier = Modifier,
    startRequester: FocusRequester = FocusRequester.Default,
    endRequester: FocusRequester = FocusRequester.Default
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier.pointerVerticalDragScroll(listState),
        contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(tabs, key = { it.key }) { tab ->
            val isChecked = membership[tab.key] == true
            Button(
                onClick = { onToggle(tab.key) },
                enabled = !isPending,
                modifier = (if (tab.key == tabs.firstOrNull()?.key) firstItemModifier else Modifier)
                    .fillMaxWidth()
                    .focusProperties {
                        start = startRequester
                        end = endRequester
                        if (tab.key == tabs.lastOrNull()?.key) down = endRequester
                    }
                    .semantics {
                        role = Role.Checkbox
                        toggleableState = if (isChecked) ToggleableState.On else ToggleableState.Off
                    },
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(
                    text = tab.localizedTitle(),
                    modifier = Modifier.weight(1f),
                    fontWeight = if (isChecked) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isChecked) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .size(20.dp)
                    )
                }
            }
        }
    }
}

private const val INITIAL_FOCUS_ATTEMPTS = 10
