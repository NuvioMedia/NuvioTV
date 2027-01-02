package com.nuvio.tv.core.player.dvmkv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor as StockMatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import com.nuvio.tv.core.player.DolbyVisionConversionConfig
import com.nuvio.tv.core.player.DolbyVisionExtractorsFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

@UnstableApi
class MatroskaDolbyVisionRpuPeekTest {

    // 1024-byte core followed by a DTS-HD extension, as in a backwards-compatible DTS:X track.
    private val core = "7ffe8001fc3c3ff2".hexToByteArray().copyOf(1024)
    private val extension = "64582025".hexToByteArray().copyOf(68)
    private val hd = core + extension

    @Test
    fun `fixed-size DTS-HD laces and the DV8 IDR are both ready before track selection`() {
        // Eight equal frames. Only the count precedes the first sync word.
        checkDtsBlock(0x84, byteArrayOf(7), List(8) { hd }, audioFirst = true)
    }

    @Test
    fun `EBML DTS-HD laces skip every size delta after the DV8 IDR`() {
        // First size 1092, then +96 and -96. The last frame size is implicit.
        val header = "034444605f5f9f".hexToByteArray()
        checkDtsBlock(0x86, header, listOf(hd, hd + ByteArray(96), hd, hd))
    }

    @Test
    fun `Xiph DTS-HD lace sizes can extend beyond the initial block peek`() {
        val size = byteArrayOf(-1, -1, -1, -1, 72) // 4 * 255 + 72 = 1092
        checkDtsBlock(0x82, byteArrayOf(2) + size + size, listOf(hd, hd, hd))
    }

    @Test
    fun `unlaced DTS-HD and core-only laces keep their respective formats`() {
        checkDtsBlock(0x80, byteArrayOf(), listOf(hd))
        checkDtsBlock(0x84, byteArrayOf(1), listOf(core, core), expectedMime = MimeTypes.AUDIO_DTS)
    }

    @Test
    fun `an extension sync in the next lace does not belong to the first frame`() {
        checkDtsBlock(
            0x86, byteArrayOf(1, 0x44, 0), listOf(core, extension), expectedMime = MimeTypes.AUDIO_DTS,
        )
    }

    @Test
    fun `header stripping restores the DTS sync word for both inspection and playback`() {
        checkDtsBlock(0x84, byteArrayOf(1), listOf(hd, hd), strippedBytes = 4)
    }

    @Test
    fun `a cut first frame does not hide DTS-HD in the next block`() {
        checkDtsBlock(0x80, byteArrayOf(), listOf(hd), cutFrame = hd.copyOf(8))
    }

    @Test
    fun `DTS-HD accepts only zero padding up to the next 32-bit boundary`() {
        for (padding in 1..3) {
            val shorter = core.copyOf(core.size - padding)
            // The low four frame-size bits are in the high nibble of byte 7.
            shorter[7] = (shorter[7] - (padding shl 4)).toByte()
            val padded = shorter + ByteArray(padding) + extension
            assertEquals(MimeTypes.AUDIO_DTS_HD, DtsUtil.sniffDtsAudioMimeType(shorter + extension))
            assertEquals(MimeTypes.AUDIO_DTS_HD, DtsUtil.sniffDtsAudioMimeType(padded))
            padded[shorter.size] = 1
            assertEquals(MimeTypes.AUDIO_DTS, DtsUtil.sniffDtsAudioMimeType(padded))
        }
    }

    @Test
    fun `DTS UHD P2 sync and non-sync frames keep their distinct MIME type`() {
        for (sync in listOf("40411bf2", "71c442e8")) {
            val frame = sync.hexToByteArray().copyOf(64)
            checkDtsBlock(0x84, byteArrayOf(1), listOf(frame, frame), expectedMime = MimeTypes.AUDIO_DTS_X)
        }
    }

    @Test
    fun `missing sync or an incomplete core leaves the DTS peek inconclusive`() {
        assertNull(DtsUtil.sniffDtsAudioMimeType(ByteArray(32)))
        assertNull(DtsUtil.sniffDtsAudioMimeType(core.copyOf(4)))
        assertNull(DtsUtil.sniffDtsAudioMimeType(core.copyOf(512)))
        assertEquals(MimeTypes.AUDIO_DTS, DtsUtil.sniffDtsAudioMimeType(core))
    }

    private fun checkDtsBlock(
        flags: Int,
        laceHeader: ByteArray,
        samples: List<ByteArray>,
        audioFirst: Boolean = false,
        expectedMime: String = MimeTypes.AUDIO_DTS_HD,
        strippedBytes: Int = 0,
        cutFrame: ByteArray? = null,
    ) {
        val idr = byteArrayOf(0x28, 1, -128, 42)
        val block = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x82.toByte(), 0, 0, flags.toByte()))
            write(laceHeader)
            samples.forEach { write(it, strippedBytes, it.size - strippedBytes) }
        }
        val cutBlock = cutFrame?.let { ebmlBinary(0xA3, byteArrayOf(0x82.toByte(), 0, 0, 0x80.toByte()) + it) }
        val expectedSamples = listOfNotNull(cutFrame) + samples
        val audioEncoding = if (strippedBytes == 0) byteArrayOf() else {
            val compression = ebmlUInt(0x4254, 3) + ebmlBinary(0x4255, samples.first().copyOf(strippedBytes))
            ebmlElement(0x6D80, ebmlElement(0x6240, ebmlElement(0x5034, compression)))
        }
        val mkv = buildMinimalHevcDvMkv(
            byteArrayOf(1, 0, 0x10, 0x1e, 0x10), lengthDelimited(idr),
            dtsBlock = (cutBlock ?: byteArrayOf()) + ebmlBinary(0xA3, block.toByteArray()), audioFirst = audioFirst,
            audioEncoding = audioEncoding,
        )
        val video = CapturingTrackOutput()
        val audio = CapturingTrackOutput()
        var mimeAtEndTracks: String? = null
        var primerAtEndTracks: ByteArray? = null
        val extractor = MatroskaExtractor(DefaultSubtitleParserFactory(), 0, idrTransformer)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = if (type == C.TRACK_TYPE_AUDIO) audio else video
            override fun endTracks() {
                mimeAtEndTracks = audio.trackFormat.sampleMimeType
                primerAtEndTracks = (video.trackFormat.customData as MatroskaExtractor.DolbyVisionPrimer).idr
            }
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val input = DefaultExtractorInput(ChunkedDataReader(mkv, 2), 0L, mkv.size.toLong())
        val holder = PositionHolder()
        while (extractor.read(input, holder) != Extractor.RESULT_END_OF_INPUT) {}
        assertEquals(expectedMime, mimeAtEndTracks)
        assertEquals(expectedMime, audio.trackFormat.sampleMimeType)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + idr, primerAtEndTracks)
        assertArrayEquals(primerAtEndTracks, video.emittedSamples.single())
        assertEquals(expectedSamples.size, audio.emittedSamples.size)
        expectedSamples.forEachIndexed { i, sample -> assertArrayEquals(sample, audio.emittedSamples[i]) }
    }

    private val idrTransformer = object : MatroskaExtractor.DolbyVisionSampleTransformer {
        override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?) = false
        override fun needsDolbyVisionIdr() = true
    }

    @Test
    fun `eligible DV8 track keeps same source IDR without consuming the first sample`() {
        val idr = byteArrayOf(0x28, 1, -128, 42)
        val rpu = byteArrayOf(0x7c, 1, 99)
        val mkv = buildMinimalHevcDvMkv(
            byteArrayOf(1, 0, 0x10, 0x1e, 0x10),
            lengthDelimited(idr, rpu), lengthDelimited(byteArrayOf(2, 1, -128, 33)),
        )
        val output = CapturingTrackOutput()
        val extractor = MatroskaExtractor(DefaultSubtitleParserFactory(), 0, idrTransformer)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val input = DefaultExtractorInput(ChunkedDataReader(mkv, 2), 0L, mkv.size.toLong())
        val holder = PositionHolder()
        while (extractor.read(input, holder) != Extractor.RESULT_END_OF_INPUT) {}
        assertEquals("dvhe.08.03", output.trackFormat.codecs)
        val cache = output.trackFormat.customData as MatroskaExtractor.DolbyVisionPrimer
        val prefix = byteArrayOf(0, 0, 0, 1)
        assertArrayEquals(prefix + idr + prefix + rpu, cache.idr)
        assertEquals(2, output.emittedSamples.size)
        assertArrayEquals(cache.idr, output.emittedSamples.first())
    }

    @Test
    fun `passthrough HEVC DV MKV peeks NAL 62 once under partial reads and emits byte-identical Annex-B`() {
        val idrNal = byteArrayOf(0x26, 0x01, 0x11, 0x22, 0x33, 0x44, 0x55)
        val rpuNal1 = byteArrayOf(0x7C.toByte(), 0x01, 0x19, 0x08, 0x09, 0x0A, 0x0B)
        val rpuNal2 = byteArrayOf(0x7C.toByte(), 0x01, 0x19, 0x08, 0x0C, 0x0D, 0x0E)
        val sample1 = lengthDelimited(idrNal, rpuNal1)
        val sample2 = lengthDelimited(idrNal, rpuNal2)
        val dvcC = byteArrayOf(1, 0, 0x0E, 0x1E, 0x60)

        val mkvBytes = buildMinimalHevcDvMkv(dvcC, sample1, sample2)

        val inspectedNals = mutableListOf<ByteArray>()
        val transformer = object : MatroskaExtractor.DolbyVisionSampleTransformer {
            private var done = false

            override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean = false

            override fun needsDolbyVisionRpuInspection(): Boolean = !done

            override fun onDolbyVisionRpuNal(
                rpuNalData: ByteArray,
                dolbyVisionConfigBytes: ByteArray?
            ): Boolean {
                inspectedNals += rpuNalData.copyOf()
                done = true
                return true
            }
        }

        val extractor = MatroskaExtractor(
            DefaultSubtitleParserFactory(),
            MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
            transformer
        )

        val trackOutput = CapturingTrackOutput()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = trackOutput
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })

        // Force tiny 2-byte reads to exercise partial-read boundaries in writeSampleData + peekFully.
        val reader = ChunkedDataReader(mkvBytes, maxChunkBytes = 2)
        val input = DefaultExtractorInput(reader, 0L, mkvBytes.size.toLong())
        val positionHolder = PositionHolder()
        while (extractor.read(input, positionHolder) != Extractor.RESULT_END_OF_INPUT) {
            // Drain both frames.
        }

        assertEquals(1, inspectedNals.size)
        assertArrayEquals(rpuNal1, inspectedNals[0])

        val startCode = byteArrayOf(0, 0, 0, 1)
        assertEquals(2, trackOutput.emittedSamples.size)
        assertArrayEquals(startCode + idrNal + startCode + rpuNal1, trackOutput.emittedSamples[0])
        assertArrayEquals(startCode + idrNal + startCode + rpuNal2, trackOutput.emittedSamples[1])
    }

    @Test
    fun enabledCompatibilityMappingStillIncludesProfile5() {
        val previous = DolbyVisionCompatibility.isMapDv7ToHevcEnabled()
        try {
            DolbyVisionCompatibility.setMapDv7ToHevcEnabled(true)
            val mime = MimeTypes.VIDEO_DOLBY_VISION
            assertTrue(DolbyVisionCompatibility.shouldMapDolbyVisionProfile7(mime, "dvhe.05.06"))
            assertTrue(DolbyVisionCompatibility.shouldMapDolbyVisionProfile7(mime, "dvhe.07.06"))
        } finally {
            DolbyVisionCompatibility.setMapDv7ToHevcEnabled(previous)
        }
    }

    @Test
    fun profile5BaseLayerMappingWaitsForStaticSeiBeforeStrippingRpu() {
        checkProfile5(stripDv = true)
    }

    @Test
    fun profile5KeepsRpuWhenOnlyFilteringHdr10Plus() {
        checkProfile5(stripDv = false)
    }

    private fun checkProfile5(stripDv: Boolean) {
        val config = byteArrayOf(1, 0, 0x0A, 0x35, 0)
        val idr = "26018042".hexToByteArray()
        val rpu = "7c011908".hexToByteArray()
        val cll = "4e01900403e8019080".hexToByteArray()
        val hdr10Plus = "4e010407b5003c0001040180".hexToByteArray()
        val start = byteArrayOf(0, 0, 0, 1)
        val original = start + idr + start + rpu
        val afterStaticSei = if (stripDv) start + idr else original
        val mkv = buildMinimalHevcDvMkv(
            config, lengthDelimited(idr, rpu), lengthDelimited(cll, hdr10Plus, idr, rpu),
            lengthDelimited(idr, rpu),
            // HEVC Main 10 with an SPS so the extractor can recover the base codec string.
            hevcConfig = ("01022000000090000000000096f000fcfdfafa00000f01a10001002c" +
                "420101022000000300900000030000030096a001e020064136595952930bc05a020000030002000003003010")
                .hexToByteArray()
        )
        val previous = DolbyVisionCompatibility.isHdr10BaseLayerModeActive()
        try {
            DolbyVisionCompatibility.setHdr10BaseLayerModeActive(stripDv)
            for (stripHdr in listOf(false, true)) {
                val extractor = DolbyVisionExtractorsFactory(
                    delegate = ExtractorsFactory { arrayOf(StockMatroskaExtractor(DefaultSubtitleParserFactory())) },
                    config = DolbyVisionConversionConfig(active = false),
                    stripDvRpu = stripDv,
                    stripHdr10PlusSei = stripHdr
                ).createExtractors().single()
                val output = CapturingTrackOutput()
                extractor.init(object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = output
                    override fun endTracks() = Unit
                    override fun seekMap(seekMap: SeekMap) = Unit
                })
                val input = DefaultExtractorInput(ChunkedDataReader(mkv, 2), 0L, mkv.size.toLong())
                val holder = PositionHolder()
                while (extractor.read(input, holder) != Extractor.RESULT_END_OF_INPUT) {}
                extractor.release()
                assertEquals(if (stripDv) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_DOLBY_VISION,
                    output.trackFormat.sampleMimeType)
                assertEquals(if (stripDv) "hvc1.2.4.L150.90" else "dvhe.05.06", output.trackFormat.codecs)
                assertEquals(3, output.emittedSamples.size)
                assertArrayEquals(original, output.emittedSamples[0])
                val dynamic = if (stripHdr) byteArrayOf() else start + hdr10Plus
                assertArrayEquals(start + cll + dynamic + afterStaticSei, output.emittedSamples[1])
                assertArrayEquals(afterStaticSei, output.emittedSamples[2])
            }
        } finally {
            DolbyVisionCompatibility.setHdr10BaseLayerModeActive(previous)
        }
    }

    private fun buildMinimalHevcDvMkv(
        dvcC: ByteArray,
        vararg samples: ByteArray,
        dtsBlock: ByteArray? = null,
        audioFirst: Boolean = false,
        audioEncoding: ByteArray = byteArrayOf(),
        hevcConfig: ByteArray? = null,
    ): ByteArray {
        val ebmlHeader = ebmlElement(
            0x1A45DFA3,
            ebmlString(0x4282, "matroska")
        )
        val info = ebmlElement(
            0x1549A966,
            ebmlUInt(0x2AD7B1, 1_000_000L) // TimecodeScale = 1 ms
        )
        // Minimal valid hvcC header: configurationVersion=1, lengthSizeMinusOne=3 (4-byte NAL lengths), 0 arrays.
        val hvcC = hevcConfig ?: ByteArray(23).apply {
            this[0] = 1
            this[21] = 0xFF.toByte()
            this[22] = 0
        }
        val blockAddMapping = ebmlElement(
            0x41E4,
            ebmlUInt(0x41E7, 0x64766343L) + // BlockAddIDType = 'dvcC'
                ebmlBinary(0x41ED, dvcC)    // BlockAddIDExtraData
        )
        val videoElement = ebmlElement(
            0xE0,
            ebmlUInt(0xB0, 3840) + ebmlUInt(0xBA, 2160)
        )
        val trackEntry = ebmlElement(
            0xAE,
            ebmlUInt(0xD7, 1) + // TrackNumber = 1
                ebmlUInt(0x83, 1) + // TrackType = video
                ebmlString(0x86, "V_MPEGH/ISO/HEVC") +
                ebmlBinary(0x63A2, hvcC) +
                videoElement +
                blockAddMapping
        )
        val audioTrack = if (dtsBlock == null) byteArrayOf() else ebmlElement(
            0xAE, ebmlUInt(0xD7, 2) + ebmlUInt(0x83, 2) + ebmlString(0x86, "A_DTS") + audioEncoding
        )
        val tracks = ebmlElement(0x1654AE6B, trackEntry + audioTrack)

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0)) // Cluster Timecode = 0
        if (dtsBlock != null && audioFirst) clusterPayload.write(dtsBlock)
        samples.forEachIndexed { index, sample ->
            val block = ByteArrayOutputStream()
            block.write(0x81) // TrackNumber vint = 1
            val timecode = index * 42
            block.write((timecode ushr 8) and 0xFF)
            block.write(timecode and 0xFF)
            block.write(if (index == 0) 0x80 else 0x00) // Flags: keyframe on sample 0
            block.write(sample)
            clusterPayload.write(ebmlBinary(0xA3, block.toByteArray())) // SimpleBlock
        }
        if (dtsBlock != null && !audioFirst) clusterPayload.write(dtsBlock)
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())

        val segment = ebmlElement(0x18538067, info + tracks + cluster)
        return ebmlHeader + segment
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

    private fun ebmlBinary(id: Int, value: ByteArray): ByteArray =
        ebmlElement(id, value)

    private fun ebmlUInt(id: Int, value: Long): ByteArray {
        val bytes = mutableListOf<Byte>()
        var v = value
        do {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        } while (v > 0L)
        return ebmlElement(id, bytes.toByteArray())
    }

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
            else -> {
                out.write(0x20 or (size ushr 16))
                out.write((size ushr 8) and 0xFF)
                out.write(size and 0xFF)
            }
        }
    }

    private class ChunkedDataReader(
        private val data: ByteArray,
        private val maxChunkBytes: Int
    ) : DataReader {
        private var pos = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, maxChunkBytes, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, toRead)
            pos += toRead
            return toRead
        }
    }

    private class CapturingTrackOutput : TrackOutput {
        private val current = ByteArrayOutputStream()
        val emittedSamples = mutableListOf<ByteArray>()

        lateinit var trackFormat: Format
        override fun format(format: Format) { trackFormat = format }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int {
            val buf = ByteArray(length)
            val read = input.read(buf, 0, length)
            if (read > 0 && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                current.write(buf, 0, read)
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buf = ByteArray(length)
            data.readBytes(buf, 0, length)
            if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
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
            current.reset()
        }
    }
}
