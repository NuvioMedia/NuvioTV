package com.nuvio.tv.domain.model

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.LOCAL_LIBRARY_ALL_KEY
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.TrackingProviderId

@Composable
fun LibraryListTab.localizedMembershipTitle(): String {
    val provider = when (TrackingProviderId.fromStorage(trackingProviderId)) {
        TrackingProviderId.TRAKT -> stringResource(R.string.trakt_name)
        TrackingProviderId.SIMKL -> stringResource(R.string.simkl_name)
        TrackingProviderId.MDBLIST -> stringResource(R.string.mdblist_name)
        null -> if (status != null) stringResource(R.string.library_title) else null
    }
    return provider?.let { "$it · ${localizedTitle()}" } ?: localizedTitle()
}

@Composable
fun LibraryListTab.localizedTitle(): String {
    return when {
        key == LOCAL_LIBRARY_ALL_KEY -> stringResource(R.string.library_type_all)
        status != null -> status.localizedTitle()
        type == LibraryListTab.Type.WATCHLIST -> stringResource(R.string.library_watchlist)
        else -> title
    }
}

@Composable
fun TrackingListStatus.localizedTitle(): String = stringResource(
    when (this) {
        TrackingListStatus.WATCHING -> R.string.library_status_watching
        TrackingListStatus.PLAN_TO_WATCH -> R.string.library_status_plan_to_watch
        TrackingListStatus.ON_HOLD -> R.string.library_status_on_hold
        TrackingListStatus.COMPLETED -> R.string.library_status_completed
        TrackingListStatus.DROPPED -> R.string.library_status_dropped
    }
)
