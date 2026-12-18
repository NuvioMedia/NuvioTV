package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor
import com.nuvio.tv.data.local.Dv7FelFallbackMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

@UnstableApi
class DolbyVisionFelFallbackTest {

    // dvcC: version=1.0, profile=7, level=6, rpu=1, el=1, bl=1, bl_signal_compatibility_id=1
    private val dv7ConfigBytes = byteArrayOf(1, 0, 0x0E, 0x1E, 0x10)
    // dvcC: version=1.0, profile=8, level=6, rpu=1, el=0, bl=1, bl_signal_compatibility_id=1
    private val dv81ConfigBytes = byteArrayOf(1, 0, 0x10, 0x1A, 0x10)
    // dvcC: version=1.0, profile=5, level=6, rpu=1, el=0, bl=1, bl_signal_compatibility_id=0
    private val dv5ConfigBytes = byteArrayOf(1, 0, 0x0A, 0x1A, 0x00)

    // HEVC IDR_W_RADL (type 19 -> 0x26 0x01)
    private val idrNal = byteArrayOf(0x26, 0x01, 0x11, 0x22, 0x33, 0x44)
    // HEVC TRAIL_R non-IRAP P/B slice (type 1 -> 0x02 0x01)
    private val nonIrapSliceNal = byteArrayOf(0x02, 0x01, 0x11, 0x22, 0x33, 0x44)
    // HEVC Prefix SEI (type 39 -> 0x4E 0x01): payloadType=4, payloadSize=8, T.35 Samsung HDR10+ signature + stop bit 0x80
    private val hdr10PlusPrefixSeiNal = byteArrayOf(
        0x4E, 0x01,
        0x04, 0x08,
        0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04, 0x00, 0x00,
        0x80.toByte()
    )
    // HEVC Suffix SEI (type 40 -> 0x50 0x01) carrying HDR10+ after a dummy SEI with emulation-prevention 00 00 03 00
    private val hdr10PlusSuffixSeiWithEpNal = byteArrayOf(
        0x50, 0x01,
        0x05, 0x04, 0x00, 0x00, 0x03, 0x00, 0x01, // payloadType=5, size=4 (escaped 00 00 03 00 -> 00 00 00, plus 01)
        0x04, 0x06,
        0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04,
        0x80.toByte()
    )
    // Non-HDR10+ Prefix SEI (Mastering Display Colour Volume, payloadType=137)
    private val hdr10StaticSeiNal = byteArrayOf(
        0x4E, 0x01,
        0x89.toByte(), 0x04, 0x01, 0x02, 0x03, 0x04,
        0x80.toByte()
    )
    // Truncated / malformed Prefix SEI claiming payloadSize=40 with only 4 bytes present
    private val truncatedSeiNal = byteArrayOf(
        0x4E, 0x01,
        0x04, 0x28,
        0xB5.toByte(), 0x00, 0x3C, 0x00
    )
    // HEVC NAL type 63 at layerId=0: (63 << 1) = 0x7E, tid=1 -> 0x01
    private val felElNal = byteArrayOf(0x7E, 0x01, 0x55, 0x66, 0x77)
    // HEVC NAL type 1 at layerId=1: bit0 of byte0 = 0, top 5 bits of byte1 = 1 -> 0x08 | 0x01 = 0x09
    private val layer1ElNal = byteArrayOf(0x02, 0x09, 0x44, 0x33)
    // HEVC NAL type 62 (UNSPEC 62 RPU)
    private val felRpuNal = byteArrayOf(0x7C, 0x01, 0x19, 0x02, 0xAA.toByte())
    private val melRpuNal = byteArrayOf(0x7C, 0x01, 0x19, 0x01, 0xBB.toByte())

    private val felMeta = DolbyVisionRpuMetadata(
        profile = 7,
        enhancementLayer = DolbyVisionEnhancementLayer.FEL,
        cmVersion = DolbyVisionCmVersion.CMV4_0
    )
    private val melMeta = DolbyVisionRpuMetadata(
        profile = 7,
        enhancementLayer = DolbyVisionEnhancementLayer.MEL,
        cmVersion = DolbyVisionCmVersion.CMV2_9
    )

    @Before
    fun setUp() {
        DolbyVisionConversionStats.reset()
    }

    @Test
    fun `stripRpuLengthDelimited drops RPU type 62, EL type 63, and layerId greater than 0`() {
        for (lenSize in 1..4) {
            val sample = lengthDelimited(lenSize, hdr10PlusPrefixSeiNal, idrNal, felElNal, layer1ElNal, felRpuNal)

            val stripped = HevcDvRpuStripper.stripRpuLengthDelimited(
                sample = sample,
                sampleLen = sample.size,
                nalLengthFieldLength = lenSize
            )

            assertNotNull("lenSize=$lenSize", stripped)
            assertArrayEquals(
                "lenSize=$lenSize",
                lengthDelimited(lenSize, hdr10PlusPrefixSeiNal, idrNal),
                stripped
            )
        }
    }

    @Test
    fun `stripRpuLengthDelimited never emits empty sample when AU contains only RPU or EL NALs`() {
        val elAndRpuOnly = lengthDelimited(4, felElNal, felRpuNal)
        assertNull(HevcDvRpuStripper.stripRpuLengthDelimited(elAndRpuOnly, elAndRpuOnly.size, 4))

        val baseOnly = lengthDelimited(4, idrNal)
        assertNull(HevcDvRpuStripper.stripRpuLengthDelimited(baseOnly, baseOnly.size, 4))
    }

    @Test
    fun `containsHdr10PlusSeiLengthDelimited handles length sizes 1 to 4, emulation prevention, and malformed SEI`() {
        for (lenSize in 1..4) {
            val prefixSample = lengthDelimited(lenSize, hdr10PlusPrefixSeiNal, idrNal)
            assertTrue(
                "lenSize=$lenSize",
                HevcHdr10PlusStripper.containsHdr10PlusSeiLengthDelimited(prefixSample, 0, prefixSample.size, lenSize)
            )
        }

        val suffixSample = lengthDelimited(4, idrNal, hdr10PlusSuffixSeiWithEpNal)
        assertTrue(HevcHdr10PlusStripper.containsHdr10PlusSeiLengthDelimited(suffixSample, 0, suffixSample.size, 4))

        val staticOnlySample = lengthDelimited(4, hdr10StaticSeiNal, idrNal)
        assertFalse(HevcHdr10PlusStripper.containsHdr10PlusSeiLengthDelimited(staticOnlySample, 0, staticOnlySample.size, 4))

        val malformedSeiSample = lengthDelimited(4, truncatedSeiNal, idrNal)
        assertFalse(HevcHdr10PlusStripper.containsHdr10PlusSeiLengthDelimited(malformedSeiSample, 0, malformedSeiSample.size, 4))

        val truncatedNalLengthSample = byteArrayOf(0x00, 0x00, 0x00, 0x7F, 0x4E, 0x01)
        assertFalse(
            HevcHdr10PlusStripper.containsHdr10PlusSeiLengthDelimited(
                truncatedNalLengthSample, 0, truncatedNalLengthSample.size, 4
            )
        )
    }

    @Test
    fun `wantsProfile7FelFallback activates only for Profile 7 when mode is not OFF and inspection is available`() {
        val t = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER
        for (mode in listOf(Dv7FelFallbackMode.HDR10_PLUS_ONLY, Dv7FelFallbackMode.ALL_FEL)) {
            val enabled = DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                canInspectRpu = { true },
                dv7FelFallbackMode = mode
            )
            assertTrue(enabled.wantsProfile7FelFallback(t, "dvhe.07.06", dv7ConfigBytes))
            assertTrue(enabled.wantsProfile7FelFallback(t, "dvhe.07.06", null))
            assertFalse(enabled.wantsProfile7FelFallback(t, "dvhe.08.06", dv81ConfigBytes))
            assertFalse(enabled.wantsProfile7FelFallback(t, "dvhe.05.06", dv5ConfigBytes))
            assertFalse(enabled.wantsProfile7FelFallback(t, "hvc1.2.4.L153.B0", null))
        }

        val disabled = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            dv7FelFallbackMode = Dv7FelFallbackMode.OFF
        )
        assertFalse(disabled.wantsProfile7FelFallback(t, "dvhe.07.06", dv7ConfigBytes))

        val stripOnly = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            stripRpuOnly = true,
            canInspectRpu = { true },
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )
        assertFalse(stripOnly.wantsProfile7FelFallback(t, "dvhe.07.06", dv7ConfigBytes))

        val noInspection = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { false },
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )
        assertFalse(noInspection.wantsProfile7FelFallback(t, "dvhe.07.06", dv7ConfigBytes))
    }

    @Test
    fun `recordFelFallbackApplied clears provisional DV81 rewrite and conversion mode and tracks HDR10+`() {
        val staleGen = DolbyVisionConversionStats.reset()
        val currentGen = DolbyVisionConversionStats.reset()

        DolbyVisionConversionStats.recordSourceProfile(7, currentGen)
        DolbyVisionConversionStats.recordConversionMode(2, currentGen)
        DolbyVisionConversionStats.recordCodecStringRewrite(currentGen)
        DolbyVisionConversionStats.recordRpuMetadata(felMeta, currentGen)

        DolbyVisionConversionStats.recordFelFallbackApplied(preservedHdr10Plus = true, expectedGeneration = staleGen)
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(1L, DolbyVisionConversionStats.getCodecStringRewriteCount())
        assertEquals(2, DolbyVisionConversionStats.getLastSelectedConversionMode())

        DolbyVisionConversionStats.recordFelFallbackApplied(preservedHdr10Plus = true, expectedGeneration = currentGen)
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(0L, DolbyVisionConversionStats.getCodecStringRewriteCount())
        assertNull(DolbyVisionConversionStats.getLastSelectedConversionMode())
        assertEquals(7, DolbyVisionConversionStats.getLastSourceProfile())
        assertEquals(felMeta, DolbyVisionConversionStats.getLastRpuMetadata())

        DolbyVisionConversionStats.reset()
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
    }

    @Test
    fun `ALL_FEL triggers fallback on FEL, strips RPU and EL, and respects Strip HDR10+ setting`() {
        // With stripHdr10PlusSei = false, HDR10+ SEI is preserved and reported as HDR10+.
        run {
            val gen = DolbyVisionConversionStats.reset()
            var fallbackCallbacks = 0
            val transformer = DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                stripHdr10PlusSei = false,
                canInspectRpu = { true },
                inspectRpu = { _, _, _ -> felMeta },
                onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
                statsGeneration = gen,
                dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL,
                onFelFallbackApplied = { preservedHdr10Plus ->
                    fallbackCallbacks++
                    DolbyVisionConversionStats.recordFelFallbackApplied(preservedHdr10Plus, gen)
                }
            )

            assertEquals("dvhe.08.06", transformer.onDolbyVisionCodecString("dvhe.07.06", dv7ConfigBytes))
            assertEquals(1L, DolbyVisionConversionStats.getCodecStringRewriteCount())

            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
                transformer.evaluateProfile7FelFallback(
                    MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
                )
            )
            assertEquals(1, fallbackCallbacks)
            assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
            assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
            assertEquals(0L, DolbyVisionConversionStats.getCodecStringRewriteCount())
            assertNull(DolbyVisionConversionStats.getLastSelectedConversionMode())

            val blockAddResult = transformer.onDolbyVisionBlockAdditionalData(felRpuNal, 0x64766343, dv7ConfigBytes)
            assertNotNull(blockAddResult)
            assertEquals(0, blockAddResult!!.size)

            val sample = lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal, felElNal, felRpuNal)
            val out = transformer.transformHevcSample(sample, sample.size, 4, felRpuNal, dv7ConfigBytes)
            assertNotNull(out)
            val actual = out!!.copyOfRange(0, transformer.lastTransformedSampleLength())
            assertArrayEquals(lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal), actual)
        }

        // With stripHdr10PlusSei = true in ALL_FEL, HDR10+ SEI is stripped and fallback reports static HDR10.
        run {
            val gen = DolbyVisionConversionStats.reset()
            val transformer = DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                stripHdr10PlusSei = true,
                canInspectRpu = { true },
                inspectRpu = { _, _, _ -> felMeta },
                onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
                statsGeneration = gen,
                dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
            )

            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
                transformer.evaluateProfile7FelFallback(
                    MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
                )
            )
            assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
            assertFalse(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())

            val sample = lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal, felElNal, felRpuNal)
            val out = transformer.transformHevcSample(sample, sample.size, 4, null, dv7ConfigBytes)
            assertNotNull(out)
            val actual = out!!.copyOfRange(0, transformer.lastTransformedSampleLength())
            assertArrayEquals(lengthDelimited(4, idrNal), actual)
        }
    }

    @Test
    fun `HDR10_PLUS_ONLY falls back only on HDR10+, ignores UNKNOWN blocks, and preserves HDR10+ over global strip`() {
        // Hybrid FEL + HDR10+ triggers fallback and preserves HDR10+ SEI even when stripHdr10PlusSei = true.
        run {
            val gen = DolbyVisionConversionStats.reset()
            val transformer = DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                stripHdr10PlusSei = true,
                canInspectRpu = { true },
                inspectRpu = { _, _, _ -> felMeta },
                onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
                statsGeneration = gen,
                dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
            )

            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
                transformer.evaluateProfile7FelFallback(
                    MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
                )
            )
            assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
            assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())

            val sample = lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal, felElNal, felRpuNal)
            val out = transformer.transformHevcSample(sample, sample.size, 4, null, dv7ConfigBytes)
            assertNotNull(out)
            val actual = out!!.copyOfRange(0, transformer.lastTransformedSampleLength())
            assertArrayEquals(lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal), actual)
        }

        // UNKNOWN HDR10+ blocks (e.g. truncated/oversized) do not count toward the 3-frame absent cap.
        run {
            val gen = DolbyVisionConversionStats.reset()
            val transformer = DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                canInspectRpu = { true },
                inspectRpu = { _, _, _ -> felMeta },
                onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
                statsGeneration = gen,
                dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
            )

            val t = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER
            repeat(3) {
                assertEquals(
                    MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
                    transformer.evaluateProfile7FelFallback(
                        t,
                        felRpuNal,
                        dv7ConfigBytes,
                        MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_UNKNOWN
                    )
                )
            }
            assertTrue(transformer.wantsMoreProfile7FelSamples(t))
            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
                transformer.evaluateProfile7FelFallback(
                    t,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
                )
            )
            assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
            assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        }

        // FEL with 3 confirmed ABSENT blocks finalizes KEEP_DV.
        run {
            val gen = DolbyVisionConversionStats.reset()
            val transformer = DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                canInspectRpu = { true },
                inspectRpu = { _, _, _ -> felMeta },
                onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
                statsGeneration = gen,
                dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
            )

            val t = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER
            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
                transformer.evaluateProfile7FelFallback(
                    t,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
                )
            )
            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
                transformer.evaluateProfile7FelFallback(
                    t,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
                )
            )
            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV,
                transformer.evaluateProfile7FelFallback(
                    t,
                    felRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
                )
            )
            assertFalse(transformer.wantsMoreProfile7FelSamples(t))
            assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        }
    }

    @Test
    fun `late fallback defers non-IRAP P-frame activation until the next HEVC IRAP keyframe`() {
        val gen = DolbyVisionConversionStats.reset()
        var call = 0
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ ->
                call++
                if (call == 1) melMeta else felMeta
            },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val t = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER
        // Frame 1: IRAP keyframe carrying MEL -> stays in DV.
        val frame1IdrMel = lengthDelimited(4, idrNal, melRpuNal)
        val out1 = transformer.transformHevcSample(frame1IdrMel, frame1IdrMel.size, 4, null, dv7ConfigBytes)
        assertFalse(transformer.consumePendingFelFallbackFormatDowngrade(t))
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertArrayEquals(frame1IdrMel, out1!!.copyOfRange(0, transformer.lastTransformedSampleLength()))

        // Frame 2: non-IRAP P-frame carrying FEL -> arms deferred switch, does NOT downgrade or strip mid-GOP.
        val frame2NonIrapFel = lengthDelimited(4, nonIrapSliceNal, felElNal, felRpuNal)
        val out2 = transformer.transformHevcSample(frame2NonIrapFel, frame2NonIrapFel.size, 4, null, dv7ConfigBytes)
        assertFalse(transformer.consumePendingFelFallbackFormatDowngrade(t))
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(transformer.wantsMoreProfile7FelSamples(t))
        assertArrayEquals(frame2NonIrapFel, out2!!.copyOfRange(0, transformer.lastTransformedSampleLength()))

        // Frame 3: next IRAP keyframe -> activates FEL fallback, requests format downgrade, and strips cleanly.
        val frame3IdrFel = lengthDelimited(4, idrNal, felElNal, felRpuNal)
        val out3 = transformer.transformHevcSample(frame3IdrFel, frame3IdrFel.size, 4, null, dv7ConfigBytes)
        assertTrue(transformer.consumePendingFelFallbackFormatDowngrade(t))
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(transformer.wantsMoreProfile7FelSamples(t))
        assertArrayEquals(lengthDelimited(4, idrNal), out3!!.copyOfRange(0, transformer.lastTransformedSampleLength()))
    }

    @Test
    fun `disarmProfile7FelFallback prevents late BlockAdditional or sample from activating strip without format downgrade`() {
        val gen = DolbyVisionConversionStats.reset()
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> felMeta },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val t = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER
        transformer.disarmProfile7FelFallback(t)
        assertFalse(transformer.wantsMoreProfile7FelSamples(t))

        // Subsequent BlockAdditional must NOT activate fallback or return empty strip array.
        assertNull(transformer.onDolbyVisionBlockAdditionalData(felRpuNal, 0x64766343, dv7ConfigBytes))
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(transformer.consumePendingFelFallbackFormatDowngrade(t))

        // Subsequent IRAP sample must NOT strip or downgrade.
        val sample = lengthDelimited(4, idrNal, felElNal, felRpuNal)
        val out = transformer.transformHevcSample(sample, sample.size, 4, null, dv7ConfigBytes)
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(transformer.consumePendingFelFallbackFormatDowngrade(t))
        assertArrayEquals(sample, out!!.copyOfRange(0, transformer.lastTransformedSampleLength()))
    }

    @Test
    fun `plain HEVC second track with HDR10+ SEI does not pollute DV7 FEL HDR10_PLUS_ONLY decision`() {
        val gen = DolbyVisionConversionStats.reset()
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> felMeta },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        // Plain HEVC track (dolbyVisionConfigBytes = null) with HDR10+ SEI passes through transformHevcSample.
        val plainHevcSample = lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal)
        transformer.transformHevcSample(plainHevcSample, plainHevcSample.size, 4, null, null)

        // DV7 FEL track WITHOUT HDR10+ SEI must NOT inherit HDR10+ from the plain HEVC track.
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
            transformer.evaluateProfile7FelFallback(
                MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
                felRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
            )
        )
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
    }

    @Test
    fun `evaluateProfile7FelFallback confirms MEL across 3 samples and resets partial early scan`() {
        val t = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER
        val melTransformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> melMeta },
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
            melTransformer.evaluateProfile7FelFallback(
                t,
                melRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
            )
        )
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
            melTransformer.evaluateProfile7FelFallback(
                t,
                melRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
            )
        )
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV,
            melTransformer.evaluateProfile7FelFallback(
                t,
                melRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
            )
        )
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())

        val partialTransformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> melMeta },
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )
        repeat(2) {
            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
                partialTransformer.evaluateProfile7FelFallback(
                    t,
                    melRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
                )
            )
        }
        partialTransformer.resetEarlyProfile7FelInspection(t)
        assertTrue(partialTransformer.needsDolbyVisionRpuInspection(t))
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
            partialTransformer.evaluateProfile7FelFallback(
                t,
                melRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
            )
        )
    }

    @Test
    fun `stream info label distinguishes Profile 7 FEL fallback to HDR10 vs HDR10+`() {
        val hdr10Label = DolbyVisionMetadataFormatter.formatStreamInfoLabel(
            rpuMetadata = felMeta,
            sourceProfile = 7,
            blSignalCompatibilityId = 1,
            activeVideoMimeType = MimeTypes.VIDEO_H265,
            activeVideoCodecs = "hvc1.2.4.L153.B0",
            colorTransfer = C.COLOR_TRANSFER_ST2084,
            convertedToDv81 = false,
            playingBaseLayerFallback = true,
            playingHdr10PlusFallback = false
        )
        assertEquals("Profile 7 FEL (CMv4.0) → HDR10 base", hdr10Label)

        val hdr10PlusLabel = DolbyVisionMetadataFormatter.formatStreamInfoLabel(
            rpuMetadata = felMeta,
            sourceProfile = 7,
            blSignalCompatibilityId = 1,
            activeVideoMimeType = MimeTypes.VIDEO_H265,
            activeVideoCodecs = "hvc1.2.4.L153.B0",
            colorTransfer = C.COLOR_TRANSFER_ST2084,
            convertedToDv81 = false,
            playingBaseLayerFallback = true,
            playingHdr10PlusFallback = true
        )
        assertEquals("Profile 7 FEL (CMv4.0) + HDR10+ → HDR10+", hdr10PlusLabel)

        val hdr10PlusNoCmLabel = DolbyVisionMetadataFormatter.formatStreamInfoLabel(
            rpuMetadata = DolbyVisionRpuMetadata(
                profile = 7,
                enhancementLayer = DolbyVisionEnhancementLayer.FEL,
                cmVersion = null
            ),
            sourceProfile = 7,
            blSignalCompatibilityId = 1,
            activeVideoMimeType = MimeTypes.VIDEO_H265,
            activeVideoCodecs = "hvc1.2.4.L153.B0",
            colorTransfer = C.COLOR_TRANSFER_ST2084,
            convertedToDv81 = false,
            playingBaseLayerFallback = true,
            playingHdr10PlusFallback = true
        )
        assertEquals("Profile 7 FEL + HDR10+ → HDR10+", hdr10PlusNoCmLabel)
    }

    @Test
    fun `inspectHdr10PlusSei guards against Int overflow, enforces ST 2094-40 app id 0x04, and returns UNKNOWN on malformed inputs`() {
        // Overflowing 4-byte nalSize (0x7FFFFFFF) must return UNKNOWN without attempting a ~2 GiB allocation.
        val overflowSample = byteArrayOf(
            0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0x4E, 0x01, 0x04, 0x06,
            0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04
        )
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_UNKNOWN,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(overflowSample, 0, overflowSample.size, 4)
        )
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_UNKNOWN,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiInNal(overflowSample, 4, Int.MAX_VALUE)
        )

        // 5-byte Samsung T.35 prefix without application_identifier=0x04 must NOT match HDR10+.
        val t35WithoutAppId = byteArrayOf(
            0x4E, 0x01,
            0x04, 0x05,
            0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01,
            0x80.toByte()
        )
        val t35WrongAppId = byteArrayOf(
            0x4E, 0x01,
            0x04, 0x06,
            0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x05,
            0x80.toByte()
        )
        val sampleWithoutAppId = lengthDelimited(4, t35WithoutAppId, idrNal)
        val sampleWrongAppId = lengthDelimited(4, t35WrongAppId, idrNal)
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_ABSENT,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(sampleWithoutAppId, 0, sampleWithoutAppId.size, 4)
        )
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_ABSENT,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(sampleWrongAppId, 0, sampleWrongAppId.size, 4)
        )

        // Valid ST 2094-40 (application_identifier=0x04) returns PRESENT.
        val validSample = lengthDelimited(4, hdr10PlusPrefixSeiNal, idrNal)
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_PRESENT,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(validSample, 0, validSample.size, 4)
        )

        // Truncated SEI payload returns UNKNOWN, not ABSENT.
        val truncatedSample = lengthDelimited(4, truncatedSeiNal, idrNal)
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_UNKNOWN,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(truncatedSample, 0, truncatedSample.size, 4)
        )

        // 1-byte NAL lacks mandatory 2-byte HEVC NAL header -> UNKNOWN.
        val oneByteNalSample = lengthDelimited(4, byteArrayOf(0x26), idrNal)
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_UNKNOWN,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(oneByteNalSample, 0, oneByteNalSample.size, 4)
        )

        // Enhancement-layer (nuh_layer_id = 1) Prefix SEI carrying ST 2094-40 must be ignored
        // because HevcDvRpuStripper strips all layerId > 0 NALs on FEL fallback.
        val elHdr10PlusSeiNal = hdr10PlusPrefixSeiNal.copyOf().apply {
            this[1] = (this[1].toInt() or 0x08).toByte() // nuh_layer_id = 1
        }
        val elSeiOnlySample = lengthDelimited(4, elHdr10PlusSeiNal, idrNal)
        assertEquals(
            HevcHdr10PlusStripper.SEI_STATE_ABSENT,
            HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(elSeiOnlySample, 0, elSeiOnlySample.size, 4)
        )
    }

    @Test
    fun `FEL without cmVersion preserves FEL when a later sample reports MEL with cmVersion`() {
        val gen = DolbyVisionConversionStats.reset()
        val felNoCm = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = null
        )
        val melWithCm40 = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.MEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )
        var callIndex = 0
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> if (callIndex++ == 0) felNoCm else melWithCm40 },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        // Frame 1: FEL without cmVersion and without HDR10+ yet -> CONTINUE.
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
            transformer.evaluateProfile7FelFallback(
                1,
                felRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
            )
        )
        assertEquals(felNoCm, DolbyVisionConversionStats.getLastRpuMetadata())

        // Frame 2: MEL with CMv4.0 and HDR10+ PRESENT -> MUST preserve FEL (not overwrite with MEL),
        // upgrade cmVersion to CMv4.0, and apply HDR10+ fallback.
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
            transformer.evaluateProfile7FelFallback(
                1,
                melRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT
            )
        )
        assertEquals(felMeta, DolbyVisionConversionStats.getLastRpuMetadata())
        assertFalse(transformer.needsDolbyVisionRpuInspection(1))
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
    }

    @Test
    fun `FEL without cmVersion on frame 1 still upgrades cmVersion on frame 2`() {
        val gen = DolbyVisionConversionStats.reset()
        val felNoCm = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = null
        )
        var callIndex = 0
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> if (callIndex++ == 0) felNoCm else felMeta },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        // Early scan frame 1: FEL without cmVersion activates fallback immediately,
        // but keeps RPU inspection open so a subsequent frame can populate cmVersion.
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
            transformer.evaluateProfile7FelFallback(
                1,
                felRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
            )
        )
        assertEquals(felNoCm, DolbyVisionConversionStats.getLastRpuMetadata())
        assertTrue(transformer.needsDolbyVisionRpuInspection(1))

        // Streaming sample: inspects RPU before stripping and upgrades cmVersion to CMv4.0.
        val sample = lengthDelimited(4, idrNal, felElNal, felRpuNal)
        val out = transformer.transformHevcSample(1, sample, sample.size, 4, null, dv7ConfigBytes, true)
        assertEquals(felMeta, DolbyVisionConversionStats.getLastRpuMetadata())
        assertFalse(transformer.needsDolbyVisionRpuInspection(1))
        assertArrayEquals(lengthDelimited(4, idrNal), out!!.copyOfRange(0, transformer.lastTransformedSampleLength()))
    }

    @Test
    fun `per-track FEL state isolates Track 1 FEL fallback from Track 2 MEL DV8_1 track`() {
        val gen = DolbyVisionConversionStats.reset()
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = { data, offset, _ ->
                if (data[offset + 3] == 0x01.toByte()) melMeta else felMeta
            },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        assertTrue(transformer.wantsProfile7FelFallback(1, "dvhe.07.06", dv7ConfigBytes))
        assertTrue(transformer.wantsProfile7FelFallback(2, "dvhe.07.06", dv7ConfigBytes))

        // Track 1 triggers FEL fallback; Track 2 confirms MEL across 3 samples.
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY,
            transformer.evaluateProfile7FelFallback(
                1,
                felRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
            )
        )
        repeat(2) {
            assertEquals(
                MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE,
                transformer.evaluateProfile7FelFallback(
                    2,
                    melRpuNal,
                    dv7ConfigBytes,
                    MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
                )
            )
        }
        assertEquals(
            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV,
            transformer.evaluateProfile7FelFallback(
                2,
                melRpuNal,
                dv7ConfigBytes,
                MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT
            )
        )

        assertTrue(transformer.isProfile7FelFallbackApplied(1))
        assertFalse(transformer.isProfile7FelFallbackApplied(2))

        // Track 1 strips RPU+EL; Track 2 must NOT strip its RPU.
        val track1Sample = lengthDelimited(4, idrNal, felElNal, felRpuNal)
        val track1Out = transformer.transformHevcSample(1, track1Sample, track1Sample.size, 4, null, dv7ConfigBytes, true)
        assertArrayEquals(
            lengthDelimited(4, idrNal),
            track1Out!!.copyOfRange(0, transformer.lastTransformedSampleLength())
        )

        val track2Sample = lengthDelimited(4, idrNal, melRpuNal)
        val track2Out = transformer.transformHevcSample(2, track2Sample, track2Sample.size, 4, null, dv7ConfigBytes, true)
        val track2Bytes = track2Out!!.copyOfRange(0, transformer.lastTransformedSampleLength())
        assertTrue("Track 2 MEL must keep its RPU NAL", track2Bytes.size > lengthDelimited(4, idrNal).size)
    }

    private fun lengthDelimited(lengthFieldBytes: Int, vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            for (shift in (lengthFieldBytes - 1) downTo 0) {
                out.write((nal.size ushr (shift * 8)) and 0xFF)
            }
            out.write(nal)
        }
        return out.toByteArray()
    }
}
