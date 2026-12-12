package com.nuvio.tv.core.player

import android.util.Log
import androidx.media3.common.util.UnstableApi
import java.io.ByteArrayOutputStream

/**
 * Strips HDR10+ SEI messages from an HEVC bitstream, leaving the HDR10 base
 * layer and all other SEI content intact.
 *
 * HDR10+ metadata arrives as user_data_registered_itu_t_t35 SEI (payload type 4)
 * inside HEVC Prefix SEI (NAL type 39) or Suffix SEI (NAL type 40) NAL units.
 * Identified by: ITU-T T.35 country_code=0xB5, provider_code=0x003C (Samsung),
 * provider_oriented_code=0x0001.
 *
 * Per-SEI-message filtering is used: non-HDR10+ messages in the same NAL unit
 * are preserved. If an entire SEI NAL contains only HDR10+ messages it is
 * dropped; if it has mixed content the NAL is reconstructed without HDR10+.
 */
@UnstableApi
internal object HevcHdr10PlusStripper {

    private const val NAL_TYPE_PREFIX_SEI = 39
    private const val NAL_TYPE_SUFFIX_SEI = 40
    private const val SEI_PAYLOAD_TYPE_USER_DATA_REGISTERED = 4

    // ITU-T T.35: country_code=0xB5 (USA), provider_code=0x003C, provider_oriented_code=0x0001
    private val HDR10_PLUS_T35_SIGNATURE = byteArrayOf(
        0xB5.toByte(), 0x00, 0x3C.toByte(), 0x00, 0x01
    )

    // SMPTE ST 2094-40 HDR10+ requires application_identifier=0x04 after provider_oriented_code.
    private val HDR10_PLUS_ST2094_40_SIGNATURE = byteArrayOf(
        0xB5.toByte(), 0x00, 0x3C.toByte(), 0x00, 0x01, 0x04
    )

    const val SEI_STATE_UNKNOWN = -1
    const val SEI_STATE_ABSENT = 0
    const val SEI_STATE_PRESENT = 1

    /**
     * Inspects a length-delimited HEVC sample slice for an HDR10+ (ST 2094-40)
     * user_data_registered_itu_t_t35 SEI message in any Prefix/Suffix SEI NAL unit.
     *
     * Returns [SEI_STATE_PRESENT] when a valid ST 2094-40 HDR10+ SEI is found,
     * [SEI_STATE_UNKNOWN] if the sample or any Prefix/Suffix SEI NAL is malformed/truncated
     * without finding HDR10+, or [SEI_STATE_ABSENT] when the sample parsed cleanly without HDR10+.
     */
    fun inspectHdr10PlusSeiLengthDelimited(
        sample: ByteArray,
        offset: Int,
        length: Int,
        nalLengthFieldLength: Int
    ): Int {
        if (nalLengthFieldLength !in 1..4 ||
            offset < 0 ||
            length < nalLengthFieldLength ||
            length > sample.size - offset
        ) {
            return SEI_STATE_UNKNOWN
        }
        val end = offset + length
        var pos = offset
        var sawMalformed = false
        while (pos <= end - nalLengthFieldLength) {
            var nalSize = 0
            for (i in 0 until nalLengthFieldLength) {
                nalSize = (nalSize shl 8) or (sample[pos + i].toInt() and 0xFF)
            }
            val nalStart = pos + nalLengthFieldLength
            if (nalSize < 2 || nalSize > end - nalStart) {
                return SEI_STATE_UNKNOWN
            }
            val nalType = (sample[nalStart].toInt() ushr 1) and 0x3F
            val layerId = ((sample[nalStart].toInt() and 0x01) shl 5) or
                ((sample[nalStart + 1].toInt() ushr 3) and 0x1F)
            if (layerId == 0 && (nalType == NAL_TYPE_PREFIX_SEI || nalType == NAL_TYPE_SUFFIX_SEI)) {
                when (inspectHdr10PlusSeiInNal(sample, nalStart, nalSize)) {
                    SEI_STATE_PRESENT -> return SEI_STATE_PRESENT
                    SEI_STATE_UNKNOWN -> sawMalformed = true
                }
            }
            pos = nalStart + nalSize
        }
        if (pos != end) {
            return SEI_STATE_UNKNOWN
        }
        return if (sawMalformed) SEI_STATE_UNKNOWN else SEI_STATE_ABSENT
    }

    /**
     * Returns true if a length-delimited HEVC sample slice contains an HDR10+ (ST 2094-40)
     * user_data_registered_itu_t_t35 SEI message in any Prefix/Suffix SEI NAL unit.
     */
    fun containsHdr10PlusSeiLengthDelimited(
        sample: ByteArray,
        offset: Int,
        length: Int,
        nalLengthFieldLength: Int
    ): Boolean = inspectHdr10PlusSeiLengthDelimited(sample, offset, length, nalLengthFieldLength) ==
        SEI_STATE_PRESENT

    internal fun inspectHdr10PlusSeiInNal(data: ByteArray, nalOffset: Int, nalSize: Int): Int {
        if (nalSize < 3 || nalOffset < 0 || nalSize > data.size - nalOffset) {
            return SEI_STATE_UNKNOWN
        }
        val rbsp = ByteArray(nalSize)
        rbsp[0] = data[nalOffset]
        rbsp[1] = data[nalOffset + 1]
        var rbspLen = 2
        var i = nalOffset + 2
        val end = nalOffset + nalSize
        while (i < end) {
            if (i + 2 < end && data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 3) {
                rbsp[rbspLen++] = 0
                rbsp[rbspLen++] = 0
                i += 3
            } else {
                rbsp[rbspLen++] = data[i++]
            }
        }

        var pos = 2
        while (pos < rbspLen) {
            if (rbspLen - pos == 1 && (rbsp[pos].toInt() and 0xFF) == 0x80) break
            var payloadType = 0
            var typeTerminated = false
            while (pos < rbspLen) {
                val b = rbsp[pos++].toInt() and 0xFF
                if (payloadType > Int.MAX_VALUE - b) return SEI_STATE_UNKNOWN
                payloadType += b
                if (b != 0xFF) {
                    typeTerminated = true
                    break
                }
            }
            if (!typeTerminated || pos >= rbspLen) return SEI_STATE_UNKNOWN

            var payloadSize = 0
            var sizeTerminated = false
            while (pos < rbspLen) {
                val b = rbsp[pos++].toInt() and 0xFF
                if (payloadSize > Int.MAX_VALUE - b) return SEI_STATE_UNKNOWN
                payloadSize += b
                if (b != 0xFF) {
                    sizeTerminated = true
                    break
                }
            }
            if (!sizeTerminated || payloadSize < 0 || payloadSize > rbspLen - pos) {
                return SEI_STATE_UNKNOWN
            }
            if (payloadType == SEI_PAYLOAD_TYPE_USER_DATA_REGISTERED &&
                payloadSize >= HDR10_PLUS_ST2094_40_SIGNATURE.size &&
                matchesSignature(rbsp, pos, HDR10_PLUS_ST2094_40_SIGNATURE)
            ) {
                return SEI_STATE_PRESENT
            }
            pos += payloadSize
        }
        return SEI_STATE_ABSENT
    }

    internal fun containsHdr10PlusSeiInNal(data: ByteArray, nalOffset: Int, nalSize: Int): Boolean =
        inspectHdr10PlusSeiInNal(data, nalOffset, nalSize) == SEI_STATE_PRESENT

    /**
     * Rewrites a length-delimited (MP4/fMP4) sample, removing HDR10+ SEI messages.
     * Returns the rewritten bytes, or null if nothing was stripped.
     */
    fun stripHdr10PlusLengthDelimited(
        sample: ByteArray,
        sampleLen: Int,
        nalLengthFieldLength: Int
    ): ByteArray? {
        if (sampleLen < nalLengthFieldLength) return null
        val out = ByteArrayOutputStream(sampleLen)
        var pos = 0
        var changed = false
        while (pos + nalLengthFieldLength <= sampleLen) {
            var nalSize = 0
            for (i in 0 until nalLengthFieldLength) {
                nalSize = (nalSize shl 8) or (sample[pos + i].toInt() and 0xFF)
            }
            val nalStart = pos + nalLengthFieldLength
            if (nalSize <= 0 || nalStart + nalSize > sampleLen) {
                // Fallback: If length field parsing fails due to missing/corrupted CSD,
                // perform an emergency Annex-B byte scan pass over this sample frame.
                return stripHdr10PlusAnnexB(sample, sampleLen)
            }
            val nalType = (sample[nalStart].toInt() ushr 1) and 0x3F
            if (nalType == NAL_TYPE_PREFIX_SEI || nalType == NAL_TYPE_SUFFIX_SEI) {
                val filtered = filterSeiNal(sample, nalStart, nalSize)
                when {
                    filtered == null -> {
                        // No HDR10+ in this NAL; keep as-is
                        for (i in nalLengthFieldLength - 1 downTo 0) {
                            out.write((nalSize ushr (i * 8)) and 0xFF)
                        }
                        out.write(sample, nalStart, nalSize)
                    }
                    filtered.isNotEmpty() -> {
                        // Some HDR10+ stripped; output reduced SEI NAL
                        changed = true
                        for (i in nalLengthFieldLength - 1 downTo 0) {
                            out.write((filtered.size ushr (i * 8)) and 0xFF)
                        }
                        out.write(filtered)
                    }
                    else -> changed = true // entire NAL was HDR10+; drop it
                }
            } else {
                for (i in nalLengthFieldLength - 1 downTo 0) {
                    out.write((nalSize ushr (i * 8)) and 0xFF)
                }
                out.write(sample, nalStart, nalSize)
            }
            pos = nalStart + nalSize
        }
        return if (changed) out.toByteArray() else null
    }

    /**
     * Rewrites an Annex-B (TS/raw HEVC) sample, removing HDR10+ SEI messages.
     * Returns the rewritten bytes, or null if nothing was stripped.
     */
    fun stripHdr10PlusAnnexB(sample: ByteArray, sampleLen: Int): ByteArray? {
        val out = ByteArrayOutputStream(sampleLen)
        var scan = 0
        var changed = false
        while (scan < sampleLen) {
            val startCode = findStartCode(sample, scan, sampleLen)
            if (startCode < 0) {
                out.write(sample, scan, sampleLen - scan)
                break
            }
            val scLen = startCodeLength(sample, startCode, sampleLen)
            val nalBegin = startCode + scLen
            val nextStartCode = findStartCode(sample, nalBegin + 2, sampleLen)
            val nalEnd = if (nextStartCode < 0) sampleLen else nextStartCode

            if (startCode > scan) out.write(sample, scan, startCode - scan)

            if (nalBegin < nalEnd) {
                val nalSize = nalEnd - nalBegin
                val nalType = (sample[nalBegin].toInt() ushr 1) and 0x3F
                if (nalType == NAL_TYPE_PREFIX_SEI || nalType == NAL_TYPE_SUFFIX_SEI) {
                    val filtered = filterSeiNal(sample, nalBegin, nalSize)
                    when {
                        filtered == null -> out.write(sample, startCode, nalEnd - startCode)
                        filtered.isNotEmpty() -> {
                            changed = true
                            out.write(sample, startCode, scLen)
                            out.write(filtered)
                        }
                        else -> changed = true // entire NAL was HDR10+; drop it
                    }
                } else {
                    out.write(sample, startCode, nalEnd - startCode)
                }
            }
            scan = nalEnd
        }
        return if (changed) out.toByteArray() else null
    }

    /**
     * Parses a SEI NAL unit and removes HDR10+ messages.
     * Returns null  → no HDR10+ found (caller keeps original)
     * Returns empty → all messages were HDR10+ (caller drops NAL)
     * Returns bytes → filtered NAL with HDR10+ messages removed
     */
    private fun filterSeiNal(data: ByteArray, nalOffset: Int, nalSize: Int): ByteArray? {
        if (nalSize < 3) return null

        // 1. Un-escape the NAL unit payload to get raw RBSP bytes (remove 0x00 0x00 0x03)
        val rbsp = ByteArrayOutputStream(nalSize)
        // Preserve the 2-byte HEVC NAL header
        rbsp.write(data[nalOffset].toInt() and 0xFF)
        rbsp.write(data[nalOffset + 1].toInt() and 0xFF)

        var i = nalOffset + 2
        val end = nalOffset + nalSize
        while (i < end) {
            if (i + 2 < end && data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 3) {
                rbsp.write(0)
                rbsp.write(0)
                i += 3
            } else {
                rbsp.write(data[i].toInt() and 0xFF)
                i++
            }
        }

        val rbspData = rbsp.toByteArray()
        val rbspEnd = rbspData.size

        // 2. Filter out HDR10+ messages from the un-escaped RBSP data
        val outRbsp = ByteArrayOutputStream(rbspEnd)
        outRbsp.write(rbspData[0].toInt() and 0xFF)
        outRbsp.write(rbspData[1].toInt() and 0xFF)

        var pos = 2
        var hasHdr10Plus = false

        while (pos < rbspEnd) {
            // Lone 0x80 at end = RBSP stop bit; nothing more to parse
            if (rbspEnd - pos == 1 && (rbspData[pos].toInt() and 0xFF) == 0x80) break

            val msgStart = pos

            // Read SEI payloadType (variable-length encoding)
            var payloadType = 0
            while (pos < rbspEnd) {
                val b = rbspData[pos++].toInt() and 0xFF
                payloadType += b
                if (b != 0xFF) break
            }

            // Read SEI payloadSize (variable-length encoding)
            var payloadSize = 0
            while (pos < rbspEnd) {
                val b = rbspData[pos++].toInt() and 0xFF
                payloadSize += b
                if (b != 0xFF) break
            }

            if (pos + payloadSize > rbspEnd) return null // malformed; keep original
            val payloadStart = pos
            pos += payloadSize
            val msgEnd = pos

            if (payloadType == SEI_PAYLOAD_TYPE_USER_DATA_REGISTERED &&
                payloadSize >= HDR10_PLUS_T35_SIGNATURE.size &&
                matchesSignature(rbspData, payloadStart, HDR10_PLUS_T35_SIGNATURE)
            ) {
                hasHdr10Plus = true // strip this SEI message
            } else {
                outRbsp.write(rbspData, msgStart, msgEnd - msgStart) // keep verbatim
            }
        }

        if (!hasHdr10Plus) return null
        if (outRbsp.size() <= 2) return ByteArray(0) // only NAL header left → whole NAL was HDR10+

        outRbsp.write(0x80) // RBSP stop bit
        val filteredRbsp = outRbsp.toByteArray()

        // 3. Re-escape the modified RBSP data back into a valid NAL unit payload
        val finalNal = ByteArrayOutputStream(filteredRbsp.size)
        finalNal.write(filteredRbsp[0].toInt() and 0xFF)
        finalNal.write(filteredRbsp[1].toInt() and 0xFF)

        var consecutiveZeros = 0
        if (filteredRbsp[0] == 0.toByte()) consecutiveZeros++
        if (filteredRbsp[1] == 0.toByte()) {
            consecutiveZeros = if (consecutiveZeros == 1) 2 else 1
        } else {
            consecutiveZeros = 0
        }

        for (j in 2 until filteredRbsp.size) {
            val b = filteredRbsp[j].toInt() and 0xFF
            if (consecutiveZeros == 2 && (b == 0 || b == 1 || b == 2 || b == 3)) {
                finalNal.write(0x03)
                consecutiveZeros = 0
            }
            finalNal.write(b)
            if (b == 0) {
                consecutiveZeros++
            } else {
                consecutiveZeros = 0
            }
        }

        return finalNal.toByteArray()
    }

    // ── Strict variants (HDR10+ to Dolby Vision 8.1 promotion only) ──
    //
    // Used only for promoted tracks and their hvcC CSD. Unlike [filterSeiNal] they match the full
    // 6-byte ST 2094-40 signature (application_identifier = 4), only touch base-layer SEI, walk
    // every message with overflow / termination guards, honour rbsp_trailing_bits and re-escape
    // from the start of the RBSP payload. The legacy 5-byte path above stays untouched.

    /** [filterSeiNalStrictInto] result: no ST 2094-40 message, keep the NAL verbatim. */
    const val STRICT_FILTER_KEEP = -1
    /** [filterSeiNalStrictInto] result: the NAL only carried ST 2094-40 messages, drop it. */
    const val STRICT_FILTER_DROP = 0
    /** [filterSeiNalStrictInto] result: the SEI envelope cannot be split safely. */
    const val STRICT_FILTER_MALFORMED = -2

    /** Minimum [filterSeiNalStrictInto] output capacity for a SEI NAL of [nalLength] bytes. */
    @JvmStatic
    fun strictFilterOutputCapacity(nalLength: Int): Int = nalLength + nalLength / 2 + 3

    /**
     * Removes every ST 2094-40 message from the base-layer SEI NAL at `src[off, off + len)`
     * (header included, still escaped), writing the re-escaped NAL into [out].
     *
     * @param rbsp Scratch buffer of at least [len] bytes; on return it holds the unescaped NAL.
     * @param out Output buffer of at least [strictFilterOutputCapacity] bytes.
     * @return [STRICT_FILTER_KEEP], [STRICT_FILTER_DROP], [STRICT_FILTER_MALFORMED] or the length
     *     of the filtered NAL written to [out].
     */
    @JvmStatic
    fun filterSeiNalStrictInto(src: ByteArray, off: Int, len: Int, rbsp: ByteArray, out: ByteArray): Int {
        if (len < 3 || len > Hdr10PlusSeiParser.MAX_SEI_NAL_BYTES) return STRICT_FILTER_MALFORMED
        val rbspLen = Hdr10PlusSeiParser.unescapeNal(src, off, len, rbsp)
        return filterUnescapedSeiStrictInto(rbsp, rbspLen, out)
    }

    /** Same as [filterSeiNalStrictInto] over an already unescaped SEI NAL (`rbsp[0, rbspLen)`). */
    @JvmStatic
    fun filterUnescapedSeiStrictInto(rbsp: ByteArray, rbspLen: Int, out: ByteArray): Int {
        if (rbspLen < 3) return STRICT_FILTER_MALFORMED
        val nalType = (rbsp[0].toInt() ushr 1) and 0x3F
        val layerId = ((rbsp[0].toInt() and 0x01) shl 5) or ((rbsp[1].toInt() ushr 3) and 0x1F)
        if (layerId != 0 || (nalType != NAL_TYPE_PREFIX_SEI && nalType != NAL_TYPE_SUFFIX_SEI)) {
            return STRICT_FILTER_KEEP
        }
        val header = IntArray(3)
        // Pass 1: validate the envelope and count ST 2094-40 / other messages.
        var st2094Count = 0
        var keptCount = 0
        var pos = 2
        while (pos < rbspLen) {
            if (Hdr10PlusSeiParser.isRbspTrailingBits(rbsp, pos, rbspLen)) break
            if (!readSeiMessageHeader(rbsp, pos, rbspLen, header)) return STRICT_FILTER_MALFORMED
            val payloadStart = header[0]
            val payloadType = header[1]
            val payloadSize = header[2]
            if (Hdr10PlusSeiParser.isSt2094_40Message(payloadType, rbsp, payloadStart, payloadSize)) {
                st2094Count++
            } else {
                keptCount++
            }
            pos = payloadStart + payloadSize
        }
        if (st2094Count == 0) return STRICT_FILTER_KEEP
        if (keptCount == 0) return STRICT_FILTER_DROP
        require(out.size >= strictFilterOutputCapacity(rbspLen)) { "Strict SEI output buffer too small" }
        // Pass 2: header, kept messages verbatim (RBSP), stop bit, re-escaped from the payload start.
        out[0] = rbsp[0]
        out[1] = rbsp[1]
        var o = 2
        var zeros = 0
        pos = 2
        while (pos < rbspLen) {
            if (Hdr10PlusSeiParser.isRbspTrailingBits(rbsp, pos, rbspLen)) break
            readSeiMessageHeader(rbsp, pos, rbspLen, header)
            val payloadStart = header[0]
            val payloadType = header[1]
            val payloadSize = header[2]
            val messageEnd = payloadStart + payloadSize
            if (!Hdr10PlusSeiParser.isSt2094_40Message(payloadType, rbsp, payloadStart, payloadSize)) {
                for (i in pos until messageEnd) {
                    val b = rbsp[i].toInt() and 0xFF
                    if (zeros >= 2 && b <= 3) {
                        out[o++] = 0x03
                        zeros = 0
                    }
                    out[o++] = b.toByte()
                    zeros = if (b == 0) zeros + 1 else 0
                }
            }
            pos = messageEnd
        }
        // rbsp_trailing_bits: 0x80 never needs an emulation prevention byte.
        out[o++] = 0x80.toByte()
        return o
    }

    /**
     * Strict Annex-B variant for `hvcC` CSD (`initializationData`): removes every ST 2094-40
     * message from base-layer SEI NAL units, preserving all other NAL units and messages.
     *
     * @return The rewritten buffer, or `null` when nothing was removed.
     * @throws IllegalArgumentException if a base-layer SEI envelope cannot be split safely.
     */
    @JvmStatic
    fun stripSt2094_40AnnexBStrict(data: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(data.size)
        var changed = false
        var scan = 0
        while (scan < data.size) {
            val startCode = findStartCode(data, scan, data.size)
            if (startCode < 0) {
                out.write(data, scan, data.size - scan)
                break
            }
            if (startCode > scan) out.write(data, scan, startCode - scan)
            val scLen = startCodeLength(data, startCode, data.size)
            val nalBegin = startCode + scLen
            val nextStartCode = findStartCode(data, nalBegin, data.size)
            val nalEnd = if (nextStartCode < 0) data.size else nextStartCode
            val nalSize = nalEnd - nalBegin
            var handled = false
            if (nalSize >= 2) {
                val nalType = (data[nalBegin].toInt() ushr 1) and 0x3F
                val layerId = ((data[nalBegin].toInt() and 0x01) shl 5) or
                    ((data[nalBegin + 1].toInt() ushr 3) and 0x1F)
                if (layerId == 0 && (nalType == NAL_TYPE_PREFIX_SEI || nalType == NAL_TYPE_SUFFIX_SEI)) {
                    val rbsp = ByteArray(nalSize)
                    val filtered = ByteArray(strictFilterOutputCapacity(nalSize))
                    when (val result = filterSeiNalStrictInto(data, nalBegin, nalSize, rbsp, filtered)) {
                        STRICT_FILTER_MALFORMED ->
                            throw IllegalArgumentException("Malformed SEI envelope in hvcC")
                        STRICT_FILTER_KEEP -> Unit
                        STRICT_FILTER_DROP -> {
                            changed = true
                            handled = true
                        }
                        else -> {
                            changed = true
                            handled = true
                            out.write(data, startCode, scLen)
                            out.write(filtered, 0, result)
                        }
                    }
                }
            }
            if (!handled) out.write(data, startCode, nalEnd - startCode)
            scan = nalEnd
        }
        return if (changed) out.toByteArray() else null
    }

    /**
     * Reads one SEI message header at [start] into [header] (`payloadStart`, `payloadType`,
     * `payloadSize`); returns false when it is unterminated, overflows or is truncated.
     */
    private fun readSeiMessageHeader(rbsp: ByteArray, start: Int, rbspLen: Int, header: IntArray): Boolean {
        var pos = start
        var payloadType = 0
        while (true) {
            if (pos >= rbspLen) return false
            val b = rbsp[pos++].toInt() and 0xFF
            if (payloadType > Int.MAX_VALUE - b) return false
            payloadType += b
            if (b != 0xFF) break
        }
        var payloadSize = 0
        while (true) {
            if (pos >= rbspLen) return false
            val b = rbsp[pos++].toInt() and 0xFF
            if (payloadSize > Int.MAX_VALUE - b) return false
            payloadSize += b
            if (b != 0xFF) break
        }
        if (payloadSize > rbspLen - pos) return false
        header[0] = pos
        header[1] = payloadType
        header[2] = payloadSize
        return true
    }

    private fun findStartCode(data: ByteArray, from: Int, limit: Int): Int {
        var i = from
        while (i + 2 < limit) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) return i
                if (i + 3 < limit && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) return i
            }
            i++
        }
        return -1
    }

    private fun matchesSignature(data: ByteArray, offset: Int, sig: ByteArray): Boolean {
        if (offset + sig.size > data.size) return false
        for (i in sig.indices) {
            if (data[offset + i] != sig[i]) return false
        }
        return true
    }

    private fun startCodeLength(data: ByteArray, offset: Int, limit: Int): Int {
        return if (offset + 3 < limit &&
            data[offset].toInt() == 0 && data[offset + 1].toInt() == 0 &&
            data[offset + 2].toInt() == 0 && data[offset + 3].toInt() == 1
        ) 4 else 3
    }
}