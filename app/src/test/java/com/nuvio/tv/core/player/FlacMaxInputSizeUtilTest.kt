package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlacMaxInputSizeUtilTest {

    @Test
    fun matroskaCodecPrivate_withLargeStereoFrame_exceeds32KiB() {
        val codecPrivate = buildFlacHeader(
            includeMarker = true,
            includeBlockHeader = true,
            maxBlockSize = 8_222,
            maxFrameSize = 32_900,
            channels = 2,
            bitsPerSample = 16
        )

        val size = FlacMaxInputSizeUtil.computeMaxInputSizeFromCodecPrivate(
            codecPrivate = codecPrivate,
            fallbackChannelCount = 2,
            fallbackBitsPerSample = 16
        )

        assertEquals(34_964, size)
        assertTrue(size >= 32_900)
    }

    @Test
    fun matroskaCodecPrivate_withZeroMaxFrameSize_51_24bit_computesTheoreticalUpperBound() {
        val codecPrivate = buildFlacHeader(
            includeMarker = true,
            includeBlockHeader = true,
            maxBlockSize = 4_096,
            maxFrameSize = 0,
            channels = 6,
            bitsPerSample = 24
        )

        val size = FlacMaxInputSizeUtil.computeMaxInputSizeFromCodecPrivate(
            codecPrivate = codecPrivate,
            fallbackChannelCount = 6,
            fallbackBitsPerSample = 24
        )

        assertEquals(76_824, size)
    }

    @Test
    fun mp4DflaBoxWithoutMarker_parsesStreamInfoCorrectly() {
        val dflaPayload = buildFlacHeader(
            includeMarker = false,
            includeBlockHeader = true,
            maxBlockSize = 4_608,
            maxFrameSize = 0,
            channels = 8,
            bitsPerSample = 24
        )
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setChannelCount(8)
            .setSampleRate(48_000)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .setInitializationData(listOf(dflaPayload))
            .build()

        val size = FlacMaxInputSizeUtil.computeMaxInputSizeForFormat(format)

        assertEquals(115_226, size)
    }

    @Test
    fun raw34ByteStreamInfo_honorsLargerDeclaredMaxFrameSize() {
        val rawStreamInfo = buildFlacHeader(
            includeMarker = false,
            includeBlockHeader = false,
            maxBlockSize = 4_096,
            maxFrameSize = 90_000,
            channels = 6,
            bitsPerSample = 24
        )

        val size = FlacMaxInputSizeUtil.computeMaxInputSize(
            initializationData = listOf(rawStreamInfo),
            fallbackChannelCount = 6,
            fallbackBitsPerSample = 24
        )

        assertEquals(90_000, size)
    }

    @Test
    fun corruptHugeMaxFrameSize_isClampedToSafeCeiling() {
        val rawStreamInfo = buildFlacHeader(
            includeMarker = false,
            includeBlockHeader = false,
            maxBlockSize = 65_535,
            maxFrameSize = 0xFFFFFF,
            channels = 8,
            bitsPerSample = 24
        )

        val size = FlacMaxInputSizeUtil.computeMaxInputSize(
            initializationData = listOf(rawStreamInfo),
            fallbackChannelCount = 8,
            fallbackBitsPerSample = 24
        )

        assertEquals(FlacMaxInputSizeUtil.MAX_FLAC_INPUT_SIZE_BYTES, size)
    }

    @Test
    fun missingStreamInfo_fallsBackToChannelCountEstimate() {
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build()

        val size = FlacMaxInputSizeUtil.computeMaxInputSizeForFormat(format)

        assertEquals(86_424, size)
    }

    @Test
    fun nonFlacFormat_returnsNoValue() {
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build()

        assertEquals(Format.NO_VALUE, FlacMaxInputSizeUtil.computeMaxInputSizeForFormat(format))
    }

    private fun buildFlacHeader(
        includeMarker: Boolean,
        includeBlockHeader: Boolean,
        maxBlockSize: Int,
        maxFrameSize: Int,
        channels: Int,
        bitsPerSample: Int,
        sampleRate: Int = 48_000
    ): ByteArray {
        val out = ByteArrayOutputStream(42)
        if (includeMarker) {
            out.write(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
        }
        if (includeBlockHeader) {
            out.write(0x80)
            out.write(0x00)
            out.write(0x00)
            out.write(34)
        }
        out.write((maxBlockSize ushr 8) and 0xFF)
        out.write(maxBlockSize and 0xFF)
        out.write((maxBlockSize ushr 8) and 0xFF)
        out.write(maxBlockSize and 0xFF)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write((maxFrameSize ushr 16) and 0xFF)
        out.write((maxFrameSize ushr 8) and 0xFF)
        out.write(maxFrameSize and 0xFF)
        val packed = ((sampleRate.toLong() and 0xFFFFFL) shl 44) or
            (((channels - 1).toLong() and 0x7L) shl 41) or
            (((bitsPerSample - 1).toLong() and 0x1FL) shl 36)
        for (shift in 56 downTo 0 step 8) {
            out.write(((packed ushr shift) and 0xFFL).toInt())
        }
        out.write(ByteArray(16))
        return out.toByteArray()
    }
}
