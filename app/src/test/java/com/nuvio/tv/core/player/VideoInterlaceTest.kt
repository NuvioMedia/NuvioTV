package com.nuvio.tv.core.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.nuvio.tv.core.player.FrameRateUtils.DisplayModeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoInterlaceTest {

    private val ntsc30 = 30000f / 1001f

    private class Bits {
        private val bits = ArrayList<Int>()
        fun u(value: Int, count: Int) { for (i in count - 1 downTo 0) bits += (value shr i) and 1 }
        fun ue(value: Int) {
            val v = value + 1
            val length = 32 - Integer.numberOfLeadingZeros(v)
            u(0, length - 1)
            u(v, length)
        }
        fun bytes(): ByteArray {
            bits += 1
            while (bits.size % 8 != 0) bits += 0
            return ByteArray(bits.size / 8) { i -> (0 until 8).fold(0) { acc, b -> (acc shl 1) or bits[i * 8 + b] }.toByte() }
        }
    }

    private fun escape(rbsp: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        var zeros = 0
        for (b in rbsp) {
            if (zeros >= 2 && (b.toInt() and 0xFF) <= 3) { out += 3; zeros = 0 }
            out += b
            zeros = if (b.toInt() == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    /** Main profile 1920x1080 SPS NAL (header included), coded as fields or as frames. */
    private fun sps(interlaced: Boolean): ByteArray {
        val w = Bits()
        w.u(77, 8)
        w.u(0, 8)
        w.u(40, 8)
        w.ue(0)
        w.ue(0)
        w.ue(0)
        w.ue(0)
        w.ue(4)
        w.u(0, 1)
        w.ue(119)
        w.ue(if (interlaced) 33 else 67)
        w.u(if (interlaced) 0 else 1, 1)
        if (interlaced) w.u(1, 1)
        w.u(1, 1)
        w.u(1, 1)
        w.ue(0)
        w.ue(0)
        w.ue(0)
        w.ue(if (interlaced) 2 else 4)
        w.u(0, 1)
        return byteArrayOf(0x67) + escape(w.bytes())
    }

    private val start4 = byteArrayOf(0, 0, 0, 1)
    private val start3 = byteArrayOf(0, 0, 1)
    private val pps = byteArrayOf(0x68, 0xEE.toByte(), 0x3C, 0x80.toByte())

    private fun h264(vararg initData: ByteArray): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H264)
        .setWidth(1920)
        .setHeight(1080)
        .setFrameRate(25f)
        .setInitializationData(initData.toList())
        .build()

    private fun mpeg2(progressive: Boolean): ByteArray = byteArrayOf(
        0, 0, 1, 0xB3.toByte(), 0x78, 0x04, 0x38, 0x34, 0xFF.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x18,
        0, 0, 1, 0xB5.toByte(), 0x14, if (progressive) 0x8A.toByte() else 0x82.toByte(), 0x00, 0x01, 0x00, 0x00
    )

    private fun avcC(sps: ByteArray): ByteArray =
        byteArrayOf(1, 77, 0, 40, 0xFF.toByte(), 0xE1.toByte(), 0, sps.size.toByte()) + sps +
            byteArrayOf(1, 0, pps.size.toByte()) + pps

    private fun el(id: Long, payload: ByteArray) = MatroskaAfrProbe.buildElement(id, payload)

    private fun uintEl(id: Long, value: Long) = el(id, byteArrayOf(value.toByte()))

    private fun mkvHead(codecId: String, codecPrivate: ByteArray?, flagInterlaced: Long?): ByteArray {
        var entry = uintEl(0x83L, 1L) + el(0x86L, codecId.toByteArray(Charsets.US_ASCII))
        if (codecPrivate != null) entry += el(0x63A2L, codecPrivate)
        var video = uintEl(0xB0L, 0x78) + uintEl(0xBAL, 0x44)
        if (flagInterlaced != null) video += uintEl(0x9AL, flagInterlaced)
        entry += el(0xE0L, video)
        val audio = el(0xAEL, uintEl(0x83L, 2L) + el(0x86L, "A_AC3".toByteArray()))
        val ebml = el(MatroskaAfrProbe.ID_EBML, byteArrayOf(0x42.toByte(), 0x86.toByte(), 0x81.toByte(), 0x01))
        val tracks = el(MatroskaAfrProbe.ID_TRACKS, audio + el(0xAEL, entry))
        return ebml + el(MatroskaAfrProbe.ID_SEGMENT, tracks)
    }

    @Test
    fun `an H264 SPS coded as fields is interlaced`() {
        assertTrue(VideoInterlace.isInterlaced(h264(start4 + sps(true), start4 + pps)))
        assertTrue(VideoInterlace.isInterlaced(h264(start3 + sps(true), start3 + pps)))
        assertTrue(VideoInterlace.isInterlaced(h264(sps(true))))
        assertTrue(VideoInterlace.isInterlaced(h264(start4 + sps(true) + start4 + pps)))
    }

    @Test
    fun `an H264 SPS coded as frames is progressive`() {
        assertFalse(VideoInterlace.isInterlaced(h264(start4 + sps(false), start4 + pps)))
        assertFalse(VideoInterlace.isInterlaced(h264(sps(false))))
        assertFalse(VideoInterlace.isInterlaced(h264(start4 + pps + start4 + sps(false))))
    }

    @Test
    fun `MPEG-2 follows progressive_sequence`() {
        assertTrue(VideoInterlace.isInterlaced(MimeTypes.VIDEO_MPEG2, listOf(mpeg2(progressive = false))))
        assertFalse(VideoInterlace.isInterlaced(MimeTypes.VIDEO_MPEG2, listOf(mpeg2(progressive = true))))
    }

    @Test
    fun `missing or broken setup data and other codecs count as progressive`() {
        assertFalse(VideoInterlace.isInterlaced(h264()))
        assertFalse(VideoInterlace.isInterlaced(h264(byteArrayOf(0, 0, 0, 1, 0x67))))
        assertFalse(VideoInterlace.isInterlaced(MimeTypes.VIDEO_H265, listOf(start4 + sps(true))))
        assertFalse(VideoInterlace.isInterlaced(MimeTypes.VIDEO_MPEG2, listOf(byteArrayOf(0, 0, 1, 0xB3.toByte()))))
    }

    @Test
    fun `avcC follows its SPS`() {
        assertTrue(VideoInterlace.avcConfigIsInterlaced(avcC(sps(true))))
        assertFalse(VideoInterlace.avcConfigIsInterlaced(avcC(sps(false))))
        assertFalse(VideoInterlace.avcConfigIsInterlaced(byteArrayOf(1, 2)))
    }

    @Test
    fun `a Matroska head reads the setup data first`() {
        assertTrue(MatroskaAfrProbe.parseVideoInterlaceFromHead(mkvHead("V_MPEG4/ISO/AVC", avcC(sps(true)), null)))
        assertFalse(MatroskaAfrProbe.parseVideoInterlaceFromHead(mkvHead("V_MPEG4/ISO/AVC", avcC(sps(false)), 1L)))
    }

    @Test
    fun `a Matroska head falls back to FlagInterlaced`() {
        assertTrue(MatroskaAfrProbe.parseVideoInterlaceFromHead(mkvHead("V_MPEGH/ISO/HEVC", null, 1L)))
        assertFalse(MatroskaAfrProbe.parseVideoInterlaceFromHead(mkvHead("V_MPEGH/ISO/HEVC", null, 2L)))
        assertFalse(MatroskaAfrProbe.parseVideoInterlaceFromHead(mkvHead("V_MPEGH/ISO/HEVC", null, null)))
        assertFalse(MatroskaAfrProbe.parseVideoInterlaceFromHead(byteArrayOf(1, 2, 3, 4, 5)))
    }

    @Test
    fun `interlaced 25 and 30 fps get the field rate`() {
        assertEquals(50f, FrameRateUtils.displayRateFor(25f, interlaced = true), 0.001f)
        assertEquals(59.94f, FrameRateUtils.displayRateFor(ntsc30, interlaced = true), 0.01f)
        assertEquals(60f, FrameRateUtils.displayRateFor(30f, interlaced = true), 0.001f)
    }

    @Test
    fun `progressive video and other interlaced rates keep their rate`() {
        assertEquals(25f, FrameRateUtils.displayRateFor(25f, interlaced = false), 0.001f)
        assertEquals(ntsc30, FrameRateUtils.displayRateFor(ntsc30, interlaced = false), 0.001f)
        assertEquals(24000f / 1001f, FrameRateUtils.displayRateFor(24000f / 1001f, interlaced = true), 0.001f)
        assertEquals(50f, FrameRateUtils.displayRateFor(50f, interlaced = true), 0.001f)
        assertEquals(60f, FrameRateUtils.displayRateFor(60f, interlaced = true), 0.001f)
    }

    @Test
    fun `interlaced 1080i50 lands on 50 Hz when the TV also offers 25 Hz`() {
        val tv = listOf(
            DisplayModeSpec(1, 3840, 2160, 60f),
            DisplayModeSpec(2, 3840, 2160, 50f),
            DisplayModeSpec(3, 3840, 2160, 25f),
            DisplayModeSpec(4, 3840, 2160, 24f)
        )
        fun pick(rate: Float) = FrameRateUtils.selectDisplayMode(tv, tv[0], rate, 1920, 1080, false)?.refreshRate
        assertEquals(25f, pick(FrameRateUtils.displayRateFor(25f, interlaced = false))!!, 0.01f)
        assertEquals(50f, pick(FrameRateUtils.displayRateFor(25f, interlaced = true))!!, 0.01f)
    }

    @Test
    fun `a head without a complete video track gives no answer`() {
        val ebml = el(MatroskaAfrProbe.ID_EBML, byteArrayOf(0x42.toByte(), 0x86.toByte(), 0x81.toByte(), 0x01))
        val audioOnly = el(MatroskaAfrProbe.ID_TRACKS, el(0xAEL, uintEl(0x83L, 2L) + el(0x86L, "A_AC3".toByteArray())))
        assertEquals(null, MatroskaAfrProbe.videoInterlaceFromHead(ebml + el(MatroskaAfrProbe.ID_SEGMENT, audioOnly)))
        assertEquals(null, MatroskaAfrProbe.videoInterlaceFromHead(ebml + el(MatroskaAfrProbe.ID_SEGMENT, byteArrayOf())))
        assertEquals(false, MatroskaAfrProbe.videoInterlaceFromHead(mkvHead("V_MPEG4/ISO/AVC", avcC(sps(false)), null)))
        assertEquals(true, MatroskaAfrProbe.videoInterlaceFromHead(mkvHead("V_MPEG4/ISO/AVC", avcC(sps(true)), null)))
    }

    @Test
    fun `the track check only acts when the display shows the frame rate`() {
        assertTrue(FrameRateUtils.isFrameRateNotFieldRate(25f, 25f))
        assertTrue(FrameRateUtils.isFrameRateNotFieldRate(29.97f, ntsc30))
        assertFalse(FrameRateUtils.isFrameRateNotFieldRate(50f, 25f))
        assertFalse(FrameRateUtils.isFrameRateNotFieldRate(59.94f, ntsc30))
        assertFalse(FrameRateUtils.isFrameRateNotFieldRate(60f, 25f))
        assertFalse(FrameRateUtils.isFrameRateNotFieldRate(24f, 24f))
        assertFalse(FrameRateUtils.isFrameRateNotFieldRate(50f, 50f))
    }
}
