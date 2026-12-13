package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.data.simkl.SimklAuthState
import com.nuvio.tv.data.simkl.SimklConnectionMode

internal fun shouldRefreshMissingSimklIdentity(
    state: SimklAuthState,
    isRefreshBlocked: Boolean
): Boolean = state.isAuthenticated && state.username.isNullOrBlank() && !isRefreshBlocked

internal fun shouldPollSimklPin(state: SimklAuthState): Boolean =
    state.pinSession != null

internal fun shouldCancelSimklPolling(mode: SimklConnectionMode): Boolean =
    mode == SimklConnectionMode.DISCONNECTED

internal fun shouldOfferSimklV2Reconnect(
    state: SimklAuthState,
    hasV2Credentials: Boolean
): Boolean = state.isLegacyAuth && hasV2Credentials

internal fun shouldClearSimklCacheOnReconnect(
    previousAccountId: Long?,
    currentAccountId: Long?
): Boolean = previousAccountId != null && currentAccountId != null && previousAccountId != currentAccountId
