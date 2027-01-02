package com.nuvio.tv.ui.screens.player

import android.media.MediaCodec
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import com.nuvio.tv.core.player.OMX_DV_ST_DECODER
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor.DolbyVisionPrimer
import java.nio.ByteBuffer

/**
 * Dolby's single-track OMX decoder can stall when a seek starts on a CRA. Send the
 * same track's IDR first, then the original CRA at its original time. Media3 sees
 * only the CRA. Never expose the extra picture to the display or frame counters.
 */
internal class OmxDvPrimingAdapter(
    private val delegate: MediaCodecAdapter,
) : MediaCodecAdapter by delegate {
    private class PendingCra(val bytes: ByteArray, val ptsUs: Long, val flags: Int)

    private var firstInput = true
    private var leadingPictures = false
    private var source: ByteBuffer? = null
    private var primer: ByteArray? = null
    private var pendingCra: PendingCra? = null
    private var primerPtsUs = C.TIME_UNSET
    private var awaitingOutput = false

    /** Called before Media3 flips the input. Only inspect the landing and its leading pictures. */
    fun shouldDiscard(buffer: DecoderInputBuffer, format: Format?, afterSeek: Boolean, tunneling: Boolean): Boolean {
        if (!firstInput && !leadingPictures) return false
        val landing = firstInput
        firstInput = false
        leadingPictures = false
        if (!afterSeek || tunneling || buffer.isEncrypted || !eligible(format)) return false
        val data = buffer.data?.duplicate()?.apply { flip() } ?: return false
        if (!landing) {
            // RASL pictures can reference the missing GOP. Never skip RADL or later pictures.
            leadingPictures = firstSlice(data) in 8..9
            return leadingPictures
        }
        if (!buffer.isKeyFrame || data.isReadOnly || firstSlice(data) != 21) return false
        val idr = (format?.customData as? DolbyVisionPrimer)?.idr
        if (idr == null || idr.size > data.capacity() || firstSlice(ByteBuffer.wrap(idr)) !in 19..20) {
            Log.i(PlayerRuntimeController.TAG, "DV_SEEK: no usable same-track IDR")
            return false
        }
        source = data
        primer = idr
        return false
    }

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        val data = source
        val idr = primer
        source = null
        primer = null
        if (data == null || idr == null || offset != 0 || size != data.remaining() ||
            flags and (MediaCodec.BUFFER_FLAG_END_OF_STREAM or MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
        ) {
            delegate.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
            return
        }

        // Reuse the acquired slot for the IDR. A second input slot may not be available yet.
        val cra = ByteArray(size)
        data.get(cra)
        data.clear()
        data.put(idr)
        primerPtsUs = presentationTimeUs - 1_000L
        delegate.queueInputBuffer(index, 0, idr.size, primerPtsUs, 0)
        pendingCra = PendingCra(cra, presentationTimeUs, flags)
    }

    override fun dequeueInputBufferIndex(): Int {
        val cra = pendingCra ?: return delegate.dequeueInputBufferIndex()
        val index = delegate.dequeueInputBufferIndex()
        if (index < 0) return index
        val input = checkNotNull(delegate.getInputBuffer(index))
        input.clear()
        input.put(cra.bytes)
        delegate.queueInputBuffer(index, 0, cra.bytes.size, cra.ptsUs, cra.flags)
        pendingCra = null
        leadingPictures = true
        awaitingOutput = true
        Log.i(PlayerRuntimeController.TAG, "DV_SEEK: IDR + CRA queued ptsUs=${cra.ptsUs}")
        return delegate.dequeueInputBufferIndex()
    }

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        val index = delegate.dequeueOutputBufferIndex(bufferInfo)
        if (index < 0 || bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return index
        if (primerPtsUs != C.TIME_UNSET && bufferInfo.presentationTimeUs == primerPtsUs) {
            delegate.releaseOutputBuffer(index, false)
            primerPtsUs = C.TIME_UNSET
            return MediaCodec.INFO_TRY_AGAIN_LATER
        }
        if (awaitingOutput) {
            Log.i(PlayerRuntimeController.TAG, "DV_SEEK: IDR + CRA first codec output ptsUs=${bufferInfo.presentationTimeUs}")
            awaitingOutput = false
        }
        return index
    }

    override fun flush() {
        firstInput = true
        leadingPictures = false
        source = null
        primer = null
        pendingCra = null
        primerPtsUs = C.TIME_UNSET
        awaitingOutput = false
        delegate.flush()
    }

    companion object {
        fun factory(base: MediaCodecAdapter.Factory) = MediaCodecAdapter.Factory { config ->
            val codec = base.createAdapter(config)
            if (config.codecInfo.name == OMX_DV_ST_DECODER && config.crypto == null && eligible(config.format)) {
                OmxDvPrimingAdapter(codec)
            } else codec
        }

        private fun eligible(format: Format?) =
            format?.containerMimeType == MimeTypes.VIDEO_MATROSKA &&
                format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION &&
                format.codecs == "dvhe.08.03" && format.drmInitData == null

        // MatroskaExtractor emits four-byte Annex B prefixes. Skip parameter sets, SEI and RPU.
        private fun firstSlice(data: ByteBuffer): Int {
            for (i in 0..data.limit() - 7) {
                if (data[i].toInt() != 0 || data[i + 1].toInt() != 0 ||
                    data[i + 2].toInt() != 0 || data[i + 3].toInt() != 1) continue
                val header = data[i + 4].toInt() and 0xff
                val type = header shr 1
                if (type >= 32) continue
                val temporalIdPlusOne = data[i + 5].toInt()
                if (header and 1 != 0 || temporalIdPlusOne !in 1..7 ||
                    (type in 19..21 && temporalIdPlusOne != 1) ||
                    data[i + 6].toInt() and 0x80 == 0) return -1
                return type
            }
            return -1
        }
    }
}
