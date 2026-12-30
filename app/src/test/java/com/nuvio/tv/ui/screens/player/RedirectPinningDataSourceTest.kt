package com.nuvio.tv.ui.screens.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.ByteBufferDataReader
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

class RedirectPinningDataSourceTest {

    private val file = ByteArray(600 * 1024) { (it * 31 + 7).toByte() }
    private val server = MockWebServer()

    private val redirectorHits = AtomicInteger(0)
    private val cdnHits = AtomicInteger(0)

    @Volatile private var redirectTarget: String? = "/cdn-v1/movie.mkv"
    @Volatile private var failPathPrefix: String? = null
    @Volatile private var failStatusCode: Int = 403

    private fun uriOf(url: String): Uri = mockk(relaxed = true) {
        every { this@mockk.toString() } returns url
        every { host } returns url.substringAfter("://").substringBefore('/').substringBefore(':')
        every { path } returns "/" + url.substringAfter("://").substringAfter('/', "")
        every { getQueryParameter(any()) } returns null
    }

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers { uriOf(firstArg()) }
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val target = redirectTarget
                if (path.startsWith("/play") && target != null) {
                    redirectorHits.incrementAndGet()
                    return MockResponse().setResponseCode(302).setHeader("Location", target)
                }
                if (path == "/subtitle") {
                    return MockResponse().setResponseCode(302).setHeader("Location", "/cdn/subtitle.srt")
                }
                val failPrefix = failPathPrefix
                if (failPrefix != null && path.startsWith(failPrefix)) {
                    return MockResponse().setResponseCode(failStatusCode)
                }
                cdnHits.incrementAndGet()
                return serveFile(request.getHeader("Range"))
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        unmockkStatic(Log::class)
        unmockkStatic(Uri::class)
    }

    private fun serveFile(range: String?): MockResponse {
        if (range == null) return MockResponse().setResponseCode(200).setBody(Buffer().write(file))
        val (from, to) = range.removePrefix("bytes=").split("-").let { parts ->
            val start = parts[0].toInt()
            val end = parts.getOrNull(1)?.toIntOrNull() ?: (file.size - 1)
            start to minOf(end, file.size - 1)
        }
        return MockResponse().setResponseCode(206)
            .setHeader("Accept-Ranges", "bytes")
            .setHeader("Content-Range", "bytes $from-$to/${file.size}")
            .setBody(Buffer().write(file, from, to - from + 1))
    }

    private fun url(path: String) = server.url(path).toString()

    private fun pinningFactory(
        upstream: DataSource.Factory = OkHttpDataSource.Factory(OkHttpClient()),
        requestedUrl: String = url("/play"),
        headers: Map<String, String> = emptyMap()
    ) = RedirectPinningDataSource.Factory(upstream, requestedUrl, headers)

    private fun readRange(
        factory: DataSource.Factory,
        path: String = "/play",
        position: Long = 0L,
        length: Long = C.LENGTH_UNSET.toLong()
    ): ByteArray {
        val source = factory.createDataSource()
        val spec = DataSpec.Builder()
            .setUri(uriOf(url(path)))
            .setPosition(position)
            .setLength(length)
            .build()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        try {
            source.open(spec)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    @Test
    fun `subsequent range opens skip the redirector and go straight to pinned target`() {
        val factory = pinningFactory()

        // Open 1: MKV header at 0
        val header = readRange(factory, position = 0L, length = 16L * 1024L)
        assertArrayEquals(file.copyOfRange(0, 16 * 1024), header)
        assertEquals(1, redirectorHits.get())
        assertEquals(1, cdnHits.get())

        // Open 2: MKV Cues near EOF
        val cuesStart = 500 * 1024
        val cues = readRange(factory, position = cuesStart.toLong())
        assertArrayEquals(file.copyOfRange(cuesStart, file.size), cues)
        assertEquals(1, redirectorHits.get())
        assertEquals(2, cdnHits.get())

        // Open 3: resume seek mid-file
        val resumeStart = 200 * 1024
        val resume = readRange(factory, position = resumeStart.toLong(), length = 32L * 1024L)
        assertArrayEquals(file.copyOfRange(resumeStart, resumeStart + 32 * 1024), resume)
        assertEquals(1, redirectorHits.get())
        assertEquals(3, cdnHits.get())
    }

    @Test
    fun `expired pinned target clears pin, falls back to redirector, and repins new target`() {
        val factory = pinningFactory()

        readRange(factory, position = 0L, length = 16L * 1024L)
        assertEquals(1, redirectorHits.get())

        // Simulate signed CDN token expiring on v1 and redirector issuing v2
        failPathPrefix = "/cdn-v1"
        failStatusCode = 403
        redirectTarget = "/cdn-v2/movie.mkv"

        val resumeStart = 300 * 1024
        val dataAfterFallback = readRange(factory, position = resumeStart.toLong())
        assertArrayEquals(file.copyOfRange(resumeStart, file.size), dataAfterFallback)
        assertEquals(2, redirectorHits.get())

        // Subsequent open uses newly pinned v2 without hitting redirector again
        readRange(factory, position = 100L * 1024L, length = 8L * 1024L)
        assertEquals(2, redirectorHits.get())
    }

    @Test
    fun `reporting layer above pinning layer reports initial redirect and new fallback target`() {
        val reported = mutableListOf<String>()
        val factory = RedirectReportingDataSource.Factory(
            pinningFactory(),
            url("/play")
        ) { resolvedUrl -> reported += resolvedUrl }

        readRange(factory, position = 0L, length = 8L * 1024L)
        readRange(factory, position = 400L * 1024L, length = 8L * 1024L)
        assertEquals(listOf(url("/cdn-v1/movie.mkv")), reported)
        assertEquals(1, redirectorHits.get())

        failPathPrefix = "/cdn-v1"
        failStatusCode = 410
        redirectTarget = "/cdn-v2/movie.mkv"

        readRange(factory, position = 200L * 1024L, length = 8L * 1024L)
        assertEquals(listOf(url("/cdn-v1/movie.mkv"), url("/cdn-v2/movie.mkv")), reported)
        assertEquals(2, redirectorHits.get())
    }

    @Test
    fun `cancellation preserves pin and does not retry redirector`() {
        val openedUris = mutableListOf<String>()
        val failNextWithCancel = AtomicInteger(0)
        val requested = "https://redirector.example.test/play"
        val resolved = "https://cdn.example.test/movie.mkv"

        val fakeUpstream = DataSource.Factory {
            object : DataSource {
                private var currentUri: Uri? = null
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long {
                    val uriStr = dataSpec.uri.toString()
                    openedUris += uriStr
                    if (failNextWithCancel.getAndSet(0) == 1) {
                        throw HttpDataSource.HttpDataSourceException(
                            InterruptedIOException("canceled"),
                            dataSpec,
                            HttpDataSource.HttpDataSourceException.TYPE_OPEN
                        )
                    }
                    currentUri = if (uriStr == requested) uriOf(resolved) else dataSpec.uri
                    return 100L
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
                override fun getUri(): Uri? = currentUri
                override fun close() = Unit
            }
        }

        val factory = RedirectPinningDataSource.Factory(fakeUpstream, requested)

        // Open 1 pins resolved URL
        factory.createDataSource().open(DataSpec.Builder().setUri(uriOf(requested)).build())

        // Open 2 is canceled by ExoPlayer (e.g. immediate seek to resume position)
        failNextWithCancel.set(1)
        try {
            factory.createDataSource().open(DataSpec.Builder().setUri(uriOf(requested)).setPosition(11583L).build())
            fail("Expected cancellation exception")
        } catch (_: HttpDataSource.HttpDataSourceException) {
            // Expected
        }

        // Open 3 must still use pinned URL directly
        factory.createDataSource().open(DataSpec.Builder().setUri(uriOf(requested)).setPosition(50000L).build())

        assertEquals(listOf(requested, resolved, resolved), openedUris)
    }

    @Test
    fun `socket timeout is not treated as cancellation and falls back to redirector`() {
        assertFalse(RedirectPinningDataSource.isOpenCancellation(SocketTimeoutException("read timed out")))
        assertTrue(RedirectPinningDataSource.isOpenCancellation(InterruptedIOException("canceled")))
        assertTrue(RedirectPinningDataSource.isOpenCancellation(IOException("Canceled")))

        val openedUris = mutableListOf<String>()
        val failNextWithTimeout = AtomicInteger(0)
        val requested = "https://redirector.example.test/play"
        val resolvedV1 = "https://cdn1.example.test/movie.mkv"
        val resolvedV2 = "https://cdn2.example.test/movie.mkv"
        var currentResolved = resolvedV1

        val fakeUpstream = DataSource.Factory {
            object : DataSource {
                private var currentUri: Uri? = null
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long {
                    val uriStr = dataSpec.uri.toString()
                    openedUris += uriStr
                    if (failNextWithTimeout.getAndSet(0) == 1) {
                        throw HttpDataSource.HttpDataSourceException(
                            SocketTimeoutException("timeout"),
                            dataSpec,
                            HttpDataSource.HttpDataSourceException.TYPE_OPEN
                        )
                    }
                    currentUri = if (uriStr == requested) uriOf(currentResolved) else dataSpec.uri
                    return 100L
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
                override fun getUri(): Uri? = currentUri
                override fun close() = Unit
            }
        }

        val factory = RedirectPinningDataSource.Factory(fakeUpstream, requested)
        factory.createDataSource().open(DataSpec.Builder().setUri(uriOf(requested)).build())

        currentResolved = resolvedV2
        failNextWithTimeout.set(1)
        factory.createDataSource().open(DataSpec.Builder().setUri(uriOf(requested)).setPosition(1000L).build())

        // Open 3 uses newly pinned v2
        factory.createDataSource().open(DataSpec.Builder().setUri(uriOf(requested)).setPosition(2000L).build())

        assertEquals(listOf(requested, resolvedV1, requested, resolvedV2), openedUris)
    }

    @Test
    fun `cross-origin redirect is not pinned when Authorization header is configured`() {
        val cdnServer = MockWebServer()
        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                cdnHits.incrementAndGet()
                return serveFile(request.getHeader("Range"))
            }
        }
        cdnServer.start()
        try {
            redirectTarget = cdnServer.url("/movie.mkv").toString()
            val factory = pinningFactory(headers = mapOf("Authorization" to "Bearer secret"))

            readRange(factory, position = 0L, length = 8L * 1024L)
            readRange(factory, position = 100L * 1024L, length = 8L * 1024L)

            // Cross-origin redirect with Authorization must not be pinned
            assertEquals(2, redirectorHits.get())
            assertEquals(2, cdnHits.get())
        } finally {
            cdnServer.shutdown()
        }
    }

    @Test
    fun `unrelated url passes through without affecting pinned stream`() {
        val factory = pinningFactory()

        readRange(factory, path = "/subtitle", position = 0L, length = 4L * 1024L)
        assertEquals(0, redirectorHits.get())

        readRange(factory, path = "/play", position = 0L, length = 8L * 1024L)
        readRange(factory, path = "/play", position = 100L * 1024L, length = 8L * 1024L)
        assertEquals(1, redirectorHits.get())
    }

    @Test
    fun `buffer reads delegate cleanly through RedirectPinningDataSource`() {
        val factory = pinningFactory(
            upstream = ParallelRangeDataSource.Factory(
                OkHttpDataSource.Factory(OkHttpClient()),
                parallelConnections = 2,
                chunkSize = 128L * 1024L
            )
        )
        val source = factory.createDataSource() as ByteBufferDataReader
        assertTrue(source.supportsByteBufferRead())
        val out = ByteArrayOutputStream()
        val target = ByteBuffer.allocateDirect(64 * 1024)
        try {
            (source as DataSource).open(DataSpec.Builder().setUri(uriOf(url("/play"))).build())
            while (true) {
                target.clear()
                val read = source.read(target, target.capacity())
                if (read == C.RESULT_END_OF_INPUT) break
                target.flip()
                val bytes = ByteArray(target.remaining())
                target.get(bytes)
                out.write(bytes)
            }
        } finally {
            (source as DataSource).close()
        }
        assertArrayEquals(file, out.toByteArray())
    }
}
