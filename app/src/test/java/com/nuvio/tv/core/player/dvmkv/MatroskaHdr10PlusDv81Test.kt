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
import com.nuvio.tv.core.player.DolbyVisionConversionConfig
import com.nuvio.tv.core.player.DolbyVisionConversionStats
import com.nuvio.tv.core.player.DolbyVisionL1
import com.nuvio.tv.core.player.DolbyVisionL6
import com.nuvio.tv.core.player.DolbyVisionMatroskaTransformer
import com.nuvio.tv.core.player.DolbyVisionProfile81RpuEncoder
import com.nuvio.tv.core.player.Dv81TestBitstreams
import com.nuvio.tv.core.player.Dv81TestBitstreams.SpsParams
import com.nuvio.tv.core.player.Dv81TestBitstreams.St2094Window
import com.nuvio.tv.core.player.Dv81TestBitstreams.VECTOR_122_PERCENTAGES
import com.nuvio.tv.core.player.Dv81TestBitstreams.VECTOR_122_PERCENTILES
import com.nuvio.tv.core.player.Dv81TestBitstreams.atcMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.captionMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.lengthDelimited
import com.nuvio.tv.core.player.Dv81TestBitstreams.nal
import com.nuvio.tv.core.player.Dv81TestBitstreams.prefixSeiNal
import com.nuvio.tv.core.player.Dv81TestBitstreams.spsNal
import com.nuvio.tv.core.player.Dv81TestBitstreams.st2094Message
import com.nuvio.tv.core.player.Dv81TestBitstreams.st2094Payload
import com.nuvio.tv.core.player.Dv81TestBitstreams.suffixSeiNal
import com.nuvio.tv.core.player.Hdr10ContentLightLevel
import com.nuvio.tv.core.player.Hdr10PlusConversionException
import com.nuvio.tv.core.player.Hdr10PlusDv81PreCheckResult
import com.nuvio.tv.core.player.Hdr10PlusPromotedFormatMarker
import com.nuvio.tv.core.player.Hdr10PlusSeiParser
import com.nuvio.tv.core.player.Hdr10PlusToDolbyVisionMapper
import com.nuvio.tv.core.player.Hdr10PlusToDv81Config
import com.nuvio.tv.core.player.Hdr10StaticMetadataInput
import com.nuvio.tv.data.local.Hdr10PlusToDv81Mode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException

@UnstableApi
class MatroskaHdr10PlusDv81Test {

    private val startCode = byteArrayOf(0, 0, 0, 1)
    private val idr = nal(19, byteArrayOf(0x11, 0x22, 0x33, 0x44))
    private val cra = nal(21, byteArrayOf(0x21, 0x22, 0x23))
    private val trail = nal(1, byteArrayOf(0x31, 0x32, 0x33, 0x34, 0x35))
    private val pps = nal(34, byteArrayOf(0xC1.toByte(), 0x72, 0xB4.toByte(), 0x62))
    private val eos = Dv81TestBitstreams.nalHeader(36)
    private val eob = Dv81TestBitstreams.nalHeader(37)

    private val windowA = St2094Window(
        maxScl = intArrayOf(70_000, 65_000, 60_000),
        averageMaxRgb = 1_200,
        percentages = VECTOR_122_PERCENTAGES,
        percentiles = VECTOR_122_PERCENTILES,
    )
    private val windowB = St2094Window(
        maxScl = intArrayOf(8_000, 6_000, 4_000),
        averageMaxRgb = 900,
        percentages = intArrayOf(1, 50, 99),
        percentiles = intArrayOf(100, 2_000, 8_000),
    )
    private val windowC = St2094Window(maxScl = intArrayOf(3_000, 2_000, 1_000), averageMaxRgb = 400)
    private val seiA = prefixSeiNal(st2094Message(st2094Payload(windowA)))
    private val seiB = prefixSeiNal(st2094Message(st2094Payload(windowB)))

    private val staticL6 = DolbyVisionL6(1000, 50, 1000, 400)
    private val staticMetadata = Hdr10PlusToDolbyVisionMapper.resolveStatic(
        Hdr10StaticMetadataInput(
            ebmlMaxMasteringLuminance = 1000f,
            ebmlMinMasteringLuminance = 0.005f,
            ebmlMaxCll = 1000L,
            ebmlMaxFall = 400L,
        )
    )

    private var generation = 0L

    @Before
    fun setUp() {
        generation = DolbyVisionConversionStats.reset()
        DolbyVisionCompatibility.setMapDv7ToHevcEnabled(false)
        DolbyVisionCompatibility.setHdr10BaseLayerModeActive(false)
    }

    // ── Expected bitstream helpers ──

    private fun l1For(window: St2094Window): DolbyVisionL1 {
        val payload = st2094Payload(window)
        val meta = Hdr10PlusSeiParser.parseSt2094_40Payload(payload, 0, payload.size)!!
        return Hdr10PlusToDolbyVisionMapper.mapDynamic(meta, staticMetadata, staticMetadata.staticL1.maxPq)!!.l1
    }

    private fun rpu(l1: DolbyVisionL1): ByteArray =
        DolbyVisionProfile81RpuEncoder().encode(l1, staticL6, staticMetadata.sourceMinPq, staticMetadata.sourceMaxPq, true)

    private fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        nals.forEach {
            out.write(startCode)
            out.write(it)
        }
        return out.toByteArray()
    }

    private fun transformer(
        armed: Boolean = true,
        stripHdr10PlusSei: Boolean = false,
        preCheck: (Format) -> Hdr10PlusDv81PreCheckResult = {
            Hdr10PlusDv81PreCheckResult(true, decoderName = "c2.test.dolby-vision.decoder", decoderCodecMimeType = "video/dv_hevc")
        },
        mode: Hdr10PlusToDv81Mode = Hdr10PlusToDv81Mode.ON,
    ) = DolbyVisionMatroskaTransformer(
        config = DolbyVisionConversionConfig(active = false),
        stripHdr10PlusSei = stripHdr10PlusSei,
        canInspectRpu = { false },
        statsGeneration = generation,
        hdr10PlusToDv81Config = if (armed) {
            Hdr10PlusToDv81Config(mode, generation) { preCheck(it) }
        } else {
            null
        },
    )

    // ── Tests ──

    @Test
    fun `promotes an HDR10+ MKV to Dolby Vision 8_1 before endTracks with stripped SEI and appended RPU`() {
        val captionsAndB = prefixSeiNal(captionMessage(0x55), st2094Message(st2094Payload(windowB)))
        val mkv = buildMkv(
            samples = listOf(
                lengthDelimited(seiA, idr),
                lengthDelimited(trail),
                lengthDelimited(captionsAndB, trail),
            ),
            hvcCSei = prefixSeiNal(captionMessage(0x77), st2094Message(st2094Payload(windowC))),
        )
        val result = extract(mkv, transformer())

        assertTrue(result.endTracksCalled)
        val format = result.formatsBeforeEndTracks.last()
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, format.sampleMimeType)
        assertEquals("dvhe.08.06", format.codecs)
        // Declared by DefaultDuration, as on every other MKV video track.
        assertEquals(23.976f, format.frameRate, 0.001f)
        val marker = format.customData as Hdr10PlusPromotedFormatMarker
        assertEquals(generation, marker.statsGeneration)
        assertEquals(1, marker.trackNumber)
        assertEquals(23.976f, marker.verifiedFrameRate, 0.001f)
        assertEquals(C.COLOR_TRANSFER_ST2084, format.colorInfo!!.colorTransfer)
        assertTrue(result.formatsAfterEndTracks.isEmpty())
        assertTrue(result.formatsBeforeEndTracks.none { it.sampleMimeType == MimeTypes.VIDEO_H265 && it !== result.formatsBeforeEndTracks.first() })
        // ST 2094-40 is gone from csd-0; every other NAL and SEI message is kept.
        assertArrayEquals(
            annexB(hvcCSps(), pps, prefixSeiNal(captionMessage(0x77))),
            format.initializationData.single()
        )

        val l1A = l1For(windowA)
        val l1B = l1For(windowB)
        assertEquals(DolbyVisionL1(0, 3079, 865), l1A)
        assertEquals(3, result.samples.size)
        assertArrayEquals(annexB(idr, rpu(l1A)), result.samples[0])
        assertArrayEquals(annexB(trail, rpu(l1A)), result.samples[1])
        assertArrayEquals(annexB(prefixSeiNal(captionMessage(0x55)), trail, rpu(l1B)), result.samples[2])
        result.samples.forEachIndexed { index, sample ->
            assertEquals(sample.size, result.sampleSizes[index])
        }

        val stats = DolbyVisionConversionStats.getHdr10PlusToDv81()!!
        assertTrue(stats.promoted)
        assertEquals("c2.test.dolby-vision.decoder", stats.decoderName)
        assertEquals("video/dv_hevc", stats.decoderCodecMimeType)
        assertEquals("histogram", stats.lastL1Method)
    }

    @Test
    fun `every emitted RPU carries scene_refresh_flag 1`() {
        val mkv = buildMkv(samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail), lengthDelimited(seiB, trail)))
        val result = extract(mkv, transformer())
        result.samples.forEach { sample ->
            val rpuNal = sample.copyOfRange(lastStartCode(sample) + 4, sample.size)
            assertEquals(0x7C, rpuNal[0].toInt() and 0xFF)
            val payload = unescape(rpuNal)
            val reader = com.nuvio.tv.core.player.BoundedBitReader(payload, 0, payload.size)
            reader.skipBits(8 + 60 + 227)
            reader.readUe()
            reader.readUe()
            assertEquals(1, reader.readUe())
        }
    }

    @Test
    fun `off leaves the legacy path untouched with no extra peeks`() {
        val samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail))
        val mkv = buildMkv(samples = samples)
        val off = extract(mkv, transformer(armed = false), countPeeks = true)
        val noTransformer = extract(mkv, null, countPeeks = true)
        assertNull(DolbyVisionConversionStats.getHdr10PlusToDv81())
        val armed = extract(mkv, transformer(), countPeeks = true)

        assertEquals(noTransformer.peekedBytes, off.peekedBytes)
        assertTrue(armed.peekedBytes > off.peekedBytes)
        assertEquals(MimeTypes.VIDEO_H265, off.formatsBeforeEndTracks.last().sampleMimeType)
        assertNull(off.formatsBeforeEndTracks.last().customData)
        assertEquals(noTransformer.formatsBeforeEndTracks.last(), off.formatsBeforeEndTracks.last())
        assertArrayEquals(annexB(seiA, idr), off.samples[0])
        assertArrayEquals(annexB(trail), off.samples[1])

        // Legacy strip_hdr10plus_sei keeps working exactly as before when Off.
        val legacyStrip = extract(mkv, transformer(armed = false, stripHdr10PlusSei = true))
        assertEquals(MimeTypes.VIDEO_H265, legacyStrip.formatsBeforeEndTracks.last().sampleMimeType)
        assertArrayEquals(annexB(idr), legacyStrip.samples[0])
    }

    @Test
    fun `a malformed MatrixCoefficients element never fails the parse`() {
        val samples = listOf(lengthDelimited(seiA, idr))
        val oversized = buildMkv(samples = samples, matrixBytes = ByteArray(9) { 1 })
        assertEquals(MimeTypes.VIDEO_H265, extract(oversized, transformer(armed = false)).formatsBeforeEndTracks.last().sampleMimeType)
        val armed = extract(oversized, transformer())
        assertEquals(MimeTypes.VIDEO_H265, armed.formatsBeforeEndTracks.last().sampleMimeType)
        assertArrayEquals(annexB(seiA, idr), armed.samples[0])
    }

    @Test
    fun `ineligible tracks stay HEVC`() {
        val good = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail))
        val cases = mapOf(
            "MaxBlockAdditionID > 0" to buildMkv(samples = good, maxBlockAdditionId = 1),
            "no DefaultDuration" to buildMkv(samples = good, defaultDurationNs = null),
            "invalid dvcC" to buildMkv(samples = good, blockAddMappings = listOf(0x64766343L to byteArrayOf(1, 0, 0xFE.toByte(), 0, 0))),
            "dvvC then another mapping" to buildMkv(
                samples = good,
                blockAddMappings = listOf(0x64767643L to null, 0x12345678L to null)
            ),
            "BT.709 container primaries" to buildMkv(samples = good, primaries = 1),
            "HLG container transfer" to buildMkv(samples = good, transfer = 18),
            "ICtCp container matrix" to buildMkv(samples = good, matrix = 14),
            "full range container" to buildMkv(samples = good, range = 2),
            "BT.709 SPS" to buildMkv(samples = good, sps = SpsParams(colourPrimaries = 1, transferCharacteristics = 1, matrixCoeffs = 1)),
            "interlaced SPS" to buildMkv(samples = good, sps = SpsParams(fieldSeq = true)),
            "8-bit SPS" to buildMkv(samples = good, sps = SpsParams(bitDepthLuma = 8, bitDepthChroma = 8)),
            "no HDR10+ metadata" to buildMkv(samples = listOf(lengthDelimited(idr), lengthDelimited(trail), lengthDelimited(seiA, trail))),
            "laced first block" to buildMkv(samples = good, lacedIndices = setOf(0)),
            "HLG alternative transfer" to buildMkv(samples = listOf(lengthDelimited(prefixSeiNal(atcMessage(18)), seiA, idr))),
            "NAL 62 in first block" to buildMkv(samples = listOf(lengthDelimited(seiA, idr, nal(62, byteArrayOf(1, 2, 3))))),
            "enhancement layer NAL" to buildMkv(samples = listOf(lengthDelimited(seiA, idr, nal(1, byteArrayOf(1, 2), layerId = 1)))),
            "first AU without VCL" to buildMkv(samples = listOf(lengthDelimited(seiA), lengthDelimited(idr))),
            "no Dolby Vision level" to buildMkv(samples = good, defaultDurationNs = 2_000_000L, width = 7680, height = 4320, sps = SpsParams(width = 7680, height = 4320)),
        )
        cases.forEach { (name, mkv) ->
            generation = DolbyVisionConversionStats.reset()
            val result = extract(mkv, transformer())
            assertTrue(name, result.endTracksCalled)
            assertEquals(name, MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
            assertTrue(name, result.formatsBeforeEndTracks.none { it.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION })
            val stats = DolbyVisionConversionStats.getHdr10PlusToDv81()
            assertNotNull(name, stats)
            assertFalse(name, stats!!.promoted)
            assertNotNull(name, stats.rejectionReason)
        }
    }

    @Test
    fun `failed or throwing decoder pre-check keeps HEVC and still finishes tracks`() {
        val mkv = buildMkv(samples = listOf(lengthDelimited(seiA, idr)))
        val unsupported = extract(mkv, transformer(preCheck = { Hdr10PlusDv81PreCheckResult(false, "c2.x", reason = "achievableFrameRates") }))
        assertTrue(unsupported.endTracksCalled)
        assertEquals(MimeTypes.VIDEO_H265, unsupported.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(DolbyVisionConversionStats.getHdr10PlusToDv81()!!.rejectionReason!!.contains("achievableFrameRates"))

        val decoderQueryException = Class.forName("androidx.media3.exoplayer.mediacodec.MediaCodecUtil\$DecoderQueryException")
            .getDeclaredConstructor(Throwable::class.java)
            .apply { isAccessible = true }
            .newInstance(IllegalStateException("query")) as Exception
        val throwing = extract(mkv, transformer(preCheck = { throw decoderQueryException }))
        assertTrue(throwing.endTracksCalled)
        assertEquals(MimeTypes.VIDEO_H265, throwing.formatsBeforeEndTracks.last().sampleMimeType)
        assertArrayEquals(annexB(seiA, idr), throwing.samples.single())
    }

    @Test
    fun `interrupted early peek never skips finishing the tracks`() {
        val mkv = buildMkv(samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail)))
        val clusterOffset = indexOf(mkv, byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75))
        val result = extract(mkv, transformer(), interruptPeekBeyond = clusterOffset + 4)
        assertTrue(result.endTracksCalled)
        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals(2, result.samples.size)
        assertArrayEquals(annexB(seiA, idr), result.samples[0])
    }

    @Test
    fun `late contradictions fail with Hdr10PlusConversionException`() {
        val head = lengthDelimited(seiA, idr)
        val cases = mapOf(
            "laced block" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(trail)), lacedIndices = setOf(2)),
            "NAL 62" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(nal(62, byteArrayOf(1, 2, 3)), trail))),
            "NAL 63" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(nal(63, byteArrayOf(1, 2, 3)), trail))),
            "layer 1 SEI" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(prefixSeiNal(captionMessage(), layerId = 1), trail))),
            "SPS with other dimensions" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(spsNal(SpsParams(width = 1920, height = 1080)), trail))),
            "BT.709 in-band SPS" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(spsNal(SpsParams(colourPrimaries = 1)), trail))),
            "HLG alternative transfer" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(prefixSeiNal(atcMessage(18)), trail))),
            "truncated SEI envelope" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(nal(39, byteArrayOf(0x05, 0x40, 0x01)), trail))),
            "NAL length 1" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(trail) + byteArrayOf(0, 0, 0, 1, 0x02))),
            "NAL length overflow" to buildMkv(samples = listOf(head, lengthDelimited(trail), byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()) + trail)),
            "NAL after EOB" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(trail, eob, trail))),
            "VCL after EOS" to buildMkv(samples = listOf(head, lengthDelimited(trail), lengthDelimited(trail, eos, trail))),
        )
        cases.forEach { (name, mkv) ->
            generation = DolbyVisionConversionStats.reset()
            try {
                extract(mkv, transformer())
                fail("$name: expected Hdr10PlusConversionException")
            } catch (e: Hdr10PlusConversionException) {
                assertEquals(name, generation, e.statsGeneration)
                assertEquals(name, 1, e.trackNumber)
                assertTrue(name, e.contentIsMalformed)
                assertEquals(name, C.DATA_TYPE_MEDIA, e.dataType)
            }
        }
    }

    @Test
    fun `end of sequence and end of bitstream close the AU after the RPU`() {
        val mkv = buildMkv(samples = listOf(lengthDelimited(seiA, idr, eos), lengthDelimited(idr, eos, eob)))
        val result = extract(mkv, transformer())
        val rpuA = rpu(l1For(windowA))
        assertArrayEquals(annexB(idr, rpuA, eos), result.samples[0])
        assertArrayEquals(annexB(idr, rpuA, eos, eob), result.samples[1])
    }

    @Test
    fun `empty NAL length fields are skipped without writing a start code`() {
        val zero = byteArrayOf(0, 0, 0, 0)
        val mkv = buildMkv(samples = listOf(lengthDelimited(seiA, idr) + zero, zero + lengthDelimited(trail) + zero))
        val result = extract(mkv, transformer())
        val rpuA = rpu(l1For(windowA))
        assertArrayEquals(annexB(idr, rpuA), result.samples[0])
        assertArrayEquals(annexB(trail, rpuA), result.samples[1])
    }

    @Test
    fun `in-band identical SPS, suffix SEI and multiple different ST 2094-40 in one AU`() {
        val conflicting = prefixSeiNal(st2094Message(st2094Payload(windowB)), st2094Message(st2094Payload(windowC)))
        val mkv = buildMkv(
            samples = listOf(
                lengthDelimited(hvcCSps(), pps, seiA, idr),
                lengthDelimited(conflicting, trail),
                lengthDelimited(trail, suffixSeiNal(st2094Message(st2094Payload(windowB)))),
            )
        )
        val result = extract(mkv, transformer())
        val rpuA = rpu(l1For(windowA))
        assertArrayEquals(annexB(hvcCSps(), pps, idr, rpuA), result.samples[0])
        // Different payloads in one AU: all removed, L1 not updated, never fatal.
        assertArrayEquals(annexB(trail, rpuA), result.samples[1])
        // A suffix SEI still drives the RPU of its own AU.
        assertArrayEquals(annexB(trail, rpu(l1For(windowB))), result.samples[2])
    }

    @Test
    fun `dhdr10-opt streams inherit in DTS order and seek drops continuity and the hvcC seed`() {
        // hvcC carries HDR10+ C; the IDR has A; CRAs and trailing pictures carry nothing.
        val mkv = buildMkv(
            samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(cra), lengthDelimited(trail)),
            hvcCSei = prefixSeiNal(st2094Message(st2094Payload(windowC))),
            samplesPerCluster = 1,
        )
        val linear = extract(mkv, transformer())
        val rpuA = rpu(l1For(windowA))
        assertArrayEquals(annexB(idr, rpuA), linear.samples[0])
        assertArrayEquals(annexB(cra, rpuA), linear.samples[1])
        assertArrayEquals(annexB(trail, rpuA), linear.samples[2])

        // After a seek to the second cluster: neither the previous L1 nor the hvcC seed apply.
        val clusters = clusterOffsets(mkv)
        val seeked = extract(mkv, transformer(), seekAfterSamples = 1, seekTo = clusters[1])
        val staticRpu = rpu(staticMetadata.staticL1)
        assertArrayEquals(annexB(cra, staticRpu), seeked.samples[1])
        assertArrayEquals(annexB(trail, staticRpu), seeked.samples[2])

        // Before any seek, an AU without HDR10+ uses the hvcC seed.
        val seeded = extract(
            buildMkv(samples = listOf(lengthDelimited(idr), lengthDelimited(seiA, trail)), hvcCSei = prefixSeiNal(st2094Message(st2094Payload(windowC)))),
            transformer()
        )
        assertArrayEquals(annexB(idr, rpu(l1For(windowC))), seeded.samples[0])
        assertArrayEquals(annexB(trail, rpuA), seeded.samples[1])
    }

    @Test
    fun `resuming after an IOException at every offset reproduces the baseline output`() {
        val zero = byteArrayOf(0, 0, 0, 0)
        val mixed = prefixSeiNal(captionMessage(0x10), st2094Message(st2094Payload(windowB)), captionMessage(0x20))
        val mkv = buildMkv(
            samples = listOf(
                lengthDelimited(hvcCSps(), pps, seiA, idr),
                lengthDelimited(mixed, trail),
                lengthDelimited(trail, suffixSeiNal(st2094Message(st2094Payload(windowC)))),
                lengthDelimited(cra, eos, eob) + zero,
            ),
            samplesPerCluster = 2,
        )
        val baseline = extract(mkv, transformer())
        assertEquals(4, baseline.samples.size)
        val firstCluster = clusterOffsets(mkv).first()
        var failures = 0
        for (k in firstCluster until mkv.size) {
            generation = DolbyVisionConversionStats.reset()
            val resumed = extract(mkv, transformer(), failOnceAt = k)
            failures += resumed.ioFailures
            assertEquals("k=$k", baseline.samples.size, resumed.samples.size)
            for (i in baseline.samples.indices) {
                assertArrayEquals("k=$k sample $i", baseline.samples[i], resumed.samples[i])
            }
            assertEquals("k=$k", baseline.sampleSizes, resumed.sampleSizes)
            assertEquals("k=$k", baseline.sampleFlags, resumed.sampleFlags)
        }
        assertTrue(failures > 0)
    }

    @Test
    fun `resuming with a new DefaultExtractorInput at the committed position after an IOException`() {
        val mixed = prefixSeiNal(captionMessage(0x10), st2094Message(st2094Payload(windowB)), captionMessage(0x20))
        val mkv = buildMkv(
            samples = listOf(
                lengthDelimited(hvcCSps(), pps, seiA, idr),
                lengthDelimited(mixed, trail),
                lengthDelimited(trail, suffixSeiNal(st2094Message(st2094Payload(windowC)))),
                // An empty NAL length field closes the last block of the file.
                lengthDelimited(cra, eos, eob) + byteArrayOf(0, 0, 0, 0),
            ),
            samplesPerCluster = 2,
        )
        val baseline = extract(mkv, transformer())
        assertArrayEquals(annexB(cra, rpu(l1For(windowC)), eos, eob), baseline.samples[3])
        val firstCluster = clusterOffsets(mkv).first()
        var failures = 0
        for (k in firstCluster until mkv.size) {
            generation = DolbyVisionConversionStats.reset()
            val extractor = MatroskaExtractor(
                DefaultSubtitleParserFactory(),
                MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
                transformer()
            )
            var ended = false
            val output = RecordingTrackOutput { ended }
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = output
                override fun endTracks() {
                    ended = true
                }
                override fun seekMap(seekMap: SeekMap) = Unit
            })
            var failed = false
            fun openAt(position: Long): DefaultExtractorInput {
                val reader = object : DataReader {
                    var pos = position.toInt()
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (pos >= mkv.size) return C.RESULT_END_OF_INPUT
                        var toRead = minOf(length, mkv.size - pos)
                        if (!failed && ended && k >= pos && k < pos + toRead) {
                            if (k == pos) {
                                failed = true
                                throw IOException("simulated transient failure at $k")
                            }
                            toRead = k - pos
                        }
                        System.arraycopy(mkv, pos, buffer, offset, toRead)
                        pos += toRead
                        return toRead
                    }
                }
                return DefaultExtractorInput(reader, position, mkv.size.toLong())
            }
            var input = openAt(0L)
            val positionHolder = PositionHolder()
            var guard = 0
            while (guard++ < 100_000) {
                val res = try {
                    extractor.read(input, positionHolder)
                } catch (e: Hdr10PlusConversionException) {
                    throw e
                } catch (e: IOException) {
                    if (e is EOFException) throw e
                    // Media3 reopens the source at the committed position and keeps the extractor.
                    failures++
                    input = openAt(input.position)
                    continue
                }
                if (res == Extractor.RESULT_END_OF_INPUT) break
                if (res == Extractor.RESULT_SEEK) input = openAt(positionHolder.position)
            }
            assertEquals("k=$k", baseline.samples.size, output.samples.size)
            for (i in baseline.samples.indices) {
                assertArrayEquals("k=$k sample $i", baseline.samples[i], output.samples[i])
            }
            assertEquals("k=$k", baseline.sampleSizes, output.sampleSizes)
        }
        assertTrue(failures > 0)
    }

    @Test
    fun `re-reading the TrackEntry after seek(0) republishes the identical promoted format`() {
        val mkv = buildMkvWithSeekHeadAndCues(samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail)))
        val result = extract(mkv, transformer(), flags = 0, seekAfterSamples = 2, seekTo = 0)
        val promoted = result.allFormats.filter { it.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION }
        assertTrue(promoted.size >= 2)
        val afterCues = promoted[promoted.size - 2]
        val reRead = promoted.last()
        // ThumbnailMetadata added at Cues is kept on the later re-read.
        assertNotNull(afterCues.metadata)
        assertEquals(afterCues, reRead)
        val firstPromotionIndex = result.allFormats.indexOfFirst { it.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION }
        assertTrue(result.allFormats.drop(firstPromotionIndex).all { it.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION })
        assertEquals(4, result.samples.size)
        assertArrayEquals(result.samples[0], result.samples[2])
    }

    @Test
    fun `libass extractor swap keeps the configuration and the promotion`() {
        val underlying = MatroskaExtractor(DefaultSubtitleParserFactory(), 0, transformer())
        val swappedTransformer = underlying.dolbyVisionSampleTransformer
        assertNotNull(swappedTransformer!!.hdr10PlusToDv81Config)
        val assHandler = io.mockk.mockk<com.nuvio.tv.libass.media.AssHandler>(relaxed = true)
        val libassExtractor = com.nuvio.tv.ui.screens.player.NuvioAssMatroskaExtractor(
            subtitleParserFactory = DefaultSubtitleParserFactory(),
            assHandler = assHandler,
            flags = MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
            dolbyVisionSampleTransformer = swappedTransformer
        )
        val mkv = buildMkv(samples = listOf(lengthDelimited(seiA, idr)))
        val result = extractWith(libassExtractor, mkv)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertArrayEquals(annexB(idr, rpu(l1For(windowA))), result.samples.single())
    }

    @Test
    fun `static metadata combines container and SEI sources`() {
        val mkv = buildMkv(
            samples = listOf(lengthDelimited(prefixSeiNal(Dv81TestBitstreams.cllMessage(700, 0)), seiA, idr)),
            masteringMax = null,
            masteringMin = null,
            maxCll = 0,
            maxFall = 300,
            hvcCSei = prefixSeiNal(Dv81TestBitstreams.mdcvMessage(40_000_000L, 50L)),
        )
        val result = extract(mkv, transformer())
        val stats = DolbyVisionConversionStats.getHdr10PlusToDv81()!!
        assertTrue(stats.promoted)
        assertEquals("62/3696 (min SEI, max SEI)", stats.sourcePqSummary)
        val expectedStatic = Hdr10PlusToDolbyVisionMapper.resolveStatic(
            Hdr10StaticMetadataInput(
                ebmlMaxCll = 0L,
                ebmlMaxFall = 300L,
                seiMasteringDisplay = com.nuvio.tv.core.player.Hdr10MasteringDisplayLuminance(40_000_000L, 50L),
                seiContentLightLevel = Hdr10ContentLightLevel(700, 0),
            )
        )
        assertEquals(DolbyVisionL6(4000, 50, 700, 300), expectedStatic.l6)
        val l1 = Hdr10PlusToDolbyVisionMapper.mapDynamic(
            Hdr10PlusSeiParser.parseSt2094_40Payload(st2094Payload(windowA), 0, st2094Payload(windowA).size)!!,
            expectedStatic,
            expectedStatic.staticL1.maxPq
        )!!.l1
        val expectedRpu = DolbyVisionProfile81RpuEncoder().encode(l1, expectedStatic.l6, expectedStatic.sourceMinPq, expectedStatic.sourceMaxPq, true)
        assertArrayEquals(annexB(prefixSeiNal(Dv81TestBitstreams.cllMessage(700, 0)), idr, expectedRpu), result.samples.single())
    }

    @Test
    fun `extractors factory carries the configuration only into the Matroska transformer`() {
        val config = Hdr10PlusToDv81Config(Hdr10PlusToDv81Mode.AUTO, generation) {
            Hdr10PlusDv81PreCheckResult(true)
        }
        val factory = com.nuvio.tv.core.player.DolbyVisionExtractorsFactory(
            delegate = androidx.media3.extractor.DefaultExtractorsFactory(),
            config = DolbyVisionConversionConfig(active = false),
            statsGeneration = generation,
            hdr10PlusToDv81Config = config,
        )
        val uri = io.mockk.mockk<android.net.Uri>(relaxed = true)
        val extractors = factory.createExtractors(uri, emptyMap())
        val matroska = extractors.filterIsInstance<MatroskaExtractor>().single()
        assertEquals(config, matroska.dolbyVisionSampleTransformer!!.hdr10PlusToDv81Config)
        // Without the configuration nothing is armed.
        val offFactory = com.nuvio.tv.core.player.DolbyVisionExtractorsFactory(
            delegate = androidx.media3.extractor.DefaultExtractorsFactory(),
            config = DolbyVisionConversionConfig(active = false),
        )
        assertNull(
            offFactory.createExtractors(uri, emptyMap()).filterIsInstance<MatroskaExtractor>().single()
                .dolbyVisionSampleTransformer!!.hdr10PlusToDv81Config
        )
    }

    @Test
    fun `stats reset clears the HDR10+ state and stale generations are ignored`() {
        val stale = generation
        DolbyVisionConversionStats.recordHdr10PlusToDv81Promoted(stale, 1, "dvhe.08.06", "c2.x", "video/dv_hevc", "62/3079")
        assertTrue(DolbyVisionConversionStats.isHdr10PlusToDv81Promoted())
        val next = DolbyVisionConversionStats.reset()
        assertNull(DolbyVisionConversionStats.getHdr10PlusToDv81())
        DolbyVisionConversionStats.recordHdr10PlusToDv81Promoted(stale, 1, "dvhe.08.06", "c2.x", null, "62/3079")
        assertFalse(DolbyVisionConversionStats.isHdr10PlusToDv81Promoted())
        DolbyVisionConversionStats.recordHdr10PlusToDv81Rejected(next, 1, "no HDR10+")
        assertEquals("no HDR10+", DolbyVisionConversionStats.getHdr10PlusToDv81()!!.rejectionReason)
    }

    @Test
    fun `container ISO codes that Media3 collapses are rejected without turning on hasColorInfo`() {
        val good = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail))
        // Primaries 12 (P3-D65) and transfer 14 (BT.2020 10-bit) both map to NO_VALUE in ColorInfo.
        for ((primaries, transfer) in listOf(12 to 16, 9 to 14)) {
            generation = DolbyVisionConversionStats.reset()
            val mkv = buildMkv(samples = good, primaries = primaries, transfer = transfer)
            val armed = extract(mkv, transformer())
            assertEquals(MimeTypes.VIDEO_H265, armed.formatsBeforeEndTracks.last().sampleMimeType)
            assertFalse(DolbyVisionConversionStats.getHdr10PlusToDv81()!!.promoted)
            val off = extract(mkv, transformer(armed = false))
            val legacy = extract(mkv, null)
            assertEquals(legacy.formatsBeforeEndTracks.last(), off.formatsBeforeEndTracks.last())
            assertEquals(legacy.formatsBeforeEndTracks.last(), armed.formatsBeforeEndTracks.last())
        }
        // Transfer, matrix and range alone never turn on hasColorInfo, armed or not.
        val noColorInfo = buildMkv(samples = good, primaries = null, transfer = 14, masteringMax = null, masteringMin = null)
        assertNull(extract(noColorInfo, transformer(armed = false)).formatsBeforeEndTracks.last().colorInfo)
        assertNull(extract(noColorInfo, transformer()).formatsBeforeEndTracks.last().colorInfo)
    }

    @Test
    fun `a second incompatible SPS in hvcC rejects the track`() {
        val mkv = buildMkv(
            samples = listOf(lengthDelimited(seiA, idr)),
            extraSps = spsNal(SpsParams(colourPrimaries = 1)),
        )
        val result = extract(mkv, transformer())
        assertEquals(MimeTypes.VIDEO_H265, result.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(DolbyVisionConversionStats.getHdr10PlusToDv81()!!.rejectionReason!!.contains("hvcC SPS incompatible"))
    }

    @Test
    fun `BlockAddIdType and MaxBlockAdditionID are judged on their original 64-bit values`() {
        val good = listOf(lengthDelimited(seiA, idr))
        // 0x1_64766343 only looks like dvcC once truncated to 32 bits: not Dolby Vision signalling.
        val wide = extract(buildMkv(samples = good, blockAddMappings = listOf(0x1_64766343L to null)), transformer())
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, wide.formatsBeforeEndTracks.last().sampleMimeType)
        for (mkv in listOf(
            buildMkv(samples = good, blockAddMappings = listOf(0x64767743L to null)), // dvwC
            buildMkv(samples = good, maxBlockAdditionId = 0x8000_0000L),
            buildMkv(samples = good, maxBlockAdditionId = 0x1_0000_0000L),
        )) {
            generation = DolbyVisionConversionStats.reset()
            assertEquals(MimeTypes.VIDEO_H265, extract(mkv, transformer()).formatsBeforeEndTracks.last().sampleMimeType)
        }
    }

    @Test
    fun `nested SeekHead without Cues still publishes the promoted format`() {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlElement(0x4282, "matroska".toByteArray(Charsets.US_ASCII)))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(
            0x1654AE6B,
            buildTrackEntry(
                SpsParams(width = 3840, height = 2160), null, 41_708_333L, null, emptyList(), 3840, 2160,
                9, 16, 9, null, 1, 1000L, 400L, 1000f, 0.005f
            )
        )
        val cluster = buildClusters(listOf(lengthDelimited(seiA, idr), lengthDelimited(trail)), emptySet(), Int.MAX_VALUE)
        fun seekHead(seekId: ByteArray, position: Long) = ebmlElement(
            0x114D9B74,
            ebmlElement(0x4DBB, ebmlElement(0x53AB, seekId) + ebmlUIntFixed4(0x53AC, position))
        )
        val seekHeadId = byteArrayOf(0x11, 0x4D, 0x9B.toByte(), 0x74)
        val infoId = byteArrayOf(0x15, 0x49, 0xA9.toByte(), 0x66)
        val firstSize = seekHead(seekHeadId, 0).size
        // The trailing SeekHead only names Info: there are no Cues anywhere.
        val trailing = seekHead(infoId, firstSize.toLong())
        val trailingOffset = (firstSize + info.size + tracks.size + cluster.size).toLong()
        val mkv = ebmlHeader + ebmlElement(0x18538067, seekHead(seekHeadId, trailingOffset) + info + tracks + cluster + trailing)

        val result = extract(mkv, transformer(), flags = 0)
        assertTrue(result.allFormats.any { it.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION })
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, result.allFormats.last().sampleMimeType)
        assertEquals(2, result.samples.size)
        assertArrayEquals(annexB(idr, rpu(l1For(windowA))), result.samples[0])
    }

    @Test
    fun `conversion failures near the end escape the truncated tail heuristics, on any video track`() {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlElement(0x4282, "matroska".toByteArray(Charsets.US_ASCII)))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        fun entry(number: Int) = buildTrackEntry(
            SpsParams(width = 3840, height = 2160), null, 41_708_333L, null, emptyList(), 3840, 2160,
            9, 16, 9, null, 1, 1000L, 400L, 1000f, 0.005f, trackNumber = number
        )
        val tracks = ebmlElement(0x1654AE6B, entry(1) + entry(2))
        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0))
        val blocks = listOf(
            1 to lengthDelimited(idr),
            2 to lengthDelimited(seiA, idr),
            1 to lengthDelimited(trail),
            2 to lengthDelimited(trail),
            2 to lengthDelimited(nal(62, byteArrayOf(1, 2, 3)), trail),
        )
        blocks.forEachIndexed { i, (track, sample) ->
            clusterPayload.write(ebmlElement(0xA3, blockPayload(i * 42, i < 2, sample, false, trackNumber = track)))
        }
        val mkv = ebmlHeader + ebmlElement(0x18538067, info + tracks + ebmlElement(0x1F43B675, clusterPayload.toByteArray()))
        try {
            // FLAG_DISABLE_SEEK_FOR_CUES sends the seek map at the first Cluster; the failing block is
            // within the truncated-tail budget at the very end of the file.
            extract(mkv, transformer())
            fail("expected Hdr10PlusConversionException")
        } catch (e: Hdr10PlusConversionException) {
            assertEquals(2, e.trackNumber)
            assertEquals(generation, e.statsGeneration)
        }
    }

    @Test
    fun `BlockGroup blocks are promoted exactly like SimpleBlocks`() {
        val samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail), lengthDelimited(seiB, trail))
        val simple = extract(buildMkv(samples = samples), transformer())
        val grouped = extract(buildMkv(samples = samples, blockGroups = true), transformer())
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, grouped.formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals(simple.samples.size, grouped.samples.size)
        for (i in simple.samples.indices) assertArrayEquals(simple.samples[i], grouped.samples[i])
    }

    @Test
    fun `invalid or conflicting ST 2094-40 at runtime are removed without failing and keep the inherited L1`() {
        val invalid = prefixSeiNal(st2094Message(st2094Payload(windowB, applicationVersion = 3)))
        val seiC = prefixSeiNal(st2094Message(st2094Payload(windowC)))
        val mkv = buildMkv(
            samples = listOf(
                lengthDelimited(seiA, idr),
                lengthDelimited(invalid, trail),
                // Two valid but different payloads in two SEI NALs of the same AU.
                lengthDelimited(seiB, seiC, trail),
            )
        )
        val result = extract(mkv, transformer())
        val rpuA = rpu(l1For(windowA))
        assertArrayEquals(annexB(trail, rpuA), result.samples[1])
        assertArrayEquals(annexB(trail, rpuA), result.samples[2])
    }

    @Test
    fun `strip_hdr10plus_sei never reaches a promoted track and is active again once disarmed`() {
        val samples = listOf(lengthDelimited(seiA, idr), lengthDelimited(trail))
        val mkv = buildMkv(samples = samples)
        val promotedExtractor = MatroskaExtractor(
            DefaultSubtitleParserFactory(), MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES, transformer(stripHdr10PlusSei = true)
        )
        val promoted = extractWith(promotedExtractor, mkv)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, promoted.formatsBeforeEndTracks.last().sampleMimeType)
        assertFalse(requiresDolbyVisionTransform(promotedExtractor))
        val plain = extract(mkv, transformer())
        for (i in plain.samples.indices) assertArrayEquals(plain.samples[i], promoted.samples[i])

        // After the circuit breaker the stream is rebuilt without the configuration.
        val disarmedExtractor = MatroskaExtractor(
            DefaultSubtitleParserFactory(), MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
            transformer(armed = false, stripHdr10PlusSei = true)
        )
        val disarmed = extractWith(disarmedExtractor, mkv)
        assertEquals(MimeTypes.VIDEO_H265, disarmed.formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(requiresDolbyVisionTransform(disarmedExtractor))
        assertArrayEquals(annexB(idr), disarmed.samples[0])
    }

    @Test
    fun `MatrixCoefficients outside a TrackEntry or empty never fails the parse`() {
        val good = listOf(lengthDelimited(seiA, idr))
        val stray = buildMkv(samples = good, segmentExtra = ebmlElement(0x55B1, byteArrayOf(9)))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, extract(stray, transformer()).formatsBeforeEndTracks.last().sampleMimeType)
        assertEquals(MimeTypes.VIDEO_H265, extract(stray, transformer(armed = false)).formatsBeforeEndTracks.last().sampleMimeType)

        // An empty unsigned integer is 0 (GBR / identity matrix): incompatible, rejected.
        generation = DolbyVisionConversionStats.reset()
        val empty = buildMkv(samples = good, matrixBytes = ByteArray(0))
        assertEquals(MimeTypes.VIDEO_H265, extract(empty, transformer()).formatsBeforeEndTracks.last().sampleMimeType)
        assertTrue(DolbyVisionConversionStats.getHdr10PlusToDv81()!!.rejectionReason!!.contains("container matrix 0"))
        assertEquals(MimeTypes.VIDEO_H265, extract(empty, transformer(armed = false)).formatsBeforeEndTracks.last().sampleMimeType)
    }

    private fun requiresDolbyVisionTransform(extractor: MatroskaExtractor): Boolean {
        val tracksField = MatroskaExtractor::class.java.getDeclaredField("tracks").apply { isAccessible = true }
        val track = (tracksField.get(extractor) as android.util.SparseArray<*>).get(1)!!
        return track.javaClass.getDeclaredField("requiresDolbyVisionTransform")
            .apply { isAccessible = true }
            .getBoolean(track)
    }

    // ── Extraction harness ──

    private class Result(
        val endTracksCalled: Boolean,
        val formatsBeforeEndTracks: List<Format>,
        val formatsAfterEndTracks: List<Format>,
        val allFormats: List<Format>,
        val samples: List<ByteArray>,
        val sampleSizes: List<Int>,
        val sampleFlags: List<Int>,
        val peekedBytes: Long,
        val ioFailures: Int,
    )

    private fun extract(
        mkv: ByteArray,
        transformer: MatroskaExtractor.DolbyVisionSampleTransformer?,
        flags: Int = MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
        countPeeks: Boolean = false,
        failOnceAt: Int? = null,
        interruptPeekBeyond: Int? = null,
        seekAfterSamples: Int? = null,
        seekTo: Int = 0,
    ): Result = extractWith(
        MatroskaExtractor(DefaultSubtitleParserFactory(), flags, transformer),
        mkv,
        countPeeks,
        failOnceAt,
        interruptPeekBeyond,
        seekAfterSamples,
        seekTo,
    )

    private fun extractWith(
        extractor: MatroskaExtractor,
        mkv: ByteArray,
        countPeeks: Boolean = false,
        failOnceAt: Int? = null,
        interruptPeekBeyond: Int? = null,
        seekAfterSamples: Int? = null,
        seekTo: Int = 0,
    ): Result {
        var ended = false
        val output = RecordingTrackOutput { ended }
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output
            override fun endTracks() {
                ended = true
            }
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val input = FakeInput(mkv, failOnceAt = failOnceAt, armed = { ended }, interruptPeekBeyond = interruptPeekBeyond)
        val positionHolder = PositionHolder()
        var seeked = false
        var guard = 0
        while (guard++ < 100_000) {
            if (!seeked && seekAfterSamples != null && output.samples.size >= seekAfterSamples) {
                seeked = true
                extractor.seek(seekTo.toLong(), 0L)
                input.seekTo(seekTo)
            }
            val res = try {
                extractor.read(input, positionHolder)
            } catch (e: Hdr10PlusConversionException) {
                throw e
            } catch (e: IOException) {
                if (failOnceAt == null || e is EOFException) throw e
                // Media3 retries read() on the same extractor from the committed position.
                input.ioFailures++
                continue
            }
            if (res == Extractor.RESULT_END_OF_INPUT) break
            if (res == Extractor.RESULT_SEEK) input.seekTo(positionHolder.position.toInt())
        }
        return Result(
            endTracksCalled = ended,
            formatsBeforeEndTracks = output.formatsBeforeEndTracks,
            formatsAfterEndTracks = output.formatsAfterEndTracks,
            allFormats = output.allFormats,
            samples = output.samples,
            sampleSizes = output.sampleSizes,
            sampleFlags = output.sampleFlags,
            peekedBytes = if (countPeeks) input.peekedBytes else 0L,
            ioFailures = input.ioFailures,
        )
    }

    /**
     * Direct (unbuffered) ExtractorInput with DefaultExtractorInput's commit semantics: read()
     * may return partial data, readFully/skipFully/peekFully either complete or change nothing.
     * Optionally fails once when an operation touches [failOnceAt] after [armed] turns true.
     */
    private class FakeInput(
        private val data: ByteArray,
        private val failOnceAt: Int?,
        private val armed: () -> Boolean,
        private val interruptPeekBeyond: Int?,
    ) : ExtractorInput {
        private var position = 0
        private var peekPosition = 0
        private var failed = false
        var peekedBytes = 0L
        var ioFailures = 0

        fun seekTo(newPosition: Int) {
            position = newPosition
            peekPosition = newPosition
        }

        private fun touchesFailure(start: Int, length: Int): Boolean {
            val k = failOnceAt ?: return false
            return !failed && armed() && length > 0 && k >= start && k < start + length
        }

        private fun maybeFail(start: Int, length: Int) {
            if (touchesFailure(start, length)) {
                failed = true
                throw IOException("simulated transient failure at $failOnceAt")
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            var toRead = minOf(length, data.size - position)
            val k = failOnceAt
            if (k != null && touchesFailure(position, toRead)) {
                if (k == position) {
                    failed = true
                    throw IOException("simulated transient failure at $k")
                }
                toRead = k - position
            }
            System.arraycopy(data, position, buffer, offset, toRead)
            position += toRead
            peekPosition = position
            return toRead
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (length == 0) return true
            if (position >= data.size && allowEndOfInput) return false
            if (position + length > data.size) throw EOFException()
            maybeFail(position, length)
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
            val toSkip = minOf(length, data.size - position)
            maybeFail(position, toSkip)
            position += toSkip
            peekPosition = position
            return toSkip
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
            if (position >= data.size && allowEndOfInput && length > 0) return false
            if (position + length > data.size) throw EOFException()
            maybeFail(position, length)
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
            checkInterrupt(peekPosition, toPeek)
            maybeFail(peekPosition, toPeek)
            System.arraycopy(data, peekPosition, target, offset, toPeek)
            peekPosition += toPeek
            peekedBytes += toPeek
            return toPeek
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (peekPosition + length > data.size) {
                if (allowEndOfInput && peekPosition >= data.size) return false
                throw EOFException()
            }
            checkInterrupt(peekPosition, length)
            maybeFail(peekPosition, length)
            System.arraycopy(data, peekPosition, target, offset, length)
            peekPosition += length
            peekedBytes += length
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
            checkInterrupt(peekPosition, length)
            maybeFail(peekPosition, length)
            peekPosition += length
            peekedBytes += length
            return true
        }

        override fun advancePeekPosition(length: Int) {
            advancePeekPosition(length, false)
        }

        private fun checkInterrupt(start: Int, length: Int) {
            val limit = interruptPeekBeyond ?: return
            if (start + length > limit && !armed()) throw InterruptedIOException("cancelled")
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

    private class RecordingTrackOutput(private val isEnded: () -> Boolean) : TrackOutput {
        private val current = ByteArrayOutputStream()
        val formatsBeforeEndTracks = mutableListOf<Format>()
        val formatsAfterEndTracks = mutableListOf<Format>()
        val allFormats = mutableListOf<Format>()
        val samples = mutableListOf<ByteArray>()
        val sampleSizes = mutableListOf<Int>()
        val sampleFlags = mutableListOf<Int>()

        override fun format(format: Format) {
            allFormats += format
            if (isEnded()) formatsAfterEndTracks += format else formatsBeforeEndTracks += format
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val buf = ByteArray(length)
            val read = input.read(buf, 0, length)
            if (read > 0 && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) current.write(buf, 0, read)
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buf = ByteArray(length)
            data.readBytes(buf, 0, length)
            if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) current.write(buf, 0, length)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            samples += current.toByteArray()
            sampleSizes += size
            sampleFlags += flags
            current.reset()
        }
    }

    // ── Synthetic MKV ──

    private fun hvcCSps(): ByteArray = spsNal(SpsParams(width = 3840, height = 2160))

    private fun buildHvcC(sps: ByteArray, sei: ByteArray?, extraSps: ByteArray? = null): ByteArray {
        val arrays = mutableListOf(33 to listOfNotNull(sps, extraSps), 34 to listOf(pps))
        if (sei != null) arrays += 39 to listOf(sei)
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                1, 0x02, 0x20, 0, 0, 0, 0xB0.toByte(), 0, 0, 0, 0, 0, 0x99.toByte(),
                0xF0.toByte(), 0, 0xFC.toByte(), 0xFD.toByte(), 0xFA.toByte(), 0xFA.toByte(), 0, 0,
                0x0F, arrays.size.toByte()
            )
        )
        for ((type, nals) in arrays) {
            out.write(0x80 or type)
            out.write(0)
            out.write(nals.size)
            for (nal in nals) {
                out.write((nal.size ushr 8) and 0xFF)
                out.write(nal.size and 0xFF)
                out.write(nal)
            }
        }
        return out.toByteArray()
    }

    private fun buildTrackEntry(
        sps: SpsParams,
        hvcCSei: ByteArray?,
        defaultDurationNs: Long?,
        maxBlockAdditionId: Long?,
        blockAddMappings: List<Pair<Long, ByteArray?>>,
        width: Int,
        height: Int,
        primaries: Int?,
        transfer: Int?,
        matrix: Int?,
        matrixBytes: ByteArray?,
        range: Int?,
        maxCll: Long?,
        maxFall: Long?,
        masteringMax: Float?,
        masteringMin: Float?,
        trackNumber: Int = 1,
        extraSps: ByteArray? = null,
    ): ByteArray {
        val colour = ByteArrayOutputStream()
        primaries?.let { colour.write(ebmlUInt(0x55BB, it.toLong())) }
        transfer?.let { colour.write(ebmlUInt(0x55BA, it.toLong())) }
        matrix?.let { colour.write(ebmlUInt(0x55B1, it.toLong())) }
        matrixBytes?.let { colour.write(ebmlElement(0x55B1, it)) }
        range?.let { colour.write(ebmlUInt(0x55B9, it.toLong())) }
        maxCll?.let { colour.write(ebmlUInt(0x55BC, it)) }
        maxFall?.let { colour.write(ebmlUInt(0x55BD, it)) }
        if (masteringMax != null || masteringMin != null) {
            colour.write(
                ebmlElement(
                    0x55D0,
                    (masteringMax?.let { ebmlFloat4(0x55D9, it) } ?: ByteArray(0)) +
                        (masteringMin?.let { ebmlFloat4(0x55DA, it) } ?: ByteArray(0))
                )
            )
        }
        val video = ebmlElement(
            0xE0,
            ebmlUInt(0xB0, width.toLong()) + ebmlUInt(0xBA, height.toLong()) +
                (if (colour.size() > 0) ebmlElement(0x55B0, colour.toByteArray()) else ByteArray(0))
        )
        val mappings = blockAddMappings.joinToBytes { (type, extra) ->
            ebmlElement(0x41E4, ebmlUInt(0x41E7, type) + (extra?.let { ebmlElement(0x41ED, it) } ?: ByteArray(0)))
        }
        return ebmlElement(
            0xAE,
            ebmlUInt(0xD7, trackNumber.toLong()) +
                ebmlUInt(0x83, 1) +
                ebmlElement(0x86, "V_MPEGH/ISO/HEVC".toByteArray(Charsets.US_ASCII)) +
                ebmlElement(0x63A2, buildHvcC(spsNal(sps), hvcCSei, extraSps)) +
                (defaultDurationNs?.let { ebmlUInt(0x23E383, it) } ?: ByteArray(0)) +
                (maxBlockAdditionId?.let { ebmlUInt(0x55EE, it) } ?: ByteArray(0)) +
                video +
                mappings
        )
    }

    private fun buildMkv(
        samples: List<ByteArray>,
        sps: SpsParams = SpsParams(width = 3840, height = 2160),
        hvcCSei: ByteArray? = null,
        defaultDurationNs: Long? = 41_708_333L,
        maxBlockAdditionId: Long? = null,
        blockAddMappings: List<Pair<Long, ByteArray?>> = emptyList(),
        width: Int = 3840,
        height: Int = 2160,
        primaries: Int? = 9,
        transfer: Int? = 16,
        matrix: Int? = 9,
        matrixBytes: ByteArray? = null,
        range: Int? = 1,
        maxCll: Long? = 1000L,
        maxFall: Long? = 400L,
        masteringMax: Float? = 1000f,
        masteringMin: Float? = 0.005f,
        lacedIndices: Set<Int> = emptySet(),
        samplesPerCluster: Int = Int.MAX_VALUE,
        extraSps: ByteArray? = null,
        blockGroups: Boolean = false,
        segmentExtra: ByteArray = ByteArray(0),
    ): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlElement(0x4282, "matroska".toByteArray(Charsets.US_ASCII)))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L))
        val tracks = ebmlElement(
            0x1654AE6B,
            buildTrackEntry(
                sps, hvcCSei, defaultDurationNs, maxBlockAdditionId, blockAddMappings, width, height,
                primaries, transfer, if (matrixBytes != null) null else matrix, matrixBytes, range,
                maxCll, maxFall, masteringMax, masteringMin, extraSps = extraSps
            )
        )
        return ebmlHeader + ebmlElement(
            0x18538067,
            info + segmentExtra + tracks + buildClusters(samples, lacedIndices, samplesPerCluster, blockGroups)
        )
    }

    private fun buildClusters(
        samples: List<ByteArray>,
        lacedIndices: Set<Int>,
        samplesPerCluster: Int,
        blockGroups: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        samples.chunked(samplesPerCluster.coerceAtMost(maxOf(samples.size, 1))).let { chunks ->
            var index = 0
            for (chunk in chunks) {
                val payload = ByteArrayOutputStream()
                payload.write(ebmlUInt(0xE7, index * 42L))
                chunk.forEachIndexed { i, sample ->
                    val block = blockPayload(i * 42, index == 0, sample, index in lacedIndices)
                    if (blockGroups) {
                        payload.write(ebmlElement(0xA0, ebmlElement(0xA1, block)))
                    } else {
                        payload.write(ebmlElement(0xA3, block))
                    }
                    index++
                }
                out.write(ebmlElement(0x1F43B675, payload.toByteArray()))
            }
        }
        return out.toByteArray()
    }

    private fun buildMkvWithSeekHeadAndCues(samples: List<ByteArray>): ByteArray {
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlElement(0x4282, "matroska".toByteArray(Charsets.US_ASCII)))
        val info = ebmlElement(0x1549A966, ebmlUInt(0x2AD7B1, 1_000_000L) + ebmlFloat4(0x4489, 1000f))
        val tracks = ebmlElement(
            0x1654AE6B,
            buildTrackEntry(
                SpsParams(width = 3840, height = 2160), null, 41_708_333L, null, emptyList(), 3840, 2160,
                9, 16, 9, null, 1, 1000L, 400L, 1000f, 0.005f
            )
        )
        val cluster = buildClusters(samples, emptySet(), Int.MAX_VALUE)
        fun seekHead(cuesOffset: Long) = ebmlElement(
            0x114D9B74,
            ebmlElement(0x4DBB, ebmlElement(0x53AB, byteArrayOf(0x1C, 0x53, 0xBB.toByte(), 0x6B)) + ebmlUIntFixed4(0x53AC, cuesOffset))
        )
        val dummy = seekHead(0)
        val clusterOffset = (dummy.size + info.size + tracks.size).toLong()
        val cuesOffset = clusterOffset + cluster.size
        val cues = ebmlElement(
            0x1C53BB6B,
            ebmlElement(0xBB, ebmlUInt(0xB3, 0) + ebmlElement(0xB7, ebmlUInt(0xF7, 1) + ebmlUInt(0xF1, clusterOffset)))
        )
        return ebmlHeader + ebmlElement(0x18538067, seekHead(cuesOffset) + info + tracks + cluster + cues)
    }

    private fun blockPayload(
        timecode: Int,
        keyframe: Boolean,
        sample: ByteArray,
        laced: Boolean,
        trackNumber: Int = 1,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x80 or trackNumber)
        out.write((timecode ushr 8) and 0xFF)
        out.write(timecode and 0xFF)
        if (laced) {
            // Fixed-size lacing with two copies of the sample.
            out.write((if (keyframe) 0x80 else 0) or 0x04)
            out.write(1)
            out.write(sample)
            out.write(sample)
        } else {
            out.write(if (keyframe) 0x80 else 0)
            out.write(sample)
        }
        return out.toByteArray()
    }

    private fun clusterOffsets(mkv: ByteArray): List<Int> {
        val id = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
        val offsets = mutableListOf<Int>()
        var from = 0
        while (true) {
            val at = indexOf(mkv, id, from)
            if (at < 0) break
            offsets += at
            from = at + 4
        }
        return offsets
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..data.size - pattern.size) {
            for (j in pattern.indices) if (data[i + j] != pattern[j]) continue@outer
            return i
        }
        return -1
    }

    private fun lastStartCode(sample: ByteArray): Int {
        for (i in sample.size - 4 downTo 0) {
            if (sample[i].toInt() == 0 && sample[i + 1].toInt() == 0 && sample[i + 2].toInt() == 0 && sample[i + 3].toInt() == 1) return i
        }
        return -1
    }

    private fun unescape(nal: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var zeros = 0
        for (i in 2 until nal.size) {
            val b = nal[i].toInt() and 0xFF
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private fun <T> List<T>.joinToBytes(transform: (T) -> ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        forEach { out.write(transform(it)) }
        return out.toByteArray()
    }

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        when {
            id > 0xFFFFFF -> out.write(byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte()))
            id > 0xFFFF -> out.write(byteArrayOf((id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte()))
            id > 0xFF -> out.write(byteArrayOf((id ushr 8).toByte(), id.toByte()))
            else -> out.write(id)
        }
        val size = payload.size
        when {
            size < 0x7F -> out.write(0x80 or size)
            size < 0x3FFF -> out.write(byteArrayOf((0x40 or (size ushr 8)).toByte(), size.toByte()))
            size < 0x1FFFFF -> out.write(byteArrayOf((0x20 or (size ushr 16)).toByte(), (size ushr 8).toByte(), size.toByte()))
            else -> out.write(byteArrayOf((0x10 or (size ushr 24)).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()))
        }
        out.write(payload)
        return out.toByteArray()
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

    private fun ebmlUIntFixed4(id: Int, value: Long): ByteArray =
        ebmlElement(id, byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()))

    private fun ebmlFloat4(id: Int, value: Float): ByteArray {
        val bits = java.lang.Float.floatToIntBits(value)
        return ebmlElement(id, byteArrayOf((bits ushr 24).toByte(), (bits ushr 16).toByte(), (bits ushr 8).toByte(), bits.toByte()))
    }

}
