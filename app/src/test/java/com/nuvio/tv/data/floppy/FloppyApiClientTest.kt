package com.nuvio.tv.data.floppy

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FloppyApiClientTest {
    private val body = buildJsonObject { put("action", "start") }

    @Test
    fun `a request carries the current access token and body`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()

        h.api.scrobble(body)

        val sent = h.engine.requests.single()
        assertEquals("/api/v1/scrobble/", sent.path)
        assertEquals("flp_access_1", sent.accessToken)
        assertEquals("""{"action":"start"}""", sent.json)
    }

    @Test
    fun `a scrobble query carries the completion threshold`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()

        h.api.scrobble(h.store.scope(), body, mapOf("min_progress" to "95"))

        val sent = h.engine.requests.single()
        assertEquals("/api/v1/scrobble/", sent.path)
        assertEquals(mapOf("min_progress" to "95"), sent.query)
    }

    @Test
    fun `other Floppy calls use the same authenticated path`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        h.engine.on(FloppyHttpMethod.GET, "/api/v1/media/", 200, """{"results":[]}""")

        val response = h.api.send(method = FloppyHttpMethod.GET, path = "/api/v1/media/")

        assertEquals("""{"results":[]}""", response.body)
        assertEquals("flp_access_1", h.engine.requests.single().accessToken)
    }

    @Test
    fun `an expiring token is refreshed before the request`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        h.engine.onceFirst(
            FloppyHttpMethod.POST, "/oauth/token", 200,
            """{"access_token":"flp_access_2","token_type":"Bearer","expires_in":3600,"refresh_token":"flp_refresh_2"}"""
        )
        h.now += 3_550_000L

        h.api.scrobble(body)

        assertEquals(listOf("/oauth/token", "/api/v1/scrobble/"), h.engine.paths())
        assertEquals("flp_access_2", h.engine.requests.last().accessToken)
        assertEquals("flp_refresh_2", h.store.authorization()!!.credentials.refreshToken)
    }

    @Test
    fun `a 403 that the probe accepts is a missing scope and keeps the connection`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 403)

        val error = apiError { h.api.scrobble(body) }

        assertEquals(403, error.status)
        assertEquals("insufficient_scope", error.code)
        assertTrue(h.store.state.value.isAuthenticated)
        assertEquals(listOf("/api/v1/scrobble/", FloppyAuthRepository.CONNECTION_CHECK_PATH), h.engine.paths())
    }

    @Test
    fun `a dead pasted token disconnects instead of showing connected`() = runTest {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.auth.connectWithToken(FloppyTestHarness.SERVER, "flp_pasted")
        h.engine.requests.clear()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 403)
        h.engine.onceFirst(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 403)

        try {
            h.api.scrobble(body)
            fail("expected the revoked token to be reported")
        } catch (error: FloppyAuthException) {
            assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, error.error)
        }

        assertFalse(h.store.state.value.isAuthenticated)
        assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, h.store.state.value.error)
        assertEquals(FloppyTestHarness.SERVER, h.store.state.value.lastServerUrl)
    }

    @Test
    fun `a rejected code sign-in is refreshed once and the request retried`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 401)
        h.engine.onceFirst(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 401)
        h.engine.onceFirst(
            FloppyHttpMethod.POST, "/oauth/token", 200,
            """{"access_token":"flp_access_2","token_type":"Bearer","expires_in":3600,"refresh_token":"flp_refresh_2"}"""
        )

        h.api.scrobble(body)

        val scrobbles = h.engine.requests.filter { it.path == "/api/v1/scrobble/" }
        assertEquals(listOf("flp_access_1", "flp_access_2"), scrobbles.map { it.accessToken })
        assertTrue(h.store.state.value.isAuthenticated)
    }

    @Test
    fun `a refresh that is still refused leaves the profile disconnected`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        // Handlers added later win only when "once": two refusals each for the call and its probe.
        repeat(2) {
            h.engine.onceFirst(FloppyHttpMethod.POST, "/api/v1/scrobble/", 401)
            h.engine.onceFirst(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 401)
        }
        h.engine.onceFirst(
            FloppyHttpMethod.POST, "/oauth/token", 200,
            """{"access_token":"flp_access_2","token_type":"Bearer","expires_in":3600,"refresh_token":"flp_refresh_2"}"""
        )

        val error = apiError { h.api.scrobble(body) }

        assertEquals("rejected", error.code)
        assertFalse(h.store.state.value.isAuthenticated)
        assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, h.store.state.value.error)
    }

    @Test
    fun `a profile switch during a request is never applied to the new profile`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        h.engine.onRequest = { h.store.selectProfile(2) }

        try {
            h.api.scrobble(body)
            fail("expected the account change to be reported")
        } catch (_: FloppyAccountChangedException) {
        }

        h.engine.onRequest = null
        h.store.selectProfile(1)
        assertNotNull(h.store.authorization())
    }

    @Test
    fun `an unreachable server is a status 0 error and keeps the connection`() = runTest {
        val h = FloppyTestHarness()
        h.signIn()
        h.engine.requests.clear()
        val offline = FloppyApiClient({ throw java.io.IOException("down") }, h.auth, h.store)

        val error = apiError { offline.scrobble(body) }

        assertEquals(0, error.status)
        assertTrue(h.store.state.value.isAuthenticated)
    }

    @Test
    fun `not connected is reported as revoked rather than sending anything`() = runTest {
        val h = FloppyTestHarness()
        try {
            h.api.scrobble(body)
            fail("expected an error")
        } catch (error: FloppyAuthException) {
            assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, error.error)
        }
        assertTrue(h.engine.requests.isEmpty())
    }

    private suspend fun apiError(block: suspend () -> Unit): FloppyApiException {
        try {
            block()
        } catch (error: FloppyApiException) {
            return error
        }
        fail("expected a Floppy API error")
        throw AssertionError()
    }
}
