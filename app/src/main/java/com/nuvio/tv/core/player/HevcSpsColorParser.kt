package com.nuvio.tv.core.player

/**
 * Minimal HEVC sequence parameter set parser that walks up to `field_seq_flag` in the VUI.
 *
 * It validates the base-layer colour signalling needed by the HDR10+ to Dolby Vision 8.1
 * conversion and enforces the H.265 normative limits on every read, rejecting anything
 * ambiguous (returns `null`). The short-term reference picture set walk keeps the previous
 * set's `NumNegativePics` / `NumPositivePics` / `DeltaPocS0` / `DeltaPocS1` between iterations,
 * exactly like Media3's `NalUnitUtil.skipH265ShortTermReferencePictureSets`.
 */
internal object HevcSpsColorParser {

    const val NAL_TYPE_SPS = 33

    const val ISO_UNSPECIFIED = 2
    const val ISO_PRIMARIES_BT2020 = 9
    const val ISO_TRANSFER_PQ = 16
    const val ISO_MATRIX_BT2020_NCL = 9

    private const val EXTENDED_SAR = 255
    private const val MAX_SUB_LAYERS_MINUS1 = 6
    private const val MAX_SHORT_TERM_REF_PIC_SETS = 64
    private const val MAX_DELTA_POCS = 16
    private const val MAX_LONG_TERM_REF_PICS_SPS = 32
    private const val MAX_LOG2_MAX_POC_LSB_MINUS4 = 12

    class Result(
        val nuhLayerId: Int,
        val maxSubLayersMinus1: Int,
        val generalProfileIdc: Int,
        val chromaFormatIdc: Int,
        val bitDepthLuma: Int,
        val bitDepthChroma: Int,
        val picWidthInLumaSamples: Int,
        val picHeightInLumaSamples: Int,
        /** Width after the conformance window crop (as Media3 reports it). */
        val width: Int,
        /** Height after the conformance window crop (as Media3 reports it). */
        val height: Int,
        val vuiPresent: Boolean,
        val colourDescriptionPresent: Boolean,
        /** ISO/IEC 23091-2 code; [ISO_UNSPECIFIED] when not signalled. */
        val colourPrimaries: Int,
        val transferCharacteristics: Int,
        val matrixCoeffs: Int,
        val videoFullRangeFlag: Boolean,
        val fieldSeqFlag: Boolean,
    ) {
        /**
         * Whether this SPS can carry an HDR10 (BT.2020 PQ) Main 10 base layer for Dolby Vision
         * Profile 8.1: 4:2:0, 10-bit luma and chroma, progressive, limited range and colour
         * signalling that is either unspecified or BT.2020 / PQ / BT.2020 NCL.
         */
        fun isCompatibleHdr10BaseLayer(): Boolean =
            nuhLayerId == 0 &&
                chromaFormatIdc == 1 &&
                bitDepthLuma == 10 &&
                bitDepthChroma == 10 &&
                width > 0 &&
                height > 0 &&
                !fieldSeqFlag &&
                !videoFullRangeFlag &&
                (colourPrimaries == ISO_UNSPECIFIED || colourPrimaries == ISO_PRIMARIES_BT2020) &&
                (transferCharacteristics == ISO_UNSPECIFIED || transferCharacteristics == ISO_TRANSFER_PQ) &&
                (matrixCoeffs == ISO_UNSPECIFIED || matrixCoeffs == ISO_MATRIX_BT2020_NCL)
    }

    /**
     * Parses the SPS NAL unit at `nal[off, off + len)` (2-byte header included, emulation
     * prevention bytes still present). Returns `null` when the NAL is not a base-layer SPS,
     * violates a normative limit or ends before `field_seq_flag`.
     */
    fun parse(nal: ByteArray, off: Int, len: Int): Result? {
        if (off < 0 || len < 3 || len > nal.size - off) return null
        val rbsp = ByteArray(len)
        val rbspLen = Hdr10PlusSeiParser.unescapeNal(nal, off, len, rbsp)
        val nalType = (rbsp[0].toInt() ushr 1) and 0x3F
        val layerId = ((rbsp[0].toInt() and 0x01) shl 5) or ((rbsp[1].toInt() ushr 3) and 0x1F)
        if (nalType != NAL_TYPE_SPS || layerId != 0) return null
        val reader = BoundedBitReader(rbsp, 2, rbspLen)
        return try {
            parsePayload(reader, layerId)
        } catch (_: BoundedBitReader.OutOfBitsException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun parsePayload(r: BoundedBitReader, layerId: Int): Result? {
        r.skipBits(4) // sps_video_parameter_set_id
        val maxSubLayersMinus1 = r.readBits(3)
        if (maxSubLayersMinus1 > MAX_SUB_LAYERS_MINUS1) return null
        r.skipBits(1) // sps_temporal_id_nesting_flag
        val profileIdc = parseProfileTierLevel(r, maxSubLayersMinus1)
        if (r.readUe() > 15) return null // sps_seq_parameter_set_id
        val chromaFormatIdc = r.readUe()
        if (chromaFormatIdc > 3) return null
        if (chromaFormatIdc == 3) r.skipBits(1) // separate_colour_plane_flag
        val picWidth = r.readUe()
        val picHeight = r.readUe()
        if (picWidth <= 0 || picHeight <= 0) return null
        var width = picWidth
        var height = picHeight
        if (r.readBit()) { // conformance_window_flag
            val left = r.readUe().toLong()
            val right = r.readUe().toLong()
            val top = r.readUe().toLong()
            val bottom = r.readUe().toLong()
            val subWidthC = if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
            val subHeightC = if (chromaFormatIdc == 1) 2 else 1
            val croppedWidth = picWidth - subWidthC * (left + right)
            val croppedHeight = picHeight - subHeightC * (top + bottom)
            if (croppedWidth <= 0 || croppedHeight <= 0) return null
            width = croppedWidth.toInt()
            height = croppedHeight.toInt()
        }
        val bitDepthLumaMinus8 = r.readUe()
        val bitDepthChromaMinus8 = r.readUe()
        if (bitDepthLumaMinus8 > 8 || bitDepthChromaMinus8 > 8) return null
        val log2MaxPocLsbMinus4 = r.readUe()
        if (log2MaxPocLsbMinus4 > MAX_LOG2_MAX_POC_LSB_MINUS4) return null
        val subLayerOrderingInfoPresent = r.readBit()
        val firstSubLayer = if (subLayerOrderingInfoPresent) 0 else maxSubLayersMinus1
        for (i in firstSubLayer..maxSubLayersMinus1) {
            r.readUe() // sps_max_dec_pic_buffering_minus1
            r.readUe() // sps_max_num_reorder_pics
            r.readUe() // sps_max_latency_increase_plus1
        }
        r.readUe() // log2_min_luma_coding_block_size_minus3
        r.readUe() // log2_diff_max_min_luma_coding_block_size
        r.readUe() // log2_min_luma_transform_block_size_minus2
        r.readUe() // log2_diff_max_min_luma_transform_block_size
        r.readUe() // max_transform_hierarchy_depth_inter
        r.readUe() // max_transform_hierarchy_depth_intra
        if (r.readBit()) { // scaling_list_enabled_flag
            if (r.readBit()) { // sps_scaling_list_data_present_flag
                skipScalingListData(r)
            }
        }
        r.skipBits(2) // amp_enabled_flag, sample_adaptive_offset_enabled_flag
        if (r.readBit()) { // pcm_enabled_flag
            r.skipBits(8) // pcm_sample_bit_depth_luma_minus1, pcm_sample_bit_depth_chroma_minus1
            r.readUe() // log2_min_pcm_luma_coding_block_size_minus3
            r.readUe() // log2_diff_max_min_pcm_luma_coding_block_size
            r.skipBits(1) // pcm_loop_filter_disabled_flag
        }
        if (!skipShortTermRefPicSets(r)) return null
        if (r.readBit()) { // long_term_ref_pics_present_flag
            val numLongTerm = r.readUe()
            if (numLongTerm > MAX_LONG_TERM_REF_PICS_SPS) return null
            val pocLsbBits = log2MaxPocLsbMinus4 + 4
            for (i in 0 until numLongTerm) {
                r.skipBits(pocLsbBits + 1) // lt_ref_pic_poc_lsb_sps + used_by_curr_pic_lt_sps_flag
            }
        }
        r.skipBits(2) // sps_temporal_mvp_enabled_flag, strong_intra_smoothing_enabled_flag
        val vuiPresent = r.readBit()
        var colourDescriptionPresent = false
        var primaries = ISO_UNSPECIFIED
        var transfer = ISO_UNSPECIFIED
        var matrix = ISO_UNSPECIFIED
        var fullRange = false
        var fieldSeq = false
        if (vuiPresent) {
            if (r.readBit()) { // aspect_ratio_info_present_flag
                if (r.readBits(8) == EXTENDED_SAR) r.skipBits(32)
            }
            if (r.readBit()) r.skipBits(1) // overscan_info_present_flag, overscan_appropriate_flag
            if (r.readBit()) { // video_signal_type_present_flag
                r.skipBits(3) // video_format
                fullRange = r.readBit()
                colourDescriptionPresent = r.readBit()
                if (colourDescriptionPresent) {
                    primaries = r.readBits(8)
                    transfer = r.readBits(8)
                    matrix = r.readBits(8)
                }
            }
            if (r.readBit()) { // chroma_loc_info_present_flag
                r.readUe()
                r.readUe()
            }
            r.skipBits(1) // neutral_chroma_indication_flag
            fieldSeq = r.readBit()
        }
        return Result(
            nuhLayerId = layerId,
            maxSubLayersMinus1 = maxSubLayersMinus1,
            generalProfileIdc = profileIdc,
            chromaFormatIdc = chromaFormatIdc,
            bitDepthLuma = bitDepthLumaMinus8 + 8,
            bitDepthChroma = bitDepthChromaMinus8 + 8,
            picWidthInLumaSamples = picWidth,
            picHeightInLumaSamples = picHeight,
            width = width,
            height = height,
            vuiPresent = vuiPresent,
            colourDescriptionPresent = colourDescriptionPresent,
            colourPrimaries = primaries,
            transferCharacteristics = transfer,
            matrixCoeffs = matrix,
            videoFullRangeFlag = fullRange,
            fieldSeqFlag = fieldSeq,
        )
    }

    /** Returns `general_profile_idc`. */
    private fun parseProfileTierLevel(r: BoundedBitReader, maxSubLayersMinus1: Int): Int {
        r.skipBits(3) // general_profile_space, general_tier_flag
        val profileIdc = r.readBits(5)
        r.skipBits(32) // general_profile_compatibility_flag[32]
        r.skipBits(48) // progressive/interlaced/non_packed/frame_only + 44 constraint bits
        r.skipBits(8) // general_level_idc
        val profilePresent = BooleanArray(maxSubLayersMinus1)
        val levelPresent = BooleanArray(maxSubLayersMinus1)
        for (i in 0 until maxSubLayersMinus1) {
            profilePresent[i] = r.readBit()
            levelPresent[i] = r.readBit()
        }
        if (maxSubLayersMinus1 > 0) {
            r.skipBits(2 * (8 - maxSubLayersMinus1)) // reserved_zero_2bits
        }
        for (i in 0 until maxSubLayersMinus1) {
            if (profilePresent[i]) r.skipBits(88)
            if (levelPresent[i]) r.skipBits(8)
        }
        return profileIdc
    }

    private fun skipScalingListData(r: BoundedBitReader) {
        for (sizeId in 0 until 4) {
            var matrixId = 0
            while (matrixId < 6) {
                if (!r.readBit()) { // scaling_list_pred_mode_flag
                    r.readUe() // scaling_list_pred_matrix_id_delta
                } else {
                    val coefNum = minOf(64, 1 shl (4 + (sizeId shl 1)))
                    if (sizeId > 1) r.readSe() // scaling_list_dc_coef_minus8
                    for (i in 0 until coefNum) r.readSe() // scaling_list_delta_coef
                }
                matrixId += if (sizeId == 3) 3 else 1
            }
        }
    }

    /**
     * Walks `num_short_term_ref_pic_sets` + every `st_ref_pic_set()`, deriving the inter-predicted
     * sets from the previous one (RefRpsIdx = stRpsIdx - 1 inside an SPS).
     */
    private fun skipShortTermRefPicSets(r: BoundedBitReader): Boolean {
        val numSets = r.readUe()
        if (numSets > MAX_SHORT_TERM_REF_PIC_SETS) return false
        var previousNumNegative = 0
        var previousNumPositive = 0
        var previousDeltaPocS0 = IntArray(0)
        var previousDeltaPocS1 = IntArray(0)
        for (stRpsIdx in 0 until numSets) {
            val numNegative: Int
            val numPositive: Int
            val deltaPocS0: IntArray
            val deltaPocS1: IntArray
            val interPrediction = stRpsIdx != 0 && r.readBit()
            if (interPrediction) {
                val previousNumDeltaPocs = previousNumNegative + previousNumPositive
                val deltaRpsSign = if (r.readBit()) 1 else 0
                // Checked before adding 1 so readUe() == Int.MAX_VALUE cannot wrap negative.
                val rawAbsDeltaRps = r.readUe()
                if (rawAbsDeltaRps >= (1 shl 15)) return false
                val absDeltaRps = rawAbsDeltaRps + 1
                val deltaRps = (1 - 2 * deltaRpsSign) * absDeltaRps
                val useDelta = BooleanArray(previousNumDeltaPocs + 1)
                for (j in 0..previousNumDeltaPocs) {
                    useDelta[j] = if (!r.readBit()) r.readBit() else true
                }
                val s0 = IntArray(previousNumDeltaPocs + 1)
                var i = 0
                for (j in previousNumPositive - 1 downTo 0) {
                    val dPoc = previousDeltaPocS1[j] + deltaRps
                    if (dPoc < 0 && useDelta[previousNumNegative + j]) s0[i++] = dPoc
                }
                if (deltaRps < 0 && useDelta[previousNumDeltaPocs]) s0[i++] = deltaRps
                for (j in 0 until previousNumNegative) {
                    val dPoc = previousDeltaPocS0[j] + deltaRps
                    if (dPoc < 0 && useDelta[j]) s0[i++] = dPoc
                }
                numNegative = i
                deltaPocS0 = s0.copyOf(numNegative)
                val s1 = IntArray(previousNumDeltaPocs + 1)
                i = 0
                for (j in previousNumNegative - 1 downTo 0) {
                    val dPoc = previousDeltaPocS0[j] + deltaRps
                    if (dPoc > 0 && useDelta[j]) s1[i++] = dPoc
                }
                if (deltaRps > 0 && useDelta[previousNumDeltaPocs]) s1[i++] = deltaRps
                for (j in 0 until previousNumPositive) {
                    val dPoc = previousDeltaPocS1[j] + deltaRps
                    if (dPoc > 0 && useDelta[previousNumNegative + j]) s1[i++] = dPoc
                }
                numPositive = i
                deltaPocS1 = s1.copyOf(numPositive)
            } else {
                numNegative = r.readUe()
                numPositive = r.readUe()
                if (numNegative > MAX_DELTA_POCS || numPositive > MAX_DELTA_POCS) return false
                deltaPocS0 = IntArray(numNegative)
                for (k in 0 until numNegative) {
                    val rawDelta = r.readUe()
                    if (rawDelta >= (1 shl 15)) return false
                    val delta = rawDelta + 1
                    deltaPocS0[k] = (if (k > 0) deltaPocS0[k - 1] else 0) - delta
                    r.skipBits(1) // used_by_curr_pic_s0_flag
                }
                deltaPocS1 = IntArray(numPositive)
                for (k in 0 until numPositive) {
                    val rawDelta = r.readUe()
                    if (rawDelta >= (1 shl 15)) return false
                    val delta = rawDelta + 1
                    deltaPocS1[k] = (if (k > 0) deltaPocS1[k - 1] else 0) + delta
                    r.skipBits(1) // used_by_curr_pic_s1_flag
                }
            }
            if (numNegative + numPositive > MAX_DELTA_POCS) return false
            previousNumNegative = numNegative
            previousNumPositive = numPositive
            previousDeltaPocS0 = deltaPocS0
            previousDeltaPocS1 = deltaPocS1
        }
        return true
    }
}
