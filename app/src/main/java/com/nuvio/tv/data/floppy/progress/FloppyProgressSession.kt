package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.data.floppy.FloppyAuthState
import com.nuvio.tv.data.floppy.FloppyAuthStore
import com.nuvio.tv.data.floppy.FloppyCredentials
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The active profile and, when connected, its Floppy server. Never carries the token. */
data class FloppyConnection(val profileId: Int, val baseUrl: String?) {
    val isConnected: Boolean get() = baseUrl != null
}

/**
 * The only thing the Watch Progress source needs from authentication: whether a profile is
 * connected, and the base URL plus bearer token to call with right now.
 *
 * Auth is being reworked (device-code sign-in, token refresh). Only this adapter has to change
 * when that lands: [credentials] must return a currently valid token, refreshing if necessary.
 */
interface FloppyProgressSession {
    val connection: Flow<FloppyConnection>
    fun currentConnection(): FloppyConnection
    fun credentials(): FloppyCredentials?
}

@Singleton
class FloppyAuthStoreProgressSession @Inject constructor(
    private val auth: FloppyAuthStore
) : FloppyProgressSession {
    override val connection: Flow<FloppyConnection> = auth.state.map(::toConnection).distinctUntilChanged()

    override fun currentConnection(): FloppyConnection = toConnection(auth.state.value)

    /** Carries only the server address; the token is supplied by [FloppyApiClient] on every request. */
    override fun credentials(): FloppyCredentials? =
        currentConnection().baseUrl?.let { FloppyCredentials(serverUrl = it, accessToken = "") }

    private fun toConnection(state: FloppyAuthState) =
        FloppyConnection(state.scope.profileId, state.serverUrl?.takeIf { state.isAuthenticated })
}
