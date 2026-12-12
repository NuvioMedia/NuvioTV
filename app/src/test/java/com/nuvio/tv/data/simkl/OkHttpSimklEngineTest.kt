package com.nuvio.tv.data.simkl

import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OkHttpSimklEngineTest {
    @Test
    fun `documented bootstrap payloads above eight MiB are accepted`() {
        val payloadSize = 8 * 1024 * 1024 + 1
        val source = Buffer().write(ByteArray(payloadSize) { 'a'.code.toByte() })

        val body = readSimklResponseBody(source, payloadSize.toLong())

        assertEquals(payloadSize, body.length)
        assertTrue(SIMKL_MAX_RESPONSE_BODY_BYTES > payloadSize)
    }

    @Test
    fun `declared oversized responses are rejected before reading`() {
        val source = Buffer().writeUtf8("unread")

        assertThrows(IOException::class.java) {
            readSimklResponseBody(
                source = source,
                contentLength = 1_025L,
                maxResponseBodyBytes = 1_024L
            )
        }

        assertEquals("unread", source.readUtf8())
    }

    @Test
    fun `unknown length responses are bounded while streaming`() {
        val source = Buffer().write(ByteArray(1_025))

        assertThrows(IOException::class.java) {
            readSimklResponseBody(
                source = source,
                contentLength = -1L,
                maxResponseBodyBytes = 1_024L
            )
        }
    }

    @Test
    fun `coroutine timeout cancels an in flight okhttp call promptly`(): Unit = runBlocking {
        ServerSocket(0).use { server ->
            val acceptThread = Thread {
                runCatching {
                    server.accept().use {
                        Thread.sleep(5_000L)
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
            val engine = OkHttpSimklEngine(client)

            val startedAt = System.nanoTime()
            val result = withTimeoutOrNull(150L) {
                engine.execute(
                    method = SimklHttpMethod.POST.name,
                    url = "http://127.0.0.1:${server.localPort}/oauth2/revoke",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = "{}"
                )
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

            assertNull(result)
            assertTrue("Expected cancellation well below OkHttp 30s timeout, took ${elapsedMs}ms", elapsedMs < 3_000L)
            acceptThread.interrupt()
            client.dispatcher.executorService.shutdownNow()
        }
    }
}
