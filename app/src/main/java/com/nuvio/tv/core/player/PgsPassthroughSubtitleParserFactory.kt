package com.nuvio.tv.core.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/**
 * Leaves PGS to the text renderer. Parsed during extraction, every PGS track in the file is
 * decoded and each image re-encoded to PNG on the loading thread, selected or not: a remux with
 * dozens of tracks drops frames while it loads. Passed through raw, only the selected track is
 * decoded, by the text renderer, which needs [decodeRawPgs] for it.
 */
@OptIn(UnstableApi::class)
internal class PgsPassthroughSubtitleParserFactory(
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory()
) : SubtitleParser.Factory {

    override fun supportsFormat(format: Format): Boolean =
        !format.isPgs() && delegate.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format): Int =
        delegate.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser = delegate.create(format)
}

internal fun Format.isPgs(): Boolean = sampleMimeType == MimeTypes.APPLICATION_PGS

/**
 * Lets a text renderer decode the raw PGS that [PgsPassthroughSubtitleParserFactory] leaves
 * unparsed. Every text renderer of a player using that factory needs it: without legacy decoding,
 * a [TextRenderer] throws as soon as a PGS track is selected and playback fails.
 */
@OptIn(UnstableApi::class)
internal fun Renderer.decodeRawPgs() {
    (this as? TextRenderer)?.experimentalSetLegacyDecodingEnabled(true)
}
