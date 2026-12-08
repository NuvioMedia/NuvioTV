package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.container.NalUnitUtil
import com.nuvio.tv.core.player.Dv81TestBitstreams.SpsParams
import com.nuvio.tv.core.player.Dv81TestBitstreams.spsNal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcSpsColorParserTest {

    private fun parse(nal: ByteArray) = HevcSpsColorParser.parse(nal, 0, nal.size)

    private fun assertMatchesMedia3(params: SpsParams) {
        val nal = spsNal(params)
        val ours = parse(nal)
        assertNotNull("parser rejected $params", ours)
        ours!!
        val media3 = NalUnitUtil.parseH265SpsNalUnit(nal, 0, nal.size, null)
        assertEquals(media3.chromaFormatIdc, ours.chromaFormatIdc)
        assertEquals(media3.bitDepthLumaMinus8 + 8, ours.bitDepthLuma)
        assertEquals(media3.bitDepthChromaMinus8 + 8, ours.bitDepthChroma)
        assertEquals(media3.width, ours.width)
        // Media3 doubles the height of field sequences.
        assertEquals(media3.height, if (ours.fieldSeqFlag) ours.height * 2 else ours.height)
        assertEquals(media3.maxSubLayersMinus1, ours.maxSubLayersMinus1)
        if (ours.colourDescriptionPresent) {
            assertEquals(media3.colorSpace, ColorInfo.isoColorPrimariesToColorSpace(ours.colourPrimaries))
            assertEquals(media3.colorTransfer, ColorInfo.isoTransferCharacteristicsToColorTransfer(ours.transferCharacteristics))
            assertEquals(media3.colorRange, if (ours.videoFullRangeFlag) C.COLOR_RANGE_FULL else C.COLOR_RANGE_LIMITED)
        }
    }

    @Test
    fun `differential against Media3 for HDR10 Main 10 SPS variants`() {
        val variants = listOf(
            SpsParams(),
            SpsParams(conformanceWindow = intArrayOf(0, 0, 0, 4), width = 3840, height = 2168),
            SpsParams(scalingList = true),
            SpsParams(pcm = true),
            SpsParams(shortTermRefPicSets = listOf(null, -1, 2, null, -3), explicitNegative = 3, explicitPositive = 2),
            SpsParams(shortTermRefPicSets = listOf(null, 1, 1, -2)),
            SpsParams(longTermRefPics = 3, log2MaxPocLsbMinus4 = 6),
            SpsParams(maxSubLayersMinus1 = 3),
            SpsParams(maxSubLayersMinus1 = 6),
            SpsParams(aspectRatioExtended = true, chromaLoc = true),
            SpsParams(fieldSeq = true),
            SpsParams(fullRange = true, colourPrimaries = 1, transferCharacteristics = 1, matrixCoeffs = 1),
            SpsParams(vui = false),
            SpsParams(colourDescription = false),
            SpsParams(chromaFormatIdc = 2, width = 1920, height = 1080, conformanceWindow = intArrayOf(1, 1, 0, 0)),
            SpsParams(chromaFormatIdc = 3, bitDepthLuma = 12, bitDepthChroma = 12),
        )
        variants.forEach { assertMatchesMedia3(it) }
    }

    @Test
    fun `compatible HDR10 base layer`() {
        val sps = parse(spsNal())!!
        assertTrue(sps.isCompatibleHdr10BaseLayer())
        assertEquals(9, sps.colourPrimaries)
        assertEquals(16, sps.transferCharacteristics)
        assertEquals(9, sps.matrixCoeffs)
        assertFalse(sps.fieldSeqFlag)
        // Unspecified colour description is still compatible.
        assertTrue(parse(spsNal(SpsParams(colourDescription = false)))!!.isCompatibleHdr10BaseLayer())
        assertTrue(parse(spsNal(SpsParams(vui = false)))!!.isCompatibleHdr10BaseLayer())
    }

    @Test
    fun `incompatible SPS are detected`() {
        val incompatible = listOf(
            SpsParams(colourPrimaries = 1, transferCharacteristics = 1, matrixCoeffs = 1), // BT.709
            SpsParams(matrixCoeffs = 14), // ICtCp
            SpsParams(transferCharacteristics = 18), // HLG
            SpsParams(fieldSeq = true), // interlaced
            SpsParams(fullRange = true),
            SpsParams(bitDepthLuma = 8, bitDepthChroma = 8),
            SpsParams(chromaFormatIdc = 2),
        )
        incompatible.forEach { params ->
            val sps = parse(spsNal(params))
            assertNotNull(sps)
            assertFalse("$params", sps!!.isCompatibleHdr10BaseLayer())
        }
    }

    @Test
    fun `normative limits are enforced`() {
        assertNull(parse(spsNal(SpsParams(maxSubLayersMinus1 = 7))))
        assertNull(parse(spsNal(SpsParams(log2MaxPocLsbMinus4 = 13))))
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = List(65) { null }))))
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = listOf(null), explicitNegative = 9, explicitPositive = 8))))
        assertNull(parse(spsNal(SpsParams(longTermRefPics = 33))))
        assertNotNull(parse(spsNal(SpsParams(longTermRefPics = 32))))
        assertNotNull(parse(spsNal(SpsParams(shortTermRefPicSets = List(64) { null }))))
    }

    @Test
    fun `huge ue values in the reference picture sets cannot wrap negative`() {
        val sets = listOf(null, -1)
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = sets, rawFirstDeltaPocS0Minus1 = Int.MAX_VALUE))))
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = sets, rawFirstDeltaPocS1Minus1 = Int.MAX_VALUE))))
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = sets, rawAbsDeltaRpsMinus1 = Int.MAX_VALUE))))
        // The largest legal values (2^15 - 1) are still accepted, 2^15 is not.
        assertNotNull(parse(spsNal(SpsParams(shortTermRefPicSets = listOf(null), rawFirstDeltaPocS0Minus1 = 32_767))))
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = listOf(null), rawFirstDeltaPocS0Minus1 = 32_768))))
        assertNotNull(parse(spsNal(SpsParams(shortTermRefPicSets = sets, rawAbsDeltaRpsMinus1 = 32_767))))
        assertNull(parse(spsNal(SpsParams(shortTermRefPicSets = sets, rawAbsDeltaRpsMinus1 = 32_768))))
    }

    @Test
    fun `truncated SPS and enhancement layer SPS are rejected`() {
        val full = spsNal()
        for (cut in listOf(3, 8, 14, full.size - 3)) {
            assertNull("cut=$cut", HevcSpsColorParser.parse(full, 0, cut))
        }
        // Ending right after field_seq_flag is still enough.
        assertNotNull(parse(spsNal(SpsParams(truncateAfterVui = true))))
        assertNull(parse(spsNal(SpsParams(layerId = 1))))
        assertNull(parse(Dv81TestBitstreams.nal(34, byteArrayOf(0x01, 0x02, 0x03))))
    }

    @Test
    fun `emulation prevention bytes inside the SPS are handled`() {
        // The zero constraint flags and the long ue(v) code of width 65536 need emulation prevention.
        val params = SpsParams(width = 65_536, height = 1, conformanceWindow = intArrayOf(0, 0, 0, 0))
        val nal = spsNal(params)
        assertTrue(nal.indices.drop(2).any { i -> i >= 4 && nal[i].toInt() == 3 && nal[i - 1].toInt() == 0 && nal[i - 2].toInt() == 0 })
        assertMatchesMedia3(params)
    }
}
