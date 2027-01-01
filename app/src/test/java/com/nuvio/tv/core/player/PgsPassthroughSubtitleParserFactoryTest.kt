package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextRenderer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PgsPassthroughSubtitleParserFactoryTest {

    private val factory = PgsPassthroughSubtitleParserFactory()

    @Test
    fun `PGS is left raw for the text renderer`() {
        assertFalse(factory.supportsFormat(format(MimeTypes.APPLICATION_PGS)))
    }

    @Test
    fun `other subtitle formats are still parsed during extraction`() {
        assertTrue(factory.supportsFormat(format(MimeTypes.APPLICATION_SUBRIP)))
        assertTrue(factory.supportsFormat(format(MimeTypes.TEXT_SSA)))
        assertTrue(factory.supportsFormat(format(MimeTypes.APPLICATION_DVBSUBS)))
    }

    @Test
    fun `a text renderer with decodeRawPgs accepts the raw PGS the factory leaves unparsed`() {
        val renderer = TextRenderer({ }, null).apply { decodeRawPgs() }
        renderer.enableWith(format(MimeTypes.APPLICATION_PGS))
        renderer.disable()
    }

    @Test
    fun `a text renderer without decodeRawPgs rejects raw PGS`() {
        val renderer = TextRenderer({ }, null)
        assertThrows(IllegalStateException::class.java) {
            renderer.enableWith(format(MimeTypes.APPLICATION_PGS))
        }
    }

    private fun TextRenderer.enableWith(format: Format) {
        init(0, PlayerId.UNSET, Clock.DEFAULT)
        enable(
            RendererConfiguration.DEFAULT,
            arrayOf(format),
            EmptySampleStream,
            /* positionUs= */ 0,
            /* joining= */ false,
            /* mayRenderStartOfStream= */ true,
            /* startPositionUs= */ 0,
            /* offsetUs= */ 0,
            MediaSource.MediaPeriodId(Any()),
        )
    }

    private object EmptySampleStream : SampleStream {
        override fun isReady(): Boolean = true
        override fun maybeThrowError() = Unit
        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int =
            C.RESULT_NOTHING_READ
        override fun skipData(positionUs: Long): Int = 0
    }

    private fun format(mimeType: String): Format =
        Format.Builder().setSampleMimeType(mimeType).build()
}
