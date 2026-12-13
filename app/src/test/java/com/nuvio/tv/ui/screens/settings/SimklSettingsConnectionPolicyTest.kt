package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.data.simkl.SimklAuthState
import com.nuvio.tv.data.simkl.SimklAuthVersion
import com.nuvio.tv.data.simkl.SimklConnectionMode
import com.nuvio.tv.data.simkl.SimklPinSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimklSettingsConnectionPolicyTest {
    @Test
    fun `connected account with missing identity requests recovery`() {
        assertTrue(
            shouldRefreshMissingSimklIdentity(
                state = SimklAuthState(isAuthenticated = true),
                isRefreshBlocked = false
            )
        )
    }

    @Test
    fun `identity recovery skips known disconnected and blocked states`() {
        assertFalse(
            shouldRefreshMissingSimklIdentity(
                state = SimklAuthState(),
                isRefreshBlocked = false
            )
        )
        assertFalse(
            shouldRefreshMissingSimklIdentity(
                state = SimklAuthState(isAuthenticated = true, username = "Viewer"),
                isRefreshBlocked = false
            )
        )
        assertFalse(
            shouldRefreshMissingSimklIdentity(
                state = SimklAuthState(isAuthenticated = true),
                isRefreshBlocked = true
            )
        )
    }

    @Test
    fun `connected transition keeps pin polling alive for identity fetch`() {
        assertFalse(shouldCancelSimklPolling(SimklConnectionMode.CONNECTED))
        assertFalse(shouldCancelSimklPolling(SimklConnectionMode.AWAITING_APPROVAL))
        assertTrue(shouldCancelSimklPolling(SimklConnectionMode.DISCONNECTED))
    }

    @Test
    fun `pin polling runs for both initial connection and v1 to v2 reconnect`() {
        val pinSession = SimklPinSession(
            userCode = "BDWP-HQPK",
            verificationUri = "https://simkl.com/pin",
            expiresAtEpochMs = 900_000L,
            intervalSeconds = 5,
            deviceCode = "DEV123",
            authVersion = SimklAuthVersion.V2
        )
        assertTrue(shouldPollSimklPin(SimklAuthState(isAuthenticated = false, pinSession = pinSession)))
        assertTrue(
            shouldPollSimklPin(
                SimklAuthState(
                    isAuthenticated = true,
                    authVersion = SimklAuthVersion.V1,
                    pinSession = pinSession
                )
            )
        )
        assertFalse(shouldPollSimklPin(SimklAuthState(isAuthenticated = true, authVersion = SimklAuthVersion.V2)))
    }

    @Test
    fun `v2 reconnect is offered only for legacy v1 sessions when v2 credentials exist`() {
        assertTrue(
            shouldOfferSimklV2Reconnect(
                state = SimklAuthState(isAuthenticated = true, authVersion = SimklAuthVersion.V1),
                hasV2Credentials = true
            )
        )
        assertFalse(
            shouldOfferSimklV2Reconnect(
                state = SimklAuthState(isAuthenticated = true, authVersion = SimklAuthVersion.V1),
                hasV2Credentials = false
            )
        )
        assertFalse(
            shouldOfferSimklV2Reconnect(
                state = SimklAuthState(isAuthenticated = true, authVersion = SimklAuthVersion.V2),
                hasV2Credentials = true
            )
        )
        assertFalse(
            shouldOfferSimklV2Reconnect(
                state = SimklAuthState(isAuthenticated = false),
                hasV2Credentials = true
            )
        )
    }

    @Test
    fun `reconnect clears cached sync data only when the authorized simkl account changes`() {
        assertFalse(shouldClearSimklCacheOnReconnect(42L, 42L))
        assertFalse(shouldClearSimklCacheOnReconnect(null, 42L))
        assertFalse(shouldClearSimklCacheOnReconnect(42L, null))
        assertTrue(shouldClearSimklCacheOnReconnect(42L, 99L))
    }
}
