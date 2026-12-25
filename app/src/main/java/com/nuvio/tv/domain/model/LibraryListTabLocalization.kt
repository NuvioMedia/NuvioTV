package com.nuvio.tv.domain.model

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.LOCAL_LIBRARY_ALL_KEY
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.TrackingProviderId

@Composable
fun trackingSourceTitle(trackingProviderId: String?): String = stringResource(
    when (TrackingProviderId.fromStorage(trackingProviderId)) {
        TrackingProviderId.TRAKT -> R.string.trakt_name
        TrackingProviderId.SIMKL -> R.string.simkl_name
        TrackingProviderId.MDBLIST -> R.string.mdblist_name
        TrackingProviderId.WETRAKR -> R.string.wetrakr_name
        null -> R.string.library_title
    }
)

@Composable
fun LibraryListTab.localizedTitle(): String {
    return when {
        key == LOCAL_LIBRARY_ALL_KEY -> stringResource(R.string.library_type_all)
        status != null -> status.localizedTitle()
        type == LibraryListTab.Type.WATCHLIST -> stringResource(R.string.library_watchlist)
        else -> title
    }
}

val TrackingListStatus.titleRes: Int
    get() = when (this) {
        TrackingListStatus.WATCHING -> R.string.library_status_watching
        TrackingListStatus.PLAN_TO_WATCH -> R.string.library_status_plan_to_watch
        TrackingListStatus.ON_HOLD -> R.string.library_status_on_hold
        TrackingListStatus.COMPLETED -> R.string.library_status_completed
        TrackingListStatus.DROPPED -> R.string.library_status_dropped
    }

@Composable
fun TrackingListStatus.localizedTitle(): String = stringResource(titleRes)

fun Context.libraryToggleMessage(wasInLibrary: Boolean, addedStatus: TrackingListStatus?): String =
    when {
        addedStatus != null -> getString(R.string.library_added_to_status, getString(addedStatus.titleRes))
        wasInLibrary -> getString(R.string.detail_removed_from_library)
        else -> getString(R.string.detail_added_to_library)
    }
