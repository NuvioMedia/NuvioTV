package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.TsExtractor
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

@UnstableApi
class DolbyVisionRpuMetadataTest {

    @Test
    fun fromPackedNativeResult_decodesProfileElTypeAndCmVersion() {
        val p7FelCmv40 = (7) or (2 shl 8) or (2 shl 12)
        assertEquals(
            DolbyVisionRpuMetadata(
                profile = 7,
                enhancementLayer = DolbyVisionEnhancementLayer.FEL,
                cmVersion = DolbyVisionCmVersion.CMV4_0
            ),
            DolbyVisionRpuMetadata.fromPackedNativeResult(p7FelCmv40)
        )

        val p7MelCmv29 = (7) or (1 shl 8) or (1 shl 12)
        assertEquals(
            DolbyVisionRpuMetadata(
                profile = 7,
                enhancementLayer = DolbyVisionEnhancementLayer.MEL,
                cmVersion = DolbyVisionCmVersion.CMV2_9
            ),
            DolbyVisionRpuMetadata.fromPackedNativeResult(p7MelCmv29)
        )

        val p8Cmv29 = (8) or (0 shl 8) or (1 shl 12)
        assertEquals(
            DolbyVisionRpuMetadata(
                profile = 8,
                enhancementLayer = null,
                cmVersion = DolbyVisionCmVersion.CMV2_9
            ),
            DolbyVisionRpuMetadata.fromPackedNativeResult(p8Cmv29)
        )

        assertNull(DolbyVisionRpuMetadata.fromPackedNativeResult(-1))
        assertNull(DolbyVisionRpuMetadata.fromPackedNativeResult(0))
    }

    @Test
    fun parseBlSignalCompatibilityId_readsHighNibbleOfByte4() {
        assertEquals(1, DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10, 0x10)))
        assertEquals(2, DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10, 0x20)))
        assertEquals(4, DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10, 0x40)))
        assertNull(DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(byteArrayOf(1, 0, 0x10, 0x10)))
        assertNull(DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(null))
    }

    @Test
    fun formatStreamInfoLabel_formatsProfileElConversionFallbackAndCmVersion() {
        val p7FelCmv40 = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )
        val p7MelCmv29 = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.MEL,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )
        val p8Cmv40 = DolbyVisionRpuMetadata(
            profile = 8,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )
        val p5Cmv29 = DolbyVisionRpuMetadata(
            profile = 5,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )

        assertEquals(
            "Profile 7 FEL · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.07.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        assertEquals(
            "Profile 7 MEL → 8.1 · CMv2.9",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7MelCmv29,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 2
            )
        )

        // Mode 0 (copy) leaves the profile unmodified and must not append a conversion suffix.
        assertEquals(
            "Profile 7 FEL · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.07.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 0
            )
        )

        // Mode 3 in libdovi 3.3.2 targets static Profile 8.4.
        assertEquals(
            "Profile 7 FEL → 8.4 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 3
            )
        )

        assertEquals(
            "Profile 7 FEL (CMv4.0) → HDR10 base",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p7FelCmv40,
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = true
            )
        )

        // When CM version is absent on base-layer fallback, omit empty parentheses.
        assertEquals(
            "Profile 7 FEL → HDR10 base",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = DolbyVisionRpuMetadata(
                    profile = 7,
                    enhancementLayer = DolbyVisionEnhancementLayer.FEL,
                    cmVersion = null
                ),
                sourceProfile = 7,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = true
            )
        )

        assertEquals(
            "Profile 8.1 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 1,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                // P7-only codec fallback must not mark Profile 8.1 DV playback as HDR10 fallback.
                playingBaseLayerFallback = true,
                activeVideoDecoderName = "c2.mtk.dolby.vision.decoder"
            )
        )

        // When Profile 8 falls back to a non-DV HEVC decoder, surface the HDR10 base-layer fallback suffix.
        assertEquals(
            "Profile 8.1 (CMv4.0) → HDR10 base",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 1,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false,
                activeVideoDecoderName = "c2.android.hevc.decoder"
            )
        )

        // Profile 8.4 falling back to HEVC without colorTransfer infers HLG from blSignalCompatibilityId=4.
        assertEquals(
            "Profile 8.4 (CMv4.0) → HLG base",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 4,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = null,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        // Converted Blu-ray tracks carrying blSignalCompatibilityId=6 fall back to ST2084 -> 8.1.
        assertEquals(
            "Profile 8.1 · CMv4.0",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p8Cmv40,
                sourceProfile = null,
                blSignalCompatibilityId = 6,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        assertEquals(
            "Profile 5 → 8.1 · CMv2.9",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = p5Cmv29,
                sourceProfile = 5,
                blSignalCompatibilityId = 0,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dvhe.08.06",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = true,
                playingBaseLayerFallback = false,
                conversionMode = 2
            )
        )

        assertEquals(
            "Profile 10",
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = null,
                sourceProfile = null,
                blSignalCompatibilityId = null,
                activeVideoMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                activeVideoCodecs = "dav1.10.09",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )

        assertNull(
            DolbyVisionMetadataFormatter.formatStreamInfoLabel(
                rpuMetadata = null,
                sourceProfile = null,
                blSignalCompatibilityId = null,
                activeVideoMimeType = MimeTypes.VIDEO_H265,
                activeVideoCodecs = "hvc1.2.4.L153.B0",
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                convertedToDv81 = false,
                playingBaseLayerFallback = false
            )
        )
    }

    @Test
    fun formatDiagnosticsSourceProfile_formatsProfileElAndCmVersion() {
        assertEquals(
            "7 (FEL) · CMv4.0",
            DolbyVisionMetadataFormatter.formatDiagnosticsSourceProfile("7", "FEL", "CMv4.0")
        )
        assertEquals(
            "7 (MEL) · CMv2.9",
            DolbyVisionMetadataFormatter.formatDiagnosticsSourceProfile("7", "MEL", "CMv2.9")
        )
        assertEquals(
            "8 · CMv2.9",
            DolbyVisionMetadataFormatter.formatDiagnosticsSourceProfile("8", null, "CMv2.9")
        )
        assertEquals(
            "7",
            DolbyVisionMetadataFormatter.formatDiagnosticsSourceProfile("7", null, null)
        )
        assertNull(
            DolbyVisionMetadataFormatter.formatDiagnosticsSourceProfile(null, null, null)
        )
    }

    @Test
    fun matroskaTransformer_inspectsBlockAdditionalFelOnceBeforeStripping() {
        val detected = mutableListOf<DolbyVisionRpuMetadata>()
        var inspectCalls = 0
        val expected = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            stripRpuOnly = true,
            canInspectRpu = { true },
            inspectRpu = { _, _, _ ->
                inspectCalls++
                expected
            },
            onRpuMetadataDetected = { detected += it },
            onBlSignalCompatibilityDetected = {}
        )

        val rawRpu = byteArrayOf(0x7C.toByte(), 0x01, 0x19, 0x08)
        assertTrue(transformer.needsDolbyVisionRpuInspection())
        val firstOut = transformer.onDolbyVisionBlockAdditionalData(rawRpu, 0x64766343, null)
        assertEquals(0, firstOut!!.size)
        assertFalse(transformer.needsDolbyVisionRpuInspection())

        // Second frame must not re-inspect once FEL has been captured.
        transformer.onDolbyVisionBlockAdditionalData(rawRpu, 0x64766343, null)
        assertEquals(1, inspectCalls)
        assertEquals(listOf(expected), detected)
    }

    @Test
    fun matroskaTransformer_blockAdditionalCapsFailedInspectionRetriesAtFive() {
        var inspectCalls = 0
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ ->
                inspectCalls++
                null
            },
            onRpuMetadataDetected = {},
            onBlSignalCompatibilityDetected = {}
        )

        val malformed = byteArrayOf(0x7C.toByte(), 0x01, 0x00)
        repeat(10) {
            transformer.onDolbyVisionBlockAdditionalData(malformed, 0x64766343, null)
        }

        assertEquals(5, inspectCalls)
        assertFalse(transformer.needsDolbyVisionRpuInspection())
    }

    @Test
    fun matroskaTransformer_onDolbyVisionRpuNal_upgradesMelToFelAndConfirmsPureMelInThreeFrames() {
        val detected = mutableListOf<DolbyVisionRpuMetadata>()
        val blIds = mutableListOf<Int>()
        var inspectCalls = 0
        val mel = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.MEL,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )
        val fel = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )

        val upgradeTransformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ ->
                inspectCalls++
                if (inspectCalls == 1) mel else fel
            },
            onRpuMetadataDetected = { detected += it },
            onBlSignalCompatibilityDetected = { blIds += it }
        )

        val configBytes = byteArrayOf(1, 0, 0x0E, 0x1E, 0x60)
        val rpuNal = byteArrayOf(0x7C.toByte(), 0x01, 0x19, 0x08)

        // Frame 1 looks like MEL -> recorded immediately, still open for FEL confirmation.
        assertFalse(upgradeTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))
        assertTrue(upgradeTransformer.needsDolbyVisionRpuInspection())
        // Frame 2 reports FEL -> upgraded and finalized immediately.
        assertTrue(upgradeTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))
        assertFalse(upgradeTransformer.needsDolbyVisionRpuInspection())
        // Frame 3 is ignored.
        assertTrue(upgradeTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))

        assertEquals(2, inspectCalls)
        assertEquals(listOf(mel, fel), detected)
        assertEquals(listOf(6), blIds)

        // Pure MEL stream confirms and stops after 3 frames.
        var pureMelCalls = 0
        val pureMelDetected = mutableListOf<DolbyVisionRpuMetadata>()
        val pureMelTransformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { true },
            inspectRpu = { _, _, _ ->
                pureMelCalls++
                mel
            },
            onRpuMetadataDetected = { pureMelDetected += it },
            onBlSignalCompatibilityDetected = {}
        )
        assertFalse(pureMelTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))
        assertFalse(pureMelTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))
        assertTrue(pureMelTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))
        assertFalse(pureMelTransformer.needsDolbyVisionRpuInspection())
        assertTrue(pureMelTransformer.onDolbyVisionRpuNal(rpuNal, configBytes))
        assertEquals(3, pureMelCalls)
        assertEquals(listOf(mel), pureMelDetected)
    }

    @Test
    fun matroskaTransformer_needsRpuInspection_isFalseWhenBridgeUnavailable() {
        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            canInspectRpu = { false }
        )

        assertFalse(transformer.needsDolbyVisionRpuInspection())
    }

    @Test
    fun matroskaTransformer_transformHevcSample_inspectsInBandRpuOnce() {
        val detected = mutableListOf<DolbyVisionRpuMetadata>()
        var inspectCalls = 0
        val expected = DolbyVisionRpuMetadata(
            profile = 8,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )

        val transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = false),
            stripRpuOnly = true,
            canInspectRpu = { true },
            inspectRpu = { _, _, _ ->
                inspectCalls++
                expected
            },
            onRpuMetadataDetected = { detected += it },
            onBlSignalCompatibilityDetected = {}
        )

        val idrNal = byteArrayOf(0x26, 0x01, 0x11, 0x22)
        val rpuNal = byteArrayOf(0x7C.toByte(), 0x01, 0x19, 0x08)
        val sample = buildLengthDelimitedSample(idrNal, rpuNal)

        transformer.transformHevcSample(sample, sample.size, 4, null, null)
        transformer.transformHevcSample(sample, sample.size, 4, null, null)

        assertEquals(1, inspectCalls)
        assertEquals(listOf(expected), detected)
    }

    @Test
    fun extractorsFactory_mp4InspectionUsesAnnexBAndObservesWithoutMutatingCencOrSeek() {
        val mockExtractor = mockk<Mp4Extractor>(relaxed = true)
        val delegateFactory = ExtractorsFactory { arrayOf(mockExtractor) }
        val detected = mutableListOf<DolbyVisionRpuMetadata>()
        val observedFormats = mutableListOf<Int>()
        val observedSamples = mutableListOf<ByteArray>()
        val expected = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )

        val factory = DolbyVisionExtractorsFactory(
            delegate = delegateFactory,
            config = DolbyVisionConversionConfig(active = false),
            inspectDolbyVisionRpu = true,
            inspectSampleRpu = { buf, len, nalFormat, _ ->
                observedFormats += nalFormat
                observedSamples += buf.copyOf(len)
                expected
            },
            onRpuMetadataDetected = { detected += it }
        )

        val wrappedExtractor = factory.createExtractors()[0]
        val mockExtractorOutput = mockk<ExtractorOutput>(relaxed = true)
        val emittedMainChunks = mutableListOf<ByteArray>()
        val emittedEncryptionChunks = mutableListOf<ByteArray>()
        val mockTrackOutput = mockk<TrackOutput>(relaxed = true)
        every { mockTrackOutput.sampleData(any<ParsableByteArray>(), any(), any()) } answers {
            val arr = firstArg<ParsableByteArray>()
            val len = secondArg<Int>()
            val part = thirdArg<Int>()
            val copy = ByteArray(len)
            arr.readBytes(copy, 0, len)
            if (part == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                emittedMainChunks += copy
            } else if (part == TrackOutput.SAMPLE_DATA_PART_ENCRYPTION) {
                emittedEncryptionChunks += copy
            }
        }
        every { mockExtractorOutput.track(any(), C.TRACK_TYPE_VIDEO) } returns mockTrackOutput

        val extractorOutputSlot = slot<ExtractorOutput>()
        every { mockExtractor.init(capture(extractorOutputSlot)) } returns Unit

        wrappedExtractor.init(mockExtractorOutput)
        val trackOutput = extractorOutputSlot.captured.track(1, C.TRACK_TYPE_VIDEO)
        trackOutput.format(
            Format.Builder()
                .setId("1")
                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs("dvhe.07.06")
                .build()
        )

        // Feed partial bytes before a seek — seek() must discard them so they do not prefix frame 1.
        val stalePreSeek = byteArrayOf(0x55, 0x66)
        trackOutput.sampleData(ParsableByteArray(stalePreSeek), stalePreSeek.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        wrappedExtractor.seek(0L, 0L)

        // Simulate Media3 Mp4Extractor emitting CENC encryption bytes + Annex-B start-code + NALs.
        val encryptionData = byteArrayOf(0x08, 0x01, 0x02, 0x03)
        trackOutput.sampleData(ParsableByteArray(encryptionData), encryptionData.size, TrackOutput.SAMPLE_DATA_PART_ENCRYPTION)
        val startCode = byteArrayOf(0x00, 0x00, 0x00, 0x01)
        val rpuNal = byteArrayOf(0x7C.toByte(), 0x01, 0x19, 0x08)
        val reader = ByteArrayDataReader(rpuNal)
        trackOutput.sampleData(ParsableByteArray(startCode), startCode.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        assertEquals(rpuNal.size, trackOutput.sampleData(reader, rpuNal.size, false, TrackOutput.SAMPLE_DATA_PART_MAIN))

        val totalCencSampleSize = encryptionData.size + startCode.size + rpuNal.size
        trackOutput.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, totalCencSampleSize, 0, null)

        // Frame 2 arrives after FEL finalized and must pass through directly without inspecting again.
        val frame2 = ParsableByteArray(byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x26, 0x01))
        trackOutput.sampleData(frame2, frame2.limit(), TrackOutput.SAMPLE_DATA_PART_MAIN)
        trackOutput.sampleMetadata(2000L, 0, frame2.limit(), 0, null)

        // H1 check: MP4/fMP4 inspection MUST pass nalFormat = 0 (Annex-B).
        assertEquals(listOf(0), observedFormats)
        assertEquals(1, observedSamples.size)
        assertArrayEquals(startCode + rpuNal, observedSamples[0])
        assertEquals(listOf(expected), detected)
        // L1 check: CENC encryption bytes and exact sampleMetadata size pass through untouched.
        assertEquals(1, emittedEncryptionChunks.size)
        assertArrayEquals(encryptionData, emittedEncryptionChunks[0])
        verify(exactly = 1) {
            mockTrackOutput.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, totalCencSampleSize, 0, null)
        }
        verify(exactly = 1) {
            mockTrackOutput.sampleMetadata(2000L, 0, frame2.limit(), 0, null)
        }
    }

    @Test
    fun extractorsFactory_doesNotWrapTsExtractorForInspectionOnly() {
        val mockTs = mockk<TsExtractor>(relaxed = true)
        val delegateFactory = ExtractorsFactory { arrayOf(mockTs) }

        val factory = DolbyVisionExtractorsFactory(
            delegate = delegateFactory,
            config = DolbyVisionConversionConfig(active = false),
            inspectDolbyVisionRpu = true
        )

        val extractors = factory.createExtractors()
        assertEquals(1, extractors.size)
        assertSame(mockTs, extractors[0])
    }

    @Test
    fun extractorsFactory_capsRpuInspectionAfterFiveSamplesWithoutRpu() {
        val mockExtractor = mockk<Mp4Extractor>(relaxed = true)
        val delegateFactory = ExtractorsFactory { arrayOf(mockExtractor) }
        var inspectCalls = 0

        val factory = DolbyVisionExtractorsFactory(
            delegate = delegateFactory,
            config = DolbyVisionConversionConfig(active = false),
            inspectDolbyVisionRpu = true,
            inspectSampleRpu = { _, _, _, _ ->
                inspectCalls++
                null
            }
        )

        val wrappedExtractor = factory.createExtractors()[0]
        val mockExtractorOutput = mockk<ExtractorOutput>(relaxed = true)
        val mockTrackOutput = mockk<TrackOutput>(relaxed = true)
        every { mockExtractorOutput.track(any(), C.TRACK_TYPE_VIDEO) } returns mockTrackOutput

        val extractorOutputSlot = slot<ExtractorOutput>()
        every { mockExtractor.init(capture(extractorOutputSlot)) } returns Unit

        wrappedExtractor.init(mockExtractorOutput)
        val trackOutput = extractorOutputSlot.captured.track(1, C.TRACK_TYPE_VIDEO)
        trackOutput.format(
            Format.Builder()
                .setId("1")
                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs("dvhe.07.06")
                .build()
        )

        repeat(8) { index ->
            val payload = byteArrayOf(0, 0, 0, 1, 0x26, index.toByte())
            trackOutput.sampleData(ParsableByteArray(payload), payload.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
            trackOutput.sampleMetadata((index + 1) * 1000L, 0, payload.size, 0, null)
        }

        assertEquals(5, inspectCalls)

        // Repeated format() calls (e.g. fMP4 moof pssh updates) must not restart inspection.
        trackOutput.format(
            Format.Builder()
                .setId("1")
                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs("dvhe.07.06")
                .build()
        )
        val afterPssh = byteArrayOf(0, 0, 0, 1, 0x26, 0x7F)
        trackOutput.sampleData(ParsableByteArray(afterPssh), afterPssh.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        trackOutput.sampleMetadata(9000L, 0, afterPssh.size, 0, null)
        assertEquals(5, inspectCalls)
    }

    @Test
    fun matroskaTransformer_onDolbyVisionCodecString_recordsConversionModeForInBandMkv() {
        val gen0 = DolbyVisionConversionStats.reset()
        val mode0Transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, forcedMode = 0),
            statsGeneration = gen0
        )
        assertEquals("dvhe.08.06", mode0Transformer.onDolbyVisionCodecString("dvhe.07.06", null))
        assertEquals(0, DolbyVisionConversionStats.getLastSelectedConversionMode())

        val gen3 = DolbyVisionConversionStats.reset()
        val mode3Transformer = DolbyVisionMatroskaTransformer(
            config = DolbyVisionConversionConfig(active = true, forcedMode = 3),
            statsGeneration = gen3
        )
        assertEquals("dvhe.08.06", mode3Transformer.onDolbyVisionCodecString("dvhe.07.06", null))
        assertEquals(3, DolbyVisionConversionStats.getLastSelectedConversionMode())

        DolbyVisionConversionStats.reset()
    }

    @Test
    fun isNonDolbyVisionHevcDecoder_prefersAuthoritativeCapabilityOverNameHeuristic() {
        assertFalse(
            DolbyVisionMetadataFormatter.isNonDolbyVisionHevcDecoder(
                decoderName = "c2.vendor.hevc.unified.decoder",
                decoderSupportsDolbyVision = true
            )
        )
        assertTrue(
            DolbyVisionMetadataFormatter.isNonDolbyVisionHevcDecoder(
                decoderName = "c2.vendor.generic.video.decoder",
                decoderSupportsDolbyVision = false
            )
        )
    }

    @Test
    fun extractorsFactory_doesNotBufferNonDvTracksWhenInspectionEnabled() {
        val mockExtractor = mockk<Mp4Extractor>(relaxed = true)
        val delegateFactory = ExtractorsFactory { arrayOf(mockExtractor) }
        var inspectCalls = 0

        val factory = DolbyVisionExtractorsFactory(
            delegate = delegateFactory,
            config = DolbyVisionConversionConfig(active = false),
            inspectDolbyVisionRpu = true,
            inspectSampleRpu = { _, _, _, _ ->
                inspectCalls++
                null
            }
        )

        val wrappedExtractor = factory.createExtractors()[0]
        val mockExtractorOutput = mockk<ExtractorOutput>(relaxed = true)
        val mockTrackOutput = mockk<TrackOutput>(relaxed = true)
        every { mockExtractorOutput.track(any(), C.TRACK_TYPE_VIDEO) } returns mockTrackOutput

        val extractorOutputSlot = slot<ExtractorOutput>()
        every { mockExtractor.init(capture(extractorOutputSlot)) } returns Unit

        wrappedExtractor.init(mockExtractorOutput)
        val trackOutput = extractorOutputSlot.captured.track(1, C.TRACK_TYPE_VIDEO)
        trackOutput.format(
            Format.Builder()
                .setId("1")
                .setSampleMimeType(MimeTypes.VIDEO_H265)
                .setCodecs("hvc1.2.4.L153.B0")
                .build()
        )

        val sample = ParsableByteArray(byteArrayOf(1, 2, 3, 4))
        trackOutput.sampleData(sample, 4, TrackOutput.SAMPLE_DATA_PART_MAIN)
        trackOutput.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, 4, 0, null)

        assertEquals(0, inspectCalls)
        verify(exactly = 1) { mockTrackOutput.sampleData(sample, 4, TrackOutput.SAMPLE_DATA_PART_MAIN) }
        verify(exactly = 1) { mockTrackOutput.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, 4, 0, null) }
    }

    @Test
    fun conversionStats_ignoresWritesFromStalePlaybackGeneration() {
        val gen1 = DolbyVisionConversionStats.reset()
        val gen2 = DolbyVisionConversionStats.reset()

        val staleMetadata = DolbyVisionRpuMetadata(
            profile = 7,
            enhancementLayer = DolbyVisionEnhancementLayer.FEL,
            cmVersion = DolbyVisionCmVersion.CMV4_0
        )
        DolbyVisionConversionStats.recordRpuMetadata(staleMetadata, expectedGeneration = gen1)
        DolbyVisionConversionStats.recordSourceProfile(7, expectedGeneration = gen1)
        DolbyVisionConversionStats.recordBlSignalCompatibilityId(6, expectedGeneration = gen1)
        DolbyVisionConversionStats.recordConversionMode(2, expectedGeneration = gen1)
        DolbyVisionConversionStats.recordCodecStringRewrite(expectedGeneration = gen1)

        assertNull(DolbyVisionConversionStats.getLastRpuMetadata())
        assertNull(DolbyVisionConversionStats.getLastSourceProfile())
        assertNull(DolbyVisionConversionStats.getLastBlSignalCompatibilityId())
        assertNull(DolbyVisionConversionStats.getLastSelectedConversionMode())
        assertEquals(0L, DolbyVisionConversionStats.getCodecStringRewriteCount())

        val currentMetadata = DolbyVisionRpuMetadata(
            profile = 8,
            enhancementLayer = null,
            cmVersion = DolbyVisionCmVersion.CMV2_9
        )
        DolbyVisionConversionStats.recordRpuMetadata(currentMetadata, expectedGeneration = gen2)
        DolbyVisionConversionStats.recordSourceProfile(8, expectedGeneration = gen2)
        DolbyVisionConversionStats.recordBlSignalCompatibilityId(1, expectedGeneration = gen2)
        assertEquals(currentMetadata, DolbyVisionConversionStats.getLastRpuMetadata())
        assertEquals(8, DolbyVisionConversionStats.getLastSourceProfile())
        assertEquals(1, DolbyVisionConversionStats.getLastBlSignalCompatibilityId())

        DolbyVisionConversionStats.reset()
    }

    @Test
    fun lastPlaybackDiagnostics_roundTripsDvElAndCmVersion() {
        val original = LastPlaybackDiagnostics(
            timestampMs = 123456L,
            host = "example.com",
            dvSourceProfile = "7",
            dvEnhancementLayer = "FEL",
            dvCmVersion = "CMv4.0",
            result = "Played"
        )

        val parsed = LastPlaybackDiagnostics.fromJson(original.toJson())
        assertEquals("7", parsed.dvSourceProfile)
        assertEquals("FEL", parsed.dvEnhancementLayer)
        assertEquals("CMv4.0", parsed.dvCmVersion)

        // Older persisted JSON without the new fields must still parse cleanly.
        val legacyJson = """{"timestampMs":123456,"host":"example.com","dvSourceProfile":"7","result":"Played"}"""
        val legacyParsed = LastPlaybackDiagnostics.fromJson(legacyJson)
        assertEquals("7", legacyParsed.dvSourceProfile)
        assertNull(legacyParsed.dvEnhancementLayer)
        assertNull(legacyParsed.dvCmVersion)
    }

    private fun buildLengthDelimitedSample(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            val len = nal.size
            out.write((len ushr 24) and 0xFF)
            out.write((len ushr 16) and 0xFF)
            out.write((len ushr 8) and 0xFF)
            out.write(len and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    private class ByteArrayDataReader(private val data: ByteArray) : DataReader {
        private var pos = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, toRead)
            pos += toRead
            return toRead
        }
    }
}
