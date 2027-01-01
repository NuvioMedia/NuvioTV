package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes

object FlacMaxInputSizeUtil {

    private const val STREAM_MARKER_SIZE = 4
    private const val METADATA_BLOCK_HEADER_SIZE = 4
    private const val STREAMINFO_SIZE = 34
    private const val METADATA_TYPE_STREAMINFO = 0

    private const val MAX_FRAME_OVERHEAD_BYTES = 18L
    private const val FALLBACK_MAX_BLOCK_SIZE = 4608
    private const val FALLBACK_BITS_PER_SAMPLE = 24

    internal const val MAX_FLAC_INPUT_SIZE_BYTES = 2 * 1024 * 1024

    @JvmStatic
    fun computeMaxInputSizeFromCodecPrivate(
        codecPrivate: ByteArray?,
        fallbackChannelCount: Int,
        fallbackBitsPerSample: Int
    ): Int {
        val initData = if (codecPrivate != null) listOf(codecPrivate) else emptyList()
        return computeMaxInputSize(initData, fallbackChannelCount, fallbackBitsPerSample)
    }

    @JvmStatic
    fun computeMaxInputSizeForFormat(format: Format): Int {
        if (MimeTypes.AUDIO_FLAC != format.sampleMimeType) {
            return Format.NO_VALUE
        }
        val fallbackBps = bitsPerSampleFromPcmEncoding(format.pcmEncoding)
        return computeMaxInputSize(
            initializationData = format.initializationData,
            fallbackChannelCount = format.channelCount,
            fallbackBitsPerSample = fallbackBps
        )
    }

    @JvmStatic
    fun computeMaxInputSize(
        initializationData: List<ByteArray>?,
        fallbackChannelCount: Int,
        fallbackBitsPerSample: Int
    ): Int {
        if (!initializationData.isNullOrEmpty()) {
            for (buffer in initializationData) {
                val streamInfoOffset = findStreamInfoOffset(buffer)
                if (streamInfoOffset >= 0) {
                    val computed = computeFromStreamInfo(
                        data = buffer,
                        offset = streamInfoOffset,
                        fallbackChannelCount = fallbackChannelCount,
                        fallbackBitsPerSample = fallbackBitsPerSample
                    )
                    if (computed != Format.NO_VALUE) {
                        return computed
                    }
                }
            }
        }

        if (fallbackChannelCount in 1..8) {
            val bps = if (fallbackBitsPerSample in 4..32) fallbackBitsPerSample else FALLBACK_BITS_PER_SAMPLE
            return clampFrameSize(
                computeTheoreticalMaxFrameBytes(
                    maxBlockSize = FALLBACK_MAX_BLOCK_SIZE,
                    channels = fallbackChannelCount,
                    bitsPerSample = bps
                )
            )
        }
        return Format.NO_VALUE
    }

    private fun computeFromStreamInfo(
        data: ByteArray,
        offset: Int,
        fallbackChannelCount: Int,
        fallbackBitsPerSample: Int
    ): Int {
        if (offset < 0 || data.size < offset + STREAMINFO_SIZE) {
            return Format.NO_VALUE
        }
        val maxBlockSize = ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)
        val maxFrameSize = ((data[offset + 7].toInt() and 0xFF) shl 16) or
            ((data[offset + 8].toInt() and 0xFF) shl 8) or
            (data[offset + 9].toInt() and 0xFF)

        val byte12 = data[offset + 12].toInt() and 0xFF
        val byte13 = data[offset + 13].toInt() and 0xFF
        val parsedChannels = ((byte12 and 0x0E) ushr 1) + 1
        val parsedBitsPerSample = (((byte12 and 0x01) shl 4) or ((byte13 and 0xF0) ushr 4)) + 1

        val channels = if (parsedChannels in 1..8) {
            parsedChannels
        } else if (fallbackChannelCount in 1..8) {
            fallbackChannelCount
        } else {
            return if (maxFrameSize > 0) clampFrameSize(maxFrameSize.toLong()) else Format.NO_VALUE
        }

        val bitsPerSample = if (parsedBitsPerSample in 4..32) {
            parsedBitsPerSample
        } else if (fallbackBitsPerSample in 4..32) {
            fallbackBitsPerSample
        } else {
            FALLBACK_BITS_PER_SAMPLE
        }

        val theoreticalMax = if (maxBlockSize > 0) {
            computeTheoreticalMaxFrameBytes(
                maxBlockSize = maxBlockSize,
                channels = channels,
                bitsPerSample = bitsPerSample
            )
        } else {
            0L
        }

        val candidate = maxOf(maxFrameSize.toLong(), theoreticalMax)
        return if (candidate > 0L) clampFrameSize(candidate) else Format.NO_VALUE
    }

    private fun computeTheoreticalMaxFrameBytes(
        maxBlockSize: Int,
        channels: Int,
        bitsPerSample: Int
    ): Long {
        val subframeBits = maxBlockSize.toLong() * (bitsPerSample + 1).toLong()
        val subframeBytes = 1L + ((subframeBits + 7L) / 8L)
        return MAX_FRAME_OVERHEAD_BYTES + channels.toLong() * subframeBytes
    }

    private fun clampFrameSize(size: Long): Int =
        size.coerceIn(1L, MAX_FLAC_INPUT_SIZE_BYTES.toLong()).toInt()

    private fun findStreamInfoOffset(data: ByteArray): Int {
        var offset = 0
        if (data.size >= STREAM_MARKER_SIZE &&
            data[0] == 'f'.code.toByte() &&
            data[1] == 'L'.code.toByte() &&
            data[2] == 'a'.code.toByte() &&
            data[3] == 'C'.code.toByte()
        ) {
            offset = STREAM_MARKER_SIZE
        }

        if (data.size - offset == STREAMINFO_SIZE) {
            return offset
        }

        if (data.size >= offset + METADATA_BLOCK_HEADER_SIZE + STREAMINFO_SIZE) {
            val blockType = data[offset].toInt() and 0x7F
            val blockLength = ((data[offset + 1].toInt() and 0xFF) shl 16) or
                ((data[offset + 2].toInt() and 0xFF) shl 8) or
                (data[offset + 3].toInt() and 0xFF)
            if (blockType == METADATA_TYPE_STREAMINFO && blockLength == STREAMINFO_SIZE) {
                return offset + METADATA_BLOCK_HEADER_SIZE
            }
        }

        return -1
    }

    private fun bitsPerSampleFromPcmEncoding(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 32
        else -> Format.NO_VALUE
    }
}
