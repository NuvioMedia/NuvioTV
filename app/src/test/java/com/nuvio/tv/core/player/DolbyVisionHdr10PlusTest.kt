package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.TsExtractor
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

@UnstableApi
class DolbyVisionHdr10PlusTest {
    @Test
    fun mp4ExtractorsSendAnnexBSamplesToHdr10PlusFilterWithoutStrippingDv81() {
        val startCode = byteArrayOf(0, 0, 0, 1)
        val sei = byteArrayOf(0x4E, 1, 4, 7, 0xB5.toByte(), 0, 0x3C, 0, 1, 4, 1, 0x80.toByte())
        val sample = startCode + sei + startCode + byteArrayOf(0x26, 1, 0x42) +
            startCode + byteArrayOf(0x7C, 1, 0x19, 8)
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.08.06")
            .build()

        val buffers = mutableListOf<ByteArray>()
        for (extractor in listOf(mockk<Mp4Extractor>(), mockk<FragmentedMp4Extractor>())) {
            val sink = mockk<TrackOutput>(relaxed = true)
            val track = videoTrack(extractor, sink)
            track.format(format)

            mockkObject(DoviBridge) {
                val framing = mutableListOf<Int>()
                every {
                    DoviBridge.processVideoSampleNonAllocating(
                        match { it.copyOf(sample.size).contentEquals(sample) }, sample.size,
                        outBuffer = capture(buffers), nalFormat = capture(framing),
                        nalLengthFieldLength = any(), convertDovi = false,
                        doviMode = any(), doviProfile = 8, stripDoviRpu = false,
                        stripHdr10Plus = true, zeroDoviLevel5 = false
                    )
                } returns 0
                track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
                track.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, sample.size, 0, null)

                assertEquals("Expected Annex-B for ${extractor.javaClass.simpleName}", listOf(0), framing)
            }
            verify(exactly = 1) { sink.format(format) }
        }
        assertNotSame(buffers[0], buffers[1])
    }

    @Test
    fun encryptedMp4KeepsOriginalBytesAndSizeIncludingEncryptionData() {
        val sink = mockk<TrackOutput>(relaxed = true)
        val track = videoTrack(mockk<FragmentedMp4Extractor>(), sink)
        track.format(
            Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs("dvhe.08.06")
                .build()
        )
        val crypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CTR, ByteArray(16), 0, 0)
        val iv = byteArrayOf(8, 1, 2, 3, 4, 5, 6, 7, 8)
        val sample = byteArrayOf(0, 0, 0, 1, 0x26, 1, 0x42)
        val main = slot<ParsableByteArray>()
        every { sink.sampleData(capture(main), sample.size) } returns Unit

        mockkObject(DoviBridge) {
            track.sampleData(ParsableByteArray(iv), iv.size, TrackOutput.SAMPLE_DATA_PART_ENCRYPTION)
            track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
            track.sampleMetadata(2000L, C.BUFFER_FLAG_ENCRYPTED, iv.size + sample.size, 0, crypto)
            verify { DoviBridge wasNot Called }
        }
        assertArrayEquals(sample, main.captured.data.copyOf(main.captured.limit()))
        verify(exactly = 1) {
            sink.sampleData(any<ParsableByteArray>(), iv.size, TrackOutput.SAMPLE_DATA_PART_ENCRYPTION)
            sink.sampleMetadata(2000L, C.BUFFER_FLAG_ENCRYPTED, iv.size + sample.size, 0, crypto)
        }
    }

    @Test
    fun mp4Profile5UsesExistingBaseLayerAndStripPolicy() {
        val sample = byteArrayOf(0, 0, 0, 1, 0x7C, 1, 0x19, 8)
        for (stripDv in listOf(false, true)) {
            val sink = mockk<TrackOutput>(relaxed = true)
            val track = videoTrack(
                mockk<Mp4Extractor>(), sink,
                stripDv = stripDv, stripHdr10Plus = false
            )
            val format = Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs("dvhe.05.06")
                .build()
            val output = slot<Format>()
            every { sink.format(capture(output)) } returns Unit
            track.format(format)
            mockkObject(DoviBridge) {
                val stripped = mutableListOf<Boolean>()
                every {
                    DoviBridge.processVideoSampleNonAllocating(
                        any(), sample.size, any(), 0, 4, false, any(), 5,
                        stripDoviRpu = capture(stripped), stripHdr10Plus = false, zeroDoviLevel5 = false
                    )
                } returns 0
                track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
                track.sampleMetadata(1000L, 0, sample.size, 0, null)
                if (stripDv) {
                    assertEquals(MimeTypes.VIDEO_H265, output.captured.sampleMimeType)
                    assertEquals("hvc1.2.4.L153.B0", output.captured.codecs)
                    assertEquals(listOf(true), stripped)
                } else {
                    assertEquals(format, output.captured)
                    verify { DoviBridge wasNot Called }
                }
            }
        }
    }

    @Test
    fun hdr10PlusFilterUsesCurrentTrackFormatForDvStripping() {
        for (stripDv in listOf(false, true)) {
            val sink = mockk<TrackOutput>(relaxed = true)
            val track = videoTrack(
                mockk<FragmentedMp4Extractor>(), sink,
                stripDv = stripDv
            )
            val sample = byteArrayOf(0, 0, 0, 1, 0x26, 1, 0x42, 0, 0, 0, 1, 0x26, 9, 0x42)
            mockkObject(DoviBridge) {
                val stripped = mutableListOf<Boolean>()
                every {
                    DoviBridge.processVideoSampleNonAllocating(
                        any(), sample.size, any(), 0, 4, false, any(), any(),
                        stripDoviRpu = capture(stripped), stripHdr10Plus = true, zeroDoviLevel5 = false
                    )
                } returns 0
                for (codec in listOf("dvhe.07.06", "hvc1.2.4.L150.90", "dvh1.05.06", " hvc1.2.4.L150.90 ")) {
                    val mime = if (codec.startsWith("dv")) MimeTypes.VIDEO_DOLBY_VISION else MimeTypes.VIDEO_H265
                    track.format(Format.Builder().setSampleMimeType(mime).setCodecs(codec).build())
                    track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
                    track.sampleMetadata(1000L, 0, sample.size, 0, null)
                }
                assertEquals(listOf(stripDv, false, stripDv, false), stripped)
            }
        }
    }

    @Test
    fun retryUsesLargerBufferAndForwardsOnlyRewrittenBytes() {
        val sink = mockk<TrackOutput>(relaxed = true)
        val track = videoTrack(mockk<Mp4Extractor>(), sink)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build())
        val sample = byteArrayOf(0, 0, 0, 1, 0x26, 1, 0x42)
        val expected = ByteArray(33004) { it.toByte() }
        val main = slot<ParsableByteArray>()
        every { sink.sampleData(capture(main), expected.size) } returns Unit
        mockkObject(DoviBridge) {
            var calls = 0
            every {
                DoviBridge.processVideoSampleNonAllocating(
                    any(), sample.size, any(), 0, 4, false, any(), -1, false, true, false
                )
            } answers {
                calls++
                assertArrayEquals(sample, firstArg<ByteArray>().copyOf(sample.size))
                if (calls == 1) {
                    -expected.size
                } else {
                    expected.copyInto(arg<ByteArray>(2))
                    expected.size
                }
            }
            track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
            track.sampleMetadata(1000L, 0, sample.size, 0, null)
            assertEquals(2, calls)
        }
        assertArrayEquals(expected, main.captured.data.copyOf(main.captured.limit()))
        verify(exactly = 1) { sink.sampleMetadata(1000L, 0, expected.size, 0, null) }
    }

    @Test
    fun dataReaderForwardsBufferedHeaderBeforeReadingAndStopsBuffering() {
        val sink = mockk<TrackOutput>(relaxed = true)
        val track = videoTrack(mockk<TsExtractor>(), sink)
        val header = byteArrayOf(0, 0, 1, 0x40, 1)
        val reader = DataReader { _, _, _ -> C.RESULT_END_OF_INPUT }
        val tail = ParsableByteArray(byteArrayOf(3, 4))
        val part = TrackOutput.SAMPLE_DATA_PART_MAIN
        every { sink.sampleData(reader, 1, true, part) } returns C.RESULT_END_OF_INPUT

        track.sampleData(ParsableByteArray(header), header.size, part)
        assertEquals(C.RESULT_END_OF_INPUT, track.sampleData(reader, 1, true, part))
        track.sampleData(tail, 2, part)
        verifyOrder {
            sink.sampleData(any<ParsableByteArray>(), header.size)
            sink.sampleData(reader, 1, true, part)
            sink.sampleData(tail, 2, part)
        }
    }

    @Test
    fun tsOffsetExcludesOnlyBytesStillBufferedAfterEarlyFlush() {
        val sink = mockk<TrackOutput>(relaxed = true)
        val track = videoTrack(mockk<TsExtractor>(), sink)
        val part = TrackOutput.SAMPLE_DATA_PART_MAIN
        val firstSize = 4 * 1024 * 1024
        val prefix = ParsableByteArray(byteArrayOf(0, 0))
        val suffix = byteArrayOf(1, 0x26, 1)

        track.sampleData(ParsableByteArray(ByteArray(firstSize)), firstSize, part)
        track.sampleData(prefix, 2, part) // Exceeds the pre-format limit and forwards both chunks.
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build())
        track.sampleData(ParsableByteArray(suffix), suffix.size, part)
        track.sampleMetadata(1000L, 0, firstSize, 2 + suffix.size, null)
        track.sampleMetadata(2000L, 0, 2 + suffix.size, 0, null)

        verifyOrder {
            sink.sampleData(any<ParsableByteArray>(), firstSize)
            sink.sampleData(prefix, 2, part)
            sink.sampleMetadata(1000L, 0, firstSize, 2, null)
            sink.sampleData(any<ParsableByteArray>(), suffix.size)
            sink.sampleMetadata(2000L, 0, 2 + suffix.size, 0, null)
        }
    }

    @Test
    fun passThroughFormatReleasesScratchReferenceToPreFormatData() {
        val sink = mockk<TrackOutput>(relaxed = true)
        val track = videoTrack(mockk<TsExtractor>(), sink)
        val header = byteArrayOf(0, 0, 1, 0x67, 1)
        val scratch = slot<ParsableByteArray>()
        every { sink.sampleData(capture(scratch), header.size) } answers {
            assertArrayEquals(header, firstArg<ParsableByteArray>().data.copyOf(header.size))
        }
        track.sampleData(ParsableByteArray(header), header.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        assertEquals(0, scratch.captured.data.size)
    }

    @Test
    fun tsKeepsEarlyHeadersAndSkipsRpuBetweenSamples() {
        val sink = mockk<TrackOutput>(relaxed = true)
        val track = videoTrack(mockk<TsExtractor>(), sink)
        val header = byteArrayOf(0, 0, 1, 0x40, 1, 0x12)
        val idr = byteArrayOf(0, 0, 1, 0x26, 1, 0x42)
        val rpu = byteArrayOf(0, 0, 1, 0x7C, 1, 0x19, 8)
        val next = byteArrayOf(0, 0, 1, 0x02, 1, 0x44)
        val samples = mutableListOf<ByteArray>()
        every { sink.sampleData(any<ParsableByteArray>(), any()) } answers {
            val data = firstArg<ParsableByteArray>()
            samples += ByteArray(secondArg<Int>()).also { data.readBytes(it, 0, it.size) }
        }

        track.sampleData(ParsableByteArray(header), header.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build())
        val rest = idr + rpu + next
        track.sampleData(ParsableByteArray(rest), rest.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        track.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, header.size + idr.size, rpu.size + next.size, null)
        track.sampleMetadata(2000L, 0, next.size, 0, null)

        assertEquals(2, samples.size)
        assertArrayEquals(header + idr, samples[0])
        assertArrayEquals(next, samples[1])
        verify(exactly = 1) {
            sink.sampleMetadata(1000L, C.BUFFER_FLAG_KEY_FRAME, header.size + idr.size, 0, null)
            sink.sampleMetadata(2000L, 0, next.size, 0, null)
        }
    }

    @Test
    fun stripProfile8ToHdr10StripsOnlyProfile8AndLeavesProfile7AndProfile5Intact() {
        val sample = byteArrayOf(0, 0, 0, 1, 0x7C, 1, 0x19, 8)
        val config = DolbyVisionConversionConfig(active = true, stripProfile8ToHdr10 = true)

        val sink = mockk<TrackOutput>(relaxed = true)
        val extractor = mockk<Mp4Extractor>()
        val output = slot<ExtractorOutput>()
        every { extractor.init(capture(output)) } returns Unit
        val delegate = mockk<ExtractorOutput>()
        every { delegate.track(1, C.TRACK_TYPE_VIDEO) } returns sink
        DolbyVisionExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(extractor) },
            config = config,
            stripHdr10PlusSei = false
        ).createExtractors().single().init(delegate)
        val track = output.captured.track(1, C.TRACK_TYPE_VIDEO)

        val emittedFormats = mutableListOf<Format>()
        every { sink.format(capture(emittedFormats)) } returns Unit

        mockkObject(DoviBridge) {
            val calls = mutableListOf<Triple<Int, Boolean, Boolean>>()
            every {
                DoviBridge.processVideoSampleNonAllocating(
                    any(), sample.size, any(), 0, 4, any(), any(), any(), any(), false, false
                )
            } answers {
                calls += Triple(arg<Int>(7), arg<Boolean>(5), arg<Boolean>(8))
                0
            }

            track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06").build())
            track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
            track.sampleMetadata(1000L, 0, sample.size, 0, null)

            track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").build())
            track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
            track.sampleMetadata(2000L, 0, sample.size, 0, null)

            track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.05.06").build())
            track.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
            track.sampleMetadata(3000L, 0, sample.size, 0, null)

            assertEquals(MimeTypes.VIDEO_H265, emittedFormats[0].sampleMimeType)
            assertEquals("hvc1.2.4.L153.B0", emittedFormats[0].codecs)
            assertEquals(MimeTypes.VIDEO_DOLBY_VISION, emittedFormats[1].sampleMimeType)
            assertEquals("dvhe.08.06", emittedFormats[1].codecs)
            assertEquals(MimeTypes.VIDEO_DOLBY_VISION, emittedFormats[2].sampleMimeType)
            assertEquals("dvhe.05.06", emittedFormats[2].codecs)
            assertEquals(
                listOf(
                    Triple(8, false, true),
                    Triple(7, true, false)
                ),
                calls
            )
        }

        val mkv = DolbyVisionMatroskaTransformer(config = config)
        assertEquals("hvc1.2.4.L153.B0", mkv.onDolbyVisionCodecString("dvhe.08.06", null))
        assertEquals("dvhe.08.06", mkv.onDolbyVisionCodecString("dvhe.07.06", null))
        assertEquals(null, mkv.onDolbyVisionCodecString("dvhe.05.06", null))
    }

    private fun videoTrack(
        extractor: Extractor,
        sink: TrackOutput,
        stripDv: Boolean = false,
        stripHdr10Plus: Boolean = true
    ): TrackOutput {
        val output = slot<ExtractorOutput>()
        every { extractor.init(capture(output)) } returns Unit
        val delegate = mockk<ExtractorOutput>()
        every { delegate.track(1, C.TRACK_TYPE_VIDEO) } returns sink
        val factory = DolbyVisionExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(extractor) },
            config = DolbyVisionConversionConfig(active = false),
            stripDvRpu = stripDv,
            stripHdr10PlusSei = stripHdr10Plus
        )
        factory.createExtractors().single().init(delegate)
        return output.captured.track(1, C.TRACK_TYPE_VIDEO)
    }
}
