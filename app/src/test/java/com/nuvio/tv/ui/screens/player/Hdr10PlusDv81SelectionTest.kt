package com.nuvio.tv.ui.screens.player

import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.nuvio.tv.core.player.Hdr10PlusConversionException
import com.nuvio.tv.core.player.Hdr10PlusPromotedFormatMarker
import com.nuvio.tv.data.local.Dv7HandlingMode
import com.nuvio.tv.data.local.Hdr10PlusToDv81Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@UnstableApi
class Hdr10PlusDv81SelectionTest {

    private val generation = 42L

    private val promoted = Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
        .setCodecs("dvhe.08.09")
        .setWidth(3840)
        .setHeight(2160)
        .setCustomData(Hdr10PlusPromotedFormatMarker(generation, 1, 60f))
        .build()
    private val plainHevc = Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H265)
        .setCodecs("hvc1.2.4.L153.B0")
        .setWidth(3840)
        .setHeight(2160)
        .build()

    private fun decoder(name: String, mimeType: String = MimeTypes.VIDEO_DOLBY_VISION, codecMimeType: String = mimeType) =
        MediaCodecInfo.newInstance(name, mimeType, codecMimeType, null, true, false, true, false, false)

    // Decoder A supports 4K60 non-tunneled; decoder B only exists tunneled and reaches 30 fps.
    private val decoderA = decoder("c2.vendor.dolby-vision.decoder", codecMimeType = "video/dv_hevc")
    private val decoderB = decoder("c2.vendor.dolby-vision.decoder.tunneled")
    private val hevcDecoder = decoder("c2.vendor.hevc.decoder", mimeType = MimeTypes.VIDEO_H265)

    private val maxFps = mapOf(decoderA.name to 60f, decoderB.name to 30f)
    private val fakePromotable: (MediaCodecInfo, Format) -> Boolean = { info, probe ->
        info.mimeType == MimeTypes.VIDEO_DOLBY_VISION && probe.frameRate > 0f && probe.frameRate <= (maxFps[info.name] ?: 0f)
    }
    private val queries = mutableListOf<Triple<String, Boolean, Boolean>>()
    private val baseSelector = MediaCodecSelector { mimeType, secure, tunneling ->
        queries += Triple(mimeType, secure, tunneling)
        when (mimeType) {
            MimeTypes.VIDEO_DOLBY_VISION -> if (tunneling) listOf(decoderB) else listOf(decoderB, decoderA)
            MimeTypes.VIDEO_H265 -> listOf(hevcDecoder)
            else -> emptyList()
        }
    }

    @Test
    fun `DV-only selector blocks every other MIME type and filters on the probe frame rate`() {
        val marker = Hdr10PlusDv81DecoderSelection.markerOf(promoted)!!
        val probe = marker.probeFormat(promoted)
        assertEquals(60f, probe.frameRate, 0f)
        val selector = Hdr10PlusDv81DecoderSelection.dvOnlySelector(probe, baseSelector, fakePromotable)

        assertTrue(selector.getDecoderInfos(MimeTypes.VIDEO_H265, false, false).isEmpty())
        assertTrue(selector.getDecoderInfos(MimeTypes.VIDEO_H264, false, false).isEmpty())
        // Only the HEVC/H.264 queries are short-circuited: the base selector never sees them.
        assertTrue(queries.none { it.first != MimeTypes.VIDEO_DOLBY_VISION })

        // 4K60: decoder B (30 fps) is never selected, decoder A keeps its OEM codec MIME alias.
        val nonTunneled = selector.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
        assertEquals(listOf(decoderA), nonTunneled)
        assertEquals("video/dv_hevc", nonTunneled.single().codecMimeType)
        // Tunneled: no DV decoder qualifies, so Media3 reports TUNNELING_NOT_SUPPORTED.
        assertTrue(selector.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, true).isEmpty())
        assertEquals(Triple(MimeTypes.VIDEO_DOLBY_VISION, false, true), queries.last())
    }

    @Test
    fun `frame rate is never published on the promoted format`() {
        assertEquals(Format.NO_VALUE.toFloat(), promoted.frameRate, 0f)
        val marker = Hdr10PlusDv81DecoderSelection.markerOf(promoted)!!
        assertEquals(60f, marker.probeFormat(promoted).frameRate, 0f)
        assertNull(Hdr10PlusDv81DecoderSelection.markerOf(plainHevc))
    }

    @Test
    fun `codec reuse never crosses the promoted boundary in either direction`() {
        assertEquals(false, Hdr10PlusDv81DecoderSelection.reuseAllowed(decoderA, plainHevc, promoted, fakePromotable))
        assertEquals(false, Hdr10PlusDv81DecoderSelection.reuseAllowed(decoderA, promoted, plainHevc, fakePromotable))
        assertNull(Hdr10PlusDv81DecoderSelection.reuseAllowed(hevcDecoder, plainHevc, plainHevc, fakePromotable))
        // Both promoted: only on a promotable Dolby Vision decoder.
        assertNull(Hdr10PlusDv81DecoderSelection.reuseAllowed(decoderA, promoted, promoted, fakePromotable))
        assertEquals(false, Hdr10PlusDv81DecoderSelection.reuseAllowed(decoderB, promoted, promoted, fakePromotable))
        assertEquals(false, Hdr10PlusDv81DecoderSelection.reuseAllowed(hevcDecoder, promoted, promoted) { _, _ -> true })

        val refused = Hdr10PlusDv81DecoderSelection.refusedReuse(decoderA, plainHevc, promoted)
        assertEquals(DecoderReuseEvaluation.REUSE_RESULT_NO, refused.result)
        assertEquals(DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE, refused.discardReasons)
        assertEquals(4, DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE)
    }

    @Test
    fun `pre-check requires a DV display and a non-tunneled promotable decoder`() {
        val probe = Hdr10PlusDv81DecoderSelection.markerOf(promoted)!!.probeFormat(promoted)
        val ok = Hdr10PlusDv81DecoderSelection.preCheck(probe, { true }, baseSelector, fakePromotable)
        assertTrue(ok.supported)
        assertEquals(decoderA.name, ok.decoderName)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, ok.decoderMimeType)
        assertEquals("video/dv_hevc", ok.decoderCodecMimeType)
        assertEquals(Triple(MimeTypes.VIDEO_DOLBY_VISION, false, false), queries.last())

        assertFalse(Hdr10PlusDv81DecoderSelection.preCheck(probe, { false }, baseSelector, fakePromotable).supported)

        val tooFast = Hdr10PlusDv81DecoderSelection.markerOf(promoted)!!.copy(verifiedFrameRate = 120f).probeFormat(promoted)
        val failed = Hdr10PlusDv81DecoderSelection.preCheck(tooFast, { true }, baseSelector, fakePromotable)
        assertFalse(failed.supported)
        assertEquals(decoderB.name, failed.decoderName)
        assertNotNull(failed.reason)

        val empty = Hdr10PlusDv81DecoderSelection.preCheck(probe, { true }, MediaCodecSelector { _, _, _ -> emptyList() }, fakePromotable)
        assertFalse(empty.supported)
        assertEquals("no Dolby Vision decoder", empty.reason)

        val queryFailure = MediaCodecUtil.DecoderQueryException::class.java
            .getDeclaredConstructor(Throwable::class.java)
            .apply { isAccessible = true }
            .newInstance(IllegalStateException("codec list")) as MediaCodecUtil.DecoderQueryException
        val throwing = Hdr10PlusDv81DecoderSelection.preCheck(probe, { true }, MediaCodecSelector { _, _, _ -> throw queryFailure }, fakePromotable)
        assertFalse(throwing.supported)
        assertTrue(throwing.reason!!.startsWith("decoder query failed"))
    }

    @Test
    fun `real predicate needs a DV decoder that advertises DvheSt`() {
        val probe = Hdr10PlusDv81DecoderSelection.markerOf(promoted)!!.probeFormat(promoted)
        // No capabilities at all: never promotable, failure reported as a missing profile.
        assertFalse(Hdr10PlusDv81DecoderSelection.isPromotableDvDecoder(decoderA, probe))
        assertEquals("no DvheSt (Profile 8) profile", Hdr10PlusDv81DecoderSelection.describeFailure(decoderA, probe))
        assertFalse(Hdr10PlusDv81DecoderSelection.isPromotableDvDecoder(hevcDecoder, probe))

        val capabilities = CodecCapabilities()
        capabilities.profileLevels = arrayOf(
            CodecProfileLevel().apply {
                profile = Hdr10PlusDv81DecoderSelection.DOLBY_VISION_PROFILE_DVHE_ST
                level = 0x100
            }
        )
        val withProfile = MediaCodecInfo.newInstance(
            "OMX.RTK.video.decoder", MimeTypes.VIDEO_DOLBY_VISION, "video/dv_hevc", capabilities,
            true, false, true, false, false
        )
        assertTrue(Hdr10PlusDv81DecoderSelection.advertisesDvheSt(withProfile))
        // Size and rate cannot be verified without video capabilities: still refused.
        assertFalse(Hdr10PlusDv81DecoderSelection.isPromotableDvDecoder(withProfile, probe))
    }

    @Test
    fun `arming follows mode, disarm, strip DV and the AUTO display rule`() {
        fun arm(
            mode: Hdr10PlusToDv81Mode = Hdr10PlusToDv81Mode.AUTO,
            disarmed: Boolean = false,
            dv7: Dv7HandlingMode = Dv7HandlingMode.AUTO,
            capsKnown: Boolean = true,
            displayDv: Boolean = true,
            hdr10Plus: Boolean = false,
            dvheSt: Boolean = true,
            api: Int = 30,
        ) = Hdr10PlusDv81Playback.evaluateArming(mode, disarmed, dv7, capsKnown, displayDv, hdr10Plus, dvheSt, api).armed

        assertTrue(arm())
        assertFalse(arm(mode = Hdr10PlusToDv81Mode.OFF))
        assertFalse(arm(disarmed = true))
        assertFalse(arm(dv7 = Dv7HandlingMode.STRIP_DV))
        assertFalse(arm(capsKnown = false))
        assertFalse(arm(displayDv = false))
        assertFalse(arm(dvheSt = false))
        assertFalse(arm(api = 28))
        assertFalse(arm(hdr10Plus = true))
        assertTrue(arm(mode = Hdr10PlusToDv81Mode.ON, hdr10Plus = true, api = 28))
        assertFalse(arm(mode = Hdr10PlusToDv81Mode.ON, displayDv = false))
        // Independent of libdovi / DV7 conversion modes.
        assertTrue(arm(dv7 = Dv7HandlingMode.HDR10_BASE_LAYER))
        assertTrue(arm(dv7 = Dv7HandlingMode.OFF))
    }

    @Test
    fun `circuit breaker attribution`() {
        val conversion = Hdr10PlusConversionException("late SPS change", null, generation, 1)
        val staleConversion = Hdr10PlusConversionException("late SPS change", null, generation - 1, 1)

        // Parsing / IO / unspecified errors only count with the conversion exception of this session.
        assertNotNull(Hdr10PlusDv81Playback.attribute(sourceError(conversion, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED), generation))
        assertNull(Hdr10PlusDv81Playback.attribute(sourceError(staleConversion, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED), generation))
        assertNull(Hdr10PlusDv81Playback.attribute(sourceError(IOException("x"), PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED), generation))
        assertNotNull(Hdr10PlusDv81Playback.attribute(sourceError(IOException("wrapped", conversion), PlaybackException.ERROR_CODE_IO_UNSPECIFIED), generation))
        assertNull(Hdr10PlusDv81Playback.attribute(sourceError(IOException("x"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED), generation))
        assertNull(Hdr10PlusDv81Playback.attribute(PlaybackException("x", null, PlaybackException.ERROR_CODE_UNSPECIFIED), generation))
        assertNotNull(Hdr10PlusDv81Playback.attribute(PlaybackException("x", conversion, PlaybackException.ERROR_CODE_UNSPECIFIED), generation))

        // Decoder failures count through the renderer format marker, even without codec info.
        for (code in listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )) {
            assertNotNull("$code", Hdr10PlusDv81Playback.attribute(rendererError(promoted, code), generation))
            assertNull("$code other session", Hdr10PlusDv81Playback.attribute(rendererError(promoted, code), generation + 1))
            assertNull("$code plain HEVC", Hdr10PlusDv81Playback.attribute(rendererError(plainHevc, code), generation))
        }
        // Reclaimed resources and runtime checks never count without the conversion exception.
        assertNull(Hdr10PlusDv81Playback.attribute(rendererError(promoted, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED), generation))
        assertNull(Hdr10PlusDv81Playback.attribute(rendererError(promoted, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK), generation))
        assertEquals(4006, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED)
        assertEquals(1004, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
        assertEquals(2000, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        assertEquals(3001, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
    }

    @Test
    fun `rebuild position prefers the playback position then the pending seek`() {
        assertEquals(5_000L, Hdr10PlusDv81Playback.effectivePositionMs(5_000L, 3_000L))
        assertEquals(3_000L, Hdr10PlusDv81Playback.effectivePositionMs(0L, 3_000L))
        assertEquals(0L, Hdr10PlusDv81Playback.effectivePositionMs(0L, null))
        assertEquals(0L, Hdr10PlusDv81Playback.effectivePositionMs(-1L, null))
    }

    @Test
    fun `stream info and HDR type labels`() {
        assertEquals(
            "HDR10+ → Profile 8.1 (L1 · HistogramPlus) · CMv2.9",
            Hdr10PlusDv81Playback.streamInfoLabel(true, MimeTypes.VIDEO_DOLBY_VISION)
        )
        assertNull(Hdr10PlusDv81Playback.streamInfoLabel(true, MimeTypes.VIDEO_H265))
        assertNull(Hdr10PlusDv81Playback.streamInfoLabel(false, MimeTypes.VIDEO_DOLBY_VISION))

        assertEquals(
            Hdr10PlusDv81Playback.HDR_TYPE_LABEL,
            friendlyVideoHdrType(MimeTypes.VIDEO_DOLBY_VISION, C.COLOR_TRANSFER_ST2084, "DV81_LIBDOVI", false, hdr10PlusToDv81Promoted = true)
        )
        assertEquals(
            Hdr10PlusDv81Playback.HDR_TYPE_LABEL,
            friendlyVideoHdrType(MimeTypes.VIDEO_DOLBY_VISION, C.COLOR_TRANSFER_ST2084, "HDR10_BASE_LAYER", false, hdr10PlusToDv81Promoted = true)
        )
        assertEquals("HDR10", friendlyVideoHdrType(MimeTypes.VIDEO_DOLBY_VISION, C.COLOR_TRANSFER_ST2084, "DV81_LIBDOVI", false))
        assertEquals("HDR10", friendlyVideoHdrType(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, "OFF", false, hdr10PlusToDv81Promoted = true))
    }

    private fun sourceError(cause: IOException, code: Int): PlaybackException =
        ExoPlaybackException.createForSource(cause, code)

    private fun rendererError(format: Format, code: Int): PlaybackException =
        ExoPlaybackException.createForRenderer(
            IllegalStateException("decoder"),
            "MediaCodecVideoRenderer",
            0,
            format,
            C.FORMAT_HANDLED,
            false,
            code
        )
}
