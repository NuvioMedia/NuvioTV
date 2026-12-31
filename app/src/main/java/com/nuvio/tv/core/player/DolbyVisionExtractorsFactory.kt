package com.nuvio.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.TsExtractor
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor as DvMatroskaExtractor
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * App-level Dolby Vision Profile 7 to 8.1 conversion that needs no forked Media3.
 *
 * Media3 replaces MP4/fMP4 NAL lengths with Annex-B start codes before calling
 * [TrackOutput], so MP4, fMP4 and TS all use Annex-B here. The wrapper rewrites the
 * Dolby Vision RPU NAL (type 62) via [DoviBridge], drops the enhancement-layer
 * NAL units, and rewrites the codec string (dvhe.07 becomes dvhe.08).
 *
 * Matroska is special for two reasons:
 * 1. DV7 RPU arrives as BlockAdditional data that stock Media3 discards before
 *    any TrackOutput, so MKV swaps in the vendored
 *    [com.nuvio.tv.core.player.dvmkv.MatroskaExtractor] for RPU transform.
 * 2. That same vendored extractor sniffs the first DTS sample to distinguish
 *    core DTS vs DTS-HD MA / DTS:X (mkvmerge tags every DTS variant as A_DTS;
 *    stock media3 maps that to core DTS with no inspection). The Matroska swap
 *    is therefore unconditional — even when DV conversion is inactive — so
 *    native-DV / policy-OFF boxes still get correct HD audio mime for bitstream.
 *
 * Other transformations, including HDR10+ SEI stripping, can run independently
 * of profile conversion.
 */
@UnstableApi
internal class DolbyVisionExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val config: DolbyVisionConversionConfig,
    private val stripDvRpu: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val inspectDolbyVisionRpu: Boolean = false,
    private val statsGeneration: Long? = null,
    private val inspectSampleRpu: (sample: ByteArray, sampleLen: Int, nalFormat: Int, nalLengthFieldLength: Int) -> DolbyVisionRpuMetadata? = DoviBridge::inspectRpuInVideoSample,
    private val onRpuMetadataDetected: (DolbyVisionRpuMetadata) -> Unit = { metadata ->
        DolbyVisionConversionStats.recordRpuMetadata(metadata, statsGeneration)
    }
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> =
        delegate.createExtractors().map(::wrap).toTypedArray()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>
    ): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders).map(::wrap).toTypedArray()

    private fun wrap(extractor: Extractor): Extractor {
        // Matroska is swapped unconditionally: the vendored extractor carries the
        // DTS-HD MA / DTS:X first-sample sniff. Gating behind DV features meant
        // native-DV boxes (policy OFF — most likely to bitstream) never got the
        // sniff and negotiated core DTS for DTS-HD content. With an inactive
        // config, shouldTransform() is false so non-DV samples pass through.
        if (extractor.javaClass.name == STOCK_MATROSKA_EXTRACTOR) {
            return DvMatroskaExtractor(
                PgsPassthroughSubtitleParserFactory(),
                /* flags= */ 0,
                DolbyVisionMatroskaTransformer(
                    config = config,
                    stripRpuOnly = stripDvRpu && !config.active,
                    stripHdr10PlusSei = stripHdr10PlusSei,
                    zeroDoviLevel5 = zeroDoviLevel5,
                    canInspectRpu = { inspectDolbyVisionRpu },
                    onRpuMetadataDetected = onRpuMetadataDetected,
                    onBlSignalCompatibilityDetected = { id ->
                        DolbyVisionConversionStats.recordBlSignalCompatibilityId(id, statsGeneration)
                    },
                    statsGeneration = statsGeneration,
                )
            )
        }
        val transformRequested = config.active || config.stripProfile8ToHdr10 ||
            stripDvRpu || stripHdr10PlusSei || zeroDoviLevel5
        val isMp4 = extractor is Mp4Extractor || extractor is FragmentedMp4Extractor
        if (!isMp4 && extractor !is TsExtractor) return extractor
        // TS delivers sampleData before format() and does not signal Dolby Vision.
        val inspectRpu = inspectDolbyVisionRpu && isMp4
        if (!transformRequested && !inspectRpu) return extractor
        return DolbyVisionExtractor(
            delegate = extractor,
            config = config,
            stripDvRpu = stripDvRpu,
            stripHdr10PlusSei = stripHdr10PlusSei,
            zeroDoviLevel5 = zeroDoviLevel5,
            inspectDolbyVisionRpu = inspectRpu,
            statsGeneration = statsGeneration,
            inspectSampleRpu = inspectSampleRpu,
            onRpuMetadataDetected = onRpuMetadataDetected
        )
    }

    private companion object {
        const val STOCK_MATROSKA_EXTRACTOR = "androidx.media3.extractor.mkv.MatroskaExtractor"
    }
}

/**
 * Per-playback DV7 to 8.1 conversion diagnostics, fed by the factory/transformer and read
 * by the player diagnostics. Reset per playback alongside the DoviBridge counters.
 */
internal object DolbyVisionConversionStats {
    private val generation = AtomicLong(0)
    private val codecStringRewriteCount = AtomicLong(0)
    @Volatile private var lastSourceProfile: Int? = null
    @Volatile private var lastConversionMode: Int? = null
    @Volatile private var lastRpuMetadata: DolbyVisionRpuMetadata? = null
    @Volatile private var lastBlSignalCompatibilityId: Int? = null

    /**
     * Resets per-playback stats and advances the generation token so any background
     * extractor thread still draining a previous playback cannot overwrite the new one.
     */
    @Synchronized
    fun reset(): Long {
        val nextGeneration = generation.incrementAndGet()
        codecStringRewriteCount.set(0)
        lastSourceProfile = null
        lastConversionMode = null
        lastRpuMetadata = null
        lastBlSignalCompatibilityId = null
        return nextGeneration
    }

    fun currentGeneration(): Long = generation.get()

    private fun isCurrent(expectedGeneration: Long?): Boolean =
        expectedGeneration == null || expectedGeneration == generation.get()

    /** Records the SOURCE DV profile (pre-conversion), e.g. 7. */
    @Synchronized
    fun recordSourceProfile(profile: Int?, expectedGeneration: Long? = null) {
        if (profile != null && isCurrent(expectedGeneration)) {
            lastSourceProfile = profile
        }
    }

    @Synchronized
    fun recordConversionMode(mode: Int, expectedGeneration: Long? = null) {
        if (isCurrent(expectedGeneration)) {
            lastConversionMode = mode
        }
    }

    @Synchronized
    fun recordCodecStringRewrite(expectedGeneration: Long? = null) {
        if (isCurrent(expectedGeneration)) {
            codecStringRewriteCount.incrementAndGet()
        }
    }

    @Synchronized
    fun recordRpuMetadata(metadata: DolbyVisionRpuMetadata?, expectedGeneration: Long? = null) {
        if (metadata != null && isCurrent(expectedGeneration)) {
            lastRpuMetadata = metadata
        }
    }

    @Synchronized
    fun recordBlSignalCompatibilityId(id: Int?, expectedGeneration: Long? = null) {
        if (id != null && id > 0 && isCurrent(expectedGeneration)) {
            lastBlSignalCompatibilityId = id
        }
    }

    fun getCodecStringRewriteCount(): Long = codecStringRewriteCount.get()
    fun getLastSourceProfile(): Int? = lastSourceProfile
    fun getLastSelectedConversionMode(): Int? = lastConversionMode
    fun getLastRpuMetadata(): DolbyVisionRpuMetadata? = lastRpuMetadata
    fun getLastBlSignalCompatibilityId(): Int? = lastBlSignalCompatibilityId
}

/**
 * Drives the per-stream conversion decision. Mirrors the auto-pick used by the
 * extractor hook installer: profile-7 default = mode 1 (ToMel); profile-7 with
 * preserve-mapping = mode 5 (8.1 preserve); profile 5 = mode 3; a [forcedMode]
 * in 0..4 overrides all of it.
 */
internal data class DolbyVisionConversionConfig(
    val active: Boolean,
    val forcedMode: Int = -1,
    val preserveMapping: Boolean = false,
    val dv5Enabled: Boolean = false,
    /** True when the user explicitly chose "Convert to DV8.1" (not AUTO). */
    val manualDv81: Boolean = false,
    /** Fire TV AUTO can strip Profile 8 while still converting Profile 7. */
    val stripProfile8ToHdr10: Boolean = false
) {
    /** Manual mode-2 default with per-RPU fallback to mode 1 (not for AUTO / forced). */
    val allowMode2Fallback: Boolean get() = manualDv81 && forcedMode !in 0..4

    /**
     * DV5 via the toggle is signal-only (codec rewritten to 8.1, profile-5 RPU kept). A
     * libdovi RPU rewrite runs only when a mode is forced in Advanced, OR when the user
     * explicitly chose Convert to DV8.1 with DV5 enabled. DV7 always converts.
     */
    val convertDv5Rpu: Boolean get() = forcedMode in 0..4 || (dv5Enabled && manualDv81)

    fun shouldStripDv(profile: Int?, stripDvRpu: Boolean): Boolean =
        stripDvRpu || (stripProfile8ToHdr10 && profile == 8)

    fun strippedCodecs(codecs: String?, profile: Int?, stripDvRpu: Boolean): String? {
        if (!shouldStripDv(profile, stripDvRpu) || codecs.isNullOrBlank()) return null
        val trimmed = codecs.trim()
        return Regex("(?i)^(dvhe|dvh1)\\.[0-9]+\\.[0-9]+")
            .replace(trimmed) { "hvc1.2.4.L153.B0" }
            .takeIf { it != trimmed }
    }

    /** True when a track of [profile] should be converted. */
    fun shouldConvert(profile: Int?): Boolean {
        if (!active) return false
        return when (profile) {
            7 -> true
            // DV5 is already single-layer; only convert it when the user explicitly chose
            // Convert to DV8.1. AUTO leaves DV5 alone (converting it breaks colors).
            5 -> dv5Enabled && manualDv81
            else -> false
        }
    }

    /** libdovi conversion mode to use for [profile]. */
    fun conversionMode(profile: Int?): Int {
        if (forcedMode in 0..4) return forcedMode
        return when {
            (profile == 7 || profile == null) && preserveMapping -> 5
            profile == 5 -> 3
            manualDv81 -> 2 // manual Convert to DV8.1 prefers mode 2 (falls back to 1)
            else -> 1       // AUTO convert stays on mode 1
        }
    }
}

/** Wraps an [Extractor] to inject a DV-rewriting [ExtractorOutput]. */
@UnstableApi
private class DolbyVisionExtractor(
    private val delegate: Extractor,
    private val config: DolbyVisionConversionConfig,
    private val stripDvRpu: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val inspectDolbyVisionRpu: Boolean = false,
    private val statsGeneration: Long? = null,
    private val inspectSampleRpu: (sample: ByteArray, sampleLen: Int, nalFormat: Int, nalLengthFieldLength: Int) -> DolbyVisionRpuMetadata?,
    private val onRpuMetadataDetected: (DolbyVisionRpuMetadata) -> Unit
) : Extractor {

    private var extractorOutput: DolbyVisionExtractorOutput? = null

    override fun init(output: ExtractorOutput) {
        val wrapped = DolbyVisionExtractorOutput(
            delegate = output,
            config = config,
            stripDvRpu = stripDvRpu,
            stripHdr10PlusSei = stripHdr10PlusSei,
            zeroDoviLevel5 = zeroDoviLevel5,
            inspectDolbyVisionRpu = inspectDolbyVisionRpu,
            statsGeneration = statsGeneration,
            inspectSampleRpu = inspectSampleRpu,
            onRpuMetadataDetected = onRpuMetadataDetected
        )
        extractorOutput = wrapped
        delegate.init(wrapped)
    }

    @Throws(IOException::class)
    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun getSniffFailureDetails(): List<SniffFailure> = delegate.sniffFailureDetails

    @Throws(IOException::class)
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) {
        extractorOutput?.onSeek()
        delegate.seek(position, timeUs)
    }

    override fun release() = delegate.release()

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
}

/** Wraps an [ExtractorOutput] to swap video [TrackOutput]s for DV-rewriting ones. */
@UnstableApi
private class DolbyVisionExtractorOutput(
    private val delegate: ExtractorOutput,
    private val config: DolbyVisionConversionConfig,
    private val stripDvRpu: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val inspectDolbyVisionRpu: Boolean = false,
    private val statsGeneration: Long? = null,
    private val inspectSampleRpu: (sample: ByteArray, sampleLen: Int, nalFormat: Int, nalLengthFieldLength: Int) -> DolbyVisionRpuMetadata?,
    private val onRpuMetadataDetected: (DolbyVisionRpuMetadata) -> Unit
) : ExtractorOutput {

    private val videoTracks = mutableListOf<NativeOptimizedVideoTrackOutput>()

    override fun track(id: Int, type: Int): TrackOutput {
        val track = delegate.track(id, type)
        return if (type == C.TRACK_TYPE_VIDEO) {
            NativeOptimizedVideoTrackOutput(
                delegate = track,
                config = config,
                stripDvRpu = stripDvRpu,
                stripHdr10PlusSei = stripHdr10PlusSei,
                zeroDoviLevel5 = zeroDoviLevel5,
                inspectDolbyVisionRpu = inspectDolbyVisionRpu,
                statsGeneration = statsGeneration,
                inspectSampleRpu = inspectSampleRpu,
                onRpuMetadataDetected = onRpuMetadataDetected
            ).also { videoTracks += it }
        } else {
            track
        }
    }

    fun onSeek() {
        videoTracks.forEach { it.onSeek() }
    }

    override fun endTracks() = delegate.endTracks()

    override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)
}

@UnstableApi
private class NativeOptimizedVideoTrackOutput(
    private val delegate: TrackOutput,
    private val config: DolbyVisionConversionConfig,
    private val stripDvRpu: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val inspectDolbyVisionRpu: Boolean = false,
    private val statsGeneration: Long? = null,
    private val inspectSampleRpu: (sample: ByteArray, sampleLen: Int, nalFormat: Int, nalLengthFieldLength: Int) -> DolbyVisionRpuMetadata?,
    private val onRpuMetadataDetected: (DolbyVisionRpuMetadata) -> Unit
) : TrackOutput {

    private var pendingBuf = ByteArray(0)
    private var pendingLen = 0
    private var observeBuf = ByteArray(0)
    private var observeLen = 0
    private var observeOverflow = false
    private var inputScratch = ByteArray(0)
    private val scratch = ParsableByteArray()

    private var converting = false
    private var rewriteSamples = false
    private var shouldStripDovi = false
    private var shouldStripHdr10Plus = false
    private var shouldZeroL5 = false
    private var shouldProcess = false
    private var bufferUntilFormat = stripHdr10PlusSei
    private var shouldInspectRpu = false
    private var rpuInspectionFinalized = false
    private var detectedRpuMetadata: DolbyVisionRpuMetadata? = null
    private var rpuInspectSamplesChecked = 0
    private var melSamplesSeen = 0
    private var profile: Int? = null

    fun onSeek() {
        pendingLen = 0
        observeLen = 0
        observeOverflow = false
    }

    private fun ensurePendingCapacity(extra: Int) {
        val need = pendingLen + extra
        if (pendingBuf.size < need) {
            var newSize = if (pendingBuf.isEmpty()) 16 * 1024 else pendingBuf.size
            while (newSize < need) newSize = newSize shl 1
            pendingBuf = pendingBuf.copyOf(newSize)
        }
    }

    private fun appendObserveBytes(src: ByteArray, offset: Int, length: Int) {
        if (observeOverflow || length <= 0) return
        val need = observeLen + length
        if (need > MAX_OBSERVE_SAMPLE_BYTES) {
            observeOverflow = true
            observeLen = 0
            return
        }
        if (observeBuf.size < need) {
            var newSize = if (observeBuf.isEmpty()) 16 * 1024 else observeBuf.size
            while (newSize < need) newSize = newSize shl 1
            observeBuf = observeBuf.copyOf(minOf(newSize, MAX_OBSERVE_SAMPLE_BYTES))
        }
        System.arraycopy(src, offset, observeBuf, observeLen, length)
        observeLen += length
    }

    private fun releaseObserverBuffers() {
        observeLen = 0
        observeOverflow = false
        if (observeBuf.isNotEmpty()) observeBuf = ByteArray(0)
        if (!shouldProcess) {
            if (inputScratch.isNotEmpty()) inputScratch = ByteArray(0)
            scratch.reset(ByteArray(0))
        }
    }

    private fun inspectObservedSample(sampleBuf: ByteArray, sampleEnd: Int) {
        if (!shouldInspectRpu || rpuInspectionFinalized || sampleEnd <= 0) return
        val metadata = inspectSampleRpu(sampleBuf, sampleEnd, NAL_FORMAT_ANNEX_B, 4)
        rpuInspectSamplesChecked++
        if (metadata != null) {
            val previous = detectedRpuMetadata
            val upgraded = previous == null ||
                (previous.enhancementLayer != DolbyVisionEnhancementLayer.FEL &&
                    metadata.enhancementLayer == DolbyVisionEnhancementLayer.FEL) ||
                (previous.cmVersion == null && metadata.cmVersion != null)
            if (upgraded) {
                detectedRpuMetadata = metadata
                onRpuMetadataDetected(metadata)
            }

            val isMelCandidate = metadata.profile == 7 &&
                metadata.enhancementLayer == DolbyVisionEnhancementLayer.MEL
            if (isMelCandidate) {
                melSamplesSeen++
                if (melSamplesSeen >= MEL_CONFIRM_SAMPLE_LIMIT) {
                    rpuInspectionFinalized = true
                    shouldInspectRpu = false
                }
            } else {
                rpuInspectionFinalized = true
                shouldInspectRpu = false
            }
        }
        if (rpuInspectSamplesChecked >= RPU_INSPECT_SAMPLE_LIMIT) {
            shouldInspectRpu = false
        }
    }

    private fun ensureInputScratch(size: Int) {
        if (inputScratch.size < size) {
            var newSize = if (inputScratch.isEmpty()) 16 * 1024 else inputScratch.size
            while (newSize < size) newSize = newSize shl 1
            inputScratch = ByteArray(newSize)
        }
    }

    override fun durationUs(durationUs: Long) = delegate.durationUs(durationUs)

    override fun format(format: Format) {
        profile = parseDvProfile(format.codecs)
        converting = config.active && config.shouldConvert(profile)

        val strippedCodecs = config.strippedCodecs(format.codecs, profile, stripDvRpu)
        shouldStripDovi = strippedCodecs != null
        val codecsToUse = strippedCodecs ?: if (converting) rewriteDvCodecString(format.codecs) else format.codecs

        var outFormat = format
        if (converting) {
            DolbyVisionConversionStats.recordSourceProfile(profile, statsGeneration)
            DolbyVisionConversionStats.recordConversionMode(config.conversionMode(profile), statsGeneration)
        }
        if (codecsToUse != null && codecsToUse != format.codecs) {
            outFormat = format.buildUpon().setCodecs(codecsToUse).build()
            if (converting && strippedCodecs == null) {
                DolbyVisionConversionStats.recordCodecStringRewrite(statsGeneration)
            }
        }
        if (shouldStripDovi) {
            outFormat = outFormat.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).build()
        }

        val lowerCodecs = format.codecs?.trim()?.lowercase()
        val isNonHevcDv = lowerCodecs != null && (
            lowerCodecs.startsWith("dav1.") ||
                lowerCodecs.startsWith("av01.") ||
                lowerCodecs.startsWith("dvav.") ||
                lowerCodecs.startsWith("dva1.")
            )
        val isHevcDv = !isNonHevcDv && (
            lowerCodecs?.startsWith("dvhe.") == true ||
                lowerCodecs?.startsWith("dvh1.") == true ||
                format.sampleMimeType.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true)
            )
        rewriteSamples = converting && !(profile == 5 && !config.convertDv5Rpu)
        shouldZeroL5 = zeroDoviLevel5 && isHevcDv && !shouldStripDovi

        shouldStripHdr10Plus = stripHdr10PlusSei && (isHevcDv || format.sampleMimeType == MimeTypes.VIDEO_H265)
        shouldProcess = rewriteSamples || shouldStripDovi || shouldStripHdr10Plus || shouldZeroL5
        shouldInspectRpu = inspectDolbyVisionRpu &&
            isHevcDv &&
            !rpuInspectionFinalized &&
            rpuInspectSamplesChecked < RPU_INSPECT_SAMPLE_LIMIT
        observeLen = 0
        observeOverflow = false
        bufferUntilFormat = false
        if (!shouldProcess) flushPending()
        delegate.format(outFormat)
    }

    private fun flushPending() {
        if (pendingLen > 0) {
            scratch.reset(pendingBuf, pendingLen)
            delegate.sampleData(scratch, pendingLen)
            pendingLen = 0
        }
        if (!bufferUntilFormat && pendingBuf.isNotEmpty()) {
            // Both references can retain the entire pre-format buffer on pass-through tracks.
            pendingBuf = ByteArray(0)
            scratch.reset(pendingBuf)
        }
    }

    @Throws(IOException::class)
    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int
    ): Int {
        // A direct read must never overtake bytes queued by the ParsableByteArray overload.
        if (bufferUntilFormat) {
            bufferUntilFormat = false
            flushPending()
        }
        if (!shouldProcess) {
            if (!shouldInspectRpu || sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)
            }
            // Side-observer mode: forward main sample bytes immediately untouched so CENC
            // encryption metadata and sample boundaries remain completely unaltered.
            ensureInputScratch(length)
            val read = input.read(inputScratch, 0, length)
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                throw EOFException()
            }
            if (read <= 0) return read
            appendObserveBytes(inputScratch, 0, read)
            scratch.reset(inputScratch, read)
            delegate.sampleData(scratch, read, sampleDataPart)
            return read
        }
        ensureInputScratch(length)
        val read = input.read(inputScratch, 0, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        if (read <= 0) return read
        if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
            ensurePendingCapacity(read)
            System.arraycopy(inputScratch, 0, pendingBuf, pendingLen, read)
            pendingLen += read
        } else {
            scratch.reset(inputScratch, read)
            delegate.sampleData(scratch, read, sampleDataPart)
        }
        return read
    }

    override fun sampleData(
        data: ParsableByteArray,
        length: Int,
        sampleDataPart: Int
    ) {
        // TsExtractor can deliver the first packet, including SEI, before format().
        if (bufferUntilFormat && (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN ||
                length > MAX_OBSERVE_SAMPLE_BYTES - pendingLen)) {
            bufferUntilFormat = false
            flushPending()
        }
        if (!shouldProcess && !bufferUntilFormat) {
            if (shouldInspectRpu && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN && length > 0) {
                val startPos = data.position
                val available = (data.limit() - startPos).coerceAtLeast(0)
                val toCopy = minOf(length, available)
                if (toCopy > 0) {
                    appendObserveBytes(data.data, startPos, toCopy)
                }
            }
            delegate.sampleData(data, length, sampleDataPart)
            return
        }
        if (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN || length <= 0) {
            delegate.sampleData(data, length, sampleDataPart)
            return
        }
        ensurePendingCapacity(length)
        data.readBytes(pendingBuf, pendingLen, length)
        pendingLen += length
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?
    ) {
        if (!shouldProcess) {
            if (bufferUntilFormat) flushPending()
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            if (shouldInspectRpu) {
                if (!observeOverflow && observeLen > 0) {
                    val carrySize = offset.coerceIn(0, observeLen)
                    val sampleEnd = observeLen - carrySize
                    inspectObservedSample(observeBuf, sampleEnd)
                    if (carrySize > 0 && shouldInspectRpu) {
                        System.arraycopy(observeBuf, sampleEnd, observeBuf, 0, carrySize)
                        observeLen = carrySize
                    } else {
                        observeLen = 0
                    }
                } else {
                    observeLen = 0
                    observeOverflow = false
                    rpuInspectSamplesChecked++
                    if (rpuInspectSamplesChecked >= RPU_INSPECT_SAMPLE_LIMIT) {
                        shouldInspectRpu = false
                    }
                }
                if (!shouldInspectRpu) {
                    releaseObserverBuffers()
                }
            }
            return
        }

        val carrySize = offset.coerceIn(0, pendingLen)
        if (carrySize == pendingLen) {
            // After an early flush the delegate may already hold part of the next sample.
            delegate.sampleMetadata(timeUs, flags, size, offset - carrySize, cryptoData)
            return
        }

        val sampleEnd = pendingLen - carrySize

        // CENC subsample sizes describe the original bytes, including separately forwarded encryption data.
        val encrypted = cryptoData != null || flags and C.BUFFER_FLAG_ENCRYPTED != 0
        var written = 0
        val canRewrite = !encrypted && size in 1..sampleEnd
        if (canRewrite) {
            // TS may leave non-sample NALs between frames. Only process [end - size, end).
            if (size < sampleEnd) {
                System.arraycopy(pendingBuf, sampleEnd - size, pendingBuf, 0, size)
            }
            if (shouldInspectRpu) inspectObservedSample(pendingBuf, size)
            // Input is now in pendingBuf. Reuse this track's read buffer for the native output.
            ensureInputScratch(size)
            written = processSample(size)
            if (written < 0) {
                ensureInputScratch(-written)
                written = processSample(size)
            }
        }

        val outputLen = when {
            written > 0 -> written
            canRewrite -> size
            else -> sampleEnd
        }
        scratch.reset(if (written > 0) inputScratch else pendingBuf, outputLen)
        delegate.sampleData(scratch, outputLen)
        delegate.sampleMetadata(timeUs, flags, if (written > 0) written else size, 0, cryptoData)

        if (carrySize > 0) {
            System.arraycopy(pendingBuf, sampleEnd, pendingBuf, 0, carrySize)
        }
        pendingLen = carrySize
    }

    private fun processSample(sampleEnd: Int): Int =
        DoviBridge.processVideoSampleNonAllocating(
            sample = pendingBuf,
            sampleLen = sampleEnd,
            outBuffer = inputScratch,
            nalFormat = NAL_FORMAT_ANNEX_B,
            nalLengthFieldLength = 4,
            convertDovi = rewriteSamples,
            doviMode = if (converting) config.conversionMode(profile) else 1,
            doviProfile = profile ?: -1,
            stripDoviRpu = shouldStripDovi,
            stripHdr10Plus = shouldStripHdr10Plus,
            zeroDoviLevel5 = shouldZeroL5
        )

    private companion object {
        const val NAL_FORMAT_ANNEX_B = 0
        const val RPU_INSPECT_SAMPLE_LIMIT = 5
        const val MEL_CONFIRM_SAMPLE_LIMIT = 3
        const val MAX_OBSERVE_SAMPLE_BYTES = 4 * 1024 * 1024
        fun parseDvProfile(codecs: String?): Int? {
            if (codecs.isNullOrBlank()) return null
            val m = Regex("^(?:dvhe|dvav|dvh1|dva1)\\.(\\d+)\\.")
                .find(codecs.trim().lowercase()) ?: return null
            return m.groupValues[1].toIntOrNull()
        }

        fun rewriteDvCodecString(codecs: String?): String? {
            if (codecs.isNullOrBlank()) return null
            return Regex("(?i)(dvhe|dvav|dvh1|dva1)\\.0[57]\\.")
                .replace(codecs) { mr -> "${mr.groupValues[1]}.08." }
        }
    }
}
