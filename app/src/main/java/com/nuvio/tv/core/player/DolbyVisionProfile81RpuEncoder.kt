package com.nuvio.tv.core.player

/** Dolby Vision L1 (dynamic) metadata, 12-bit PQ codes. */
internal data class DolbyVisionL1(val minPq: Int, val maxPq: Int, val avgPq: Int)

/** Dolby Vision L6 (static) metadata: mastering max in cd/m², min in 0.0001 cd/m², CLL/FALL in cd/m². */
internal data class DolbyVisionL6(
    val maxDisplayMasteringLuminance: Int,
    val minDisplayMasteringLuminance: Int,
    val maxContentLightLevel: Int,
    val maxFrameAverageLightLevel: Int,
)

/**
 * Serializes a Dolby Vision Profile 8.1 RPU (CM v2.9, extension blocks L1 + L5 + L6) as an
 * HEVC UNSPEC 62 NAL unit, bit-exact with `dolby_vision` 3.3.2 (`dovi_tool generate`):
 *
 *  - `0x19` prefix, `p8_default()` header (60 bits), identity polynomial mapping (227 bits),
 *    BT.2020 PQ `vdr_dm_data()` (512 bits, 514 with `scene_refresh_flag = 1`);
 *  - `num_ext_blocks = ue(3)`, a single `dm_alignment_zero_bit` run, then L1 (5 bytes),
 *    L5 (7 bytes, all zero offsets) and L6 (8 bytes), each padded to its declared length;
 *  - `byte_align`, CRC-32/MPEG-2 (big endian) over everything after the prefix, `0x80`;
 *  - emulation prevention over `0x19..0x80`, then the `0x7C 0x01` NAL header.
 *
 * The returned NAL has no start code. Instances reuse their buffers and are not thread safe.
 */
internal class DolbyVisionProfile81RpuEncoder {

    private val writer = RpuBitWriter(INITIAL_CAPACITY)
    private var escaped = ByteArray(INITIAL_CAPACITY)
    private var escapedLength = 0

    /**
     * Encodes an RPU and returns a new array holding exactly the NAL bytes (header included).
     */
    fun encode(
        l1: DolbyVisionL1,
        l6: DolbyVisionL6,
        sourceMinPq: Int,
        sourceMaxPq: Int,
        sceneRefresh: Boolean,
    ): ByteArray {
        val length = encodeInto(l1, l6, sourceMinPq, sourceMaxPq, sceneRefresh)
        return escaped.copyOf(length)
    }

    /**
     * Encodes an RPU into this encoder's reusable buffer ([buffer]) and returns its length.
     * The buffer is only valid until the next call.
     */
    fun encodeInto(
        l1: DolbyVisionL1,
        l6: DolbyVisionL6,
        sourceMinPq: Int,
        sourceMaxPq: Int,
        sceneRefresh: Boolean,
    ): Int {
        requireRange("L1 min_pq", l1.minPq, 0, PQ_MAX)
        requireRange("L1 max_pq", l1.maxPq, 0, PQ_MAX)
        requireRange("L1 avg_pq", l1.avgPq, 0, PQ_MAX)
        requireRange("source_min_pq", sourceMinPq, 0, PQ_MAX)
        requireRange("source_max_pq", sourceMaxPq, 0, PQ_MAX)
        requireRange("L6 max mastering", l6.maxDisplayMasteringLuminance, 0, 0xFFFF)
        requireRange("L6 min mastering", l6.minDisplayMasteringLuminance, 0, 0xFFFF)
        requireRange("L6 MaxCLL", l6.maxContentLightLevel, 0, 0xFFFF)
        requireRange("L6 MaxFALL", l6.maxFrameAverageLightLevel, 0, 0xFFFF)

        val w = writer
        w.reset()
        w.writeBits(RPU_PREFIX, 8)
        writeHeader(w)
        writeMapping(w)
        writeVdrDmData(w, sourceMinPq, sourceMaxPq, sceneRefresh)
        writeCmV29ExtensionBlocks(w, l1, l6)
        w.byteAlign()
        val crc = crc32Mpeg2(w.data(), 1, w.byteLength() - 1)
        w.writeBits(crc, 32)
        w.writeBits(FINAL_BYTE, 8)
        escapedLength = escapeWithHeader(w.data(), w.byteLength())
        return escapedLength
    }

    /** The buffer filled by the last [encodeInto] call. */
    fun buffer(): ByteArray = escaped

    private fun writeHeader(w: RpuBitWriter) {
        w.writeBits(2, 6) // rpu_type
        w.writeBits(18, 11) // rpu_format
        w.writeBits(1, 4) // vdr_rpu_profile
        w.writeBits(0, 4) // vdr_rpu_level
        w.writeFlag(true) // vdr_seq_info_present_flag
        w.writeFlag(false) // chroma_resampling_explicit_filter_flag
        w.writeBits(0, 2) // coefficient_data_type
        w.writeUe(COEFFICIENT_LOG2_DENOM)
        w.writeBits(1, 2) // vdr_rpu_normalized_idc
        w.writeFlag(false) // bl_video_full_range_flag
        w.writeUe(2) // bl_bit_depth_minus8
        w.writeUe(2) // el_bit_depth_minus8
        w.writeUe(4) // vdr_bit_depth_minus8
        w.writeFlag(false) // spatial_resampling_filter_flag
        w.writeBits(0, 3) // reserved_zero_3bits
        w.writeFlag(false) // el_spatial_resampling_filter_flag
        w.writeFlag(true) // disable_residual_flag
        w.writeFlag(true) // vdr_dm_metadata_present_flag
        w.writeFlag(false) // use_prev_vdr_rpu_flag
    }

    private fun writeMapping(w: RpuBitWriter) {
        w.writeUe(0) // vdr_rpu_id
        w.writeUe(0) // mapping_color_space
        w.writeUe(0) // mapping_chroma_format_idc
        repeat(NUM_COMPONENTS) {
            w.writeUe(0) // num_pivots_minus2
            w.writeBits(0, BL_BIT_DEPTH) // pred_pivot_value[0]
            w.writeBits(1023, BL_BIT_DEPTH) // pred_pivot_value[1]
        }
        w.writeUe(0) // num_x_partitions_minus1
        w.writeUe(0) // num_y_partitions_minus1
        repeat(NUM_COMPONENTS) {
            w.writeUe(0) // mapping_idc = polynomial
            w.writeUe(0) // poly_order_minus1 = linear
            w.writeFlag(false) // linear_interp_flag
            // Identity: coefficient 0 = 0.0, coefficient 1 = 1.0.
            w.writeSe(0)
            w.writeBits(0, COEFFICIENT_LOG2_DENOM)
            w.writeSe(1)
            w.writeBits(0, COEFFICIENT_LOG2_DENOM)
        }
    }

    private fun writeVdrDmData(w: RpuBitWriter, sourceMinPq: Int, sourceMaxPq: Int, sceneRefresh: Boolean) {
        w.writeUe(0) // affected_dm_metadata_id
        w.writeUe(0) // current_dm_metadata_id
        w.writeUe(if (sceneRefresh) 1 else 0) // scene_refresh_flag
        for (coef in YCC_TO_RGB_COEFS) w.writeSigned(coef, 16)
        for (offset in YCC_TO_RGB_OFFSETS) w.writeBits(offset, 32)
        for (coef in RGB_TO_LMS_COEFS) w.writeSigned(coef, 16)
        w.writeBits(65_535, 16) // signal_eotf
        w.writeBits(0, 16) // signal_eotf_param0
        w.writeBits(0, 16) // signal_eotf_param1
        w.writeBits(0, 32) // signal_eotf_param2
        w.writeBits(12, 5) // signal_bit_depth
        w.writeBits(0, 2) // signal_color_space
        w.writeBits(0, 2) // signal_chroma_format
        w.writeBits(1, 2) // signal_full_range_flag
        w.writeBits(sourceMinPq.toLong(), 12)
        w.writeBits(sourceMaxPq.toLong(), 12)
        w.writeBits(SOURCE_DIAGONAL, 10)
    }

    private fun writeCmV29ExtensionBlocks(w: RpuBitWriter, l1: DolbyVisionL1, l6: DolbyVisionL6) {
        w.writeUe(3) // num_ext_blocks
        w.byteAlign() // dm_alignment_zero_bit

        // L1: min/max/avg PQ (36 bits in a 5-byte block).
        w.writeUe(5)
        w.writeBits(1, 8)
        w.writeBits(l1.minPq.toLong(), 12)
        w.writeBits(l1.maxPq.toLong(), 12)
        w.writeBits(l1.avgPq.toLong(), 12)
        w.writeBits(0, 5 * 8 - 36)

        // L5: active area offsets, all zero (52 bits in a 7-byte block).
        w.writeUe(7)
        w.writeBits(5, 8)
        repeat(4) { w.writeBits(0, 13) }
        w.writeBits(0, 7 * 8 - 52)

        // L6: static HDR10 fallback metadata (64 bits in an 8-byte block).
        w.writeUe(8)
        w.writeBits(6, 8)
        w.writeBits(l6.maxDisplayMasteringLuminance.toLong(), 16)
        w.writeBits(l6.minDisplayMasteringLuminance.toLong(), 16)
        w.writeBits(l6.maxContentLightLevel.toLong(), 16)
        w.writeBits(l6.maxFrameAverageLightLevel.toLong(), 16)
    }

    private fun escapeWithHeader(data: ByteArray, length: Int): Int {
        val needed = 2 + length + length / 2 + 1
        if (escaped.size < needed) {
            escaped = ByteArray(maxOf(needed, escaped.size * 2))
        }
        val out = escaped
        out[0] = 0x7C
        out[1] = 0x01
        var o = 2
        var zeros = 0
        for (i in 0 until length) {
            val b = data[i].toInt() and 0xFF
            if (zeros >= 2 && b <= 3) {
                out[o++] = 0x03
                zeros = 0
            }
            out[o++] = b.toByte()
            zeros = if (b == 0) zeros + 1 else 0
        }
        return o
    }

    private fun requireRange(name: String, value: Int, min: Int, max: Int) {
        require(value in min..max) { "$name out of range: $value" }
    }

    companion object {
        const val PQ_MAX = 4095
        private const val INITIAL_CAPACITY = 256
        private const val RPU_PREFIX = 0x19L
        private const val FINAL_BYTE = 0x80L
        private const val NUM_COMPONENTS = 3
        private const val BL_BIT_DEPTH = 10
        private const val COEFFICIENT_LOG2_DENOM = 23
        private const val SOURCE_DIAGONAL = 42L

        private val YCC_TO_RGB_COEFS = intArrayOf(9574, 0, 13802, 9574, -1540, -5348, 9574, 17610, 0)
        private val YCC_TO_RGB_OFFSETS = longArrayOf(16_777_216L, 134_217_728L, 134_217_728L)
        private val RGB_TO_LMS_COEFS = intArrayOf(7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962)

        /** CRC-32/MPEG-2: poly 0x04C11DB7, init 0xFFFFFFFF, no reflection, no final XOR. */
        fun crc32Mpeg2(data: ByteArray, offset: Int, length: Int): Long {
            var crc = 0xFFFFFFFFL
            for (i in offset until offset + length) {
                crc = crc xor ((data[i].toLong() and 0xFF) shl 24)
                repeat(8) {
                    crc = if (crc and 0x80000000L != 0L) {
                        ((crc shl 1) xor 0x04C11DB7L) and 0xFFFFFFFFL
                    } else {
                        (crc shl 1) and 0xFFFFFFFFL
                    }
                }
            }
            return crc
        }
    }
}

/** Growable MSB-first bit writer for RPU serialization. */
internal class RpuBitWriter(initialCapacity: Int) {
    private var buffer = ByteArray(initialCapacity)
    private var bitLength = 0L

    fun reset() {
        java.util.Arrays.fill(buffer, 0, byteLength(), 0)
        bitLength = 0
    }

    fun data(): ByteArray = buffer

    fun byteLength(): Int = ((bitLength + 7) / 8).toInt()

    fun bitLength(): Long = bitLength

    fun writeFlag(value: Boolean) = writeBits(if (value) 1L else 0L, 1)

    fun writeBits(value: Int, count: Int) = writeBits(value.toLong(), count)

    fun writeBits(value: Long, count: Int) {
        require(count in 0..64)
        for (i in count - 1 downTo 0) {
            writeBit(((value ushr i) and 1L).toInt())
        }
    }

    fun writeSigned(value: Int, count: Int) {
        writeBits(value.toLong() and ((1L shl count) - 1), count)
    }

    fun writeUe(value: Int) {
        require(value >= 0)
        val codeNum = value.toLong() + 1
        val bits = 64 - java.lang.Long.numberOfLeadingZeros(codeNum)
        writeBits(0L, bits - 1)
        writeBits(codeNum, bits)
    }

    fun writeSe(value: Int) {
        writeUe(if (value > 0) 2 * value - 1 else -2 * value)
    }

    fun byteAlign() {
        while (bitLength % 8 != 0L) writeBit(0)
    }

    private fun writeBit(bit: Int) {
        val byteIndex = (bitLength / 8).toInt()
        if (byteIndex >= buffer.size) {
            buffer = buffer.copyOf(buffer.size * 2)
        }
        if (bit != 0) {
            buffer[byteIndex] = (buffer[byteIndex].toInt() or (0x80 ushr (bitLength % 8).toInt())).toByte()
        }
        bitLength++
    }
}
