package com.nuvio.tv.ui.screens.player

import android.media.MediaCodec
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor.DolbyVisionPrimer
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmxDvPrimingAdapterTest {
    private val input = ByteBuffer.allocateDirect(2048)
    private val queued = mutableListOf<Pair<Long, ByteArray>>()
    private val releases = mutableListOf<Any>()
    private var flushes = 0
    private var free = true
    private val delegate = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(MediaCodecAdapter::class.java)
    ) { _, method, args ->
        when (method.name) {
            "dequeueInputBufferIndex" -> if (free) 0 else -1
            "getInputBuffer" -> input.apply { clear() }
            "queueInputBuffer" -> {
                val bytes = ByteArray(args[2] as Int)
                input.duplicate().apply { clear(); position(args[1] as Int); get(bytes) }
                queued.add((args[3] as Long) to bytes)
            }
            "flush" -> { flushes++; free = true }
            "dequeueOutputBufferIndex" -> 3
            "releaseOutputBuffer" -> releases.add(args[1])
            else -> error(method.name)
        }
    } as MediaCodecAdapter
    private val adapter = OmxDvPrimingAdapter(delegate)
    private fun nal(type: Int, temporal: Int = 1) =
        byteArrayOf(0, 0, 0, 1, (type shl 1).toByte(), temporal.toByte(), -128, 0x55)
    private val idr = nal(32) + nal(33) + nal(34) + nal(20) + nal(62)
    private val cra = nal(35) + nal(21) + nal(62)
    private val target = 343301000L
    private fun format(sample: ByteArray? = idr) = Format.Builder()
        .setContainerMimeType(MimeTypes.VIDEO_MATROSKA)
        .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
        .setCodecs("dvhe.08.03")
        .setCustomData(DolbyVisionPrimer().apply { idr = sample })
        .build()

    private fun send(
        bytes: ByteArray,
        pts: Long = target,
        track: Format = format(),
        afterSeek: Boolean = true,
        tunnel: Boolean = false,
        flags: Int = C.BUFFER_FLAG_KEY_FRAME,
    ): Boolean {
        val index = adapter.dequeueInputBufferIndex()
        assertEquals(0, index)
        val sample = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
        sample.setFlags(flags)
        sample.timeUs = pts
        sample.data = adapter.getInputBuffer(index)!!.apply { put(bytes) }
        if (adapter.shouldDiscard(sample, track, afterSeek, tunnel)) return false
        sample.flip()
        adapter.queueInputBuffer(index, 0, bytes.size, pts, 0)
        return true
    }

    private fun output(pts: Long) =
        adapter.dequeueOutputBufferIndex(MediaCodec.BufferInfo().apply { presentationTimeUs = pts })

    @Test fun primesImmediatelyAndPreservesCraAndRpuUnderBackpressure() {
        send(cra)
        assertEquals(target - 1000, queued.single().first)
        assertArrayEquals(idr, queued.single().second)
        free = false
        assertEquals(-1, adapter.dequeueInputBufferIndex())
        assertEquals(-1, output(target - 1000))
        assertEquals(listOf(false), releases)
        free = true
        assertEquals(0, adapter.dequeueInputBufferIndex())
        assertEquals(2, queued.size)
        assertEquals(target, queued.last().first)
        assertArrayEquals(cra, queued.last().second)
        assertEquals(3, output(target))
        assertEquals(0, flushes)
    }

    @Test fun skipsOnlyRaslLeadingPicturesAndPrimesOnlyOnce() {
        send(cra)
        assertFalse(send(nal(9, 2), target - 83000, flags = 0))
        assertFalse(send(nal(8, 3), target - 41000, flags = 0))
        assertTrue(send(nal(7, 2), target - 20000, flags = 0))
        assertTrue(send(nal(1), target + 42000, flags = 0))
        send(cra, target + 500000)
        assertTrue(send(nal(8), target + 450000, flags = 0))
        assertEquals(6, queued.size)
        assertArrayEquals(cra, queued[4].second)
    }

    @Test fun flushDropsPendingCraAndRearmsForAnotherSeek() {
        send(cra)
        adapter.flush()
        send(cra, target * 2)
        adapter.dequeueInputBufferIndex()
        assertEquals(listOf(target - 1000, target * 2 - 1000, target * 2), queued.map { it.first })
        assertArrayEquals(cra, queued.last().second)
        assertEquals(1, flushes)
    }

    @Test fun bypassesStartSecureTunneledAndUnrelatedFormats() {
        fun unchanged(bytes: ByteArray = cra, track: Format = format(), seek: Boolean = true,
                      tunnel: Boolean = false, flags: Int = C.BUFFER_FLAG_KEY_FRAME) {
            adapter.flush()
            queued.clear()
            send(bytes, track = track, afterSeek = seek, tunnel = tunnel, flags = flags)
            adapter.dequeueInputBufferIndex()
            assertEquals(target, queued.single().first)
            assertArrayEquals(bytes, queued.single().second)
        }
        unchanged(seek = false)
        unchanged(tunnel = true)
        unchanged(flags = 0)
        unchanged(flags = C.BUFFER_FLAG_KEY_FRAME or C.BUFFER_FLAG_ENCRYPTED)
        unchanged(track = format().buildUpon().setCodecs("dvhe.08.06").build())
        unchanged(track = format().buildUpon().setContainerMimeType(MimeTypes.VIDEO_MP4).build())
        unchanged(track = format().buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).build())
        unchanged(track = format(null))
        unchanged(track = format(cra))
        unchanged(track = format(idr + ByteArray(2048)))
        unchanged(idr)
        unchanged(nal(21).copyOf(6))
        unchanged(nal(21, 2))
    }
}
