package com.nuvio.tv

import com.nuvio.tv.domain.model.AccountSession
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.ExperienceMode
import com.nuvio.tv.domain.model.UserProfile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withTimeoutOrNull

// The UI starts in Loading. After the first decision a token refresh must keep
// the current NavHost, including the player, until a new auth state is known.
internal fun Flow<AuthState>.forStartupNavigation(): Flow<AuthState> =
    filterNot { it is AuthState.Loading }.distinctUntilChanged()

// The QR screen can leave composition as soon as authentication succeeds. Finish
// loading the profile picker in the activity even if its onContinue never runs.
internal suspend fun awaitSignInProfiles(
    profiles: Flow<List<UserProfile>>,
    pull: suspend () -> Result<List<UserProfile>>
): Boolean {
    repeat(3) { attempt ->
        // Give each retry its own budget even if the first request was slow.
        val timeoutMs = if (attempt == 0) 5_000L else 2_000L
        val remote = withTimeoutOrNull(timeoutMs) { pull().getOrNull() }
        currentCoroutineContext().ensureActive()
        if (remote != null) {
            if (remote.size <= 1) return true
            return withTimeoutOrNull(2_000L) { profiles.firstOrNull { it.size > 1 } } != null
        }
        if (attempt < 2) delay(1_000)
    }
    return false
}

// The primary profile is already active when QR sign-in completes. Its guest
// preferences must not determine the first destination for the signed-in account.
// Subscribe after restoration so the navigation decision sees the updated DataStores.
internal fun <T> Flow<T>.restoreBeforeProfileSetup(
    profileId: Int,
    authState: Flow<AuthState>,
    hasChosenLayout: Flow<Boolean>,
    mode: Flow<ExperienceMode?>,
    afterSignIn: Boolean = false,
    restore: suspend (AccountSession, Int) -> Unit
): Flow<T> = onStart {
    if (profileId == 1 && !afterSignIn) return@onStart
    val account = authState.first { it !is AuthState.Loading } as? AuthState.FullAccount ?: return@onStart
    if (hasChosenLayout.first() || mode.first() != null) return@onStart
    withTimeoutOrNull(5_000L) { restore(account.session, profileId) }
}
