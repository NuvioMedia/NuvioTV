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
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor as DvMatroskaExtractor
import com.nuvio.tv.data.local.Dv7FelFallbackMode
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * App-level Dolby Vision Profile 7 to 8.1 conversion that needs no forked Media3.
 *
 * It wraps a stock [ExtractorsFactory] and, for video tracks of containers whose
 * RPU rides in-band as NAL units (MP4 / fMP4 = length-delimited, TS = Annex-B),
 * intercepts the sample stream at the [TrackOutput] level and rewrites the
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
 * For any non-DV7 content (or when [config] is inactive) every non-Matroska
 * wrapper is a strict pass-through, so normal playback of all formats is unaffected.
 */
@UnstableApi
internal class DolbyVisionExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val config: DolbyVisionConversionConfig,
    private val stripDvRpu: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val inspectDolbyVisionRpu: Boolean = false,
    private val dv7FelFallbackMode: Dv7FelFallbackMode = Dv7FelFallbackMode.OFF,
    private val statsGeneration: Long? = null,
    /** Set only when HDR10+ to Dolby Vision 8.1 conversion is armed for this playback (MKV only). */
    private val hdr10PlusToDv81Config: Hdr10PlusToDv81Config? = null,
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
                DefaultSubtitleParserFactory(),
                /* flags= */ 0,
                DolbyVisionMatroskaTransformer(
                    config = if (config.active) config else DolbyVisionConversionConfig(active = false),
                    stripRpuOnly = stripDvRpu && !config.active,
                    stripHdr10PlusSei = stripHdr10PlusSei,
                    zeroDoviLevel5 = zeroDoviLevel5,
                    canInspectRpu = { inspectDolbyVisionRpu },
                    onRpuMetadataDetected = onRpuMetadataDetected,
                    onBlSignalCompatibilityDetected = { id ->
                        DolbyVisionConversionStats.recordBlSignalCompatibilityId(id, statsGeneration)
                    },
                    statsGeneration = statsGeneration,
                    dv7FelFallbackMode = dv7FelFallbackMode,
                    onFelFallbackApplied = { preservedHdr10Plus ->
                        DolbyVisionConversionStats.recordFelFallbackApplied(preservedHdr10Plus, statsGeneration)
                    },
                    hdr10PlusToDv81Config = hdr10PlusToDv81Config,
                )
            )
        }
        val transformRequested = config.active || stripDvRpu || stripHdr10PlusSei || zeroDoviLevel5
        val nalFormat = nalFormatFor(extractor) ?: return extractor
        // Stock Media3 TsExtractor (H265Reader) never emits Dolby Vision format/codecs and
        // delivers sampleData before format(), so only wrap MP4/fMP4 for inspection-only.
        val supportsInspectionOnly = nalFormat == NalFormat.LENGTH_DELIMITED
        if (!transformRequested && !(inspectDolbyVisionRpu && supportsInspectionOnly)) {
            return extractor
        }
        return DolbyVisionExtractor(
            delegate = extractor,
            config = config,
            nalFormat = nalFormat,
            stripDvRpu = stripDvRpu,
            stripHdr10PlusSei = stripHdr10PlusSei,
            zeroDoviLevel5 = zeroDoviLevel5,
            inspectDolbyVisionRpu = inspectDolbyVisionRpu && supportsInspectionOnly,
            statsGeneration = statsGeneration,
            inspectSampleRpu = inspectSampleRpu,
            onRpuMetadataDetected = onRpuMetadataDetected
        )
    }

    private fun nalFormatFor(extractor: Extractor): NalFormat? {
        val name = extractor.javaClass.name
        return when {
            // RPU is in-band in the sample for these containers, so reachable here.
            name.contains("FragmentedMp4Extractor") -> NalFormat.LENGTH_DELIMITED
            name.contains("Mp4Extractor") -> NalFormat.LENGTH_DELIMITED
            name.contains("TsExtractor") -> NalFormat.ANNEX_B
            else -> null
        }
    }

    private companion object {
        const val STOCK_MATROSKA_EXTRACTOR = "androidx.media3.extractor.mkv.MatroskaExtractor"
    }
}

/** How HEVC NAL units are framed in the sample stream for a given container. */
internal enum class NalFormat { ANNEX_B, LENGTH_DELIMITED }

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
    @Volatile private var felFallbackApplied: Boolean = false
    @Volatile private var felFallbackPreservedHdr10Plus: Boolean = false
    @Volatile private var hdr10PlusToDv81: Hdr10PlusToDv81Stats? = null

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
        felFallbackApplied = false
        felFallbackPreservedHdr10Plus = false
        hdr10PlusToDv81 = null
        return nextGeneration
    }

    /** Records an HDR10+ track promoted to Dolby Vision Profile 8.1 (before `endTracks()`). */
    @Synchronized
    fun recordHdr10PlusToDv81Promoted(
        statsGeneration: Long,
        trackNumber: Int,
        codecs: String?,
        decoderName: String?,
        decoderCodecMimeType: String?,
        sourcePqSummary: String,
    ) {
        if (!isCurrent(statsGeneration)) return
        hdr10PlusToDv81 = Hdr10PlusToDv81Stats(
            promoted = true,
            trackNumber = trackNumber,
            codecs = codecs,
            decoderName = decoderName,
            decoderCodecMimeType = decoderCodecMimeType,
            sourcePqSummary = sourcePqSummary,
            rejectionReason = null,
            lastL1Method = Dv81L1Method.STATIC_FALLBACK.label,
        )
    }

    /** Records why an HDR10+ candidate track stayed HEVC (diagnostics only). */
    @Synchronized
    fun recordHdr10PlusToDv81Rejected(statsGeneration: Long, trackNumber: Int, reason: String) {
        if (!isCurrent(statsGeneration)) return
        if (hdr10PlusToDv81?.promoted == true) return
        hdr10PlusToDv81 = Hdr10PlusToDv81Stats(
            promoted = false,
            trackNumber = trackNumber,
            codecs = null,
            decoderName = null,
            decoderCodecMimeType = null,
            sourcePqSummary = null,
            rejectionReason = reason,
            lastL1Method = null,
        )
    }

    /** Records the provenance of the L1 of the latest emitted RPU when it changes. */
    @Synchronized
    fun recordHdr10PlusL1Method(statsGeneration: Long, method: String) {
        if (!isCurrent(statsGeneration)) return
        val current = hdr10PlusToDv81 ?: return
        if (current.lastL1Method != method) {
            hdr10PlusToDv81 = current.copy(lastL1Method = method)
        }
    }

    /** Records how many access units needed the diagnosed v0 distribution repair. */
    @Synchronized
    fun recordHdr10PlusV0Repairs(statsGeneration: Long, count: Long) {
        if (!isCurrent(statsGeneration)) return
        val current = hdr10PlusToDv81 ?: return
        hdr10PlusToDv81 = current.copy(v0RepairCount = count)
    }

    fun getHdr10PlusToDv81(): Hdr10PlusToDv81Stats? = hdr10PlusToDv81
    fun isHdr10PlusToDv81Promoted(): Boolean = hdr10PlusToDv81?.promoted == true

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

    /**
     * Records that a Dolby Vision Profile 7 FEL stream fell back to its HEVC base layer
     * (HDR10 or native HDR10+), clearing any provisional DV8.1 codec-string rewrite or
     * conversion mode recorded during initial Matroska track header parsing.
     */
    @Synchronized
    fun recordFelFallbackApplied(
        preservedHdr10Plus: Boolean = false,
        expectedGeneration: Long? = null
    ) {
        if (isCurrent(expectedGeneration)) {
            felFallbackApplied = true
            if (preservedHdr10Plus) {
                felFallbackPreservedHdr10Plus = true
            }
            if (lastSourceProfile == null) {
                lastSourceProfile = 7
            }
            codecStringRewriteCount.set(0)
            lastConversionMode = null
        }
    }

    fun getCodecStringRewriteCount(): Long = codecStringRewriteCount.get()
    fun getLastSourceProfile(): Int? = lastSourceProfile
    fun getLastSelectedConversionMode(): Int? = lastConversionMode
    fun getLastRpuMetadata(): DolbyVisionRpuMetadata? = lastRpuMetadata
    fun getLastBlSignalCompatibilityId(): Int? = lastBlSignalCompatibilityId
    fun wasFelFallbackApplied(): Boolean = felFallbackApplied
    fun wasFelFallbackHdr10Plus(): Boolean = felFallbackApplied && felFallbackPreservedHdr10Plus
}

/** Per-playback HDR10+ to Dolby Vision 8.1 diagnostics. */
internal data class Hdr10PlusToDv81Stats(
    val promoted: Boolean,
    val trackNumber: Int,
    val codecs: String?,
    val decoderName: String?,
    val decoderCodecMimeType: String?,
    /** `source_min_pq/source_max_pq` with their provenance. */
    val sourcePqSummary: String?,
    val rejectionReason: String?,
    /** Provenance of the L1 in the latest RPU (histogram, inherited, static_fallback, ...). */
    val lastL1Method: String?,
    /** Access units whose v0 distribution needed the reserved-node repair (0 when never). */
    val v0RepairCount: Long = 0L,
)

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
    val manualDv81: Boolean = false
) {
    /** Manual mode-2 default with per-RPU fallback to mode 1 (not for AUTO / forced). */
    val allowMode2Fallback: Boolean get() = manualDv81 && forcedMode !in 0..4

    /**
     * DV5 via the toggle is signal-only (codec rewritten to 8.1, profile-5 RPU kept). A
     * libdovi RPU rewrite runs only when a mode is forced in Advanced, OR when the user
     * explicitly chose Convert to DV8.1 with DV5 enabled. DV7 always converts.
     */
    val convertDv5Rpu: Boolean get() = forcedMode in 0..4 || (dv5Enabled && manualDv81)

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
    private val nalFormat: NalFormat,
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
            nalFormat = nalFormat,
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
    private val nalFormat: NalFormat,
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
                nalFormat = nalFormat,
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
    private val nalFormat: NalFormat,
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
    private var shouldZeroL5 = false
    private var shouldProcess = false
    private var shouldInspectRpu = false
    private var rpuInspectionFinalized = false
    private var detectedRpuMetadata: DolbyVisionRpuMetadata? = null
    private var rpuInspectSamplesChecked = 0
    private var melSamplesSeen = 0
    private var profile: Int? = null
    private var codecs: String? = null
    private var nalLengthFieldLength = 4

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
        // Stock Media3 Mp4Extractor / FragmentedMp4Extractor write Annex-B start codes
        // (00 00 00 01) into TrackOutput.sampleData, so RPU inspection always scans Annex-B.
        val metadata = inspectSampleRpu(sampleBuf, sampleEnd, NAL_FORMAT_ANNEX_B, nalLengthFieldLength)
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
        nalLengthFieldLength = parseNalLengthFieldLength(format)

        val strippedCodecs = if (stripDvRpu) stripDvCodecString(format.codecs) else null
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
        if (stripDvRpu && strippedCodecs != null) {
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
        val shouldStripDovi = stripDvRpu && strippedCodecs != null && strippedCodecs != format.codecs
        shouldZeroL5 = zeroDoviLevel5 && isHevcDv && !shouldStripDovi

        shouldProcess = rewriteSamples || shouldStripDovi || stripHdr10PlusSei || shouldZeroL5
        shouldInspectRpu = inspectDolbyVisionRpu &&
            isHevcDv &&
            !rpuInspectionFinalized &&
            rpuInspectSamplesChecked < RPU_INSPECT_SAMPLE_LIMIT
        observeLen = 0
        observeOverflow = false
        codecs = outFormat.codecs
        delegate.format(outFormat)
    }

    @Throws(IOException::class)
    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int
    ): Int {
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
        if (!shouldProcess) {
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

        if (pendingLen == 0) {
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }

        val carrySize = offset.coerceIn(0, pendingLen)
        val sampleEnd = pendingLen - carrySize

        val mode = if (converting) config.conversionMode(profile) else 1
        val formatVal = if (nalFormat == NalFormat.LENGTH_DELIMITED) 1 else 0

        // Inspect source RPU metadata before any conversion or stripping runs.
        if (shouldInspectRpu) {
            inspectObservedSample(pendingBuf, sampleEnd)
        }

        val written = DoviBridge.processVideoSampleNonAllocating(
            sample = pendingBuf,
            sampleLen = sampleEnd,
            nalFormat = formatVal,
            nalLengthFieldLength = nalLengthFieldLength,
            convertDovi = rewriteSamples,
            doviMode = mode,
            doviProfile = profile ?: -1,
            stripDoviRpu = stripDvRpu,
            stripHdr10Plus = stripHdr10PlusSei,
            zeroDoviLevel5 = shouldZeroL5
        )

        val useRewritten = written > 0
        val outputData = if (useRewritten) DoviBridge.rpuOutBuffer else pendingBuf
        val outputLen = if (useRewritten) written else sampleEnd

        scratch.reset(outputData, outputLen)
        delegate.sampleData(scratch, outputLen)
        delegate.sampleMetadata(timeUs, flags, outputLen, 0, cryptoData)

        if (carrySize > 0) {
            System.arraycopy(pendingBuf, sampleEnd, pendingBuf, 0, carrySize)
        }
        pendingLen = carrySize
    }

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

        fun stripDvCodecString(codecs: String?): String? {
            if (codecs.isNullOrBlank()) return null
            return Regex("(?i)(dvhe|dvh1)\\.[0-9]+\\.[0-9]+")
                .replace(codecs.trim()) { "hvc1.2.4.L153.B0" }
                .takeIf { it != codecs }
        }

        fun parseNalLengthFieldLength(format: Format): Int {
            val csd = format.initializationData.firstOrNull() ?: return 4
            if (csd.size <= 21) return 4
            if (csd[0].toInt() != 1) return 4
            return (csd[21].toInt() and 0x03) + 1
        }
    }
}
