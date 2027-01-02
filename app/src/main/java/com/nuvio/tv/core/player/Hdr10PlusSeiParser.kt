package com.nuvio.tv.core.player

/**
 * Dynamic HDR10+ metadata (SMPTE ST 2094-40) extracted from one valid
 * `user_data_registered_itu_t_t35` SEI message. Only window 0 is kept: it covers the
 * whole picture and is the one used for the Dolby Vision L1 mapping.
 *
 * Luminance values keep the bitstream units (0.1 cd/m², saturated to 100 000).
 */
internal class Hdr10PlusDynamicMetadata(
    val applicationVersion: Int,
    val numWindows: Int,
    val targetedSystemDisplayMaximumLuminance: Long,
    val maxScl: IntArray,
    val averageMaxRgb: Int,
    val distributionPercentages: IntArray,
    val distributionPercentiles: IntArray,
    val fractionBrightPixels: Int,
) {
    val distributionCount: Int get() = distributionPercentages.size
}

/** Mastering display colour volume (SEI 137) luminance fields, in 0.0001 cd/m². */
internal data class Hdr10MasteringDisplayLuminance(val maxLuminance: Long, val minLuminance: Long)

/** Content light level information (SEI 144), in cd/m². */
internal data class Hdr10ContentLightLevel(val maxContentLightLevel: Int, val maxFrameAverageLightLevel: Int)

/**
 * Result of one strict walk over all messages of an HEVC SEI NAL unit. Reused across calls
 * ([reset] clears it) so the per-AU path does not allocate for SEI NALs without HDR10+.
 */
internal class SeiEnvelopeScan {
    /** The envelope cannot be split into messages safely (truncation, overflow, junk). */
    var malformed: Boolean = false
        internal set
    var malformedReason: String? = null
        internal set
    /** Number of SEI messages in the envelope. */
    var messageCount: Int = 0
        internal set
    /** Messages carrying the 6-byte ST 2094-40 signature, valid or not. */
    var st2094MessageCount: Int = 0
        internal set
    var validDynamicCount: Int = 0
        internal set
    var invalidDynamicCount: Int = 0
        internal set
    /** Several valid ST 2094-40 payloads that differ; [dynamic] is then cleared. */
    var conflictingDynamic: Boolean = false
        internal set
    /** The single valid ST 2094-40 payload of this envelope, if unambiguous. */
    var dynamic: Hdr10PlusDynamicMetadata? = null
        internal set
    /** An alternative transfer characteristics SEI (147) that is truncated or is not PQ. */
    var alternativeTransferIncompatible: Boolean = false
        internal set
    var alternativeTransferPresent: Boolean = false
        internal set
    var masteringDisplay: Hdr10MasteringDisplayLuminance? = null
        internal set
    var contentLightLevel: Hdr10ContentLightLevel? = null
        internal set

    internal var firstValidPayloadOffset: Int = -1
    internal var firstValidPayloadLength: Int = 0

    fun reset() {
        malformed = false
        malformedReason = null
        messageCount = 0
        st2094MessageCount = 0
        validDynamicCount = 0
        invalidDynamicCount = 0
        conflictingDynamic = false
        dynamic = null
        alternativeTransferIncompatible = false
        alternativeTransferPresent = false
        masteringDisplay = null
        contentLightLevel = null
        firstValidPayloadOffset = -1
        firstValidPayloadLength = 0
    }
}

/**
 * Strict HEVC SEI envelope walker and SMPTE ST 2094-40 payload parser used by the
 * HDR10+ to Dolby Vision Profile 8.1 conversion. Pure Kotlin, no Android dependencies.
 *
 * Envelope rules (all messages are always walked, never stopping at the first HDR10+ one):
 *  - `payloadType` / `payloadSize` are accumulated over `0xFF` bytes without truncating them
 *    to 8 bits, must terminate inside the RBSP and must not overflow;
 *  - a message whose payload runs past the RBSP is a truncation;
 *  - `rbsp_trailing_bits` is a `0x80` byte followed only by `0x00` bytes up to the end of the
 *    RBSP; a `0x80` followed by anything else is a legitimate `payloadType = 128` message.
 *
 * A malformed ST 2094-40 payload inside a safe envelope is only counted, never fatal.
 */
internal object Hdr10PlusSeiParser {

    const val MAX_SEI_NAL_BYTES = 64 * 1024
    const val INITIAL_SEI_BUFFER_BYTES = 4 * 1024

    const val NAL_TYPE_PREFIX_SEI = 39
    const val NAL_TYPE_SUFFIX_SEI = 40

    const val SEI_TYPE_USER_DATA_REGISTERED_ITU_T_T35 = 4
    const val SEI_TYPE_MASTERING_DISPLAY_COLOUR_VOLUME = 137
    const val SEI_TYPE_CONTENT_LIGHT_LEVEL_INFO = 144
    const val SEI_TYPE_ALTERNATIVE_TRANSFER_CHARACTERISTICS = 147

    const val ISO_TRANSFER_SMPTE_ST_2084 = 16

    /** `itu_t_t35_country_code`, `terminal_provider_code`, `provider_oriented_code`, `application_identifier`. */
    @JvmField
    val ST2094_40_SIGNATURE: ByteArray = byteArrayOf(
        0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04
    )

    const val MAX_LUMINANCE_VALUE = 100_000

    private const val GEOMETRY_BITS_PER_EXTRA_WINDOW = 153

    /**
     * Removes emulation prevention bytes from the NAL unit at `src[off, off + len)` into [dst].
     * The 2-byte NAL header is copied verbatim. Returns the RBSP length (header included).
     */
    @JvmStatic
    fun unescapeNal(src: ByteArray, off: Int, len: Int, dst: ByteArray): Int {
        require(off >= 0 && len >= 0 && len <= src.size - off) { "NAL range out of bounds" }
        require(dst.size >= len) { "RBSP buffer too small" }
        if (len <= 2) {
            System.arraycopy(src, off, dst, 0, len)
            return len
        }
        dst[0] = src[off]
        dst[1] = src[off + 1]
        var out = 2
        var zeros = 0
        val end = off + len
        var i = off + 2
        while (i < end) {
            val b = src[i].toInt() and 0xFF
            if (zeros >= 2 && b == 0x03) {
                zeros = 0
                i++
                continue
            }
            dst[out++] = b.toByte()
            zeros = if (b == 0) zeros + 1 else 0
            i++
        }
        return out
    }

    /** Whether `rbsp[pos, len)` is exactly `rbsp_trailing_bits`: `0x80` then only `0x00`. */
    @JvmStatic
    fun isRbspTrailingBits(rbsp: ByteArray, pos: Int, len: Int): Boolean {
        if (pos >= len || (rbsp[pos].toInt() and 0xFF) != 0x80) return false
        for (i in pos + 1 until len) {
            if (rbsp[i].toInt() != 0) return false
        }
        return true
    }

    /**
     * Walks every SEI message of an unescaped SEI NAL (`rbsp[0, rbspLen)`, header included)
     * and fills [out]. Returns `false` when the envelope cannot be split safely.
     */
    fun scanSeiRbsp(rbsp: ByteArray, rbspLen: Int, out: SeiEnvelopeScan): Boolean {
        out.reset()
        if (rbspLen > MAX_SEI_NAL_BYTES) return fail(out, "SEI NAL larger than 64 KiB")
        if (rbspLen < 3) return fail(out, "SEI NAL without messages")
        var pos = 2
        while (pos < rbspLen) {
            if (isRbspTrailingBits(rbsp, pos, rbspLen)) {
                return finish(out)
            }
            var payloadType = 0
            while (true) {
                if (pos >= rbspLen) return fail(out, "unterminated payloadType")
                val b = rbsp[pos++].toInt() and 0xFF
                if (payloadType > Int.MAX_VALUE - b) return fail(out, "payloadType overflow")
                payloadType += b
                if (b != 0xFF) break
            }
            var payloadSize = 0
            while (true) {
                if (pos >= rbspLen) return fail(out, "unterminated payloadSize")
                val b = rbsp[pos++].toInt() and 0xFF
                if (payloadSize > Int.MAX_VALUE - b) return fail(out, "payloadSize overflow")
                payloadSize += b
                if (b != 0xFF) break
            }
            if (payloadSize > rbspLen - pos) return fail(out, "truncated SEI payload")
            out.messageCount++
            onMessage(rbsp, payloadType, pos, payloadSize, out)
            pos += payloadSize
        }
        // Messages parsed completely but rbsp_trailing_bits are missing: still separable.
        return finish(out)
    }

    /** Whether the message at `data[off, off + size)` with [payloadType] is an ST 2094-40 one. */
    @JvmStatic
    fun isSt2094_40Message(payloadType: Int, data: ByteArray, off: Int, size: Int): Boolean {
        if (payloadType != SEI_TYPE_USER_DATA_REGISTERED_ITU_T_T35 || size < ST2094_40_SIGNATURE.size) {
            return false
        }
        for (i in ST2094_40_SIGNATURE.indices) {
            if (data[off + i] != ST2094_40_SIGNATURE[i]) return false
        }
        return true
    }

    private fun onMessage(
        rbsp: ByteArray,
        payloadType: Int,
        payloadOffset: Int,
        payloadSize: Int,
        out: SeiEnvelopeScan
    ) {
        when (payloadType) {
            SEI_TYPE_USER_DATA_REGISTERED_ITU_T_T35 -> {
                if (!isSt2094_40Message(payloadType, rbsp, payloadOffset, payloadSize)) return
                out.st2094MessageCount++
                val parsed = parseSt2094_40Payload(rbsp, payloadOffset, payloadSize)
                if (parsed == null) {
                    out.invalidDynamicCount++
                    return
                }
                out.validDynamicCount++
                if (out.firstValidPayloadOffset < 0) {
                    out.firstValidPayloadOffset = payloadOffset
                    out.firstValidPayloadLength = payloadSize
                    out.dynamic = parsed
                } else if (!rangesEqual(
                        rbsp,
                        out.firstValidPayloadOffset,
                        out.firstValidPayloadLength,
                        payloadOffset,
                        payloadSize
                    )
                ) {
                    out.conflictingDynamic = true
                }
            }
            SEI_TYPE_ALTERNATIVE_TRANSFER_CHARACTERISTICS -> {
                out.alternativeTransferPresent = true
                if (payloadSize < 1 ||
                    (rbsp[payloadOffset].toInt() and 0xFF) != ISO_TRANSFER_SMPTE_ST_2084
                ) {
                    out.alternativeTransferIncompatible = true
                }
            }
            SEI_TYPE_MASTERING_DISPLAY_COLOUR_VOLUME -> {
                if (payloadSize >= 24 && out.masteringDisplay == null) {
                    val max = readU32(rbsp, payloadOffset + 16)
                    val min = readU32(rbsp, payloadOffset + 20)
                    out.masteringDisplay = Hdr10MasteringDisplayLuminance(max, min)
                }
            }
            SEI_TYPE_CONTENT_LIGHT_LEVEL_INFO -> {
                if (payloadSize >= 4 && out.contentLightLevel == null) {
                    out.contentLightLevel = Hdr10ContentLightLevel(
                        readU16(rbsp, payloadOffset),
                        readU16(rbsp, payloadOffset + 2)
                    )
                }
            }
        }
    }

    private fun finish(out: SeiEnvelopeScan): Boolean {
        if (out.conflictingDynamic) {
            // Several valid but different ST 2094-40 payloads in one envelope: invalid payload.
            out.dynamic = null
        }
        return true
    }

    private fun fail(out: SeiEnvelopeScan, reason: String): Boolean {
        out.malformed = true
        out.malformedReason = reason
        out.dynamic = null
        return false
    }

    private fun rangesEqual(data: ByteArray, aOff: Int, aLen: Int, bOff: Int, bLen: Int): Boolean {
        if (aLen != bLen) return false
        for (i in 0 until aLen) {
            if (data[aOff + i] != data[bOff + i]) return false
        }
        return true
    }

    private fun readU16(data: ByteArray, off: Int): Int =
        ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)

    private fun readU32(data: ByteArray, off: Int): Long =
        ((data[off].toLong() and 0xFF) shl 24) or
            ((data[off + 1].toLong() and 0xFF) shl 16) or
            ((data[off + 2].toLong() and 0xFF) shl 8) or
            (data[off + 3].toLong() and 0xFF)

    /**
     * Parses an ST 2094-40 payload (`data[off, off + size)` starting at the T.35 country code).
     * Returns `null` for an invalid payload: wrong signature, `application_version >= 2`,
     * `num_windows == 0`, invalid or non-increasing distribution percentages, or any read past
     * the payload size.
     */
    fun parseSt2094_40Payload(data: ByteArray, off: Int, size: Int): Hdr10PlusDynamicMetadata? {
        if (size < ST2094_40_SIGNATURE.size || off < 0 || size > data.size - off) return null
        if (!isSt2094_40Message(SEI_TYPE_USER_DATA_REGISTERED_ITU_T_T35, data, off, size)) return null
        val reader = BoundedBitReader(data, off + ST2094_40_SIGNATURE.size, off + size)
        return try {
            val applicationVersion = reader.readBits(8)
            if (applicationVersion >= 2) return null
            val numWindows = reader.readBits(2)
            if (numWindows == 0) return null
            for (w in 1 until numWindows) {
                reader.skipBits(GEOMETRY_BITS_PER_EXTRA_WINDOW)
            }
            val targetedMaxLuminance = reader.readBitsLong(27)
            if (reader.readBit()) {
                val rows = reader.readBits(5)
                val cols = reader.readBits(5)
                reader.skipBits(rows * cols * 4)
            }
            var maxScl = IntArray(3)
            var averageMaxRgb = 0
            var percentages = IntArray(0)
            var percentiles = IntArray(0)
            var fractionBrightPixels = 0
            for (w in 0 until numWindows) {
                val windowMaxScl = IntArray(3) { saturate(reader.readBits(17)) }
                val windowAverage = saturate(reader.readBits(17))
                val count = reader.readBits(4)
                val windowPercentages = IntArray(count)
                val windowPercentiles = IntArray(count)
                for (i in 0 until count) {
                    val percentage = reader.readBits(7)
                    val percentile = reader.readBits(17)
                    if (percentage > 100) return null
                    if (i > 0 && percentage <= windowPercentages[i - 1]) return null
                    windowPercentages[i] = percentage
                    windowPercentiles[i] = saturate(percentile)
                }
                val windowFraction = reader.readBits(10)
                if (w == 0) {
                    maxScl = windowMaxScl
                    averageMaxRgb = windowAverage
                    percentages = windowPercentages
                    percentiles = windowPercentiles
                    fractionBrightPixels = windowFraction
                }
            }
            if (reader.readBit()) {
                val rows = reader.readBits(5)
                val cols = reader.readBits(5)
                reader.skipBits(rows * cols * 4)
            }
            for (w in 0 until numWindows) {
                if (reader.readBit()) {
                    reader.skipBits(12 + 12)
                    val anchors = reader.readBits(4)
                    reader.skipBits(anchors * 10)
                }
                if (reader.readBit()) {
                    reader.skipBits(6)
                }
            }
            Hdr10PlusDynamicMetadata(
                applicationVersion = applicationVersion,
                numWindows = numWindows,
                targetedSystemDisplayMaximumLuminance = targetedMaxLuminance,
                maxScl = maxScl,
                averageMaxRgb = averageMaxRgb,
                distributionPercentages = percentages,
                distributionPercentiles = percentiles,
                fractionBrightPixels = fractionBrightPixels,
            )
        } catch (_: BoundedBitReader.OutOfBitsException) {
            null
        }
    }

    private fun saturate(value: Int): Int = if (value > MAX_LUMINANCE_VALUE) MAX_LUMINANCE_VALUE else value
}

/** MSB-first bit reader over `data[start, end)` that refuses to read past [end]. */
internal class BoundedBitReader(
    private val data: ByteArray,
    start: Int,
    private val end: Int
) {
    class OutOfBitsException : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private var bytePos = start
    private var bitPos = 0

    fun bitsLeft(): Long = (end - bytePos).toLong() * 8 - bitPos

    fun readBit(): Boolean = readBits(1) == 1

    fun readBits(count: Int): Int {
        require(count in 0..31)
        return readBitsLong(count).toInt()
    }

    fun readBitsLong(count: Int): Long {
        require(count in 0..63)
        if (count.toLong() > bitsLeft()) throw OutOfBitsException()
        var value = 0L
        repeat(count) {
            val bit = (data[bytePos].toInt() ushr (7 - bitPos)) and 1
            value = (value shl 1) or bit.toLong()
            bitPos++
            if (bitPos == 8) {
                bitPos = 0
                bytePos++
            }
        }
        return value
    }

    fun skipBits(count: Int) {
        if (count < 0 || count.toLong() > bitsLeft()) throw OutOfBitsException()
        val total = bitPos + count
        bytePos += total / 8
        bitPos = total % 8
    }

    /** Unsigned Exp-Golomb; values that do not fit a non-negative Int are rejected. */
    fun readUe(): Int {
        var leadingZeros = 0
        while (!readBit()) {
            leadingZeros++
            if (leadingZeros > 31) throw OutOfBitsException()
        }
        if (leadingZeros == 0) return 0
        val suffix = readBitsLong(leadingZeros)
        val value = (1L shl leadingZeros) - 1 + suffix
        if (value > Int.MAX_VALUE) throw OutOfBitsException()
        return value.toInt()
    }

    fun readSe(): Int {
        val codeNum = readUe().toLong()
        val magnitude = (codeNum + 1) / 2
        return (if (codeNum % 2 == 1L) magnitude else -magnitude).toInt()
    }
}
