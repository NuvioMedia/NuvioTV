@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.core.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.container.NalUnitUtil

/**
 * Whether a video track is coded interlaced, read from its codec setup before play: the H.264 SPS
 * (frame_mbs_only_flag 0) or the MPEG-2 sequence extension (progressive_sequence 0).
 */
internal object VideoInterlace {
    private const val H264_NAL_SPS = 7
    private const val MPEG2_EXTENSION_START = 0xB5
    private const val MPEG2_SEQUENCE_EXTENSION_ID = 1

    fun isInterlaced(format: Format): Boolean = isInterlaced(format.sampleMimeType, format.initializationData)

    fun isInterlaced(sampleMimeType: String?, initializationData: List<ByteArray>): Boolean = when (sampleMimeType) {
        MimeTypes.VIDEO_H264 -> initializationData.any(::h264SpsIsInterlaced)
        MimeTypes.VIDEO_MPEG2 -> initializationData.any(::mpeg2IsInterlaced)
        else -> false
    }

    internal fun h264SpsIsInterlaced(data: ByteArray): Boolean {
        val headers = nalHeaderOffsets(data).ifEmpty { if (data.isNotEmpty()) listOf(0) else emptyList() }
        headers.forEachIndexed { index, header ->
            if (header >= data.size || (data[header].toInt() and 0x1F) != H264_NAL_SPS) return@forEachIndexed
            val limit = headers.getOrNull(index + 1)?.let { (it - 3).coerceAtLeast(header + 1) } ?: data.size
            val sps = runCatching { NalUnitUtil.parseSpsNalUnit(data, header, limit) }.getOrNull()
                ?: return@forEachIndexed
            return !sps.frameMbsOnlyFlag
        }
        return false
    }

    /** An AVCDecoderConfigurationRecord (MP4 avcC, Matroska CodecPrivate): the SPS of the first set decides. */
    internal fun avcConfigIsInterlaced(avcC: ByteArray): Boolean {
        if (avcC.size < 7 || avcC[0].toInt() != 1) return false
        val spsCount = avcC[5].toInt() and 0x1F
        var at = 6
        repeat(spsCount) {
            if (at + 2 > avcC.size) return false
            val length = ((avcC[at].toInt() and 0xFF) shl 8) or (avcC[at + 1].toInt() and 0xFF)
            at += 2
            if (length <= 0 || at + length > avcC.size) return false
            if (h264SpsIsInterlaced(avcC.copyOfRange(at, at + length))) return true
            at += length
        }
        return false
    }

    internal fun mpeg2IsInterlaced(data: ByteArray): Boolean {
        var i = 0
        while (i + 5 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1 &&
                (data[i + 3].toInt() and 0xFF) == MPEG2_EXTENSION_START &&
                ((data[i + 4].toInt() and 0xF0) shr 4) == MPEG2_SEQUENCE_EXTENSION_ID
            ) {
                return ((data[i + 5].toInt() shr 3) and 1) == 0
            }
            i++
        }
        return false
    }

    private fun nalHeaderOffsets(data: ByteArray): List<Int> {
        val offsets = ArrayList<Int>(2)
        var i = 0
        while (i + 2 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                offsets += i + 3
                i += 3
            } else {
                i++
            }
        }
        return offsets
    }
}
