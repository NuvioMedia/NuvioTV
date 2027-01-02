package com.nuvio.tv.core.player

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer

class TorrentAfrProbeTest {
    @get:Rule val cache = TemporaryFolder()

    private val width = MatroskaAfrProbe.buildElement(0xB0, byteArrayOf(7, 0x80.toByte()))
    private val height = MatroskaAfrProbe.buildElement(0xBA, byteArrayOf(4, 56))

    private fun head(
        durationNs: Int?,
        duplicate: Boolean = false,
        videoFields: ByteArray = width + height,
        entryTail: ByteArray = byteArrayOf(),
        tracksTail: ByteArray = byteArrayOf()
    ): ByteArray = with(MatroskaAfrProbe) {
        fun duration(value: Int) = buildElement(0x23E383, ByteBuffer.allocate(4).putInt(value).array())
        val audio = buildElement(0xAE, buildElement(0x83, byteArrayOf(2)) + duration(20_000_000))
        val video = buildElement(
            0xAE, buildElement(0x83, byteArrayOf(1)) +
                (durationNs?.let(::duration) ?: byteArrayOf()) +
                buildElement(0xE0, buildElement(0x9A, byteArrayOf(1)) + videoFields) + entryTail
        )
        val tracks = buildElement(ID_TRACKS, audio + video + (if (duplicate) video else byteArrayOf()) + tracksTail)
        buildElement(ID_EBML, byteArrayOf()) + buildSegmentUnknownSize(tracks)
    }

    @Test
    fun `torrent uses the video duration in the first range without asking for later pieces`() {
        val context = mockk<Context> { every { cacheDir } returns cache.root }
        MockWebServer().use { proxy ->
            val prefix = head(41_708_333).copyOf(262_144)
            proxy.enqueue(MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-262143/10000000")
                .setBody(Buffer().write(prefix)))
            proxy.enqueue(MockResponse().setResponseCode(503))
            val detection = FrameRateUtils.detectFrameRateWithOkHttpProbe(
                context, proxy.url("/stream").toString(), isTorrentStream = true
            )!!
            assertEquals(1, proxy.requestCount)
            assertEquals("bytes=0-262143", proxy.takeRequest().getHeader("Range"))
            assertEquals(24000f / 1001f, detection.snapped, 0.0001f)
            assertEquals(1920, detection.videoWidth)
            assertEquals(1080, detection.videoHeight)
            assertTrue(detection.interlaced)
        }
    }

    @Test
    fun `missing invalid or ambiguous duration never substitutes an audio rate`() {
        for (duration in listOf(null, 0, 1, 200_000_000)) {
            assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(duration)))
        }
        assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(40_000_000, duplicate = true)))
        assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(40_000_000).dropLast(1).toByteArray()))
    }

    @Test
    fun `fast probe requires both positive dimensions but interlace detection does not`() {
        val zeroWidth = MatroskaAfrProbe.buildElement(0xB0, byteArrayOf(0))
        for (fields in listOf(width, height, zeroWidth + height)) {
            val bytes = head(40_000_000, videoFields = fields)
            assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(bytes))
            assertTrue(MatroskaAfrProbe.parseVideoInterlaceFromHead(bytes))
        }
    }

    @Test
    fun `torn nested children invalidate a rate even after all required fields were read`() {
        val torn = byteArrayOf(0xEC.toByte(), 0x83.toByte(), 1) // Void claims three bytes, carries one
        assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(40_000_000, videoFields = width + height + torn)))
        assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(40_000_000, entryTail = torn)))
        assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(40_000_000, tracksTail = torn)))
        val malformedSibling = MatroskaAfrProbe.buildElement(0xAE, torn)
        assertNull(MatroskaAfrProbe.declaredFrameRateFromHead(head(40_000_000, tracksTail = malformedSibling)))
    }

    @Test
    fun `a cut cluster after complete tracks does not invalidate the rate`() {
        val cluster = MatroskaAfrProbe.buildElement(MatroskaAfrProbe.ID_CLUSTER, ByteArray(64))
        val bytes = head(40_000_000) + cluster.copyOf(12)
        assertEquals(25f, MatroskaAfrProbe.declaredFrameRateFromHead(bytes)!!.snapped, 0f)
    }
}
