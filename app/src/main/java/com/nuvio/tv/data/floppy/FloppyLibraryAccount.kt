package com.nuvio.tv.data.floppy

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The Floppy server and token the active profile is connected with. Equal values are the same account. */
data class FloppyLibraryConnection(
    val profileId: Int,
    val credentials: FloppyCredentials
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

/** Adapts today's [FloppyAuthStore] (base URL + token per profile) to [FloppyLibraryAccount]. */
@Singleton
class AuthStoreFloppyLibraryAccount @Inject constructor(
    private val auth: FloppyAuthStore
) : FloppyLibraryAccount {
    override val connection: Flow<FloppyLibraryConnection?> = auth.state
        .map { current() }
        .distinctUntilChanged()

    override fun current(): FloppyLibraryConnection? {
        val state = auth.state.value
        if (!state.isConnected) return null
        val credentials = auth.credentials() ?: return null
        // The store publishes state and credentials separately; a profile switch in between is not a connection.
        return FloppyLibraryConnection(state.profileId, credentials).takeIf { auth.state.value == state }
    }
}
