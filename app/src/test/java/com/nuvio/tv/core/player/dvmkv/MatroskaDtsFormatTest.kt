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
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/** Every DTS variant is muxed as A_DTS, so the format has to come from the frames themselves. */
@UnstableApi
class MatroskaDtsFormatTest {

    @Test
    fun `DTS-HD without lacing is detected before track selection`() {
        assertDts(MimeTypes.AUDIO_DTS_HD, mkv(block(LACING_NONE, hdFrames(1))), samples = 1)
    }

    @Test
    fun `DTS-HD with Xiph lacing is detected before track selection`() {
        assertDts(MimeTypes.AUDIO_DTS_HD, mkv(block(LACING_XIPH, hdFrames(8))), samples = 8)
    }

    @Test
    fun `DTS-HD with fixed-size lacing is detected before track selection`() {
        val frames = List(4) { dtsCoreFrame() + dtsExtension(3_000) }
        assertDts(MimeTypes.AUDIO_DTS_HD, mkv(block(LACING_FIXED_SIZE, frames)), samples = 4)
    }

    @Test
    fun `DTS-HD with EBML lacing is detected before track selection`() {
        assertDts(MimeTypes.AUDIO_DTS_HD, mkv(block(LACING_EBML, hdFrames(2))), samples = 2)
        assertDts(MimeTypes.AUDIO_DTS_HD, mkv(block(LACING_EBML, hdFrames(8))), samples = 8)
    }

    @Test
    fun `core DTS stays core DTS with every lacing type`() {
        for (lacing in listOf(LACING_XIPH, LACING_FIXED_SIZE, LACING_EBML)) {
            val frames = List(8) { dtsCoreFrame() }
            assertDts(MimeTypes.AUDIO_DTS, mkv(block(lacing, frames)), samples = 8)
        }
        assertDts(MimeTypes.AUDIO_DTS, mkv(block(LACING_NONE, listOf(dtsCoreFrame()))), samples = 1)
    }

    @Test
    fun `DTS-HD behind a large block of another track is detected before track selection`() {
        val other = block(LACING_NONE, listOf(ByteArray(200_000) { 0x11 }), track = 2)
        assertDts(MimeTypes.AUDIO_DTS_HD, mkv(other, block(LACING_EBML, hdFrames(8))), samples = 8)
    }

    @Test
    fun `DTS-HD the early scan cannot read is still detected from the first sample`() {
        val blocks = List(3) { block(LACING_NONE, hdFrames(1).map(::deflate)) }
        val output = extract(mkv(*blocks.toTypedArray(), zlib = true))

        assertEquals(MimeTypes.AUDIO_DTS, output.mimeAtEndTracks)
        assertEquals(List(3) { MimeTypes.AUDIO_DTS_HD }, output.sampleMimes)
    }

    @Test
    fun `a DTS track without a sync word does not peek past its first block`() {
        val blocks = List(20) { block(LACING_NONE, listOf(ByteArray(100_000) { 0x11 })) }
        val output = extract(mkv(*blocks.toTypedArray()))

        assertEquals(MimeTypes.AUDIO_DTS, output.mimeAtEndTracks)
        assertTrue("read ${output.bytesReadAtEndTracks} bytes", output.bytesReadAtEndTracks < 200_000)
    }

    private fun assertDts(expected: String, mkv: ByteArray, samples: Int) {
        val output = extract(mkv)
        assertEquals(expected, output.mimeAtEndTracks)
        assertEquals(List(samples) { expected }, output.sampleMimes)
    }

    private fun extract(mkv: ByteArray): DtsTrackOutput {
        val reader = CountingDataReader(mkv)
        val output = DtsTrackOutput()
        val extractor = MatroskaExtractor(DefaultSubtitleParserFactory(), 0, null)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output
            override fun endTracks() {
                output.mimeAtEndTracks = output.mime
                output.bytesReadAtEndTracks = reader.position
            }
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val input = DefaultExtractorInput(reader, 0L, mkv.size.toLong())
        val holder = PositionHolder()
        while (extractor.read(input, holder) != Extractor.RESULT_END_OF_INPUT) {
            // Drain every block.
        }
        return output
    }

    private fun hdFrames(count: Int) = List(count) { dtsCoreFrame() + dtsExtension(3_000 + it * 37) }

    /** A big-endian 16-bit core frame whose header declares its own length. */
    private fun dtsCoreFrame(size: Int = 2_012) = ByteArray(size) { 0x55 }.apply {
        val declared = size - 1
        byteArrayOf(0x7F, 0xFE.toByte(), 0x80.toByte(), 0x01, 0xFC.toByte()).copyInto(this)
        this[5] = (0x3C or (declared shr 12 and 0x03)).toByte()
        this[6] = (declared shr 4).toByte()
        this[7] = (declared and 0x0F shl 4).toByte()
    }

    /** The extension substream that follows the core in DTS-HD and in DTS:X from Blu-ray. */
    private fun dtsExtension(size: Int) = ByteArray(size) { 0x33 }.apply {
        byteArrayOf(0x64, 0x58, 0x20, 0x25).copyInto(this)
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater().apply { setInput(data); finish() }
        val buffer = ByteArray(data.size + 64)
        return buffer.copyOf(deflater.deflate(buffer)).also { deflater.end() }
    }

    private fun block(lacing: Int, frames: List<ByteArray>, track: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((0x80 or track).toByte(), 0, 0, (0x80 or (lacing shl 1)).toByte()))
        if (lacing != LACING_NONE) out.write(frames.size - 1)
        val sizes = frames.dropLast(1).map { it.size }
        when (lacing) {
            LACING_XIPH -> sizes.forEach { size ->
                repeat(size / 255) { out.write(255) }
                out.write(size % 255)
            }
            // The first size is absolute, the others are signed differences.
            LACING_EBML -> sizes.forEachIndexed { index, size ->
                val value = 0x4000 or if (index == 0) size else size - sizes[index - 1] + 0x1FFF
                out.write(value shr 8)
                out.write(value and 0xFF)
            }
        }
        frames.forEach(out::write)
        return element(0xA3, out.toByteArray())
    }

    private fun mkv(vararg blocks: ByteArray, zlib: Boolean = false): ByteArray {
        val compression = element(0x5034, element(0x4254, byteArrayOf(0)))
        val encodings = if (zlib) element(0x6D80, element(0x6240, compression)) else ByteArray(0)
        val trackEntry = element(
            0xAE,
            element(0xD7, byteArrayOf(1)) + // TrackNumber
                element(0x83, byteArrayOf(2)) + // TrackType = audio
                element(0x86, "A_DTS".toByteArray()) +
                encodings +
                element(0xE1, element(0x9F, byteArrayOf(6)))
        )
        val cluster = element(0x1F43B675, element(0xE7, byteArrayOf(0)) + blocks.reduce(ByteArray::plus))
        val info = element(0x1549A966, element(0x2AD7B1, byteArrayOf(0x0F, 0x42, 0x40)))
        return element(0x1A45DFA3, element(0x4282, "matroska".toByteArray())) +
            element(0x18538067, info + element(0x1654AE6B, trackEntry) + cluster)
    }

    private fun element(id: Int, payload: ByteArray): ByteArray =
        bigEndian(id).dropWhile { it == 0.toByte() }.toByteArray() +
            bigEndian(0x10000000 or payload.size) +
            payload

    private fun bigEndian(value: Int) = ByteArray(4) { (value ushr (24 - it * 8)).toByte() }

    private class CountingDataReader(private val data: ByteArray) : DataReader {
        var position = 0
            private set

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, 1_000, data.size - position)
            data.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }
    }

    private class DtsTrackOutput : TrackOutput {
        var mime: String? = null
        var mimeAtEndTracks: String? = null
        var bytesReadAtEndTracks = 0
        val sampleMimes = mutableListOf<String?>()

        override fun format(format: Format) {
            mime = format.sampleMimeType
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            input.read(ByteArray(length), 0, length)

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            sampleMimes += mime
        }
    }

    private companion object {
        // Block flag values from the Matroska specification.
        const val LACING_NONE = 0
        const val LACING_XIPH = 1
        const val LACING_FIXED_SIZE = 2
        const val LACING_EBML = 3
    }
}
