package com.nuvio.tv.data.floppy

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The Floppy server the active profile is connected to. Equal values are the same account; tokens are handled by [FloppyApiClient]. */
data class FloppyLibraryConnection(
    val profileId: Int,
    val serverUrl: String
)

/**
 * The only thing the Floppy library source needs from authentication: which connection the active
 * profile has right now, or null when it has none. Sign-in changes (device code, token refresh) plug
 * in by replacing the binding of this interface; nothing else in the library source reads auth.
 */
interface FloppyLibraryAccount {
    /** Emits whenever the active profile's connection changes, including a switch of profile. */
    val connection: Flow<FloppyLibraryConnection?>

    fun current(): FloppyLibraryConnection?
}

/** Adapts [FloppyAuthStore] (the device-code sign-in of #2212) to [FloppyLibraryAccount]. */
@Singleton
class AuthStoreFloppyLibraryAccount @Inject constructor(
    private val auth: FloppyAuthStore
) : FloppyLibraryAccount {
    override val connection: Flow<FloppyLibraryConnection?> = auth.state
        .map { current() }
        .distinctUntilChanged()

    override fun current(): FloppyLibraryConnection? {
        val state = auth.state.value
        val serverUrl = state.serverUrl?.takeIf { state.isAuthenticated } ?: return null
        return FloppyLibraryConnection(state.scope.profileId, serverUrl)
    }
}
