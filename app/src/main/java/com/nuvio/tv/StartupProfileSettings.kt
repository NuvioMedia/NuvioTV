package com.nuvio.tv

import com.nuvio.tv.domain.model.AccountSession
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.ExperienceMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withTimeoutOrNull

// A secondary profile can have no local preferences immediately after QR sign-in.
// Subscribe after restoration so the navigation decision sees the updated DataStores.
internal fun <T> Flow<T>.restoreBeforeProfileSetup(
    profileId: Int,
    authState: Flow<AuthState>,
    hasChosenLayout: Flow<Boolean>,
    mode: Flow<ExperienceMode?>,
    restore: suspend (AccountSession, Int) -> Unit
): Flow<T> = onStart {
    if (profileId == 1) return@onStart
    val account = authState.first { it !is AuthState.Loading } as? AuthState.FullAccount ?: return@onStart
    if (hasChosenLayout.first() || mode.first() != null) return@onStart
    withTimeoutOrNull(5_000L) { restore(account.session, profileId) }
}
