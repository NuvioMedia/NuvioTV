package com.nuvio.tv.core.player

import java.io.ByteArrayOutputStream

/** Synthetic HEVC bitstream builders shared by the HDR10+ to Dolby Vision 8.1 tests. */
internal object Dv81TestBitstreams {

    class BitBuilder {
        private val out = ByteArrayOutputStream()
        private var current = 0
        private var count = 0

        fun bit(value: Int): BitBuilder {
            current = (current shl 1) or (value and 1)
            count++
            if (count == 8) {
                out.write(current)
                current = 0
                count = 0
            }
            return this
        }

        fun flag(value: Boolean): BitBuilder = bit(if (value) 1 else 0)

        fun bits(value: Long, n: Int): BitBuilder {
            for (i in n - 1 downTo 0) bit(((value ushr i) and 1L).toInt())
            return this
        }

        fun bits(value: Int, n: Int): BitBuilder = bits(value.toLong(), n)

        fun ue(value: Int): BitBuilder {
            val codeNum = value.toLong() + 1
            val len = 64 - java.lang.Long.numberOfLeadingZeros(codeNum)
            bits(0L, len - 1)
            return bits(codeNum, len)
        }

        fun se(value: Int): BitBuilder = ue(if (value > 0) 2 * value - 1 else -2 * value)

        fun isAligned(): Boolean = count == 0

        /** Pads with zero bits to a byte boundary. */
        fun alignZero(): BitBuilder {
            while (count != 0) bit(0)
            return this
        }

        /** Appends rbsp_trailing_bits (stop bit + alignment). */
        fun trailingBits(): BitBuilder {
            bit(1)
            return alignZero()
        }

        fun toByteArray(): ByteArray {
            check(count == 0) { "Unaligned bit builder" }
            return out.toByteArray()
        }
    }

    /** Adds emulation prevention bytes to an RBSP payload (header excluded). */
    fun escapePayload(rbspPayload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(rbspPayload.size + 8)
        var zeros = 0
        for (byte in rbspPayload) {
            val b = byte.toInt() and 0xFF
            if (zeros >= 2 && b <= 3) {
                out.write(3)
                zeros = 0
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    fun nalHeader(type: Int, layerId: Int = 0, temporalIdPlus1: Int = 1): ByteArray = byteArrayOf(
        (((type and 0x3F) shl 1) or ((layerId ushr 5) and 0x01)).toByte(),
        (((layerId and 0x1F) shl 3) or (temporalIdPlus1 and 0x07)).toByte()
    )

    fun nal(type: Int, rbspPayload: ByteArray, layerId: Int = 0): ByteArray =
        nalHeader(type, layerId) + escapePayload(rbspPayload)

    /** One SEI message: payloadType / payloadSize with 0xFF continuation + payload. */
    fun seiMessage(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var t = type
        while (t >= 0xFF) {
            out.write(0xFF)
            t -= 0xFF
        }
        out.write(t)
        var s = payload.size
        while (s >= 0xFF) {
            out.write(0xFF)
            s -= 0xFF
        }
        out.write(s)
        out.write(payload)
        return out.toByteArray()
    }

    /** SEI RBSP payload (after the NAL header) holding [messages] and rbsp_trailing_bits. */
    fun seiRbsp(vararg messages: ByteArray, trailing: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        messages.forEach { out.write(it) }
        if (trailing) out.write(0x80)
        return out.toByteArray()
    }

    fun prefixSeiNal(vararg messages: ByteArray, layerId: Int = 0): ByteArray =
        nal(39, seiRbsp(*messages), layerId)

    fun suffixSeiNal(vararg messages: ByteArray): ByteArray = nal(40, seiRbsp(*messages))

    class St2094Window(
        val maxScl: IntArray = intArrayOf(0, 0, 0),
        val averageMaxRgb: Int = 0,
        val percentages: IntArray = intArrayOf(),
        val percentiles: IntArray = intArrayOf(),
        val fractionBrightPixels: Int = 0,
        val toneMapping: Boolean = false,
        val colorSaturation: Boolean = false,
    )

    /** ST 2094-40 payload (T.35 header included), byte aligned with zero bits. */
    fun st2094Payload(
        window: St2094Window,
        applicationVersion: Int = 1,
        numWindows: Int = 1,
        targetedMaxLuminance: Long = 400,
        targetedPeakFlag: Boolean = false,
        masteringPeakFlag: Boolean = false,
        applicationIdentifier: Int = 4,
        truncateBits: Int = 0,
    ): ByteArray {
        val b = BitBuilder()
        b.bits(0xB5, 8).bits(0x003C, 16).bits(0x0001, 16).bits(applicationIdentifier, 8)
        b.bits(applicationVersion, 8)
        b.bits(numWindows, 2)
        for (w in 1 until numWindows) {
            repeat(4) { b.bits(100 * (w + 1), 16) } // window corners
            b.bits(50, 16).bits(60, 16).bits(0, 8) // ellipse centre + rotation
            b.bits(10, 16).bits(20, 16).bits(30, 16) // ellipse axes
            b.bits(0, 1) // overlap_process_option
        }
        b.bits(targetedMaxLuminance, 27)
        b.flag(targetedPeakFlag)
        if (targetedPeakFlag) {
            b.bits(2, 5).bits(2, 5)
            repeat(4) { b.bits(5, 4) }
        }
        for (w in 0 until numWindows) {
            window.maxScl.forEach { b.bits(it, 17) }
            b.bits(window.averageMaxRgb, 17)
            b.bits(window.percentages.size, 4)
            for (i in window.percentages.indices) {
                b.bits(window.percentages[i], 7)
                b.bits(window.percentiles[i], 17)
            }
            b.bits(window.fractionBrightPixels, 10)
        }
        b.flag(masteringPeakFlag)
        if (masteringPeakFlag) {
            b.bits(1, 5).bits(1, 5).bits(3, 4)
        }
        for (w in 0 until numWindows) {
            b.flag(window.toneMapping)
            if (window.toneMapping) {
                b.bits(1000, 12).bits(2000, 12).bits(3, 4)
                repeat(3) { b.bits(500, 10) }
            }
            b.flag(window.colorSaturation)
            if (window.colorSaturation) b.bits(8, 6)
        }
        b.alignZero()
        val bytes = b.toByteArray()
        return if (truncateBits > 0) bytes.copyOf(bytes.size - (truncateBits + 7) / 8) else bytes
    }

    fun st2094Message(payload: ByteArray): ByteArray = seiMessage(4, payload)

    /** A non-HDR10+ T.35 message (CEA-608/708 caption style: ATSC A/53 `GA94`). */
    fun captionMessage(fill: Int = 0x11): ByteArray = seiMessage(
        4,
        byteArrayOf(0xB5.toByte(), 0x00, 0x31, 0x47, 0x41, 0x39, 0x34, 0x03, fill.toByte(), 0x00, 0x00, 0xFF.toByte())
    )

    fun mdcvMessage(maxLuminance: Long, minLuminance: Long): ByteArray {
        val b = BitBuilder()
        repeat(8) { b.bits(1000 + it, 16) }
        b.bits(maxLuminance, 32).bits(minLuminance, 32)
        return seiMessage(137, b.toByteArray())
    }

    fun cllMessage(maxCll: Int, maxFall: Int): ByteArray =
        seiMessage(144, BitBuilder().bits(maxCll, 16).bits(maxFall, 16).toByteArray())

    fun atcMessage(preferredTransfer: Int?): ByteArray =
        seiMessage(147, if (preferredTransfer == null) ByteArray(0) else byteArrayOf(preferredTransfer.toByte()))

    // ── SPS ──

    class SpsParams(
        val maxSubLayersMinus1: Int = 0,
        val chromaFormatIdc: Int = 1,
        val width: Int = 3840,
        val height: Int = 2160,
        val conformanceWindow: IntArray? = null,
        val bitDepthLuma: Int = 10,
        val bitDepthChroma: Int = 10,
        val log2MaxPocLsbMinus4: Int = 4,
        val scalingList: Boolean = false,
        val pcm: Boolean = false,
        /** Each entry: null = explicit (2 negative, 1 positive), else inter-predicted with deltaRps. */
        val shortTermRefPicSets: List<Int?> = emptyList(),
        val explicitNegative: Int = 2,
        val explicitPositive: Int = 1,
        val longTermRefPics: Int = -1,
        val vui: Boolean = true,
        val colourDescription: Boolean = true,
        val colourPrimaries: Int = 9,
        val transferCharacteristics: Int = 16,
        val matrixCoeffs: Int = 9,
        val fullRange: Boolean = false,
        val fieldSeq: Boolean = false,
        val aspectRatioExtended: Boolean = false,
        val chromaLoc: Boolean = false,
        val layerId: Int = 0,
        val truncateAfterVui: Boolean = false,
        /** Raw ue(v) overrides used to probe signed-overflow guards. */
        val rawFirstDeltaPocS0Minus1: Int? = null,
        val rawFirstDeltaPocS1Minus1: Int? = null,
        val rawAbsDeltaRpsMinus1: Int? = null,
    )

    fun spsNal(p: SpsParams = SpsParams()): ByteArray {
        val b = BitBuilder()
        b.bits(0, 4).bits(p.maxSubLayersMinus1, 3).bit(1)
        // profile_tier_level
        b.bits(0, 2).bit(0).bits(2, 5)
        b.bits(0x20000000L, 32)
        b.bits(0xB0L, 8).bits(0L, 40)
        b.bits(153, 8)
        val subLayers = minOf(p.maxSubLayersMinus1, 7)
        for (i in 0 until subLayers) {
            b.bit(1).bit(1) // sub_layer_profile_present, sub_layer_level_present
        }
        if (subLayers > 0) {
            for (i in subLayers until 8) b.bits(0, 2)
        }
        for (i in 0 until subLayers) {
            b.bits(0L, 44).bits(0L, 44) // 88 bits profile
            b.bits(120, 8)
        }
        b.ue(0) // sps_seq_parameter_set_id
        b.ue(p.chromaFormatIdc)
        if (p.chromaFormatIdc == 3) b.bit(0)
        b.ue(p.width).ue(p.height)
        if (p.conformanceWindow != null) {
            b.bit(1)
            p.conformanceWindow.forEach { b.ue(it) }
        } else {
            b.bit(0)
        }
        b.ue(p.bitDepthLuma - 8).ue(p.bitDepthChroma - 8)
        b.ue(p.log2MaxPocLsbMinus4)
        b.bit(1) // sps_sub_layer_ordering_info_present_flag
        for (i in 0..subLayers) {
            b.ue(4).ue(2).ue(0)
        }
        b.ue(0).ue(3).ue(0).ue(3).ue(1).ue(1)
        b.flag(p.scalingList)
        if (p.scalingList) {
            b.bit(1) // sps_scaling_list_data_present_flag
            for (sizeId in 0 until 4) {
                var matrixId = 0
                while (matrixId < 6) {
                    if ((sizeId + matrixId) % 2 == 0) {
                        b.bit(0).ue(0)
                    } else {
                        b.bit(1)
                        val coefNum = minOf(64, 1 shl (4 + (sizeId shl 1)))
                        if (sizeId > 1) b.se(-3)
                        for (i in 0 until coefNum) b.se(if (i % 3 == 0) 2 else -1)
                    }
                    matrixId += if (sizeId == 3) 3 else 1
                }
            }
        }
        b.bit(1).bit(1) // amp, sao
        b.flag(p.pcm)
        if (p.pcm) {
            b.bits(7, 4).bits(7, 4).ue(0).ue(1).bit(0)
        }
        b.ue(p.shortTermRefPicSets.size)
        var prevS0 = IntArray(0)
        var prevS1 = IntArray(0)
        p.shortTermRefPicSets.forEachIndexed { idx, deltaRps ->
            if (idx != 0) b.flag(deltaRps != null)
            if (deltaRps != null && idx != 0) {
                b.bit(if (deltaRps < 0) 1 else 0)
                b.ue(p.rawAbsDeltaRpsMinus1 ?: (kotlin.math.abs(deltaRps) - 1))
                val numDelta = prevS0.size + prevS1.size
                for (j in 0..numDelta) {
                    // Alternate used_by_curr_pic_flag = 1 and (0, use_delta_flag = 1): all used.
                    if (j % 2 == 0) b.bit(1) else b.bit(0).bit(1)
                }
                // Derivation of H.265 7.4.8 with every use_delta_flag equal to 1.
                val s0 = ArrayList<Int>()
                for (j in prevS1.indices.reversed()) {
                    val d = prevS1[j] + deltaRps
                    if (d < 0) s0 += d
                }
                if (deltaRps < 0) s0 += deltaRps
                for (j in prevS0.indices) {
                    val d = prevS0[j] + deltaRps
                    if (d < 0) s0 += d
                }
                val s1 = ArrayList<Int>()
                for (j in prevS0.indices.reversed()) {
                    val d = prevS0[j] + deltaRps
                    if (d > 0) s1 += d
                }
                if (deltaRps > 0) s1 += deltaRps
                for (j in prevS1.indices) {
                    val d = prevS1[j] + deltaRps
                    if (d > 0) s1 += d
                }
                prevS0 = s0.toIntArray()
                prevS1 = s1.toIntArray()
            } else {
                b.ue(p.explicitNegative).ue(p.explicitPositive)
                val s0 = IntArray(p.explicitNegative)
                repeat(p.explicitNegative) {
                    b.ue(if (it == 0) p.rawFirstDeltaPocS0Minus1 ?: it else it).bit(1)
                    s0[it] = (if (it > 0) s0[it - 1] else 0) - (it + 1)
                }
                val s1 = IntArray(p.explicitPositive)
                repeat(p.explicitPositive) {
                    b.ue(if (it == 0) p.rawFirstDeltaPocS1Minus1 ?: it else it).bit(1)
                    s1[it] = (if (it > 0) s1[it - 1] else 0) + (it + 1)
                }
                prevS0 = s0
                prevS1 = s1
            }
        }
        if (p.longTermRefPics >= 0) {
            b.bit(1).ue(p.longTermRefPics)
            repeat(p.longTermRefPics) { b.bits(it, p.log2MaxPocLsbMinus4 + 4).bit(1) }
        } else {
            b.bit(0)
        }
        b.bit(1).bit(1) // temporal mvp, strong intra smoothing
        b.flag(p.vui)
        if (p.vui) {
            b.flag(p.aspectRatioExtended)
            if (p.aspectRatioExtended) b.bits(255, 8).bits(4, 16).bits(3, 16)
            b.bit(0) // overscan_info_present_flag
            b.bit(1) // video_signal_type_present_flag
            b.bits(5, 3).flag(p.fullRange).flag(p.colourDescription)
            if (p.colourDescription) {
                b.bits(p.colourPrimaries, 8).bits(p.transferCharacteristics, 8).bits(p.matrixCoeffs, 8)
            }
            b.flag(p.chromaLoc)
            if (p.chromaLoc) b.ue(2).ue(2)
            b.bit(0) // neutral_chroma_indication_flag
            b.flag(p.fieldSeq)
            if (!p.truncateAfterVui) {
                b.bit(0) // frame_field_info_present_flag
                b.bit(0) // default_display_window_flag
                b.bit(0) // vui_timing_info_present_flag
                b.bit(0) // bitstream_restriction_flag
            }
        }
        if (!p.truncateAfterVui) {
            b.bit(0) // sps_extension_present_flag
            b.trailingBits()
        } else {
            b.alignZero()
        }
        val payload = b.toByteArray()
        return nal(33, payload, p.layerId)
    }

    fun lengthDelimited(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            out.write((nal.size ushr 24) and 0xFF)
            out.write((nal.size ushr 16) and 0xFF)
            out.write((nal.size ushr 8) and 0xFF)
            out.write(nal.size and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** `#122`-style v1 distribution (published hdr10plus_tool sample). */
    val VECTOR_122_PERCENTAGES = intArrayOf(1, 5, 10, 25, 50, 75, 90, 95, 99)
    val VECTOR_122_PERCENTILES = intArrayOf(1, 73273, 89, 1, 8, 19, 1254, 11392, 64480)
}
