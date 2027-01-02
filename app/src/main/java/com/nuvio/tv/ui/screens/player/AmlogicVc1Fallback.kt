package com.nuvio.tv.ui.screens.player

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

// Xiaomi TV Box S (2nd Gen) on Android 14 advertises VC-1 as video/vc1, not Media3's video/wvc1.
internal fun MediaCodecSelector.withAmlogicVc1Fallback(device: String): MediaCodecSelector {
    if (device != "jaws") return this

    return MediaCodecSelector { mimeType, secure, tunneling ->
        val defaults = getDecoderInfos(mimeType, secure, tunneling)
        if (mimeType != MimeTypes.VIDEO_VC1 || defaults.isNotEmpty()) {
            return@MediaCodecSelector defaults
        }

        val alias = try {
            getDecoderInfos("video/vc1", secure, tunneling)
                .firstOrNull { it.name == "c2.amlogic.vc1.decoder" }
        } catch (_: MediaCodecUtil.DecoderQueryException) {
            null
        } ?: return@MediaCodecSelector defaults

        // Match the original track, but configure MediaCodec with the decoder's advertised type.
        listOf(
            MediaCodecInfo.newInstance(
                alias.name, mimeType, alias.codecMimeType, alias.capabilities,
                alias.hardwareAccelerated, alias.softwareOnly, alias.vendor,
                /* forceDisableAdaptive= */ !alias.adaptive, /* forceSecure= */ alias.secure,
            )
        )
    }
}
