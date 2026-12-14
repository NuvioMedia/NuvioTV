package com.nuvio.tv.core.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertFalse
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

    private fun format(mimeType: String): Format =
        Format.Builder().setSampleMimeType(mimeType).build()
}
