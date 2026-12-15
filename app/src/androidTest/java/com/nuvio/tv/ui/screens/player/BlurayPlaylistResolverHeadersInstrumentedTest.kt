package com.nuvio.tv.ui.screens.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BlurayPlaylistResolverHeadersInstrumentedTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private val receivedHeaders = CopyOnWriteArrayList<String>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverThread = thread(start = true, isDaemon = true, name = "bluray-probe-test-server") {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { conn ->
                    val reader = BufferedReader(InputStreamReader(conn.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        receivedHeaders += line
                    }
                    val body = "not-a-bluray-stream".toByteArray(Charsets.UTF_8)
                    val response = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/octet-stream\r\n")
                        append("Content-Length: ${body.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    conn.getOutputStream().apply {
                        write(response.toByteArray(Charsets.US_ASCII))
                        write(body)
                        flush()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        runCatching { serverSocket.close() }
        receivedHeaders.clear()
    }

    @Test
    fun probeHttp_withNonAsciiKoreanReferer_doesNotThrow() {
        val url = "http://127.0.0.1:${serverSocket.localPort}/stream.mp4"
        val headers = PlayerMediaSourceFactory.sanitizeHeaders(
            mapOf("Referer" to "https://example.com/video/테스트-영상/")
        )

        val result = BlurayPlaylistResolver.probeHttp(url, headers, client)

        assertNull(result)
        assertTrue(
            "Expected percent-encoded ASCII Referer header to be sent, got: $receivedHeaders",
            receivedHeaders.any {
                it.startsWith("Referer:", ignoreCase = true) &&
                    it.contains("https://example.com/video/%ED%85%8C")
            }
        )
    }

    @Test
    fun probeHttp_withNonAsciiArabicReferer_doesNotThrow() {
        val url = "http://127.0.0.1:${serverSocket.localPort}/stream.mp4"
        val headers = PlayerMediaSourceFactory.sanitizeHeaders(
            mapOf("Referer" to "https://example.com/watch/1234/فيلم-تجريبي")
        )

        val result = BlurayPlaylistResolver.probeHttp(url, headers, client)

        assertNull(result)
        assertTrue(
            "Expected percent-encoded ASCII Referer header to be sent, got: $receivedHeaders",
            receivedHeaders.any {
                it.startsWith("Referer:", ignoreCase = true) &&
                    it.contains("https://example.com/watch/1234/%D9%81")
            }
        )
    }

    @Test
    fun probeHttp_withRawInvalidHeaderBypassingSanitizer_doesNotThrow() {
        val url = "http://127.0.0.1:${serverSocket.localPort}/stream.mp4"
        val rawHeaders = mapOf(
            "Referer" to "https://example.com/watch/1234/فيلم-تجريبي",
            "X-Invalid" to "bad\u0000header"
        )

        val result = BlurayPlaylistResolver.probeHttp(url, rawHeaders, client)

        assertNull(result)
    }
}
