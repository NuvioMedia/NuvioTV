package com.nuvio.tv.data.simkl

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SimklApiClientTest {
    @Test
    fun `response classification retries only transient statuses`() {
        assertEquals(SimklResponseAction.SUCCESS, classifySimklResponse(200))
        assertEquals(SimklResponseAction.REAUTHENTICATE, classifySimklResponse(401))
        assertEquals(SimklResponseAction.RETRY, classifySimklResponse(429))
        assertEquals(SimklResponseAction.RETRY, classifySimklResponse(500))
        assertEquals(SimklResponseAction.RETRY, classifySimklResponse(502))
        assertEquals(SimklResponseAction.RETRY, classifySimklResponse(503))
        assertEquals(SimklResponseAction.FAIL, classifySimklResponse(400))
        assertEquals(SimklResponseAction.FAIL, classifySimklResponse(409))
        assertEquals(SimklResponseAction.SOFT_SUCCESS, classifySimklResponse(409, true))
    }

    @Test
    fun `retry schedule is exponential bounded and honors retry after`() {
        assertEquals(1_000L, retryDelayMs(0, null, 0))
        assertEquals(2_000L, retryDelayMs(1, null, 0))
        assertEquals(4_000L, retryDelayMs(2, null, 0))
        assertEquals(8_000L, retryDelayMs(3, null, 0))
        assertEquals(16_000L, retryDelayMs(4, null, 0))
        assertEquals(30_250L, retryDelayMs(0, "30", 250))
        assertEquals(60_000L, retryDelayMs(0, "120", 1_000))
    }

    @Test
    fun `required metadata and headers cannot be overridden`() = runBlocking {
        val engine = RecordingEngine(response(200))
        val harness = Harness(engine)

        harness.client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.GET,
                path = "/sync/activities",
                query = mapOf(
                    "client_id" to "spoofed",
                    "app-name" to "spoofed",
                    "app-version" to "spoofed"
                )
            )
        )

        val request = engine.requests.single()
        assertFalse("spoofed" in request.url)
        assertTrue("client_id=client-id" in request.url)
        assertTrue("app-name=nuvio" in request.url)
        assertTrue("app-version=1.0" in request.url)
        assertEquals("Bearer token", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Accept"])
        assertEquals("NuvioTV/1.0", request.headers["User-Agent"])
    }

    @Test
    fun `bodyless post has json content type and empty payload`() = runBlocking {
        val engine = RecordingEngine(response(200))
        val harness = Harness(engine)

        harness.client.execute(SimklApiRequest(SimklHttpMethod.POST, "/users/settings"))

        val request = engine.requests.single()
        assertEquals("", request.body)
        assertEquals("application/json", request.headers["Content-Type"])
    }

    @Test
    fun `sync diagnostics omit body and query values`() {
        val body = """{"movies":[{"movie":{"title":"Private title"}}]}"""
        val request = SimklApiRequest(
            method = SimklHttpMethod.GET,
            path = "/sync/all-items/",
            query = mapOf("date_from" to "2026-07-22T08:48:07Z")
        )

        val message = simklSyncResponseLogMessage(
            request,
            response(200, body, mapOf("Content-Type" to "application/json")),
            1
        )

        assertTrue("queryKeys=[date_from]" in message)
        assertTrue("bodyChars=${body.length}" in message)
        assertFalse("Private title" in message)
        assertFalse("2026-07-22T08:48:07Z" in message)
    }

    @Test
    fun `authenticated calls are serialized at method rate limits`() = runBlocking {
        val engine = RecordingEngine(response(200), response(200), response(200), response(200))
        val harness = Harness(engine)

        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/one"))
        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/two"))
        harness.client.execute(SimklApiRequest(SimklHttpMethod.POST, "/three"))
        harness.client.execute(SimklApiRequest(SimklHttpMethod.POST, "/four"))

        assertEquals(listOf(100L, 1_000L), harness.sleeps)
        assertEquals(listOf(0L, 100L, 100L, 1_100L), engine.requests.map { it.atEpochMs })
    }

    @Test
    fun `post cooldown starts after the previous response completes`() = runBlocking {
        val engine = RecordingEngine(response(200), response(200))
        val harness = Harness(engine, responseDurationMs = 400L)

        harness.client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/oauth/token",
                requiresAuthentication = false,
                retryPolicy = SimklRetryPolicy.NEVER
            )
        )
        harness.client.execute(SimklApiRequest(SimklHttpMethod.POST, "/users/settings"))

        assertEquals(listOf(1_000L), harness.sleeps)
        assertEquals(listOf(0L, 1_400L), engine.requests.map { it.atEpochMs })
    }

    @Test
    fun `transient errors retry while deterministic errors do not`() = runBlocking {
        val transientEngine = RecordingEngine(response(503), response(502), response(200))
        val transientHarness = Harness(transientEngine)

        transientHarness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/retry"))

        assertEquals(listOf(1_000L, 2_000L), transientHarness.sleeps)
        assertEquals(3, transientEngine.requests.size)

        val invalidEngine = RecordingEngine(response(400, """{"error":"wrong_parameter"}"""))
        val invalidHarness = Harness(invalidEngine)
        val error = assertThrows(SimklApiException::class.java) {
            runBlocking { invalidHarness.client.execute(SimklApiRequest(SimklHttpMethod.POST, "/bad")) }
        }
        assertEquals("wrong_parameter", error.errorCode)
        assertEquals(1, invalidEngine.requests.size)
    }

    @Test
    fun `transient errors stop after five attempts`() {
        val engine = RecordingEngine(*Array(6) { response(503) })
        val harness = Harness(engine)

        assertThrows(SimklApiException::class.java) {
            runBlocking { harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/unavailable")) }
        }

        assertEquals(5, engine.requests.size)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), harness.sleeps)
    }

    @Test
    fun `sync write lock retries once and scrobble never replays`() = runBlocking {
        val lockedEngine = RecordingEngine(
            response(400, """{"error":"rate_limit"}"""),
            response(200)
        )
        val lockedHarness = Harness(lockedEngine)

        lockedHarness.client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/sync/history",
                retryPolicy = SimklRetryPolicy.SYNC_WRITE
            )
        )

        assertEquals(2, lockedEngine.requests.size)
        assertEquals(listOf(3_000L), lockedHarness.sleeps)

        val scrobbleEngine = RecordingEngine(response(503), response(200))
        val scrobbleHarness = Harness(scrobbleEngine)
        assertThrows(SimklApiException::class.java) {
            runBlocking {
                scrobbleHarness.client.execute(
                    SimklApiRequest(
                        method = SimklHttpMethod.POST,
                        path = "/scrobble/start",
                        retryPolicy = SimklRetryPolicy.NEVER
                    )
                )
            }
        }
        assertEquals(1, scrobbleEngine.requests.size)
    }

    @Test
    fun `unauthenticated requests preserve sessions and duplicate stop is soft success`() = runBlocking {
        val unauthorizedEngine = RecordingEngine(response(401))
        val unauthorizedHarness = Harness(unauthorizedEngine)
        assertThrows(SimklApiException::class.java) {
            runBlocking {
                unauthorizedHarness.client.execute(
                    SimklApiRequest(
                        method = SimklHttpMethod.GET,
                        path = "/oauth/pin",
                        requiresAuthentication = false
                    )
                )
            }
        }
        assertFalse(unauthorizedHarness.wasUnauthorized)

        val conflictEngine = RecordingEngine(response(409))
        val conflictHarness = Harness(conflictEngine)
        val result = conflictHarness.client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/scrobble/stop",
                retryPolicy = SimklRetryPolicy.NEVER,
                scrobbleStopConflictIsSuccess = true
            )
        )
        assertTrue(result.isSoftSuccess)
    }

    @Test
    fun `dual client selects matching client id for v1 v2 and public requests`() = runBlocking {
        val engine = RecordingEngine(response(200), response(200), response(200))
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )

        harness.currentAuth = testSimklAuthorization(token = "legacy-v1-hex-token")
        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"))

        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_v2token",
            refreshToken = "simkl_rt_v2refresh",
            accessTokenExpiresAtEpochMs = 10L * 24L * 60L * 60L * 1_000L
        )
        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"))

        harness.client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.GET,
                path = "/movies/53536",
                requiresAuthentication = false
            )
        )

        assertTrue("client_id=v1-client" in engine.requests[0].url)
        assertTrue("client_id=v2-client" in engine.requests[1].url)
        assertTrue("client_id=v2-client" in engine.requests[2].url)
    }

    @Test
    fun `v2 token refuses to fall back to v1 client id when v2 client id is missing`() {
        val engine = RecordingEngine(response(200))
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "")
        )
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_v2token",
            refreshToken = "simkl_rt_v2refresh"
        )

        val error = assertThrows(SimklApiException::class.java) {
            runBlocking { harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities")) }
        }

        assertEquals("missing_client_id", error.errorCode)
        assertTrue(engine.requests.isEmpty())
        assertFalse(harness.wasUnauthorized)
    }

    @Test
    fun `v2 request proactively refreshes access token within 24 hours of expiry`() = runBlocking {
        val engine = RecordingEngine(
            response(
                200,
                """{"access_token":"simkl_at_fresh","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_same","scope":"media:read media:write"}"""
            ),
            response(200, """{"ok":true}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        val now = 10_000_000L
        harness.now = now
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_old",
            refreshToken = "simkl_rt_same",
            accessTokenExpiresAtEpochMs = now + 12L * 60L * 60L * 1_000L
        )

        val result = harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"))

        assertEquals(200, result.status)
        assertEquals(2, engine.requests.size)
        assertTrue("/oauth2/token" in engine.requests[0].url)
        assertTrue("client_id=v2-client" in engine.requests[0].url)
        assertTrue(""""grant_type":"refresh_token"""" in engine.requests[0].body)
        assertTrue(""""refresh_token":"simkl_rt_same"""" in engine.requests[0].body)
        assertEquals("Bearer simkl_at_fresh", engine.requests[1].headers["Authorization"])
        assertEquals("simkl_at_fresh", harness.currentAuth?.accessToken)
        assertEquals("simkl_rt_same", harness.currentAuth?.refreshToken)
        assertEquals(now + SIMKL_V2_REFRESH_TOKEN_LIFETIME_MS, harness.currentAuth?.refreshTokenExpiresAtEpochMs)
    }

    @Test
    fun `v2 reactive 401 refreshes once and retries even with retry policy never`() = runBlocking {
        val engine = RecordingEngine(
            response(401, """{"error":"invalid_token"}"""),
            response(
                200,
                """{"access_token":"simkl_at_refreshed","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_same","scope":"media:read media:write"}"""
            ),
            response(200, """{"action":"scrobble"}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_expired",
            refreshToken = "simkl_rt_same"
        )

        val result = harness.client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/scrobble/stop",
                retryPolicy = SimklRetryPolicy.NEVER
            )
        )

        assertEquals(200, result.status)
        assertFalse(harness.wasUnauthorized)
        assertEquals(3, engine.requests.size)
        assertEquals("Bearer simkl_at_expired", engine.requests[0].headers["Authorization"])
        assertTrue("/oauth2/token" in engine.requests[1].url)
        assertEquals("Bearer simkl_at_refreshed", engine.requests[2].headers["Authorization"])
    }

    @Test
    fun `v2 permanent invalid grant on refresh revokes auth while transient failure preserves it`() = runBlocking {
        val revokedEngine = RecordingEngine(
            response(401),
            response(400, """{"error":"invalid_grant","error_description":"Refresh token revoked"}""")
        )
        val revokedHarness = Harness(
            engine = revokedEngine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        revokedHarness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_expired",
            refreshToken = "simkl_rt_revoked"
        )
        val revokedError = assertThrows(SimklApiException::class.java) {
            runBlocking { revokedHarness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities")) }
        }
        assertEquals("invalid_grant", revokedError.errorCode)
        assertTrue(revokedHarness.wasUnauthorized)

        val transientEngine = RecordingEngine(
            response(401),
            response(503, """{"error":"server_error"}""")
        )
        val transientHarness = Harness(
            engine = transientEngine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        transientHarness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_expired",
            refreshToken = "simkl_rt_valid"
        )
        assertThrows(SimklApiException::class.java) {
            runBlocking { transientHarness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities")) }
        }
        assertFalse(transientHarness.wasUnauthorized)
    }

    @Test
    fun `v2 proactive refresh transient error falls back to unexpired token`() = runBlocking {
        val engine = RecordingEngine(
            response(503),
            response(200, """{"ok":true}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        val now = 10_000_000L
        harness.now = now
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_still_valid",
            refreshToken = "simkl_rt_valid",
            accessTokenExpiresAtEpochMs = now + 6L * 60L * 60L * 1_000L
        )

        val result = harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"))

        assertEquals(200, result.status)
        assertFalse(harness.wasUnauthorized)
        assertEquals("Bearer simkl_at_still_valid", engine.requests[1].headers["Authorization"])
    }

    @Test
    fun `v2 user_token_required does not refresh or revoke authorization`() {
        val engine = RecordingEngine(
            response(401, """{"error":"user_token_required","code":401,"message":"Token required"}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_valid",
            refreshToken = "simkl_rt_valid"
        )

        val error = assertThrows(SimklApiException::class.java) {
            runBlocking { harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/search/movie")) }
        }

        assertEquals("user_token_required", error.errorCode)
        assertEquals(1, engine.requests.size)
        assertFalse(harness.wasUnauthorized)
    }

    @Test
    fun `v1 401 revokes authorization even if response carries user_token_required`() {
        val engine = RecordingEngine(
            response(401, """{"error":"user_token_required","code":401}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("v1-client", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        harness.currentAuth = testSimklAuthorization(token = "legacy-v1-token")

        assertThrows(SimklApiException::class.java) {
            runBlocking { harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities")) }
        }

        assertTrue(harness.wasUnauthorized)
    }

    @Test
    fun `v2 proactive refresh lead time scales down for short token lifetimes`() = runBlocking {
        val engine = RecordingEngine(response(200, """{"ok":true}"""))
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        val now = 10_000_000L
        val lifetimeMs = 12L * 60L * 60L * 1_000L
        harness.now = now
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_short_lived",
            refreshToken = "simkl_rt_valid",
            accessTokenExpiresAtEpochMs = now + 10L * 60L * 60L * 1_000L,
            accessTokenLifetimeMs = lifetimeMs
        )

        val result = harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"))

        assertEquals(200, result.status)
        assertEquals(1, engine.requests.size)
        assertTrue("/sync/activities" in engine.requests.single().url)
    }

    @Test
    fun `v2 proactive refresh backs off after 503 so consecutive requests send only one refresh post`() = runBlocking {
        val engine = RecordingEngine(
            response(503, """{"error":"server_error"}"""),
            response(200, """{"ok":1}"""),
            response(200, """{"ok":2}"""),
            response(
                200,
                """{"access_token":"simkl_at_recovered","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_valid","scope":"media:read media:write"}"""
            ),
            response(200, """{"ok":3}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        val now = 10_000_000L
        harness.now = now
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_expiring",
            refreshToken = "simkl_rt_valid",
            accessTokenExpiresAtEpochMs = now + 12L * 60L * 60L * 1_000L
        )

        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"))
        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/all-items/movies"))

        assertEquals(3, engine.requests.size)
        assertEquals(1, engine.requests.count { "/oauth2/token" in it.url })
        assertEquals("Bearer simkl_at_expiring", engine.requests[1].headers["Authorization"])
        assertEquals("Bearer simkl_at_expiring", engine.requests[2].headers["Authorization"])

        // Once the 1-minute backoff window passes, the next request retries proactive refresh.
        harness.now += 61_000L
        harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/playback"))

        assertEquals(5, engine.requests.size)
        assertEquals(2, engine.requests.count { "/oauth2/token" in it.url })
        assertEquals("Bearer simkl_at_recovered", engine.requests[4].headers["Authorization"])
    }

    @Test
    fun `v2 expired token fails fast during active refresh backoff without repeating refresh post`() {
        val engine = RecordingEngine(
            response(401, """{"error":"invalid_client","error_description":"Unknown client"}""")
        )
        val harness = Harness(
            engine = engine,
            configuration = SimklApiConfiguration("", "nuvio", "1.0", v2ClientId = "v2-client")
        )
        val now = 20_000_000L
        harness.now = now
        harness.currentAuth = SimklAuthorization(
            scope = SimklAuthScope(1, 0L),
            accessToken = "simkl_at_expired",
            refreshToken = "simkl_rt_valid",
            accessTokenExpiresAtEpochMs = now - 1_000L
        )

        val firstError = assertThrows(SimklApiException::class.java) {
            runBlocking { harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/activities")) }
        }
        val secondError = assertThrows(SimklApiException::class.java) {
            runBlocking { harness.client.execute(SimklApiRequest(SimklHttpMethod.GET, "/sync/playback")) }
        }

        assertEquals("invalid_client", firstError.errorCode)
        assertEquals("invalid_client", secondError.errorCode)
        assertEquals(1, engine.requests.size)
        assertFalse(harness.wasUnauthorized)
    }

    private class Harness(
        engine: RecordingEngine,
        responseDurationMs: Long = 0L,
        configuration: SimklApiConfiguration = SimklApiConfiguration("client-id", "nuvio", "1.0")
    ) {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        var wasUnauthorized = false
        var currentAuth: SimklAuthorization? = testSimklAuthorization()
        val client = SimklApiClient(
            engine = engine.also {
                it.now = { now }
                it.onResponse = { now += responseDurationMs }
            },
            configuration = configuration,
            authorization = { currentAuth },
            onUnauthorized = { wasUnauthorized = true },
            nowEpochMs = { now },
            sleep = { delay -> sleeps += delay; now += delay },
            retryJitterMs = { 0L },
            onTokensRefreshed = { previous, tokens ->
                if (currentAuth?.scope != previous.scope || currentAuth?.accessToken != previous.accessToken) {
                    false
                } else {
                    currentAuth = previous.copy(
                        accessToken = tokens.accessToken,
                        refreshToken = tokens.refreshToken,
                        accessTokenExpiresAtEpochMs = tokens.accessTokenExpiresAtEpochMs,
                        accessTokenLifetimeMs = tokens.accessTokenLifetimeMs ?: previous.accessTokenLifetimeMs,
                        refreshTokenExpiresAtEpochMs = tokens.refreshTokenExpiresAtEpochMs,
                        authVersion = detectSimklAuthVersion(tokens.accessToken)
                    )
                    true
                }
            }
        )
    }

    private class RecordingEngine(vararg responses: SimklRawHttpResponse) : SimklHttpEngine {
        val responses = ArrayDeque(responses.toList())
        val requests = mutableListOf<RecordedRequest>()
        var now: () -> Long = { 0L }
        var onResponse: () -> Unit = {}

        override suspend fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String
        ): SimklRawHttpResponse {
            requests += RecordedRequest(method, url, headers, body, now())
            return responses.removeFirst().also { onResponse() }
        }
    }

    private data class RecordedRequest(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val body: String,
        val atEpochMs: Long
    )

    private fun response(
        status: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ) = SimklRawHttpResponse(status, body, headers)
}
