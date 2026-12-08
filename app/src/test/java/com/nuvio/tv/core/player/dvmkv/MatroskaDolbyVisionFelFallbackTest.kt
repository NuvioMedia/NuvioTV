package com.nuvio.tv.core.player.dvmkv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import com.nuvio.tv.core.player.DolbyVisionCmVersion
import com.nuvio.tv.core.player.DolbyVisionConversionConfig
import com.nuvio.tv.core.player.DolbyVisionConversionStats
import com.nuvio.tv.core.player.DolbyVisionEnhancementLayer
import com.nuvio.tv.core.player.DolbyVisionMatroskaTransformer
import com.nuvio.tv.core.player.DolbyVisionRpuMetadata
import com.nuvio.tv.data.local.Dv7FelFallbackMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer

@UnstableApi
class MatroskaDolbyVisionFelFallbackTest {

    // dvcC: version=1.0, profile=7, level=3, rpu=1, el=1, bl=1, bl_signal_compatibility_id=1
    private val dv7Config = byteArrayOf(1, 0, 0x0E, 0x1E, 0x10)
    // dvcC: version=1.0, profile=8, level=3, rpu=1, el=0, bl=1, bl_signal_compatibility_id=1
    private val dv81Config = byteArrayOf(1, 0, 0x10, 0x1A, 0x10)

    private val startCode = byteArrayOf(0, 0, 0, 1)
    // HEVC IDR_W_RADL (type 19 -> 0x26 0x01)
    private val idrNal = byteArrayOf(0x26, 0x01, 0x11, 0x22, 0x33, 0x44, 0x55)
    // HEVC TRAIL_R non-IRAP P/B slice (type 1 -> 0x02 0x01)
    private val nonIrapNal = byteArrayOf(0x02, 0x01, 0x11, 0x22, 0x33, 0x44, 0x55)
    private val hdr10PlusSeiNal = byteArrayOf(
        0x4E, 0x01,
        0x04, 0x08,
        0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04, 0x00, 0x00,
        0x80.toByte()
    )
    private val felElNal = byteArrayOf(0x7E, 0x01, 0x55, 0x66, 0x77, 0x88.toByte())
    // Tag byte[3] = 0x02 for FEL, 0x01 for MEL in test RPU payloads.
    private val felRpuNal = byteArrayOf(0x7C, 0x01, 0x19, 0x02, 0x09, 0x0A, 0x0B)
    private val melRpuNal = byteArrayOf(0x7C, 0x01, 0x19, 0x01, 0x09, 0x0A, 0x0B)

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

    private val fakeInspectRpu: (ByteArray, Int, Int) -> DolbyVisionRpuMetadata? = { buf, off, len ->
        if (len >= 4 && buf[off + 3].toInt() == 0x02) felMeta
        else if (len >= 4 && buf[off + 3].toInt() == 0x01) melMeta
        else null
    }

    @Before
    fun setUp() {
        DolbyVisionConversionStats.reset()
        DolbyVisionCompatibility.setMapDv7ToHevcEnabled(false)
        DolbyVisionCompatibility.setHdr10BaseLayerModeActive(false)
    }

    @Test
    fun `early scan downgrades single-track P7 FEL MKV to HEVC with hvc1 codec before endTracks and strips RPU and EL`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample1 = lengthDelimited(idrNal, felElNal, felRpuNal)
        val sample2 = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, sample1, sample2)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            onBlSignalCompatibilityDetected = { DolbyVisionConversionStats.recordBlSignalCompatibilityId(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer, maxChunkBytes = 3)

        assertTrue(result.endTracksCalled)
        val finalFormat = result.formatsBeforeEndTracks.last()
        assertEquals(MimeTypes.VIDEO_H265, finalFormat.sampleMimeType)
        assertEquals("hvc1.2.4.L153.B0", finalFormat.codecs)
        assertTrue(result.formatsAfterEndTracks.isEmpty())

        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(0L, DolbyVisionConversionStats.getCodecStringRewriteCount())
        assertEquals(null, DolbyVisionConversionStats.getLastSelectedConversionMode())
        assertEquals(7, DolbyVisionConversionStats.getLastSourceProfile())
        assertEquals(felMeta, DolbyVisionConversionStats.getLastRpuMetadata())

        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + nonIrapNal, result.emittedSamples[1])
    }

    @Test
    fun `production Cues-at-end layout with seekForCues enabled downgrades P7 FEL before endTracks`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample1 = lengthDelimited(hdr10PlusSeiNal, idrNal, felElNal, felRpuNal)
        val sample2 = lengthDelimited(hdr10PlusSeiNal, nonIrapNal, felElNal, felRpuNal)
        val mkvBytes = buildMkvWithSeekHeadAndTailCues(dv7Config, sample1, sample2)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        // Flags = 0 exercises production SeekHead -> Cues seek -> return to Cluster #1 flow.
        val result = extractAll(mkvBytes, transformer, flags = 0)

        assertTrue(result.endTracksCalled)
        assertTrue(result.seekCount >= 2)
        val finalFormat = result.formatsBeforeEndTracks.last()
        assertEquals(MimeTypes.VIDEO_H265, finalFormat.sampleMimeType)
        assertEquals("hvc1.2.4.L153.B0", finalFormat.codecs)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + nonIrapNal, result.emittedSamples[1])
    }

    @Test
    fun `HDR10_PLUS_ONLY downgrades hybrid P7 FEL plus HDR10+ MKV before endTracks and preserves HDR10+ SEI`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample = lengthDelimited(hdr10PlusSeiNal, idrNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, sample, sample)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            stripHdr10PlusSei = true,
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        val result = extractAll(mkvBytes, transformer, maxChunkBytes = 5)

        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(0L, DolbyVisionConversionStats.getCodecStringRewriteCount())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + idrNal, result.emittedSamples[1])
    }

    @Test
    fun `HDR10_PLUS_ONLY keeps P7 FEL MKV without HDR10+ in Dolby Vision`() {
        val gen = DolbyVisionConversionStats.reset()
        val felNoHdr10Plus = lengthDelimited(idrNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, felNoHdr10Plus, felNoHdr10Plus, felNoHdr10Plus)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals("dvhe.07.03", result.formatsBeforeEndTracks.last().codecs)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(3, result.emittedSamples.size)
        assertArrayEquals(
            startCode + idrNal + startCode + felElNal + startCode + felRpuNal,
            result.emittedSamples[0]
        )
    }

    @Test
    fun `HDR10_PLUS_ONLY detects delayed HDR10+ SEI on frame 2 before endTracks`() {
        val gen = DolbyVisionConversionStats.reset()
        val frame1NoHdr10Plus = lengthDelimited(idrNal, felElNal, felRpuNal)
        val frame2WithHdr10Plus = lengthDelimited(hdr10PlusSeiNal, nonIrapNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, frame1NoHdr10Plus, frame2WithHdr10Plus)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + nonIrapNal, result.emittedSamples[1])
    }

    @Test
    fun `early scan keeps P7 MEL MKV in DV81 conversion mode with dvhe_08 codec string`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample = lengthDelimited(idrNal, melRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, sample, sample, sample)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        val finalFormat = result.formatsBeforeEndTracks.last()
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, finalFormat.sampleMimeType)
        assertEquals("dvhe.08.03", finalFormat.codecs)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertEquals(1L, DolbyVisionConversionStats.getCodecStringRewriteCount())
        assertEquals(melMeta, DolbyVisionConversionStats.getLastRpuMetadata())
    }

    @Test
    fun `early scan downgrades P7 FEL MKV even in native AUTO mode without DV81 conversion`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample = lengthDelimited(idrNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, sample, sample)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + idrNal, result.emittedSamples[1])
    }

    @Test
    fun `early scan keeps P7 MEL MKV in Dolby Vision after 3 leading MEL frames even with HDR10+ SEI`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample = lengthDelimited(hdr10PlusSeiNal, idrNal, melRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, sample, sample, sample)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals("dvhe.07.03", result.formatsBeforeEndTracks.last().codecs)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertEquals(melMeta, DolbyVisionConversionStats.getLastRpuMetadata())
        assertEquals(3, result.emittedSamples.size)
        assertArrayEquals(
            startCode + hdr10PlusSeiNal + startCode + idrNal + startCode + melRpuNal,
            result.emittedSamples[0]
        )
    }

    @Test
    fun `early scan upgrades MEL frame 1 followed by FEL frame 2 to HDR10 before endTracks`() {
        val gen = DolbyVisionConversionStats.reset()
        val melFrame = lengthDelimited(idrNal, melRpuNal)
        val felFrame = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv7Config, melFrame, felFrame)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertEquals(felMeta, DolbyVisionConversionStats.getLastRpuMetadata())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + nonIrapNal, result.emittedSamples[1])
    }

    @Test
    fun `early scan handles BlockGroup with in-band FEL RPU and HDR10+ SEI`() {
        val gen = DolbyVisionConversionStats.reset()
        val sampleWithHdr10Plus = lengthDelimited(hdr10PlusSeiNal, idrNal, felElNal, felRpuNal)
        val mkvBytes = buildInBandBlockGroupMkv(dv7Config, sampleWithHdr10Plus, sampleWithHdr10Plus)
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        val result = extractAll(mkvBytes, transformer)

        assertTrue(result.endTracksCalled)
        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + idrNal, result.emittedSamples[1])
    }

    @Test
    fun `late fallback downgrades format before first IRAP sample when Tracks sits after Cluster`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample1 = lengthDelimited(idrNal, felElNal, felRpuNal)
        val sample2 = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val mkvBytes = buildTracksAfterClusterMkv(dv7Config, sample1, sample2)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isNotEmpty())
        assertTrue(
            "Re-reading Tracks at tail must never revert to Dolby Vision: ${result.formatsAfterEndTracks.map { it.sampleMimeType }}",
            result.formatsAfterEndTracks.all { it.sampleMimeType == MimeTypes.VIDEO_H265 }
        )
        assertEquals("hvc1.2.4.L153.B0", result.formatsAfterEndTracks.last().codecs)
        assertEquals(MimeTypes.VIDEO_H265, result.sampleMimes[0])
        assertEquals(MimeTypes.VIDEO_H265, result.sampleMimes[1])
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertEquals(2, result.emittedSamples.size)
        assertArrayEquals(startCode + idrNal, result.emittedSamples[0])
        assertArrayEquals(startCode + nonIrapNal, result.emittedSamples[1])
    }

    @Test
    fun `late fallback defers non-IRAP P-frame FEL discovery until next IRAP keyframe at extractor level`() {
        val gen = DolbyVisionConversionStats.reset()
        val frame1IdrMel = lengthDelimited(idrNal, melRpuNal)
        val frame2PFrameFel = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val frame3IdrFel = lengthDelimited(idrNal, felElNal, felRpuNal)
        val mkvBytes = buildPaddedMkv(
            dv7Config,
            voidPaddingBytes = 8 * 1024 * 1024 + 64,
            keyframeIndices = setOf(0, 2),
            frame1IdrMel,
            frame2PFrameFel,
            frame3IdrFel
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals(1, result.formatsAfterEndTracks.size)
        assertEquals(MimeTypes.VIDEO_H265, result.formatsAfterEndTracks.single().sampleMimeType)
        // Frame 1 (IDR MEL) and Frame 2 (P-frame FEL) stay in DV — no mid-GOP mime switch.
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.sampleMimes[0])
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.sampleMimes[1])
        // Frame 3 (next IDR) switches cleanly to HEVC with BUFFER_FLAG_KEY_FRAME and strips RPU/EL.
        assertEquals(MimeTypes.VIDEO_H265, result.sampleMimes[2])
        assertTrue((result.sampleFlags[2] and C.BUFFER_FLAG_KEY_FRAME) != 0)
        assertArrayEquals(startCode + idrNal + startCode + melRpuNal, result.emittedSamples[0])
        assertArrayEquals(startCode + nonIrapNal + startCode + felElNal + startCode + felRpuNal, result.emittedSamples[1])
        assertArrayEquals(startCode + idrNal, result.emittedSamples[2])
    }

    @Test
    fun `partial early scan seeing 2 MEL frames before scan budget resets cleanly for late FEL upgrade`() {
        val gen = DolbyVisionConversionStats.reset()
        // 2 MEL frames fit inside the 8 MiB early scan budget (without reset, re-reading frame 1
        // during late streaming would reach MEL_CONFIRM_SAMPLE_LIMIT=3 and lock KEEP_DV).
        val frame1Mel = lengthDelimited(idrNal, melRpuNal)
        val frame2Mel = lengthDelimited(nonIrapNal, melRpuNal)
        val frame3PFrameFel = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val frame4IdrFel = lengthDelimited(idrNal, felElNal, felRpuNal)
        val mkvBytes = buildPartialEarlyScanMkv(
            dvcC = dv7Config,
            leadingSamples = listOf(frame1Mel, frame2Mel),
            gapBytes = 8 * 1024 * 1024 + 64,
            trailingSamples = listOf(frame3PFrameFel, frame4IdrFel)
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals(1, result.formatsAfterEndTracks.size)
        assertEquals(MimeTypes.VIDEO_H265, result.formatsAfterEndTracks.single().sampleMimeType)
        assertEquals(MimeTypes.VIDEO_H265, result.sampleMimes[3])
        assertTrue((result.sampleFlags[3] and C.BUFFER_FLAG_KEY_FRAME) != 0)
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertEquals(felMeta, DolbyVisionConversionStats.getLastRpuMetadata())
    }

    @Test
    fun `two DV7 tracks in one MKV isolate Track 1 FEL fallback from Track 2 MEL DV8_1`() {
        val gen = DolbyVisionConversionStats.reset()
        val track1Sample = lengthDelimited(idrNal, felElNal, felRpuNal)
        val track2Sample = lengthDelimited(idrNal, melRpuNal)
        val mkvBytes = buildTwoDv7TrackMkv(
            track1Samples = listOf(track1Sample),
            track2Samples = listOf(track2Sample, track2Sample, track2Sample)
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val outputs = extractAllByTrack(mkvBytes, transformer)
        val out1 = outputs.getValue(1)
        val out2 = outputs.getValue(2)

        // Track 1 (FEL): downgraded to video/hevc with RPU+EL stripped.
        assertEquals(MimeTypes.VIDEO_H265, out1.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals("hvc1.2.4.L153.B0", out1.formatsBeforeEndTracks.last().codecs)
        assertEquals(MimeTypes.VIDEO_H265, out1.sampleMimes.single())
        assertArrayEquals(startCode + idrNal, out1.emittedSamples.single())

        // Track 2 (MEL): stays video/dolby-vision dvhe.08.03 and MUST NOT have its RPU stripped.
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out2.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals("dvhe.08.03", out2.formatsBeforeEndTracks.last().codecs)
        assertTrue(out2.sampleMimes.all { it == MimeTypes.VIDEO_DOLBY_VISION })
        assertTrue(out2.emittedSamples.all { it.size > (startCode + idrNal).size })
    }

    @Test
    fun `early scan handles hundreds of consecutive unknown-size Clusters without deep recursion`() {
        val gen = DolbyVisionConversionStats.reset()
        val sample = lengthDelimited(idrNal, felElNal, felRpuNal)
        val mkvBytes = buildUnknownSizeClustersMkv(
            dvcC = dv7Config,
            emptyClusterCount = 500,
            finalSample = sample
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertTrue(result.endTracksCalled)
        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertArrayEquals(startCode + idrNal, result.emittedSamples.single())
    }

    @Test
    fun `early peek reaching 5-block cap while CONTINUE hands off to late fallback instead of disarming`() {
        val gen = DolbyVisionConversionStats.reset()
        // Blocks 0..3: RPU-less frames with truncated SEI (UNKNOWN, not counted as absent);
        // Block 4 (5th block, hits MAX_EARLY_DOVI_BLOCKS_TO_SCAN): FEL without HDR10+ yet
        // (CONTINUE). Block 5 (6th block, IDR): FEL + HDR10+ SEI -> must still activate via late
        // fallback instead of having been disarmed at the 5-block early cap.
        val truncatedSeiNal = byteArrayOf(0x4E, 0x01, 0x04, 0x28, 0xB5.toByte(), 0x00)
        val rpuLessFrame = lengthDelimited(truncatedSeiNal, nonIrapNal)
        val felNoHdr10PlusFrame = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val felWithHdr10PlusIdr = lengthDelimited(hdr10PlusSeiNal, idrNal, felElNal, felRpuNal)
        val mkvBytes = buildPaddedMkv(
            dvcC = dv7Config,
            voidPaddingBytes = 0,
            keyframeIndices = setOf(0, 5),
            rpuLessFrame,
            rpuLessFrame,
            rpuLessFrame,
            rpuLessFrame,
            felNoHdr10PlusFrame,
            felWithHdr10PlusIdr
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = fakeInspectRpu,
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.HDR10_PLUS_ONLY
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals(1, result.formatsAfterEndTracks.size)
        assertEquals(MimeTypes.VIDEO_H265, result.formatsAfterEndTracks.single().sampleMimeType)
        assertEquals(MimeTypes.VIDEO_H265, result.sampleMimes[5])
        assertTrue((result.sampleFlags[5] and C.BUFFER_FLAG_KEY_FRAME) != 0)
        assertTrue(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertTrue(DolbyVisionConversionStats.wasFelFallbackHdr10Plus())
        assertArrayEquals(startCode + hdr10PlusSeiNal + startCode + idrNal, result.emittedSamples[5])
    }

    @Test
    fun `profile 8_1 MKV never triggers FEL fallback even when mode is ALL_FEL`() {
        val gen = DolbyVisionConversionStats.reset()
        val p81Meta = DolbyVisionRpuMetadata(
            profile = 8,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )
        val sample = lengthDelimited(idrNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(dv81Config, sample)

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ -> p81Meta },
            onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
            statsGeneration = gen,
            dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
        )

        val result = extractAll(mkvBytes, transformer)

        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals("dvhe.08.03", result.formatsBeforeEndTracks.last().codecs)
        assertFalse(DolbyVisionConversionStats.wasFelFallbackApplied())
        assertArrayEquals(startCode + idrNal + startCode + felRpuNal, result.emittedSamples.single())
    }

    @Test
    fun `resuming after IOException mid-buffered HEVC sample with MaxBlockAdditionID preserves 4-byte supplemental size prefix`() {
        val sample1 = lengthDelimited(idrNal, felElNal, felRpuNal)
        val sample2 = lengthDelimited(nonIrapNal, felElNal, felRpuNal)
        val mkvBytes = buildSingleTrackMkv(
            dv7Config,
            sample1,
            sample2,
            maxBlockAdditionId = 4
        )

        fun newTransformer(): DolbyVisionMatroskaTransformer {
            val gen = DolbyVisionConversionStats.reset()
            return DolbyVisionMatroskaTransformer(
                config = DolbyVisionConversionConfig(active = true, manualDv81 = true),
                canInspectRpu = { true },
                inspectRpu = fakeInspectRpu,
                onRpuMetadataDetected = { DolbyVisionConversionStats.recordRpuMetadata(it, gen) },
                statsGeneration = gen,
                dv7FelFallbackMode = Dv7FelFallbackMode.ALL_FEL
            )
        }

        fun runWithFakeInput(failOnceOnReadLength: Int?): Pair<RecordingVideoTrackOutput, Int> {
            val extractor = MatroskaExtractor(
                DefaultSubtitleParserFactory(),
                MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
                newTransformer()
            )
            var ended = false
            val videoOutput = RecordingVideoTrackOutput(isEnded = { ended })
            val audioOutput = NullTrackOutput()
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput =
                    if (type == C.TRACK_TYPE_VIDEO) videoOutput else audioOutput

                override fun endTracks() {
                    ended = true
                }

                override fun seekMap(seekMap: SeekMap) = Unit
            })

            val input = InterruptingFakeExtractorInput(
                data = mkvBytes,
                failOnceOnReadFullyLength = failOnceOnReadLength
            )
            val positionHolder = PositionHolder()
            var ioFailures = 0
            var guard = 0
            while (guard++ < 10_000) {
                try {
                    val res = extractor.read(input, positionHolder)
                    if (res == Extractor.RESULT_END_OF_INPUT) {
                        break
                    } else if (res == Extractor.RESULT_SEEK) {
                        input.seekTo(positionHolder.position.toInt())
                    }
                } catch (_: IOException) {
                    // Simulate Media3 ProgressiveMediaPeriod retrying read() on the same extractor
                    // instance from the uncommitted input position without calling seek().
                    ioFailures++
                }
            }
            return videoOutput to ioFailures
        }

        val (baseline, baselineFailures) = runWithFakeInput(failOnceOnReadLength = null)
        val (resumed, resumedFailures) = runWithFakeInput(failOnceOnReadLength = sample1.size)

        assertEquals(0, baselineFailures)
        assertEquals(1, resumedFailures)
        assertEquals(2, baseline.emittedRawSamples.size)
        assertEquals(2, resumed.emittedRawSamples.size)

        val expectedSample1Payload = startCode + idrNal
        val expectedSample1Prefix = ByteBuffer.allocate(4).putInt(expectedSample1Payload.size).array()
        val expectedSample1Raw = expectedSample1Prefix + expectedSample1Payload

        assertTrue((resumed.sampleFlags[0] and C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA) != 0)
        assertTrue((resumed.sampleFlags[1] and C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA) != 0)
        assertArrayEquals(expectedSample1Raw, resumed.emittedRawSamples[0])
        assertEquals(expectedSample1Raw.size, resumed.sampleMetadataSizes[0])

        assertEquals(baseline.sampleFlags, resumed.sampleFlags)
        assertEquals(baseline.sampleMetadataSizes, resumed.sampleMetadataSizes)
        for (i in baseline.emittedRawSamples.indices) {
            assertArrayEquals(
                "Sample $i raw bytes differed after IOException resume",
                baseline.emittedRawSamples[i],
                resumed.emittedRawSamples[i]
            )
        }
    }

    // ── Extraction harness ──

    private data class ExtractionResult(
        val endTracksCalled: Boolean,
        val seekCount: Int,
        val formatsBeforeEndTracks: List<Format>,
        val formatsAfterEndTracks: List<Format>,
        val emittedSamples: List<ByteArray>,
        val sampleMimes: List<String?>,
        val sampleFlags: List<Int>
    )

    private fun extractAll(
        mkvBytes: ByteArray,
        transformer: MatroskaExtractor.DolbyVisionSampleTransformer,
        maxChunkBytes: Int = mkvBytes.size,
        flags: Int = MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES
    ): ExtractionResult {
        val extractor = MatroskaExtractor(
            DefaultSubtitleParserFactory(),
            flags,
            transformer
        )
        var ended = false
        var seeks = 0
        val videoOutput = RecordingVideoTrackOutput(isEnded = { ended })
        val audioOutput = NullTrackOutput()

        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput =
                if (type == C.TRACK_TYPE_VIDEO) videoOutput else audioOutput

            override fun endTracks() {
                ended = true
            }

            override fun seekMap(seekMap: SeekMap) = Unit
        })

        val positionHolder = PositionHolder()
        var reader = SeekableChunkedDataReader(mkvBytes, 0, maxChunkBytes)
        var input = DefaultExtractorInput(reader, 0L, mkvBytes.size.toLong())
        var guard = 0
        while (guard++ < 10_000) {
            val res = extractor.read(input, positionHolder)
            if (res == Extractor.RESULT_END_OF_INPUT) {
                break
            } else if (res == Extractor.RESULT_SEEK) {
                seeks++
                val pos = positionHolder.position
                reader = SeekableChunkedDataReader(mkvBytes, pos.toInt(), maxChunkBytes)
                input = DefaultExtractorInput(reader, pos, mkvBytes.size.toLong())
            }
        }

        return ExtractionResult(
            endTracksCalled = ended,
            seekCount = seeks,
            formatsBeforeEndTracks = videoOutput.formatsBeforeEndTracks,
            formatsAfterEndTracks = videoOutput.formatsAfterEndTracks,
            emittedSamples = videoOutput.emittedSamples,
            sampleMimes = videoOutput.sampleMimes,
            sampleFlags = videoOutput.sampleFlags
        )
    }

    private fun extractAllByTrack(
        mkvBytes: ByteArray,
        transformer: MatroskaExtractor.DolbyVisionSampleTransformer,
        flags: Int = MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES
    ): Map<Int, RecordingVideoTrackOutput> {
        val extractor = MatroskaExtractor(
            DefaultSubtitleParserFactory(),
            flags,
            transformer
        )
        var ended = false
        val videoOutputs = mutableMapOf<Int, RecordingVideoTrackOutput>()
        val audioOutput = NullTrackOutput()

        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput =
                if (type == C.TRACK_TYPE_VIDEO) {
                    videoOutputs.getOrPut(id) { RecordingVideoTrackOutput(isEnded = { ended }) }
                } else {
                    audioOutput
                }

            override fun endTracks() {
                ended = true
            }

            override fun seekMap(seekMap: SeekMap) = Unit
        })

        val positionHolder = PositionHolder()
        var reader = SeekableChunkedDataReader(mkvBytes, 0, mkvBytes.size)
        var input = DefaultExtractorInput(reader, 0L, mkvBytes.size.toLong())
        var guard = 0
        while (guard++ < 10_000) {
            val res = extractor.read(input, positionHolder)
            if (res == Extractor.RESULT_END_OF_INPUT) {
                break
            } else if (res == Extractor.RESULT_SEEK) {
                val pos = positionHolder.position
                reader = SeekableChunkedDataReader(mkvBytes, pos.toInt(), mkvBytes.size)
                input = DefaultExtractorInput(reader, pos, mkvBytes.size.toLong())
            }
        }
        return videoOutputs
    }

    // ── Synthetic MKV builders ──

    private fun buildSingleTrackMkv(
        dvcC: ByteArray,
        vararg samples: ByteArray,
        maxBlockAdditionId: Int? = null
    ): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(
            0x1654AE6B,
            buildHevcDvTrackEntry(
                trackNumber = 1,
                dvcC = dvcC,
                maxBlockAdditionId = maxBlockAdditionId
            )
        )

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        samples.forEachIndexed { index, sample ->
            clusterPayload.write(ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index == 0, sample)))
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())
        val segment = ebmlElement(0x18538067, info + tracks + cluster)
        return ebmlHeader + segment
    }

    private fun buildMkvWithSeekHeadAndTailCues(dvcC: ByteArray, vararg samples: ByteArray): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(
            0x1549A966,
            ebmlUInt(0x2AD7B1, 1_000_000L) + ebmlFloat4(0x4489, 1000f)
        )
        val tracks = ebmlElement(0x1654AE6B, buildHevcDvTrackEntry(trackNumber = 1, dvcC = dvcC))

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        samples.forEachIndexed { index, sample ->
            clusterPayload.write(ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index == 0, sample)))
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())

        fun makeSeekHead(cuesOffset: Long): ByteArray {
            val seekEntry = ebmlElement(
                0x4DBB,
                ebmlBinary(0x53AB, byteArrayOf(0x1C, 0x53, 0xBB.toByte(), 0x6B)) +
                    ebmlUIntFixed4(0x53AC, cuesOffset)
            )
            return ebmlElement(0x114D9B74, seekEntry)
        }
        val dummySeekHead = makeSeekHead(0L)
        val clusterOffset = (dummySeekHead.size + info.size + tracks.size).toLong()
        val cuesOffset = clusterOffset + cluster.size
        val seekHead = makeSeekHead(cuesOffset)
        assertEquals(dummySeekHead.size, seekHead.size)

        val cuePoint = ebmlElement(
            0xBB,
            ebmlUInt(0xB3, 0) +
                ebmlElement(0xB7, ebmlUInt(0xF7, 1) + ebmlUInt(0xF1, clusterOffset))
        )
        val cues = ebmlElement(0x1C53BB6B, cuePoint)
        val segment = ebmlElement(0x18538067, seekHead + info + tracks + cluster + cues)
        return ebmlHeader + segment
    }

    private fun buildPaddedMkv(
        dvcC: ByteArray,
        voidPaddingBytes: Int,
        keyframeIndices: Set<Int> = setOf(0),
        vararg samples: ByteArray
    ): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(0x1654AE6B, buildHevcDvTrackEntry(trackNumber = 1, dvcC = dvcC))
        val voidElement = ebmlElement(0xEC, ByteArray(voidPaddingBytes))

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        samples.forEachIndexed { index, sample ->
            clusterPayload.write(
                ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index in keyframeIndices, sample))
            )
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())
        val segment = ebmlElement(0x18538067, info + tracks + voidElement + cluster)
        return ebmlHeader + segment
    }

    private fun buildPartialEarlyScanMkv(
        dvcC: ByteArray,
        leadingSamples: List<ByteArray>,
        gapBytes: Int,
        trailingSamples: List<ByteArray>
    ): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(0x1654AE6B, buildHevcDvTrackEntry(trackNumber = 1, dvcC = dvcC))

        val cluster1Payload = ByteArrayOutputStream()
        cluster1Payload.write(ebmlUInt(0xE7, 0))
        leadingSamples.forEachIndexed { index, sample ->
            cluster1Payload.write(ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index == 0, sample)))
        }
        val cluster1 = ebmlElement(0x1F43B675, cluster1Payload.toByteArray())
        val voidGap = ebmlElement(0xEC, ByteArray(gapBytes))
        val cluster2Payload = ByteArrayOutputStream()
        cluster2Payload.write(ebmlUInt(0xE7, leadingSamples.size * 42L))
        trailingSamples.forEachIndexed { index, sample ->
            cluster2Payload.write(ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index > 0, sample)))
        }
        val cluster2 = ebmlElement(0x1F43B675, cluster2Payload.toByteArray())
        val segment = ebmlElement(0x18538067, info + tracks + cluster1 + voidGap + cluster2)
        return ebmlHeader + segment
    }

    private fun buildTwoDv7TrackMkv(
        track1Samples: List<ByteArray>,
        track2Samples: List<ByteArray>
    ): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(
            0x1654AE6B,
            buildHevcDvTrackEntry(trackNumber = 1, dvcC = dv7Config) +
                buildHevcDvTrackEntry(trackNumber = 2, dvcC = dv7Config)
        )
        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        track1Samples.forEachIndexed { index, sample ->
            clusterPayload.write(ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index == 0, sample)))
        }
        track2Samples.forEachIndexed { index, sample ->
            clusterPayload.write(ebmlBinary(0xA3, buildBlockPayload(2, index * 42, index == 0, sample)))
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())
        val segment = ebmlElement(0x18538067, info + tracks + cluster)
        return ebmlHeader + segment
    }

    private fun buildUnknownSizeClustersMkv(
        dvcC: ByteArray,
        emptyClusterCount: Int,
        finalSample: ByteArray
    ): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(0x1654AE6B, buildHevcDvTrackEntry(trackNumber = 1, dvcC = dvcC))

        val clusters = ByteArrayOutputStream()
        for (i in 0 until emptyClusterCount) {
            writeId(clusters, 0x1F43B675)
            clusters.write(0xFF) // 1-byte unknown EBML size
            clusters.write(ebmlUInt(0xE7, i.toLong()))
        }
        writeId(clusters, 0x1F43B675)
        clusters.write(0xFF)
        clusters.write(ebmlUInt(0xE7, emptyClusterCount.toLong()))
        clusters.write(ebmlBinary(0xA3, buildBlockPayload(1, 0, true, finalSample)))

        val segment = ebmlElement(0x18538067, info + tracks + clusters.toByteArray())
        return ebmlHeader + segment
    }

    private fun buildInBandBlockGroupMkv(dvcC: ByteArray, vararg samples: ByteArray): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(0x1654AE6B, buildHevcDvTrackEntry(trackNumber = 1, dvcC = dvcC))

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        samples.forEachIndexed { index, sample ->
            val blockElem = ebmlBinary(0xA1, buildBlockPayload(1, index * 42, false, sample))
            clusterPayload.write(ebmlElement(0xA0, blockElem))
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())
        val segment = ebmlElement(0x18538067, info + tracks + cluster)
        return ebmlHeader + segment
    }

    private fun buildTracksAfterClusterMkv(dvcC: ByteArray, vararg samples: ByteArray): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlString(0x4282, "matroska"))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(0x1654AE6B, buildHevcDvTrackEntry(trackNumber = 1, dvcC = dvcC))

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        samples.forEachIndexed { index, sample ->
            clusterPayload.write(ebmlBinary(0xA3, buildBlockPayload(1, index * 42, index == 0, sample)))
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())

        fun makeSeekHead(tracksOffset: Long): ByteArray {
            val seekEntry = ebmlElement(
                0x4DBB,
                ebmlBinary(0x53AB, byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B)) +
                    ebmlUIntFixed4(0x53AC, tracksOffset)
            )
            return ebmlElement(0x114D9B74, seekEntry)
        }
        val dummySeekHead = makeSeekHead(0L)
        val tracksOffsetInSegment = (dummySeekHead.size + info.size + cluster.size).toLong()
        val seekHead = makeSeekHead(tracksOffsetInSegment)
        assertEquals(dummySeekHead.size, seekHead.size)

        val segment = ebmlElement(0x18538067, seekHead + info + cluster + tracks)
        return ebmlHeader + segment
    }

    private fun buildHevcDvTrackEntry(
        trackNumber: Int,
        dvcC: ByteArray,
        blockAddIdValue: Int? = null,
        maxBlockAdditionId: Int? = null
    ): ByteArray {
        val hvcC = buildMinimalMain10HvcC()
        val mappingBody = (blockAddIdValue?.let { ebmlUInt(0x41F0, it.toLong()) } ?: ByteArray(0)) +
            ebmlUInt(0x41E7, 0x64766343L) +
            ebmlBinary(0x41ED, dvcC)
        val blockAddMapping = ebmlElement(0x41E4, mappingBody)
        val maxBlockAddIdElement = maxBlockAdditionId?.let { ebmlUInt(0x55EE, it.toLong()) } ?: ByteArray(0)
        val videoElement = ebmlElement(
            0xE0,
            ebmlUInt(0xB0, 3840) + ebmlUInt(0xBA, 2160)
        )
        return ebmlElement(
            0xAE,
            ebmlUInt(0xD7, trackNumber.toLong()) +
                ebmlUInt(0x83, 1) +
                ebmlString(0x86, "V_MPEGH/ISO/HEVC") +
                ebmlBinary(0x63A2, hvcC) +
                maxBlockAddIdElement +
                videoElement +
                blockAddMapping
        )
    }

    /**
     * Builds a minimal valid HEVCDecoderConfigurationRecord containing one Main 10 Level 5.1
     * SPS NAL so Media3's HevcConfig.parse populates an actual `hvc1.2.4.L153.B0` codec string.
     */
    private fun buildMinimalMain10HvcC(): ByteArray {
        val sps = buildMinimalMain10SpsNal()
        val out = ByteArrayOutputStream()
        val header = ByteArray(23).apply {
            this[0] = 1          // configurationVersion = 1
            this[1] = 0x02       // general_profile_idc = 2 (Main 10)
            this[2] = 0x20       // general_profile_compatibility_flags
            this[6] = 0xB0.toByte() // general_constraint_indicator_flags
            this[12] = 0x99.toByte() // general_level_idc = 153 (L5.1)
            this[21] = 0xFF.toByte() // lengthSizeMinusOne = 3 (4-byte NAL lengths)
            this[22] = 1          // numOfArrays = 1 (SPS)
        }
        out.write(header)
        out.write(0x80 or 33) // array_completeness=1, NAL_unit_type=33 (SPS)
        out.write(0x00)
        out.write(0x01)       // numNalus = 1
        out.write((sps.size ushr 8) and 0xFF)
        out.write(sps.size and 0xFF)
        out.write(sps)
        return out.toByteArray()
    }

    private fun buildMinimalMain10SpsNal(): ByteArray {
        val out = ByteArrayOutputStream()
        // 2-byte HEVC NAL header: type = 33 (SPS), layerId = 0, tid = 1
        out.write(0x42)
        out.write(0x01)
        // sps_video_parameter_set_id(4)=0, sps_max_sub_layers_minus1(3)=0, sps_temporal_id_nesting_flag(1)=1
        out.write(0x01)
        // profile_tier_level (12 bytes): profile_space=0, tier=0, profile_idc=2 (Main 10)
        out.write(0x02)
        out.write(byteArrayOf(0x20, 0x00, 0x00, 0x00)) // general_profile_compatibility_flags
        out.write(byteArrayOf(0xB0.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00)) // general_constraint_indicator_flags
        out.write(0x99) // general_level_idc = 153 (Level 5.1)

        // Pack the remaining SPS RBSP Exp-Golomb fields.
        val bits = BitBuilder()
        bits.writeUe(0)  // sps_seq_parameter_set_id
        bits.writeUe(1)  // chroma_format_idc = 1 (4:2:0)
        bits.writeUe(16) // pic_width_in_luma_samples
        bits.writeUe(16) // pic_height_in_luma_samples
        bits.writeBit(0) // conformance_window_flag
        bits.writeUe(2)  // bit_depth_luma_minus8 = 2 (10-bit)
        bits.writeUe(2)  // bit_depth_chroma_minus8 = 2 (10-bit)
        bits.writeUe(0)  // log2_max_pic_order_cnt_lsb_minus4
        bits.writeBit(0) // sps_sub_layer_ordering_info_present_flag
        bits.writeUe(1)  // sps_max_dec_pic_buffering_minus1[0]
        bits.writeUe(0)  // sps_max_num_reorder_pics[0]
        bits.writeUe(0)  // sps_max_latency_increase_plus1[0]
        bits.writeUe(0)  // log2_min_luma_coding_block_size_minus3
        bits.writeUe(0)  // log2_diff_max_min_luma_coding_block_size
        bits.writeUe(0)  // log2_min_luma_transform_block_size_minus2
        bits.writeUe(0)  // log2_diff_max_min_luma_transform_block_size
        bits.writeUe(0)  // max_transform_hierarchy_depth_inter
        bits.writeUe(0)  // max_transform_hierarchy_depth_intra
        bits.writeBit(0) // scaling_list_enabled_flag
        bits.writeBit(0) // amp_enabled_flag
        bits.writeBit(0) // sample_adaptive_offset_enabled_flag
        bits.writeBit(0) // pcm_enabled_flag
        bits.writeUe(0)  // num_short_term_ref_pic_sets
        bits.writeBit(0) // long_term_ref_pics_present_flag
        bits.writeBit(0) // sps_temporal_mvp_enabled_flag
        bits.writeBit(0) // strong_intra_smoothing_enabled_flag
        bits.writeBit(0) // vui_parameters_present_flag
        bits.writeBit(1) // rbsp_stop_one_bit
        out.write(bits.toByteArray())
        return out.toByteArray()
    }

    private class BitBuilder {
        private val out = ByteArrayOutputStream()
        private var currentByte = 0
        private var bitsInByte = 0

        fun writeBit(bit: Int) {
            currentByte = (currentByte shl 1) or (bit and 1)
            bitsInByte++
            if (bitsInByte == 8) {
                out.write(currentByte)
                currentByte = 0
                bitsInByte = 0
            }
        }

        fun writeUe(value: Int) {
            val codeNum = value + 1
            val bitLen = 32 - Integer.numberOfLeadingZeros(codeNum)
            repeat(bitLen - 1) { writeBit(0) }
            for (i in (bitLen - 1) downTo 0) {
                writeBit((codeNum ushr i) and 1)
            }
        }

        fun toByteArray(): ByteArray {
            if (bitsInByte > 0) {
                out.write(currentByte shl (8 - bitsInByte))
            }
            return out.toByteArray()
        }
    }

    private fun buildBlockPayload(
        trackNumber: Int,
        timecode: Int,
        keyframe: Boolean,
        sample: ByteArray
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x80 or trackNumber)
        out.write((timecode ushr 8) and 0xFF)
        out.write(timecode and 0xFF)
        out.write(if (keyframe) 0x80 else 0x00)
        out.write(sample)
        return out.toByteArray()
    }

    private fun lengthDelimited(vararg nals: ByteArray): ByteArray {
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

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeId(out, id)
        writeVintSize(out, payload.size)
        out.write(payload)
        return out.toByteArray()
    }

    private fun ebmlString(id: Int, value: String): ByteArray =
        ebmlElement(id, value.toByteArray(Charsets.US_ASCII))

    private fun ebmlBinary(id: Int, value: ByteArray): ByteArray = ebmlElement(id, value)

    private fun ebmlFloat4(id: Int, value: Float): ByteArray {
        val bits = java.lang.Float.floatToIntBits(value)
        return ebmlElement(
            id,
            byteArrayOf(
                ((bits ushr 24) and 0xFF).toByte(),
                ((bits ushr 16) and 0xFF).toByte(),
                ((bits ushr 8) and 0xFF).toByte(),
                (bits and 0xFF).toByte()
            )
        )
    }

    private fun ebmlUInt(id: Int, value: Long): ByteArray {
        val bytes = mutableListOf<Byte>()
        var v = value
        do {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        } while (v > 0L)
        return ebmlElement(id, bytes.toByteArray())
    }

    private fun ebmlUIntFixed4(id: Int, value: Long): ByteArray = ebmlElement(
        id,
        byteArrayOf(
            ((value ushr 24) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte()
        )
    )

    private fun writeId(out: ByteArrayOutputStream, id: Int) {
        when {
            id > 0xFFFFFF -> {
                out.write((id ushr 24) and 0xFF)
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            id > 0xFFFF -> {
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            id > 0xFF -> {
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            else -> out.write(id and 0xFF)
        }
    }

    private fun writeVintSize(out: ByteArrayOutputStream, size: Int) {
        when {
            size < 0x7F -> out.write(0x80 or size)
            size < 0x3FFF -> {
                out.write(0x40 or (size ushr 8))
                out.write(size and 0xFF)
            }
            size < 0x1FFFFF -> {
                out.write(0x20 or (size ushr 16))
                out.write((size ushr 8) and 0xFF)
                out.write(size and 0xFF)
            }
            else -> {
                out.write(0x10 or (size ushr 24))
                out.write((size ushr 16) and 0xFF)
                out.write((size ushr 8) and 0xFF)
                out.write(size and 0xFF)
            }
        }
    }

    private class SeekableChunkedDataReader(
        private val data: ByteArray,
        startOffset: Int,
        private val maxChunkBytes: Int
    ) : DataReader {
        private var pos = startOffset

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, maxChunkBytes, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, toRead)
            pos += toRead
            return toRead
        }
    }

    private class InterruptingFakeExtractorInput(
        private val data: ByteArray,
        private val failOnceOnReadFullyLength: Int?
    ) : ExtractorInput {
        private var position = 0
        private var peekPosition = 0
        private var failedOnce = false

        fun seekTo(newPosition: Int) {
            position = newPosition
            peekPosition = newPosition
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, data.size - position)
            System.arraycopy(data, position, buffer, offset, toRead)
            position += toRead
            peekPosition = position
            return toRead
        }

        override fun readFully(
            target: ByteArray,
            offset: Int,
            length: Int,
            allowEndOfInput: Boolean
        ): Boolean {
            if (length == 0) return true
            if (failOnceOnReadFullyLength != null && !failedOnce && length == failOnceOnReadFullyLength) {
                failedOnce = true
                throw IOException("simulated transient read failure")
            }
            if (position >= data.size) {
                if (allowEndOfInput) return false
                throw EOFException()
            }
            if (position + length > data.size) {
                throw EOFException()
            }
            System.arraycopy(data, position, target, offset, length)
            position += length
            peekPosition = position
            return true
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            readFully(target, offset, length, false)
        }

        override fun skip(length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val skipped = minOf(length, data.size - position)
            position += skipped
            peekPosition = position
            return skipped
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
            if (position + length > data.size) {
                if (allowEndOfInput && position >= data.size) return false
                throw EOFException()
            }
            position += length
            peekPosition = position
            return true
        }

        override fun skipFully(length: Int) {
            skipFully(length, false)
        }

        override fun peek(target: ByteArray, offset: Int, length: Int): Int {
            if (peekPosition >= data.size) return C.RESULT_END_OF_INPUT
            val toPeek = minOf(length, data.size - peekPosition)
            System.arraycopy(data, peekPosition, target, offset, toPeek)
            peekPosition += toPeek
            return toPeek
        }

        override fun peekFully(
            target: ByteArray,
            offset: Int,
            length: Int,
            allowEndOfInput: Boolean
        ): Boolean {
            if (peekPosition + length > data.size) {
                if (allowEndOfInput && peekPosition >= data.size) return false
                throw EOFException()
            }
            System.arraycopy(data, peekPosition, target, offset, length)
            peekPosition += length
            return true
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int) {
            peekFully(target, offset, length, false)
        }

        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
            if (peekPosition + length > data.size) {
                if (allowEndOfInput && peekPosition >= data.size) return false
                throw EOFException()
            }
            peekPosition += length
            return true
        }

        override fun advancePeekPosition(length: Int) {
            advancePeekPosition(length, false)
        }

        override fun resetPeekPosition() {
            peekPosition = position
        }

        override fun getPeekPosition(): Long = peekPosition.toLong()

        override fun getPosition(): Long = position.toLong()

        override fun getLength(): Long = data.size.toLong()

        override fun <E : Throwable> setRetryPosition(position: Long, e: E) {
            this.position = position.toInt()
            peekPosition = this.position
            throw e
        }
    }

    private class RecordingVideoTrackOutput(
        private val isEnded: () -> Boolean
    ) : TrackOutput {
        private val current = ByteArrayOutputStream()
        private val currentRaw = ByteArrayOutputStream()
        val formatsBeforeEndTracks = mutableListOf<Format>()
        val formatsAfterEndTracks = mutableListOf<Format>()
        val emittedSamples = mutableListOf<ByteArray>()
        val emittedRawSamples = mutableListOf<ByteArray>()
        val sampleMimes = mutableListOf<String?>()
        val sampleFlags = mutableListOf<Int>()
        val sampleMetadataSizes = mutableListOf<Int>()
        private var currentMime: String? = null
        private var currentSampleMime: String? = null

        override fun format(format: Format) {
            currentMime = format.sampleMimeType
            if (isEnded()) {
                formatsAfterEndTracks += format
            } else {
                formatsBeforeEndTracks += format
            }
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int {
            val buf = ByteArray(length)
            val read = input.read(buf, 0, length)
            if (read > 0) {
                currentRaw.write(buf, 0, read)
                if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                    if (current.size() == 0) {
                        currentSampleMime = currentMime
                    }
                    current.write(buf, 0, read)
                }
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buf = ByteArray(length)
            data.readBytes(buf, 0, length)
            currentRaw.write(buf, 0, length)
            if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                if (current.size() == 0) {
                    currentSampleMime = currentMime
                }
                current.write(buf, 0, length)
            }
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            emittedSamples += current.toByteArray()
            emittedRawSamples += currentRaw.toByteArray()
            sampleMimes += currentSampleMime
            sampleFlags += flags
            sampleMetadataSizes += size
            current.reset()
            currentRaw.reset()
            currentSampleMime = null
        }
    }

    private class NullTrackOutput : TrackOutput {
        override fun format(format: Format) = Unit
        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int {
            val buf = ByteArray(length)
            return input.read(buf, 0, length)
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
        }
        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) = Unit
    }
}
