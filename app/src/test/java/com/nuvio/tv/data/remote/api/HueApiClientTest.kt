package com.nuvio.tv.data.remote.api

import com.nuvio.tv.domain.model.HueScene
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class HueApiClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `pair posts the Nuvio device type and returns the application key`() = runTest {
        server.enqueue(
            jsonResponse("""[{"success":{"username":"app-key","clientkey":"client-key"}}]""")
        )

        val attempt = client().pair(baseUrl())

        assertEquals(HuePairAttempt.Paired("app-key"), attempt)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"devicetype\":\"nuvio_tv#android_tv\""))
        assertTrue(body.contains("\"generateclientkey\":true"))
    }

    @Test
    fun `pair maps link button not pressed to a retryable outcome`() = runTest {
        server.enqueue(
            jsonResponse("""[{"error":{"type":101,"description":"link button not pressed"}}]""")
        )

        assertEquals(HuePairAttempt.LinkButtonNotPressed, client().pair(baseUrl()))
    }

    @Test
    fun `pair maps other bridge errors to failed with a reason`() = runTest {
        server.enqueue(
            jsonResponse("""[{"error":{"type":7,"description":"invalid value"}}]""")
        )

        assertEquals(HuePairAttempt.Failed("invalid value"), client().pair(baseUrl()))
    }

    @Test
    fun `fetch scene snapshot groups scenes by room and zone and sorts them`() = runTest {
        server.enqueue(
            jsonResponse(
                """
                {
                  "errors": [],
                  "data": [
                    {"id":"s2","metadata":{"name":"Movie Night"},"group":{"rid":"room-1","rtype":"room"}},
                    {"id":"s1","metadata":{"name":"Bright"},"group":{"rid":"zone-1","rtype":"zone"}},
                    {"id":"s3","metadata":{"name":"No area"}}
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(jsonResponse("""{"errors":[],"data":[{"id":"room-1","metadata":{"name":"Living Room"}}]}"""))
        server.enqueue(jsonResponse("""{"errors":[],"data":[{"id":"zone-1","metadata":{"name":"Downstairs"}}]}"""))

        val scenes = client().fetchSceneSnapshot(baseUrl(), "app-key")

        assertEquals(
            listOf(
                HueScene(id = "s1", name = "Bright", areaName = "Downstairs", areaType = "zone"),
                HueScene(id = "s2", name = "Movie Night", areaName = "Living Room", areaType = "room"),
                HueScene(id = "s3", name = "No area", areaName = "Other", areaType = "")
            ),
            scenes
        )
        val sceneRequest = server.takeRequest()
        assertEquals("/clip/v2/resource/scene", sceneRequest.path)
        assertEquals("app-key", sceneRequest.getHeader("hue-application-key"))
        assertEquals("/clip/v2/resource/room", server.takeRequest().path)
        assertEquals("/clip/v2/resource/zone", server.takeRequest().path)
    }

    @Test
    fun `fetch scene snapshot keeps scenes when area lookups fail`() = runTest {
        server.enqueue(
            jsonResponse(
                """{"errors":[],"data":[{"id":"s1","metadata":{"name":"Bright"},"group":{"rid":"zone-1","rtype":"zone"}}]}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"errors":[{"description":"boom"}]}"""))
        server.enqueue(jsonResponse("""{"errors":[],"data":[{"id":"zone-1","metadata":{"name":"Downstairs"}}]}"""))

        val scenes = client().fetchSceneSnapshot(baseUrl(), "app-key")

        assertEquals(
            listOf(HueScene(id = "s1", name = "Bright", areaName = "Downstairs", areaType = "zone")),
            scenes
        )
    }

    @Test
    fun `fetch scene snapshot surfaces an unauthorized bridge`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"errors":[{"description":"unauthorized"}]}""")
        )

        val error = assertFailsWith<HueApiException> {
            client().fetchSceneSnapshot(baseUrl(), "wrong-key")
        }

        assertEquals(401, error.statusCode)
        assertEquals(listOf("unauthorized"), error.errors)
    }

    @Test
    fun `fetch sunset reads the configured bridge local time`() = runTest {
        server.enqueue(
            jsonResponse(
                """{"errors":[],"data":[{"is_configured":true,"sun_today":{"sunset_time":"18:42:17"}}]}"""
            )
        )

        val sunset = client().fetchSunsetMinutes(baseUrl(), "app-key")

        assertEquals(18 * 60 + 42, sunset)
        val request = server.takeRequest()
        assertEquals("/clip/v2/resource/geolocation", request.path)
        assertEquals("app-key", request.getHeader("hue-application-key"))
    }

    @Test
    fun `fetch sunset returns null when unconfigured missing or malformed`() = runTest {
        server.enqueue(
            jsonResponse(
                """{"errors":[],"data":[{"is_configured":false,"sun_today":{"sunset_time":"18:42:00"}}]}"""
            )
        )
        assertNull(client().fetchSunsetMinutes(baseUrl(), "app-key"))

        server.enqueue(jsonResponse("""{"errors":[],"data":[{"is_configured":true}]}"""))
        assertNull(client().fetchSunsetMinutes(baseUrl(), "app-key"))

        server.enqueue(
            jsonResponse(
                """{"errors":[],"data":[{"is_configured":true,"sun_today":{"sunset_time":"25:99:00"}}]}"""
            )
        )
        assertNull(client().fetchSunsetMinutes(baseUrl(), "app-key"))
    }

    @Test
    fun `hue clock parser accepts seconds optional and rejects invalid times`() {
        assertEquals(18 * 60 + 42, parseHueClockMinutes("18:42:17"))
        assertEquals(18 * 60 + 42, parseHueClockMinutes("18:42"))
        assertEquals(0, parseHueClockMinutes("00:00:00"))
        assertEquals(23 * 60 + 59, parseHueClockMinutes("23:59:59"))
        assertNull(parseHueClockMinutes("24:00:00"))
        assertNull(parseHueClockMinutes("12:60:00"))
        assertNull(parseHueClockMinutes("12:30:60"))
        assertNull(parseHueClockMinutes(""))
        assertNull(parseHueClockMinutes(null))
    }

    @Test
    fun `recall scene sends active action with the configured transition in milliseconds`() = runTest {
        server.enqueue(jsonResponse("""{"errors":[],"data":[{"rid":"scene-1","rtype":"scene"}]}"""))

        client().recallScene(
            baseUrl = baseUrl(),
            appKey = "app-key",
            sceneId = "scene-1",
            durationMs = 2500
        )

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/clip/v2/resource/scene/scene-1", request.path)
        assertEquals("app-key", request.getHeader("hue-application-key"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"recall\""))
        assertTrue(body.contains("\"action\":\"active\""))
        assertTrue(body.contains("\"duration\":2500"))
    }

    @Test
    fun `recall scene maps 404 and body errors to HueApiException`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"errors":[{"description":"not found"}]}""")
        )
        val notFound = assertFailsWith<HueApiException> {
            client().recallScene(baseUrl(), "app-key", "missing", 1000)
        }
        assertEquals(404, notFound.statusCode)
        assertEquals(listOf("not found"), notFound.errors)

        server.enqueue(jsonResponse("""{"errors":[{"description":"schema validation"}]}"""))
        val bodyError = assertFailsWith<HueApiException> {
            client().recallScene(baseUrl(), "app-key", "scene-1", 1000)
        }
        assertEquals(listOf("schema validation"), bodyError.errors)
    }

    @Test
    fun `recall scene retries 429 and 503 busy responses`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "0")
                .setBody("""{"errors":[{"description":"busy"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"errors":[{"description":"unavailable"}]}""")
        )
        server.enqueue(jsonResponse("""{"errors":[],"data":[{"rid":"scene-1","rtype":"scene"}]}"""))

        client().recallScene(
            baseUrl = baseUrl(),
            appKey = "app-key",
            sceneId = "scene-1",
            durationMs = 1000
        )

        assertEquals(3, server.requestCount)
    }

    private fun client(): HueApiClient {
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        return HueApiClient(
            localClient = OkHttpClient(),
            discoveryClient = OkHttpClient(),
            moshi = moshi
        )
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun jsonResponse(body: String): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody(body)
}
