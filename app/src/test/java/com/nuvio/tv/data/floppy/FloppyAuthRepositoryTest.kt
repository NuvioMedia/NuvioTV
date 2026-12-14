package com.nuvio.tv.data.floppy

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FloppyAuthRepositoryTest {
    @Test
    fun `address is normalised to a server root`() {
        assertEquals("http://192.168.1.20:8000", normalizeFloppyServerUrl(" 192.168.1.20:8000/ "))
        assertEquals("https://floppy.example.com/api", normalizeFloppyServerUrl("https://floppy.example.com/api/"))
        assertEquals("https://floppy.example.com", normalizeFloppyServerUrl("https://floppy.example.com/api/v1/"))
        assertEquals("https://floppy.example.com", normalizeFloppyServerUrl("https://floppy.example.com"))
        assertEquals("https://example.com/floppy", normalizeFloppyServerUrl("https://example.com/floppy/"))
        assertNull(normalizeFloppyServerUrl(""))
        assertNull(normalizeFloppyServerUrl("not a url"))
        assertNull(normalizeFloppyServerUrl("http://user:pass@host"))
        assertNull(normalizeFloppyServerUrl("http://host/?a=1"))
    }

    @Test
    fun `a missing scheme is http for private addresses and https for public ones`() {
        listOf("192.168.1.20", "10.0.0.5:8000", "172.16.0.1", "172.31.255.1", "100.100.1.1", "127.0.0.1:8000", "floppy", "floppy:8000",
            "floppy.local", "nas.lan", "localhost:8000", "[fd12::1]:8000", "169.254.3.3").forEach {
            assertEquals(it, "http", normalizeFloppyServerUrl(it)!!.substringBefore("://"))
        }
        listOf("floppy.example.com", "8.8.8.8", "172.32.0.1", "172.15.0.1", "100.128.0.1", "192.169.1.1", "example.com/floppy").forEach {
            assertEquals(it, "https", normalizeFloppyServerUrl(it)!!.substringBefore("://"))
        }
    }

    @Test
    fun `an explicit scheme and base path are preserved`() {
        assertEquals("https://192.168.1.20:8443", normalizeFloppyServerUrl("https://192.168.1.20:8443"))
        assertEquals("http://floppy.example.com/media", normalizeFloppyServerUrl("http://floppy.example.com/media"))
        assertNull(normalizeFloppyServerUrl("ftp://floppy.example.com"))
        assertTrue(isPlainHttpFloppyUrl("http://192.168.1.20:8000"))
        assertFalse(isPlainHttpFloppyUrl("https://floppy.example.com"))
    }

    @Test
    fun `api paths keep a reverse proxy prefix`() {
        assertEquals("https://example.com/floppy/oauth/token", floppyUrl("https://example.com/floppy", "/oauth/token").toString())
        assertEquals("http://h:8000/oauth/token", floppyUrl("http://h:8000", "/oauth/token").toString())
        assertEquals(
            "http://h:8000/api/v1/scrobble/?min_progress=95",
            floppyUrl("http://h:8000", "/api/v1/scrobble/", mapOf("min_progress" to "95")).toString()
        )
    }

    @Test
    fun `code sign-in registers the app, polls and stores rotating credentials`() = runTest {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 400, """{"error":"authorization_pending"}""")

        val session = h.auth.startDeviceAuthorization("192.168.1.20:8000")

        assertEquals("K7QM-4XTD", session.userCode)
        assertEquals(FloppyTestHarness.SERVER, session.serverUrl)
        assertEquals("flp_oauth_1", session.clientId)
        assertEquals(mapOf("client_name" to "NuvioTV on Test"), h.engine.requests.first().form)
        assertEquals(FloppyDevicePollResult.Pending, h.auth.pollDeviceAuthorization())
        assertEquals(listOf("/oauth/register", "/oauth/device/authorization"), h.engine.paths())

        h.now += 6_000L
        assertEquals(FloppyDevicePollResult.Pending, h.auth.pollDeviceAuthorization())
        h.now += 6_000L
        assertEquals(FloppyDevicePollResult.Authorized, h.auth.pollDeviceAuthorization())

        val state = h.store.state.value
        assertTrue(state.isAuthenticated)
        assertNull(state.session)
        assertEquals(FloppyTestHarness.SERVER, state.serverUrl)
        val credentials = h.store.authorization()!!.credentials
        assertEquals("flp_refresh_1", credentials.refreshToken)
        assertEquals(h.now + 3_600_000L, credentials.expiresAtEpochMs)
        assertFalse(h.persistence.values.values.single().isBlank())
    }

    @Test
    fun `unknown app registration is made again once`() = runTest {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/device/authorization", 400, """{"error":"invalid_client"}""")

        h.auth.startDeviceAuthorization(FloppyTestHarness.SERVER)

        assertEquals(
            listOf("/oauth/register", "/oauth/device/authorization", "/oauth/register", "/oauth/device/authorization"),
            h.engine.paths()
        )
    }

    @Test
    fun `an older Floppy without code sign-in is told apart from something else`() = runTest {
        val old = FloppyTestHarness()
        old.engine.on(FloppyHttpMethod.POST, "/oauth/register", 404)
        old.engine.on(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 403)
        assertEquals(FloppyAuthError.NO_CODE_SIGN_IN, authError { old.auth.startDeviceAuthorization(FloppyTestHarness.SERVER) })

        val other = FloppyTestHarness()
        other.engine.on(FloppyHttpMethod.POST, "/oauth/register", 404)
        other.engine.on(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 404)
        assertEquals(FloppyAuthError.NOT_FLOPPY, authError { other.auth.startDeviceAuthorization(FloppyTestHarness.SERVER) })

        val nothing = FloppyTestHarness()
        assertEquals(FloppyAuthError.UNREACHABLE, authError { nothing.auth.startDeviceAuthorization(FloppyTestHarness.SERVER) })
        assertEquals(FloppyAuthError.INVALID_ADDRESS, authError { nothing.auth.startDeviceAuthorization("bad address") })
    }

    @Test
    fun `denied and expired codes end the session`() = runTest {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 400, """{"error":"access_denied"}""")
        h.auth.startDeviceAuthorization(FloppyTestHarness.SERVER)
        h.now += 6_000L
        assertEquals(FloppyDevicePollResult.Denied, h.auth.pollDeviceAuthorization())
        assertNull(h.store.state.value.session)
        assertEquals(FloppyAuthError.ACCESS_DENIED, h.store.state.value.error)

        h.auth.startDeviceAuthorization(FloppyTestHarness.SERVER)
        h.now += 601_000L
        assertEquals(FloppyDevicePollResult.Expired, h.auth.pollDeviceAuthorization())
        assertFalse(h.store.state.value.isAuthenticated)
    }

    @Test
    fun `slow down stretches the poll interval`() = runTest {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 400, """{"error":"slow_down"}""")
        h.auth.startDeviceAuthorization(FloppyTestHarness.SERVER)
        h.now += 6_000L
        assertEquals(FloppyDevicePollResult.Pending, h.auth.pollDeviceAuthorization())
        assertEquals(10, h.store.state.value.session!!.intervalSeconds)
    }

    @Test
    fun `app token is checked against the server before it is kept`() = runTest {
        val h = FloppyTestHarness()
        h.engine.on(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 403)
        assertEquals(FloppyAuthError.TOKEN_REJECTED, authError { h.auth.connectWithToken(FloppyTestHarness.SERVER, "flp_bad") })
        assertFalse(h.store.state.value.isAuthenticated)

        val ok = FloppyTestHarness()
        ok.floppyServer()
        ok.auth.connectWithToken("192.168.1.20:8000", "  flp_good  ")
        val credentials = ok.store.authorization()!!.credentials
        assertEquals("flp_good", credentials.accessToken)
        assertFalse(credentials.refreshes)
        assertEquals("flp_good", ok.engine.requests.single().accessToken)

        val html = FloppyTestHarness()
        html.engine.on(FloppyHttpMethod.GET, FloppyAuthRepository.CONNECTION_CHECK_PATH, 200, "<html></html>")
        assertEquals(FloppyAuthError.NOT_FLOPPY, authError { html.auth.connectWithToken(FloppyTestHarness.SERVER, "flp_x") })
    }

    @Test
    fun `refresh replaces both tokens and an app token is never refreshed`() = runTest {
        val h = signedIn()
        h.engine.onceFirst(
            FloppyHttpMethod.POST, "/oauth/token", 200,
            """{"access_token":"flp_access_2","token_type":"Bearer","expires_in":3600,"refresh_token":"flp_refresh_2"}"""
        )
        assertEquals("flp_access_1", h.auth.authorization().credentials.accessToken)

        h.now += 3_550_000L
        val refreshed = h.auth.authorization().credentials
        assertEquals("flp_access_2", refreshed.accessToken)
        assertEquals("flp_refresh_2", refreshed.refreshToken)
        val form = h.engine.requests.last().form!!
        assertEquals("refresh_token", form["grant_type"])
        assertEquals("flp_refresh_1", form["refresh_token"])
        assertEquals("flp_refresh_2", h.store.authorization()!!.credentials.refreshToken)

        val manual = FloppyTestHarness()
        manual.floppyServer()
        manual.auth.connectWithToken(FloppyTestHarness.SERVER, "flp_good")
        manual.now += 100_000_000L
        assertEquals("flp_good", manual.auth.authorization().credentials.accessToken)
        assertEquals(1, manual.engine.requests.size)
    }

    @Test
    fun `a refresh without a new refresh token or lifetime keeps the old token and an hour`() = runTest {
        val h = signedIn()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 200, """{"access_token":"flp_access_2","token_type":"Bearer"}""")
        h.now += 3_550_000L
        val refreshed = h.auth.authorization().credentials
        assertEquals("flp_access_2", refreshed.accessToken)
        assertEquals("flp_refresh_1", refreshed.refreshToken)
        assertEquals(h.now + 3_600_000L, refreshed.expiresAtEpochMs)
    }

    @Test
    fun `a refused refresh signs out`() = runTest {
        val h = signedIn()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 400, """{"error":"invalid_grant"}""")
        h.now += 3_600_000L
        assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, authError { h.auth.authorization() })
        assertFalse(h.store.state.value.isAuthenticated)
        assertEquals(FloppyTestHarness.SERVER, h.store.state.value.lastServerUrl)
    }

    @Test
    fun `disconnect forgets the account and revokes the refresh token`() = runTest {
        val h = signedIn()
        assertTrue(h.auth.disconnect())
        assertFalse(h.store.state.value.isAuthenticated)
        val revoke = h.engine.requests.last()
        assertEquals("/oauth/revoke", revoke.path)
        assertEquals(mapOf("client_id" to "flp_oauth_1", "token" to "flp_refresh_1"), revoke.form)
    }

    @Test
    fun `profiles keep separate Floppy accounts`() = runTest {
        val h = signedIn()
        h.store.selectProfile(2)
        assertFalse(h.store.state.value.isAuthenticated)
        h.store.selectProfile(1)
        assertTrue(h.store.state.value.isAuthenticated)
        h.store.removeProfile(1)
        assertFalse(h.store.state.value.isAuthenticated)
    }

    @Test
    fun `polling waits the interval plus a margin so Floppy never adds a penalty`() = runTest {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 400, """{"error":"authorization_pending"}""")
        h.auth.startDeviceAuthorization(FloppyTestHarness.SERVER)

        h.now += 5_000L
        assertEquals(FloppyDevicePollResult.Pending, h.auth.pollDeviceAuthorization())
        assertFalse("/oauth/token" in h.engine.paths())

        h.now += 1_000L
        assertEquals(FloppyDevicePollResult.Pending, h.auth.pollDeviceAuthorization())
        assertEquals(1, h.engine.paths().count { it == "/oauth/token" })
    }

    @Test
    fun `a rotated pair is saved for its own profile even if the profile changed during the refresh`() = runTest {
        val h = signedIn()
        val expected = h.store.authorization()!!
        h.store.selectProfile(2)

        val refreshed = expected.credentials.copy(accessToken = "flp_access_2", refreshToken = "flp_refresh_2")
        assertTrue(h.store.refreshCredentials(refreshed, expected))
        assertFalse(h.store.state.value.isAuthenticated)

        h.store.selectProfile(1)
        assertEquals("flp_refresh_2", h.store.authorization()!!.credentials.refreshToken)
    }

    @Test
    fun `a stale refresh result never replaces a newer pair`() = runTest {
        val h = signedIn()
        val stale = h.store.authorization()!!
        val newer = stale.credentials.copy(accessToken = "flp_access_3", refreshToken = "flp_refresh_3")
        assertTrue(h.store.refreshCredentials(newer, stale))

        val late = stale.credentials.copy(accessToken = "flp_access_2", refreshToken = "flp_refresh_2")
        assertFalse(h.store.refreshCredentials(late, stale))
        assertEquals("flp_refresh_3", h.store.authorization()!!.credentials.refreshToken)
    }

    @Test
    fun `concurrent callers share one refresh`() = runTest {
        val h = signedIn()
        h.engine.onceFirst(
            FloppyHttpMethod.POST, "/oauth/token", 200,
            """{"access_token":"flp_access_2","token_type":"Bearer","expires_in":3600,"refresh_token":"flp_refresh_2"}"""
        )
        h.now += 3_550_000L

        val results = listOf(async { h.auth.authorization() }, async { h.auth.authorization() }, async { h.auth.authorization() }).awaitAll()

        assertEquals(setOf("flp_access_2"), results.map { it.credentials.accessToken }.toSet())
        assertEquals(1, h.engine.paths().count { it == "/oauth/token" })
    }

    @Test
    fun `a dead refresh token reports revoked and the credentials are not leaked in text`() = runTest {
        val h = signedIn()
        h.engine.onceFirst(FloppyHttpMethod.POST, "/oauth/token", 400, """{"error":"invalid_grant"}""")
        h.now += 3_600_000L
        assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, authError { h.auth.authorization() })
        assertEquals(FloppyAuthError.AUTHORIZATION_REVOKED, h.store.state.value.error)

        val shown = listOf(FloppyCredentials(FloppyTestHarness.SERVER, "flp_secret_access", "flp_secret_refresh", "c").toString())
        shown.forEach { assertFalse(it.contains("flp_secret")) }
    }

    private suspend fun signedIn(): FloppyTestHarness {
        val h = FloppyTestHarness()
        h.floppyServer()
        h.auth.startDeviceAuthorization(FloppyTestHarness.SERVER)
        h.now += 6_000L
        assertEquals(FloppyDevicePollResult.Authorized, h.auth.pollDeviceAuthorization())
        h.engine.requests.clear()
        return h
    }

    private suspend fun authError(block: suspend () -> Unit): FloppyAuthError {
        try {
            block()
        } catch (error: FloppyAuthException) {
            return error.error
        }
        fail("expected a Floppy sign-in error")
        throw AssertionError()
    }
}
