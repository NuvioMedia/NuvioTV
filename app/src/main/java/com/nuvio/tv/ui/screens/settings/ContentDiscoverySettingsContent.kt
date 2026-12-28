@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Reorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R

@Composable
internal fun ContentDiscoverySettingsContent(
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToCatalogOrder: () -> Unit,
    onNavigateToCollections: () -> Unit,
    showPlugins: Boolean,
    showCatalogOrder: Boolean,
    showCollections: Boolean,
    initialFocusRequester: FocusRequester?,
    onInterceptBackToSearch: (() -> Unit)? = null
) {
    var serverPage by rememberSaveable { mutableStateOf<String?>(null) }
    var returnFocusRow by rememberSaveable { mutableStateOf(ADDONS_ROW) }
    val hubServersRequester = remember { FocusRequester() }
    val serversRequester = remember { FocusRequester() }
    val serverRequester = remember { FocusRequester() }
    var returningToHub by remember { mutableStateOf(false) }
    val deepLinkController = LocalSettingsDeepLinkController.current
    val deepLinkRequest = deepLinkController?.pendingRequest

    LaunchedEffect(deepLinkRequest?.requestId) {
        if (deepLinkRequest?.openMediaServers == true) {
            serverPage = SERVERS_PAGE
        }
    }

    BackHandler(enabled = serverPage != null) {
        if (serverPage == SERVERS_PAGE && onInterceptBackToSearch != null) {
            onInterceptBackToSearch()
        } else {
            serverPage = if (serverPage == SERVERS_PAGE) null else SERVERS_PAGE
            if (serverPage == null) returningToHub = true
        }
    }

    LaunchedEffect(serverPage, deepLinkRequest?.requestId) {
        val requester = when (serverPage) {
            null -> hubServersRequester.takeIf { returningToHub }
            SERVERS_PAGE -> serversRequester
            else -> serverRequester
        } ?: return@LaunchedEffect
        returningToHub = false
        runCatching { requester.requestFocus() }
        if (serverPage == SERVERS_PAGE && deepLinkRequest?.openMediaServers == true) {
            deepLinkController.clearPending(deepLinkRequest.requestId)
        }
    }

    when (val page = serverPage) {
        null -> ContentDiscoveryHub(
            onNavigateToAddons = {
                returnFocusRow = ADDONS_ROW
                onNavigateToAddons()
            },
            onNavigateToPlugins = {
                returnFocusRow = PLUGINS_ROW
                onNavigateToPlugins()
            },
            onNavigateToCatalogOrder = {
                returnFocusRow = CATALOG_ORDER_ROW
                onNavigateToCatalogOrder()
            },
            onNavigateToCollections = {
                returnFocusRow = COLLECTIONS_ROW
                onNavigateToCollections()
            },
            onNavigateToServers = { serverPage = SERVERS_PAGE },
            showPlugins = showPlugins,
            showCatalogOrder = showCatalogOrder,
            showCollections = showCollections,
            initialFocusRequester = initialFocusRequester,
            returnFocusRow = when (returnFocusRow) {
                PLUGINS_ROW -> returnFocusRow.takeIf { showPlugins }
                CATALOG_ORDER_ROW -> returnFocusRow.takeIf { showCatalogOrder }
                COLLECTIONS_ROW -> returnFocusRow.takeIf { showCollections }
                else -> null
            } ?: ADDONS_ROW,
            serversFocusRequester = hubServersRequester
        )
        SERVERS_PAGE -> MediaServersSettingsContent(
            initialFocusRequester = serversRequester,
            onOpenServer = { serverPage = it }
        )
        else -> MediaServerSettingsContent(
            connectionId = page,
            initialFocusRequester = serverRequester,
            onOpenServer = { serverPage = it },
            onBack = { serverPage = SERVERS_PAGE }
        )
    }
}

@Composable
private fun ContentDiscoveryHub(
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToCatalogOrder: () -> Unit,
    onNavigateToCollections: () -> Unit,
    onNavigateToServers: () -> Unit,
    showPlugins: Boolean,
    showCatalogOrder: Boolean,
    showCollections: Boolean,
    initialFocusRequester: FocusRequester?,
    returnFocusRow: String,
    serversFocusRequester: FocusRequester
) {
    fun rowModifier(row: String): Modifier =
        if (initialFocusRequester != null && returnFocusRow == row) {
            Modifier.focusRequester(initialFocusRequester)
        } else {
            Modifier
        }

    val hubScrollState = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(hubScrollState),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsDetailHeader(
                title = stringResource(R.string.settings_content_discovery),
                subtitle = stringResource(R.string.settings_content_discovery_subtitle)
            )
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.settings_content_discovery_section_sources)
            ) {
                SettingsActionRow(
                    title = stringResource(R.string.addon_title),
                    subtitle = stringResource(R.string.settings_content_discovery_addons_list_subtitle),
                    onClick = onNavigateToAddons,
                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.DISCOVERY_ADDONS),
                    leadingIcon = Icons.Default.Extension,
                    modifier = rowModifier(ADDONS_ROW)
                )
                SettingsActionRow(
                    title = stringResource(R.string.settings_media_servers),
                    subtitle = stringResource(R.string.settings_media_servers_subtitle),
                    onClick = onNavigateToServers,
                    searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.DISCOVERY_MEDIA_SERVERS),
                    leadingIcon = Icons.Default.Dns,
                    modifier = Modifier.focusRequester(serversFocusRequester)
                )
                if (showPlugins) {
                    SettingsActionRow(
                        title = stringResource(R.string.plugin_title),
                        subtitle = stringResource(R.string.settings_content_discovery_plugins_subtitle),
                        onClick = onNavigateToPlugins,
                        searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.DISCOVERY_PLUGINS),
                        leadingIcon = Icons.Default.Power,
                        modifier = rowModifier(PLUGINS_ROW)
                    )
                }
            }
            if (showCatalogOrder || showCollections) {
                SettingsGroupCard(
                    modifier = Modifier.fillMaxWidth(),
                    title = stringResource(R.string.settings_content_discovery_section_home)
                ) {
                    if (showCatalogOrder) {
                        SettingsActionRow(
                            title = stringResource(R.string.addon_reorder_title),
                            subtitle = stringResource(R.string.addon_reorder_subtitle),
                            onClick = onNavigateToCatalogOrder,
                            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.DISCOVERY_CATALOG_ORDER),
                            leadingIcon = Icons.Default.Reorder,
                            modifier = rowModifier(CATALOG_ORDER_ROW)
                        )
                    }
                    if (showCollections) {
                        SettingsActionRow(
                            title = stringResource(R.string.collections_card_title),
                            subtitle = stringResource(R.string.collections_card_subtitle),
                            onClick = onNavigateToCollections,
                            searchBinding = SettingsSearchBinding.Key(SettingsSearchKeys.DISCOVERY_COLLECTIONS),
                            leadingIcon = Icons.Default.FolderOpen,
                            modifier = rowModifier(COLLECTIONS_ROW)
                        )
                    }
                }
            }
        }
        SettingsVerticalScrollIndicators(state = hubScrollState)
    }
}

private const val SERVERS_PAGE = "servers"
private const val ADDONS_ROW = "addons"
private const val PLUGINS_ROW = "plugins"
private const val CATALOG_ORDER_ROW = "catalog_order"
private const val COLLECTIONS_ROW = "collections"
