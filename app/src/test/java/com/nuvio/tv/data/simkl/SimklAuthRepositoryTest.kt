package com.nuvio.tv.data.simkl

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class SimklAuthRepositoryTest {
    private val metadataJson = Json { encodeDefaults = true }
    @Test
    fun `pin creation persists documented session fields`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"result":"OK","device_code":"DEVICE_CODE","user_code":"A1B2C","verification_uri":"https://simkl.com/pin","expires_in":900,"interval":5}"""
            )
        )

        val session = harness.repository.startPinAuth()

        assertEquals("A1B2C", session.userCode)
        assertEquals("https://simkl.com/pin", session.verificationUri)
        assertEquals(900_000L, session.expiresAtEpochMs)
        assertEquals(5, session.intervalSeconds)
        assertEquals(SimklConnectionMode.AWAITING_APPROVAL, harness.storage.state.value.mode)
        assertFalse("Authorization" in harness.engine.requests.single().headers)
    }

    @Test
    fun `pending poll keeps the original pin session`() = runTest {
        val harness = Harness(response(200, """{"result":"KO","message":"Authorization pending"}"""))
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Pending, harness.repository.pollPin())
        assertEquals("ABCDE", harness.storage.state.value.pinSession?.userCode)
        assertFalse(harness.storage.state.value.isAuthenticated)
    }

    @Test
    fun `approved pin stores token clears code and loads identity`() = runTest {
        val harness = Harness(
            response(200, """{"result":"OK","access_token":"secret-token"}"""),
            response(200, """{"user":{"name":"viewer"},"account":{"id":42}}""")
        )
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())

        assertEquals("secret-token", harness.storage.accessToken())
        assertNull(harness.storage.state.value.pinSession)
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertEquals("viewer", harness.storage.state.value.username)
        assertEquals(42L, harness.storage.state.value.accountId)
        assertEquals("Bearer secret-token", harness.engine.requests.last().headers["Authorization"])
    }

    @Test
    fun `approved pin remains connected when identity fetch fails`() = runTest {
        val harness = Harness(
            response(200, """{"result":"OK","access_token":"secret-token"}"""),
            response(400, """{"error":"settings_unavailable"}""")
        )
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertEquals("secret-token", harness.storage.accessToken())
        assertNull(harness.storage.state.value.username)
    }

    @Test
    fun `connected account can recover a missing normalized identity`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"  Actual Viewer  "},"account":{"id":42}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())

        assertEquals("Actual Viewer", harness.repository.refreshUserSettings())
        assertEquals("Actual Viewer", harness.storage.state.value.username)
        assertEquals(42L, harness.storage.state.value.accountId)
        assertTrue(harness.storage.state.value.hasFetchedUserSettings)
    }

    @Test
    fun `fresh init response while polling invalidates original code`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"result":"OK","device_code":"DEVICE_CODE","user_code":"ZZZZZ","verification_uri":"https://simkl.com/pin","expires_in":900,"interval":5}"""
            )
        )
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Invalidated, harness.repository.pollPin())
        assertNull(harness.storage.state.value.pinSession)
        assertEquals(SimklAuthError.PIN_INVALIDATED, harness.storage.state.value.error)
    }

    @Test
    fun `expired pin stops without a network request`() = runTest {
        val harness = Harness()
        harness.now = 20_000L
        harness.storage.savePinSession(session(expiresAt = 10_000L))

        assertEquals(SimklPinPollResult.Expired, harness.repository.pollPin())
        assertTrue(harness.engine.requests.isEmpty())
        assertEquals(SimklAuthError.PIN_EXPIRED, harness.storage.state.value.error)
    }

    @Test
    fun `missing client id fails before network access`() {
        val harness = Harness(configuration = SimklApiConfiguration("", "nuvio", "1.0"))

        val error = assertThrows(SimklAuthException::class.java) {
            kotlinx.coroutines.runBlocking { harness.repository.startPinAuth() }
        }

        assertEquals(SimklAuthError.MISSING_CLIENT_ID, error.error)
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `disconnect removes identity pin and access token`() = runTest {
        val harness = Harness()
        harness.storage.completePinAuthorization("token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42)
        harness.storage.savePinSession(session())

        harness.repository.disconnect()

        assertNull(harness.storage.accessToken())
        assertEquals(SimklAuthState(), harness.storage.state.value)
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `v2 device auth requests write scope and persists complete verification uri`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"device_code":"DEV123","user_code":"BDWP-HQPK","verification_uri":"https://simkl.com/pin","verification_uri_complete":"https://simkl.com/pin?user_code=BDWP-HQPK","expires_in":900,"interval":5}"""
            ),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )

        val session = harness.repository.startPinAuth()

        assertEquals(SimklAuthVersion.V2, session.authVersion)
        assertEquals("DEV123", session.deviceCode)
        assertEquals("BDWP-HQPK", session.userCode)
        assertEquals("https://simkl.com/pin", session.verificationUri)
        assertEquals("https://simkl.com/pin?user_code=BDWP-HQPK", session.verificationUriComplete)
        assertEquals("https://simkl.com/pin?user_code=BDWP-HQPK", session.qrUri)
        assertEquals(900_000L, session.expiresAtEpochMs)
        assertEquals(5, session.intervalSeconds)

        val request = harness.engine.requests.single()
        assertEquals("POST", request.method)
        assertTrue(request.url.contains("/oauth2/device"))
        assertTrue(request.url.contains("client_id=v2-client"))
        assertFalse(request.url.contains("v1-client"))
        assertTrue(request.body.contains(""""client_id":"v2-client""""))
        assertTrue(request.body.contains(""""scope":"media:read media:write""""))
    }

    @Test
    fun `v2 device poll handles authorization pending and slow down backoff`() = runTest {
        val harness = Harness(
            response(400, """{"error":"authorization_pending","error_description":"Waiting"}"""),
            response(400, """{"error":"slow_down","error_description":"Polling too fast"}"""),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.storage.savePinSession(v2Session(intervalSeconds = 5))

        assertEquals(SimklPinPollResult.Pending, harness.repository.pollPin())
        assertEquals(5, harness.storage.state.value.pinSession?.intervalSeconds)

        assertEquals(SimklPinPollResult.Pending, harness.repository.pollPin())
        assertEquals(10, harness.storage.state.value.pinSession?.intervalSeconds)
        assertFalse(harness.storage.state.value.isAuthenticated)
    }

    @Test
    fun `v2 approved device poll stores tokens expiry and fetches identity with v2 client id`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"access_token":"simkl_at_newtoken123","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_refresh123","scope":"media:read media:write"}"""
            ),
            response(200, """{"user":{"name":"v2viewer"},"account":{"id":77,"type":"pro"}}"""),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.now = 1_000L
        harness.storage.savePinSession(v2Session())

        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())

        val auth = harness.storage.authorization()!!
        assertEquals("simkl_at_newtoken123", auth.accessToken)
        assertEquals("simkl_rt_refresh123", auth.refreshToken)
        assertEquals(SimklAuthVersion.V2, auth.authVersion)
        assertEquals(1_000L + 604_800_000L, auth.accessTokenExpiresAtEpochMs)
        assertEquals(1_000L + SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS, auth.refreshTokenExpiresAtEpochMs)
        assertEquals("v2viewer", harness.storage.state.value.username)
        assertEquals(77L, harness.storage.state.value.accountId)
        assertEquals(SimklAuthVersion.V2, harness.storage.state.value.authVersion)
        assertFalse(harness.storage.state.value.isLegacyAuth)

        val settingsRequest = harness.engine.requests.last()
        assertTrue(settingsRequest.url.contains("/users/settings"))
        assertTrue(settingsRequest.url.contains("client_id=v2-client"))
        assertEquals("Bearer simkl_at_newtoken123", settingsRequest.headers["Authorization"])
    }

    @Test
    fun `v2 approved device poll compares token type case insensitively and rejects missing write scope`() = runTest {
        val lowercaseBearerHarness = Harness(
            response(
                200,
                """{"access_token":"simkl_at_lower","token_type":"bearer","expires_in":604800,"refresh_token":"simkl_rt_lower","scope":"media:read media:write"}"""
            ),
            response(200, """{"user":{"name":"viewer"},"account":{"id":42}}"""),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        lowercaseBearerHarness.storage.savePinSession(v2Session())
        assertEquals(SimklPinPollResult.Authorized, lowercaseBearerHarness.repository.pollPin())

        val readOnlyHarness = Harness(
            response(
                200,
                """{"access_token":"simkl_at_readonly","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_readonly","scope":"media:read"}"""
            ),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        readOnlyHarness.storage.savePinSession(v2Session())
        val error = assertThrows(SimklAuthException::class.java) {
            kotlinx.coroutines.runBlocking { readOnlyHarness.repository.pollPin() }
        }
        assertEquals(SimklAuthError.INSUFFICIENT_SCOPE, error.error)
        assertFalse(readOnlyHarness.storage.state.value.isAuthenticated)
        assertNull(readOnlyHarness.storage.state.value.pinSession)
    }

    @Test
    fun `v2 device poll maps expired token invalid grant and invalid client`() = runTest {
        val expiredHarness = Harness(
            response(400, """{"error":"expired_token"}"""),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        expiredHarness.storage.savePinSession(v2Session())
        assertEquals(SimklPinPollResult.Expired, expiredHarness.repository.pollPin())
        assertEquals(SimklAuthError.PIN_EXPIRED, expiredHarness.storage.state.value.error)

        val invalidGrantHarness = Harness(
            response(400, """{"error":"invalid_grant"}"""),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        invalidGrantHarness.storage.savePinSession(v2Session())
        assertEquals(SimklPinPollResult.Invalidated, invalidGrantHarness.repository.pollPin())
        assertEquals(SimklAuthError.PIN_INVALIDATED, invalidGrantHarness.storage.state.value.error)

        val invalidClientHarness = Harness(
            response(401, """{"error":"invalid_client","error_description":"Not OAuth 2.0"}"""),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        invalidClientHarness.storage.savePinSession(v2Session())
        val error = assertThrows(SimklAuthException::class.java) {
            kotlinx.coroutines.runBlocking { invalidClientHarness.repository.pollPin() }
        }
        assertEquals(SimklAuthError.INVALID_CLIENT, error.error)
        assertNull(invalidClientHarness.storage.state.value.pinSession)
    }

    @Test
    fun `v1 to v2 reconnect keeps v1 session when cancelled and upgrades atomically on approval`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"device_code":"DEV_RECONNECT","user_code":"ABCD-EFGH","verification_uri":"https://simkl.com/pin","verification_uri_complete":"https://simkl.com/pin?user_code=ABCD-EFGH","expires_in":900,"interval":5}"""
            ),
            response(
                200,
                """{"device_code":"DEV_RECONNECT_2","user_code":"IJKL-MNOP","verification_uri":"https://simkl.com/pin","verification_uri_complete":"https://simkl.com/pin?user_code=IJKL-MNOP","expires_in":900,"interval":5}"""
            ),
            response(
                200,
                """{"access_token":"simkl_at_upgraded","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_upgraded","scope":"media:read media:write"}"""
            ),
            response(200, """{"user":{"name":"legacy-viewer"},"account":{"id":42,"type":"vip"}}"""),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.storage.completePinAuthorization("legacy-v1-hex-token", harness.storage.currentScope())
        harness.storage.saveIdentity("legacy-viewer", 42L, accountType = "vip")
        assertTrue(harness.storage.state.value.isLegacyAuth)

        harness.repository.startPinAuth(forceV2 = true)
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertTrue(harness.storage.state.value.isReconnecting)
        assertEquals("legacy-v1-hex-token", harness.storage.accessToken())

        harness.repository.cancelPinAuth()
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertFalse(harness.storage.state.value.isReconnecting)
        assertEquals("legacy-v1-hex-token", harness.storage.accessToken())

        harness.repository.startPinAuth(forceV2 = true)
        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())
        assertEquals("simkl_at_upgraded", harness.storage.accessToken())
        assertEquals("simkl_rt_upgraded", harness.storage.authorization()?.refreshToken)
        assertEquals(SimklAuthVersion.V2, harness.storage.state.value.authVersion)
        assertFalse(harness.storage.state.value.isLegacyAuth)
        assertFalse(harness.storage.state.value.isReconnecting)
    }

    @Test
    fun `v2 disconnect clears local auth and revokes refresh token`() = runTest {
        val harness = Harness(
            response(200),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.storage.completePinAuthorization(
            token = "simkl_at_token",
            scope = harness.storage.currentScope(),
            refreshToken = "simkl_rt_token",
            accessTokenExpiresAtEpochMs = 604_800_000L,
            refreshTokenExpiresAtEpochMs = SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS,
            grantedScope = SIMKL_V2_REQUIRED_SCOPE
        )

        harness.repository.disconnect()

        assertNull(harness.storage.accessToken())
        assertEquals(SimklAuthState(), harness.storage.state.value)
        val request = harness.engine.requests.single()
        assertEquals("POST", request.method)
        assertTrue(request.url.contains("/oauth2/revoke"))
        assertTrue(request.url.contains("client_id=v2-client"))
        assertTrue(request.body.contains(""""token":"simkl_rt_token""""))
        assertTrue(request.body.contains(""""client_id":"v2-client""""))
    }

    @Test
    fun `v2 disconnect runs local cleanup before network revocation`() = runTest {
        val events = mutableListOf<String>()
        val harness = Harness(
            response(200),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.storage.completePinAuthorization(
            token = "simkl_at_token",
            scope = harness.storage.currentScope(),
            refreshToken = "simkl_rt_token",
            accessTokenExpiresAtEpochMs = 604_800_000L,
            accessTokenLifetimeMs = 604_800_000L,
            refreshTokenExpiresAtEpochMs = SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS,
            grantedScope = SIMKL_V2_REQUIRED_SCOPE
        )
        harness.engine.beforeResponse = { events += "revoke" }

        harness.repository.disconnect {
            assertNull(harness.storage.accessToken())
            events += "local_cleared"
        }

        assertEquals(listOf("local_cleared", "revoke"), events)
    }

    @Test
    fun `v2 device auth defaults missing interval to five seconds`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"device_code":"DEV123","user_code":"BDWP-HQPK","verification_uri":"https://simkl.com/pin","expires_in":900}"""
            ),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )

        val session = harness.repository.startPinAuth()

        assertEquals(5, session.intervalSeconds)
    }

    @Test
    fun `v2 device poll returns pending on transient failure without burst retry and handles terminal errors`() = runTest {
        val serverFailureHarness = Harness(
            response(503),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        serverFailureHarness.storage.savePinSession(v2Session())

        assertEquals(SimklPinPollResult.Pending, serverFailureHarness.repository.pollPin())
        assertEquals(1, serverFailureHarness.engine.requests.size)
        assertEquals("BDWP-HQPK", serverFailureHarness.storage.state.value.pinSession?.userCode)

        val transportFailureHarness = Harness(
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        transportFailureHarness.storage.savePinSession(v2Session())
        transportFailureHarness.engine.throwOnRequest = java.io.IOException("Wi-Fi dropped")

        assertEquals(SimklPinPollResult.Pending, transportFailureHarness.repository.pollPin())
        assertEquals(1, transportFailureHarness.engine.requests.size)
        assertEquals("BDWP-HQPK", transportFailureHarness.storage.state.value.pinSession?.userCode)

        val deniedHarness = Harness(
            response(400, """{"error":"access_denied"}"""),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        deniedHarness.storage.savePinSession(v2Session())

        assertEquals(SimklPinPollResult.Invalidated, deniedHarness.repository.pollPin())
        assertEquals(SimklAuthError.PIN_INVALIDATED, deniedHarness.storage.state.value.error)
        assertNull(deniedHarness.storage.state.value.pinSession)

        val badClientHarness = Harness(
            response(400, """{"error":"unauthorized_client"}"""),
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        badClientHarness.storage.savePinSession(v2Session())
        val clientError = assertThrows(SimklAuthException::class.java) {
            kotlinx.coroutines.runBlocking { badClientHarness.repository.pollPin() }
        }
        assertEquals(SimklAuthError.INVALID_CLIENT, clientError.error)
        assertNull(badClientHarness.storage.state.value.pinSession)
    }

    @Test
    fun `v1 to v2 reconnect clears stale identity and keeps pending previous account id if user settings fetch fails`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"access_token":"simkl_at_other","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_other","scope":"media:read media:write"}"""
            ),
            response(503),
            response(503),
            response(503),
            response(503),
            response(503),
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.storage.completePinAuthorization("legacy-v1-token", harness.storage.currentScope())
        harness.storage.saveIdentity("alice", 42L, accountType = "pro", settingsActivityWatermark = "2026-01-01T00:00:00Z")
        harness.storage.savePinSession(v2Session())

        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())

        assertEquals("simkl_at_other", harness.storage.accessToken())
        assertNull(harness.storage.state.value.username)
        assertNull(harness.storage.state.value.accountId)
        assertNull(harness.storage.state.value.accountType)
        assertNull(harness.storage.state.value.settingsActivityWatermark)
        assertFalse(harness.storage.state.value.hasFetchedUserSettings)
        assertEquals(42L, harness.storage.state.value.pendingReconnectPreviousAccountId)
    }

    @Test
    fun `pin session metadata serialization omits secret device code`() {
        val metadata = SimklStoredAuthMetadata(
            pinSession = v2Session()
        )
        val encoded = metadataJson.encodeToString(metadata)

        assertFalse("DEV123" in encoded)
        assertFalse("deviceCode" in encoded)
        assertTrue("BDWP-HQPK" in encoded)
    }

    @Test
    fun `approved pin is discarded when the active profile changes during polling`() = runTest {
        val harness = Harness(response(200, """{"result":"OK","access_token":"profile-one-token"}"""))
        harness.storage.savePinSession(session())
        harness.engine.beforeResponse = { harness.storage.switchProfile(2) }

        assertEquals(SimklPinPollResult.Invalidated, harness.repository.pollPin())
        assertNull(harness.storage.accessToken())

        harness.storage.switchProfile(1)

        assertNull(harness.storage.accessToken())
        assertFalse(harness.storage.state.value.isAuthenticated)
    }

    @Test
    fun `delayed unauthorized response cannot disconnect the newly active profile`() {
        val harness = Harness(response(401))
        harness.storage.completePinAuthorization("profile-one-token", harness.storage.currentScope())
        harness.storage.switchProfile(2)
        harness.storage.completePinAuthorization("profile-two-token", harness.storage.currentScope())
        harness.storage.switchProfile(1)
        harness.engine.beforeResponse = { harness.storage.switchProfile(2) }

        assertThrows(SimklApiException::class.java) {
            kotlinx.coroutines.runBlocking { harness.repository.refreshUserSettings() }
        }

        assertEquals("profile-two-token", harness.storage.accessToken())
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertNull(harness.storage.state.value.error)
    }

    @Test
    fun `user settings store the plan the rewatch feature needs`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"pro"}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())

        assertEquals("viewer", harness.repository.refreshUserSettings())

        assertEquals(42L, harness.storage.state.value.accountId)
        assertEquals("pro", harness.storage.state.value.accountType)
    }

    @Test
    fun `a plan that is missing or blank keeps the one already stored`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"vip"}}"""),
            response(200, """{"user":{"name":"viewer"},"account":{"id":42}}"""),
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"   "}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())

        harness.repository.refreshUserSettings()
        harness.repository.refreshUserSettings()
        harness.repository.refreshUserSettings()

        assertEquals("vip", harness.storage.state.value.accountType)
    }

    @Test
    fun `an eligible plan is reused without reading the account again`() = runTest {
        val harness = Harness()
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42, accountType = "pro")

        assertEquals("pro", harness.repository.ensurePlanLoaded())
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `an unknown plan is read once and then reused`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"pro"}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())

        assertEquals("pro", harness.repository.ensurePlanLoaded())

        val request = harness.engine.requests.single()
        assertEquals("POST", request.method)
        assertTrue(request.url.contains("/users/settings"))
        assertEquals("Bearer secret-token", request.headers["Authorization"])

        assertEquals("pro", harness.repository.ensurePlanLoaded())
        assertEquals(1, harness.engine.requests.size)
    }

    @Test
    fun `a plan that does not prove pro is read again so an upgrade is picked up`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"free"}}"""),
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"vip"}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())

        assertEquals("free", harness.repository.ensurePlanLoaded())
        assertEquals("vip", harness.repository.ensurePlanLoaded())

        assertEquals(2, harness.engine.requests.size)
    }

    @Test
    fun `a failed plan read keeps the stored plan instead of throwing`() = runTest {
        val harness = Harness(response(400, """{"error":"settings_unavailable"}"""))
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42, accountType = "free")

        assertEquals("free", harness.repository.ensurePlanLoaded())

        assertEquals("free", harness.storage.state.value.accountType)
    }

    @Test
    fun `a disconnected account reports the stored plan without a request`() = runTest {
        val harness = Harness()

        assertNull(harness.repository.ensurePlanLoaded())
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `a stop that says rewatches need a plan corrects the cached one`() = runTest {
        val harness = Harness()
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42, accountType = "pro")

        assertTrue(harness.repository.markPlanAsFree())

        assertEquals("free", harness.storage.state.value.accountType)
        assertFalse(isSimklRewatchPlanEligible(harness.storage.state.value.accountType))
        // Only the plan moves. The identity the app already knows is kept, and nothing is asked of the
        // account: the answer that said the plan no longer covers rewatches is the one being acted on.
        assertEquals("viewer", harness.storage.state.value.username)
        assertEquals(42L, harness.storage.state.value.accountId)
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `a corrected plan is read again, so a resubscription is picked up`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"viewer"},"account":{"id":42,"type":"vip"}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42, accountType = "pro")

        assertTrue(harness.repository.markPlanAsFree())
        // A plan that does not prove Pro or VIP is read again, which is where the upgrade arrives.
        assertEquals("vip", harness.repository.ensurePlanLoaded())

        assertEquals("vip", harness.storage.state.value.accountType)
    }

    @Test
    fun `a plan without rewatches already is left as it is`() = runTest {
        val harness = Harness()
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42, accountType = "free")

        assertFalse(harness.repository.markPlanAsFree())

        assertEquals("free", harness.storage.state.value.accountType)
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `a disconnected account has no plan to correct`() = runTest {
        val harness = Harness()

        assertFalse(harness.repository.markPlanAsFree())

        assertTrue(harness.engine.requests.isEmpty())
    }

    private class Harness(
        vararg responses: SimklRawHttpResponse,
        configuration: SimklApiConfiguration = SimklApiConfiguration("client-id", "nuvio", "1.0")
    ) {
        var now = 0L
        val engine = RecordingEngine(*responses)
        val storage = FakeStorage()
        val client = SimklApiClient(
            engine = engine,
            configuration = configuration,
            authorization = storage::authorization,
            onUnauthorized = { authorization ->
                storage.clearAuth(
                    error = SimklAuthError.AUTHORIZATION_REVOKED,
                    scope = authorization.scope,
                    expectedAccessToken = authorization.accessToken
                )
            },
            nowEpochMs = { now },
            sleep = { now += it },
            retryJitterMs = { 0L },
            onTokensRefreshed = { authorization, tokens ->
                storage.updateRefreshedTokens(
                    tokens = tokens,
                    scope = authorization.scope,
                    expectedAccessToken = authorization.accessToken
                )
            }
        )
        val repository = SimklAuthRepository(client, configuration, storage) { now }
    }

    private class FakeStorage : SimklAuthStorage {
        private val profiles = mutableMapOf(1 to StoredProfile())
        private val mutableState = MutableStateFlow(SimklAuthState())
        private var activeProfileId = 1
        private var generation = 0L
        override val state: StateFlow<SimklAuthState> = mutableState

        override fun currentScope() = SimklAuthScope(activeProfileId, generation)

        override fun isCurrent(scope: SimklAuthScope): Boolean = scope == currentScope()

        override fun authorization(): SimklAuthorization? {
            val profile = currentProfile()
            val token = profile.token ?: return null
            return SimklAuthorization(
                scope = currentScope(),
                accessToken = token,
                refreshToken = profile.refreshToken,
                accessTokenExpiresAtEpochMs = profile.accessTokenExpiresAtEpochMs,
                accessTokenLifetimeMs = profile.accessTokenLifetimeMs,
                refreshTokenExpiresAtEpochMs = profile.refreshTokenExpiresAtEpochMs,
                authVersion = detectSimklAuthVersion(token)
            )
        }

        override fun savePinSession(session: SimklPinSession, scope: SimklAuthScope): Boolean =
            mutate(scope) { profile ->
                profile.state = profile.state.copy(pinSession = session, error = null)
            }

        override fun clearPinSession(error: SimklAuthError?, scope: SimklAuthScope): Boolean =
            mutate(scope) { profile ->
                profile.state = profile.state.copy(pinSession = null, error = error)
            }

        override fun completePinAuthorization(
            token: String,
            scope: SimklAuthScope,
            refreshToken: String?,
            accessTokenExpiresAtEpochMs: Long?,
            accessTokenLifetimeMs: Long?,
            refreshTokenExpiresAtEpochMs: Long?,
            grantedScope: String?
        ): Boolean =
            mutate(scope) { profile ->
                val previousAccountId = if (!profile.token.isNullOrBlank()) {
                    profile.state.accountId ?: profile.state.pendingReconnectPreviousAccountId
                } else {
                    null
                }
                profile.token = token
                profile.refreshToken = refreshToken
                profile.accessTokenExpiresAtEpochMs = accessTokenExpiresAtEpochMs
                profile.accessTokenLifetimeMs = accessTokenLifetimeMs
                profile.refreshTokenExpiresAtEpochMs = refreshTokenExpiresAtEpochMs
                profile.state = SimklAuthState(
                    isAuthenticated = true,
                    authVersion = detectSimklAuthVersion(token),
                    pendingReconnectPreviousAccountId = previousAccountId,
                    pinSession = null,
                    error = null
                )
            }

        override fun updateRefreshedTokens(
            tokens: SimklRefreshedTokens,
            scope: SimklAuthScope,
            expectedAccessToken: String?
        ): Boolean {
            if (!isCurrent(scope)) return false
            val profile = currentProfile()
            if (expectedAccessToken != null && profile.token != expectedAccessToken) return false
            profile.token = tokens.accessToken
            profile.refreshToken = tokens.refreshToken
            profile.accessTokenExpiresAtEpochMs = tokens.accessTokenExpiresAtEpochMs
            profile.accessTokenLifetimeMs = tokens.accessTokenLifetimeMs ?: profile.accessTokenLifetimeMs
            profile.refreshTokenExpiresAtEpochMs = tokens.refreshTokenExpiresAtEpochMs
            profile.state = profile.state.copy(
                isAuthenticated = true,
                authVersion = detectSimklAuthVersion(tokens.accessToken),
                error = null
            )
            publish()
            return true
        }

        override fun saveIdentity(
            username: String?,
            accountId: Long?,
            accountType: String?,
            settingsActivityWatermark: String?,
            scope: SimklAuthScope
        ): Boolean = mutate(scope) { profile ->
            profile.state = profile.state.copy(
                username = username,
                accountId = accountId,
                accountType = accountType ?: profile.state.accountType,
                hasFetchedUserSettings = true,
                settingsActivityWatermark = settingsActivityWatermark
                    ?: profile.state.settingsActivityWatermark
            )
        }

        override fun recordSettingsActivityWatermark(
            watermark: String,
            scope: SimklAuthScope
        ): Boolean = mutate(scope) { profile ->
            profile.state = profile.state.copy(settingsActivityWatermark = watermark)
        }

        override fun clearPendingReconnectAccount(scope: SimklAuthScope): Boolean =
            mutate(scope) { profile ->
                profile.state = profile.state.copy(pendingReconnectPreviousAccountId = null)
            }

        override fun clearAuth(
            error: SimklAuthError?,
            scope: SimklAuthScope,
            expectedAccessToken: String?
        ): Boolean {
            if (!isCurrent(scope)) return false
            val profile = currentProfile()
            if (expectedAccessToken != null && profile.token != expectedAccessToken) return false
            profile.token = null
            profile.refreshToken = null
            profile.accessTokenExpiresAtEpochMs = null
            profile.accessTokenLifetimeMs = null
            profile.refreshTokenExpiresAtEpochMs = null
            profile.state = SimklAuthState(error = error)
            generation += 1L
            publish()
            return true
        }

        override fun removeProfile(profileId: Int) {
            profiles.remove(profileId)
            if (profileId == activeProfileId) {
                generation += 1L
                profiles[profileId] = StoredProfile()
                publish()
            }
        }

        override fun clearAllProfiles() {
            profiles.clear()
            generation += 1L
            profiles[activeProfileId] = StoredProfile()
            publish()
        }

        fun switchProfile(profileId: Int) {
            if (profileId != activeProfileId) {
                activeProfileId = profileId
                generation += 1L
            }
            profiles.getOrPut(profileId, ::StoredProfile)
            publish()
        }

        private fun currentProfile(): StoredProfile = profiles.getOrPut(activeProfileId, ::StoredProfile)

        private fun mutate(scope: SimklAuthScope, block: (StoredProfile) -> Unit): Boolean {
            if (!isCurrent(scope)) return false
            block(currentProfile())
            publish()
            return true
        }

        private fun publish() {
            mutableState.value = currentProfile().state
        }

        private data class StoredProfile(
            var token: String? = null,
            var refreshToken: String? = null,
            var accessTokenExpiresAtEpochMs: Long? = null,
            var accessTokenLifetimeMs: Long? = null,
            var refreshTokenExpiresAtEpochMs: Long? = null,
            var state: SimklAuthState = SimklAuthState()
        )
    }

    private class RecordingEngine(vararg responses: SimklRawHttpResponse) : SimklHttpEngine {
        private val responses = ArrayDeque(responses.toList())
        val requests = mutableListOf<Request>()
        var beforeResponse: ((Int) -> Unit)? = null
        var throwOnRequest: Throwable? = null

        override suspend fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String
        ): SimklRawHttpResponse {
            requests += Request(method, url, headers, body)
            beforeResponse?.invoke(requests.size)
            throwOnRequest?.let { throw it }
            return responses.removeFirst()
        }
    }

    private data class Request(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val body: String
    )

    private fun session(expiresAt: Long = 100_000L) = SimklPinSession(
        userCode = "ABCDE",
        verificationUri = "https://simkl.com/pin",
        expiresAtEpochMs = expiresAt,
        intervalSeconds = 5,
        authVersion = SimklAuthVersion.V1
    )

    private fun v2Session(
        expiresAt: Long = 100_000L,
        intervalSeconds: Int = 5
    ) = SimklPinSession(
        userCode = "BDWP-HQPK",
        verificationUri = "https://simkl.com/pin",
        verificationUriComplete = "https://simkl.com/pin?user_code=BDWP-HQPK",
        deviceCode = "DEV123",
        expiresAtEpochMs = expiresAt,
        intervalSeconds = intervalSeconds,
        authVersion = SimklAuthVersion.V2
    )

    private fun response(status: Int, body: String = "") = SimklRawHttpResponse(status, body)
}
