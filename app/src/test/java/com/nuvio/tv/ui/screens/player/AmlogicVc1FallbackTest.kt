package com.nuvio.tv.ui.screens.player

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AmlogicVc1FallbackTest {
    private fun decoder(name: String, mime: String) = MediaCodecInfo.newInstance(
        name, mime, mime, null, true, false, true, false, false,
    )

    @Test
    fun otherDevicesKeepOriginalSelector() {
        val selector = MediaCodecSelector { _, _, _ -> emptyList() }
        assertSame(selector, selector.withAmlogicVc1Fallback("other"))
    }

    @Test
    fun preservesNativeVc1AndDoesNotRetryOtherFormats() {
        val native = listOf(decoder("native", MimeTypes.VIDEO_VC1))
        val selector = MediaCodecSelector { mime, _, _ ->
            when (mime) {
                MimeTypes.VIDEO_VC1 -> native
                MimeTypes.VIDEO_H265 -> emptyList()
                else -> error("Unexpected lookup: $mime")
            }
        }.withAmlogicVc1Fallback("jaws")

        assertSame(native, selector.getDecoderInfos(MimeTypes.VIDEO_VC1, false, false))
        assertTrue(selector.getDecoderInfos(MimeTypes.VIDEO_H265, false, false).isEmpty())
    }

    @Test
    fun usesHardwareAliasAndPreservesTrackMime() {
        val hardware = decoder("c2.amlogic.vc1.decoder", "video/vc1")
        val selector = MediaCodecSelector { mime, _, _ ->
            if (mime == "video/vc1") listOf(decoder("other", mime), hardware) else emptyList()
        }.withAmlogicVc1Fallback("jaws")

        val result = selector.getDecoderInfos(MimeTypes.VIDEO_VC1, false, false).single()
        assertEquals(hardware.name, result.name)
        assertEquals(MimeTypes.VIDEO_VC1, result.mimeType)
        assertEquals("video/vc1", result.codecMimeType)
        assertTrue(result.hardwareAccelerated)
    }

    @Test
    fun preservesQueryRequirementsAndIgnoresUnverifiedDecoders() {
        val queries = mutableListOf<String>()
        val selector = MediaCodecSelector { mime, secure, tunneling ->
            assertTrue(secure)
            assertTrue(tunneling)
            queries += mime
            if (mime == "video/vc1") listOf(decoder("c2.amlogic.vc1.decoder.sw", mime)) else emptyList()
        }.withAmlogicVc1Fallback("jaws")

        assertTrue(selector.getDecoderInfos(MimeTypes.VIDEO_VC1, true, true).isEmpty())
        assertEquals(listOf(MimeTypes.VIDEO_VC1, "video/vc1"), queries)
    }
}
