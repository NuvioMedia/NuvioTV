package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.sync.androidtv.LauncherCatalogChannelSyncService
import com.nuvio.tv.core.sync.androidtv.LauncherCatalogChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** Catalogs of one addon, in the order shown in settings. */
internal data class LauncherCatalogAddonGroup(
    val key: String,
    val title: String,
    val catalogs: List<LauncherCatalogChoice>
)

internal data class LauncherChannelsUiState(
    val groups: List<LauncherCatalogAddonGroup> = emptyList(),
    val selected: Set<String> = emptySet()
)

internal fun launcherCatalogGroups(choices: List<LauncherCatalogChoice>): List<LauncherCatalogAddonGroup> =
    choices.groupBy { it.addonKey }
        .map { (key, catalogs) ->
            LauncherCatalogAddonGroup(
                key = key,
                title = catalogs.first().addon.displayName,
                catalogs = catalogs.sortedBy { "${it.catalog.name} ${it.catalog.apiType}".lowercase(Locale.ROOT) }
            )
        }
        .sortedBy { it.title.lowercase(Locale.ROOT) }

@HiltViewModel
class LauncherChannelSettingsViewModel @Inject constructor(
    private val syncService: LauncherCatalogChannelSyncService
) : ViewModel() {
    internal val uiState: StateFlow<LauncherChannelsUiState> = combine(
        syncService.choices,
        syncService.selectedCatalogKeys
    ) { choices, selected ->
        LauncherChannelsUiState(launcherCatalogGroups(choices), selected)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LauncherChannelsUiState())

    fun setSelected(catalogKey: String, selected: Boolean) {
        viewModelScope.launch { syncService.setSelected(catalogKey, selected) }
    }
}

@Composable
internal fun LayoutLauncherChannelsSection(
    viewModel: LauncherChannelSettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var expandedAddons by rememberSaveable { mutableStateOf(emptyList<String>()) }

    SettingsNote(text = stringResource(R.string.launcher_channels_note))

    if (uiState.groups.isEmpty()) {
        SettingsNote(text = stringResource(R.string.launcher_channels_empty))
        return
    }

    uiState.groups.forEach { group ->
        val expanded = group.key in expandedAddons
        SettingsCollapsibleSection(
            title = group.title,
            description = stringResource(
                R.string.launcher_channels_addon_selected,
                group.catalogs.count { it.key in uiState.selected },
                group.catalogs.size
            ),
            expanded = expanded,
            onToggle = {
                expandedAddons = if (expanded) expandedAddons - group.key else expandedAddons + group.key
            }
        ) {
            group.catalogs.forEach { choice ->
                val checked = choice.key in uiState.selected
                SettingsToggleRow(
                    title = choice.catalog.name,
                    subtitle = stringResource(
                        R.string.launcher_channels_catalog_sub,
                        choice.catalog.apiType.replaceFirstChar { it.titlecase(Locale.ROOT) }
                    ),
                    checked = checked,
                    onToggle = { viewModel.setSelected(choice.key, !checked) }
                )
            }
        }
    }
}
