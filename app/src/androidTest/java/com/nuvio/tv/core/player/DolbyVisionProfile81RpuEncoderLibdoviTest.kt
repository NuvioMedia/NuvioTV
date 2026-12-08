package com.nuvio.tv.core.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Round-trip of the app's Profile 8.1 RPU serializer through the bundled libdovi:
 * `dovi_parse_unspec62_nalu()` must parse every RPU without error and expose exactly the encoded
 * fields, and a lossless `dovi_write_unspec62_nalu()` re-serialization must reproduce the bytes.
 */
@RunWith(AndroidJUnit4::class)
class DolbyVisionProfile81RpuEncoderLibdoviTest {

    @Before
    fun requireLibdovi() {
        assumeTrue("libdovi bridge not available in this build", DoviBridge.isLibraryLoaded)
    }

    private data class Case(
        val l1: DolbyVisionL1,
        val l6: DolbyVisionL6,
        val sourceMinPq: Int,
        val sourceMaxPq: Int,
        val sceneRefresh: Boolean,
    )

    private val cases = listOf(
        Case(DolbyVisionL1(0, 3079, 1500), DolbyVisionL6(1000, 50, 1000, 400), 62, 3079, false),
        Case(DolbyVisionL1(0, 3079, 1500), DolbyVisionL6(1000, 50, 1000, 400), 62, 3079, true),
        Case(DolbyVisionL1(0, 3905, 865), DolbyVisionL6(10_000, 1, 0, 0), 7, 4095, true),
        Case(DolbyVisionL1(0, 2081, 819), DolbyVisionL6(4000, 50, 10_000, 10_000), 62, 3696, true),
        Case(DolbyVisionL1(0, 3388, 3387), DolbyVisionL6(2000, 500, 1500, 0), 189, 3388, true),
    )

    @Test
    fun libdoviParsesEveryFieldOfTheEncodedRpu() {
        val encoder = DolbyVisionProfile81RpuEncoder()
        for (case in cases) {
            val nal = encoder.encode(case.l1, case.l6, case.sourceMinPq, case.sourceMaxPq, case.sceneRefresh)
            val fields = DoviBridge.describeRpuForTesting(nal)
            assertNotNull("libdovi failed to parse $case", fields)
            fields!!
            var i = 0
            fun next(): Long = fields[i++]
            assertEquals("guessed profile", 8L, next())
            assertEquals("el_type", 0L, next())
            assertEquals("rpu_type", 2L, next())
            assertEquals("rpu_format", 18L, next())
            assertEquals("vdr_rpu_profile", 1L, next())
            assertEquals("vdr_rpu_level", 0L, next())
            assertEquals("coefficient_log2_denom", 23L, next())
            assertEquals("bl_bit_depth_minus8", 2L, next())
            assertEquals("el_bit_depth_minus8", 2L, next())
            assertEquals("vdr_bit_depth_minus8", 4L, next())
            assertEquals("disable_residual_flag", 1L, next())
            assertEquals("vdr_dm_metadata_present_flag", 1L, next())
            assertEquals("scene_refresh_flag", if (case.sceneRefresh) 1L else 0L, next())
            assertEquals("source_min_pq", case.sourceMinPq.toLong(), next())
            assertEquals("source_max_pq", case.sourceMaxPq.toLong(), next())
            assertEquals("source_diagonal", 42L, next())
            assertEquals("signal_eotf", 65_535L, next())
            assertEquals("signal_bit_depth", 12L, next())
            assertEquals("signal_color_space", 0L, next())
            assertEquals("signal_chroma_format", 0L, next())
            assertEquals("signal_full_range_flag", 1L, next())
            for (coef in longArrayOf(9574, 0, 13802, 9574, -1540, -5348, 9574, 17610, 0)) {
                assertEquals("ycc_to_rgb", coef, next())
            }
            for (offset in longArrayOf(16_777_216, 134_217_728, 134_217_728)) {
                assertEquals("ycc_to_rgb_offset", offset, next())
            }
            for (coef in longArrayOf(7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962)) {
                assertEquals("rgb_to_lms", coef, next())
            }
            assertEquals("num_ext_blocks", 3L, next())
            assertEquals("L1 present", 1L, next())
            assertEquals("L1 min", case.l1.minPq.toLong(), next())
            assertEquals("L1 max", case.l1.maxPq.toLong(), next())
            assertEquals("L1 avg", case.l1.avgPq.toLong(), next())
            assertEquals("L5 present", 1L, next())
            repeat(4) { assertEquals("L5 offset", 0L, next()) }
            assertEquals("L6 present", 1L, next())
            assertEquals("L6 max mastering", case.l6.maxDisplayMasteringLuminance.toLong(), next())
            assertEquals("L6 min mastering", case.l6.minDisplayMasteringLuminance.toLong(), next())
            assertEquals("L6 MaxCLL", case.l6.maxContentLightLevel.toLong(), next())
            assertEquals("L6 MaxFALL", case.l6.maxFrameAverageLightLevel.toLong(), next())
            assertEquals("L254 (CM v4.0) absent", 0L, next())
            // Identity mapping as parsed by libdovi (independent of the lossless rewrite below).
            assertEquals("vdr_rpu_id", 0L, next())
            assertEquals("mapping_color_space", 0L, next())
            assertEquals("mapping_chroma_format_idc", 0L, next())
            assertEquals("num_x_partitions_minus1", 0L, next())
            assertEquals("num_y_partitions_minus1", 0L, next())
            assertEquals("NLQ absent", 0L, next())
            repeat(3) { cmp ->
                assertEquals("cmp $cmp num_pivots_minus2", 0L, next())
                assertEquals("cmp $cmp pivot count", 2L, next())
                assertEquals("cmp $cmp first pivot", 0L, next())
                assertEquals("cmp $cmp last pivot", 1023L, next())
                assertEquals("cmp $cmp mapping_idc (polynomial)", 0L, next())
                assertEquals("cmp $cmp polynomial present", 1L, next())
                assertEquals("cmp $cmp polynomial pieces", 1L, next())
                assertEquals("cmp $cmp poly_order_minus1 (linear)", 0L, next())
                assertEquals("cmp $cmp coefficient count", 2L, next())
                assertEquals("cmp $cmp poly_coef_int[0]", 0L, next())
                assertEquals("cmp $cmp poly_coef_int[1]", 1L, next())
                assertEquals("cmp $cmp poly_coef[0]", 0L, next())
                assertEquals("cmp $cmp poly_coef[1]", 0L, next())
                assertEquals("cmp $cmp MMR absent", 0L, next())
            }
            assertEquals(fields.size, i)
        }
    }

    @Test
    fun losslessLibdoviRewriteReproducesTheEncodedBytes() {
        val encoder = DolbyVisionProfile81RpuEncoder()
        for (case in cases) {
            val nal = encoder.encode(case.l1, case.l6, case.sourceMinPq, case.sourceMaxPq, case.sceneRefresh)
            // Mode 0 = libdovi lossless: dovi_parse_unspec62_nalu() then dovi_write_unspec62_nalu().
            val rewritten = DoviBridge.convertDv7RpuToDv81(nal, mode = 0)
            assertNotNull("libdovi failed to rewrite $case", rewritten)
            assertArrayEquals("libdovi rewrite differs for $case", nal, rewritten)
        }
    }

    @Test
    fun libdoviInspectionReportsProfile8Cmv29() {
        val nal = DolbyVisionProfile81RpuEncoder().encode(
            DolbyVisionL1(0, 3079, 1500), DolbyVisionL6(1000, 50, 1000, 400), 62, 3079, true
        )
        val metadata = DoviBridge.inspectRpu(nal, 0, nal.size)
        assertNotNull(metadata)
        assertEquals(8, metadata!!.profile)
        assertEquals(DolbyVisionCmVersion.CMV2_9, metadata.cmVersion)
    }
}
