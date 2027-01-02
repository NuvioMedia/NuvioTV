package com.nuvio.tv.core.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.DolbyVisionConfig
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor
import com.nuvio.tv.data.local.Dv7FelFallbackMode
import java.io.ByteArrayOutputStream

/**
 * App-level (AAR mode) implementation of the vendored Matroska extractor's
 * [MatroskaExtractor.DolbyVisionSampleTransformer] seam.
 *
 * Performs the DV7 to DV8.1 conversion for MKV, wired to [DoviBridge]. The
 * extractor calls:
 *
 *  - [onDolbyVisionBlockAdditionalData] when it reads the DV7 enhancement-layer
 *    RPU from a Matroska BlockAdditional; we convert it to an 8.1 RPU NAL.
 *  - [transformHevcSample] just before committing the HEVC sample; we rewrite
 *    the base-layer NALs (dropping EL NALs, converting any in-band RPU) and
 *    append the converted BlockAdditional RPU.
 *  - [onDolbyVisionCodecString] when building the output Format; dvhe.07/dvh1.07
 *    becomes dvhe.08/dvh1.08 to advertise single-layer 8.1.
 *
 * Mode selection, the manual-DV8.1 mode-2 default and its per-RPU fallback to
 * mode 1 all come from [config], so behaviour matches the MP4/TS path in
 * [DolbyVisionExtractorsFactory].
 */
@UnstableApi
internal class DolbyVisionMatroskaTransformer(
    private val config: DolbyVisionConversionConfig,
    private val stripRpuOnly: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val zeroLevel5Rpu: (sample: ByteArray, offset: Int, len: Int) -> Int = DoviBridge::zeroDoviLevel5NonAllocating,
    private val rpuOutputBuffer: () -> ByteArray = { DoviBridge.rpuOutBuffer },
    private val canInspectRpu: () -> Boolean = DoviBridge::isInspectionAvailable,
    private val inspectRpu: (sample: ByteArray, offset: Int, len: Int) -> DolbyVisionRpuMetadata? = DoviBridge::inspectRpu,
    private val onRpuMetadataDetected: (DolbyVisionRpuMetadata) -> Unit = DolbyVisionConversionStats::recordRpuMetadata,
    private val onBlSignalCompatibilityDetected: (Int) -> Unit = DolbyVisionConversionStats::recordBlSignalCompatibilityId,
    private val statsGeneration: Long? = null,
    private val dv7FelFallbackMode: Dv7FelFallbackMode = Dv7FelFallbackMode.OFF,
    private val onFelFallbackApplied: (preservedHdr10Plus: Boolean) -> Unit = { preservedHdr10Plus ->
        DolbyVisionConversionStats.recordFelFallbackApplied(preservedHdr10Plus, statsGeneration)
    },
    /**
     * Immutable HDR10+ to Dolby Vision 8.1 configuration. Carried here (not in the extractor) so it
     * survives the libass swap, which keeps only this transformer; per-track state stays in the
     * extractor instance.
     */
    private val hdr10PlusToDv81Config: Hdr10PlusToDv81Config? = null,
) : MatroskaExtractor.DolbyVisionSampleTransformer {

    override fun getHdr10PlusToDv81Config(): Hdr10PlusToDv81Config? = hdr10PlusToDv81Config

    private class TrackState {
        var rpuInspectionFinalized = false
        var detectedRpuMetadata: DolbyVisionRpuMetadata? = null
        var rpuInspectAttempts = 0
        var melSamplesSeen = 0
        var blSignalCompatibilityRecorded = false
        var rpuInspectSamplesChecked = 0
        var felFallbackApplied = false
        var felFallbackPreservedHdr10Plus = false
        var felDecisionFinalized = false
        var deferredLateFelFallbackReady = false
        var hdr10PlusSeiDetected = false
        var felHdr10PlusSamplesChecked = 0
        var allFelHdr10PlusProbeCount = 0
        var pendingFelFallbackFormatDowngrade = false
        // Cached per-track once resolved. SEI carrying mastering-display/CLL info
        // is typically only sent on keyframes, so we keep checking each sample
        // until we find it or hit the detection window, rather than deciding off
        // just the first frame.
        var dv5StripDecision: Boolean? = null
        var dv5DetectionSamplesChecked = 0
    }

    private var lastTransformedLength = 0
    private val trackStates = HashMap<Int, TrackState>()
    private var primaryStatsTrackNumber: Int? = null

    // Reused across samples; grows to the largest frame once.
    private val scratch = ExposedByteArrayOutputStream(64 * 1024)

    private fun stateFor(trackNumber: Int): TrackState =
        trackStates.getOrPut(trackNumber) { TrackState() }

    private fun isPrimaryStatsTrack(trackNumber: Int): Boolean {
        val primary = primaryStatsTrackNumber
        if (primary == null) {
            primaryStatsTrackNumber = trackNumber
            return true
        }
        return primary == trackNumber
    }

    private fun shouldStripDv5Rpu(
        state: TrackState,
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        state.dv5StripDecision?.let { return it }
        val detected = HevcDvRpuStripper.containsHdr10StaticMetadataSei(
            sample, sampleLength, nalUnitLengthFieldLength
        )
        if (detected) {
            state.dv5StripDecision = true
            android.util.Log.i("DVStrip", "DV5_STRIP_DECISION: hdr10StaticSeiPresent=true -> STRIP")
            return true
        }
        state.dv5DetectionSamplesChecked++
        if (state.dv5DetectionSamplesChecked >= DV5_DETECTION_SAMPLE_LIMIT) {
            state.dv5StripDecision = false
            android.util.Log.i(
                "DVStrip",
                "DV5_STRIP_DECISION: hdr10StaticSeiPresent=false after ${state.dv5DetectionSamplesChecked} samples -> SKIP"
            )
            return false
        }
        return false
    }

    // Reuses the package-private ExposedByteArrayOutputStream from HevcDvRpuStripper.kt

    override fun onDolbyVisionBlockAdditionalData(
        blockAdditionalData: ByteArray?,
        blockAddIdType: Int,
        dolbyVisionConfigBytes: ByteArray?
    ): ByteArray? = onDolbyVisionBlockAdditionalData(
        MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
        blockAdditionalData,
        blockAddIdType,
        dolbyVisionConfigBytes
    )

    override fun onDolbyVisionBlockAdditionalData(
        trackNumber: Int,
        blockAdditionalData: ByteArray?,
        blockAddIdType: Int,
        dolbyVisionConfigBytes: ByteArray?
    ): ByteArray? {
        if (blockAdditionalData == null) return null
        val state = stateFor(trackNumber)
        // Inspect the source RPU before any conversion or stripping mutates/drops it.
        inspectRpuNalOnce(state, trackNumber, blockAdditionalData, 0, blockAdditionalData.size, dolbyVisionConfigBytes)
        val profile = resolveProfile(null, dolbyVisionConfigBytes)
        // BlockAdditional may arrive after the sample's main Block payload or before it; never
        // downgrade mid-sample here—arm deferred switch so transformHevcSample applies it cleanly
        // on an HEVC IRAP keyframe (including the current sample when BlockGroup defers writing).
        maybeActivateLateFelFallback(
            state = state,
            trackNumber = trackNumber,
            profile = profile,
            countHdr10PlusSample = false,
            isKeyframeSample = false
        )
        if (stripRpuOnly || isFelFallbackStripActiveFor(state, profile)) return ByteArray(0)
        if (config.shouldConvert(profile)) {
            // Single conversion site for BlockAdditional RPUs; transformHevcSample appends as-is.
            return convertRpuNal(
                nal = blockAdditionalData,
                primaryMode = config.conversionMode(profile),
                recordStats = isPrimaryStatsTrack(trackNumber)
            )
        }
        if (zeroDoviLevel5) {
            return zeroRpuLevel5Nal(blockAdditionalData)
        }
        return null
    }

    override fun needsDolbyVisionRpuInspection(): Boolean =
        needsDolbyVisionRpuInspection(MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER)

    override fun needsDolbyVisionRpuInspection(trackNumber: Int): Boolean {
        val state = stateFor(trackNumber)
        return !state.rpuInspectionFinalized &&
            state.rpuInspectAttempts < RPU_INSPECT_SAMPLE_LIMIT &&
            state.rpuInspectSamplesChecked < RPU_INSPECT_SAMPLE_LIMIT &&
            canInspectRpu()
    }

    override fun onDolbyVisionRpuNal(
        rpuNalData: ByteArray,
        dolbyVisionConfigBytes: ByteArray?
    ): Boolean = onDolbyVisionRpuNal(
        MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
        rpuNalData,
        dolbyVisionConfigBytes
    )

    override fun onDolbyVisionRpuNal(
        trackNumber: Int,
        rpuNalData: ByteArray,
        dolbyVisionConfigBytes: ByteArray?
    ): Boolean = inspectRpuNalOnce(
        stateFor(trackNumber),
        trackNumber,
        rpuNalData,
        0,
        rpuNalData.size,
        dolbyVisionConfigBytes
    )

    override fun wantsProfile7FelFallback(
        trackNumber: Int,
        codecs: String?,
        dolbyVisionConfigBytes: ByteArray?
    ): Boolean {
        if (dv7FelFallbackMode == Dv7FelFallbackMode.OFF || stripRpuOnly || !canInspectRpu()) {
            return false
        }
        val state = trackStates[trackNumber]
        if (state != null && (state.felFallbackApplied || state.felDecisionFinalized)) {
            return false
        }
        if (resolveProfile(codecs, dolbyVisionConfigBytes) != 7) {
            return false
        }
        isPrimaryStatsTrack(trackNumber)
        return true
    }

    override fun isProfile7FelFallbackApplied(trackNumber: Int): Boolean =
        trackStates[trackNumber]?.felFallbackApplied == true

    override fun inspectHdr10PlusSei(
        sampleData: ByteArray,
        sampleOffset: Int,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Int = HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(
        sample = sampleData,
        offset = sampleOffset,
        length = sampleLength,
        nalLengthFieldLength = nalUnitLengthFieldLength
    )

    override fun evaluateProfile7FelFallback(
        trackNumber: Int,
        rpuNalData: ByteArray,
        dolbyVisionConfigBytes: ByteArray?,
        hdr10PlusSeiState: Int
    ): Int {
        val state = stateFor(trackNumber)
        if (dv7FelFallbackMode == Dv7FelFallbackMode.OFF || stripRpuOnly || state.felDecisionFinalized) {
            return MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV
        }
        if (hdr10PlusSeiState == MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_PRESENT) {
            state.hdr10PlusSeiDetected = true
        }
        if (state.felFallbackApplied) {
            return MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY
        }
        if (rpuNalData.isNotEmpty()) {
            inspectRpuNalOnce(state, trackNumber, rpuNalData, 0, rpuNalData.size, dolbyVisionConfigBytes)
        }
        val metadata = state.detectedRpuMetadata
        if (metadata?.profile == 7 &&
            metadata.enhancementLayer == DolbyVisionEnhancementLayer.FEL
        ) {
            return when (dv7FelFallbackMode) {
                Dv7FelFallbackMode.ALL_FEL -> {
                    activateFelFallback(state, trackNumber, markPendingFormatDowngrade = false)
                    MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY
                }
                Dv7FelFallbackMode.HDR10_PLUS_ONLY -> {
                    if (state.hdr10PlusSeiDetected) {
                        activateFelFallback(state, trackNumber, markPendingFormatDowngrade = false)
                        MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_APPLY
                    } else if (hdr10PlusSeiState == MatroskaExtractor.DolbyVisionSampleTransformer.HDR10_PLUS_STATE_ABSENT) {
                        state.felHdr10PlusSamplesChecked++
                        if (state.felHdr10PlusSamplesChecked >= HDR10_PLUS_CONFIRM_SAMPLE_LIMIT) {
                            state.felDecisionFinalized = true
                            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV
                        } else {
                            MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE
                        }
                    } else {
                        // Block could not be inspected for HDR10+ SEI (e.g. truncated/oversized);
                        // do not count it as absent.
                        MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE
                    }
                }
                Dv7FelFallbackMode.OFF ->
                    MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV
            }
        }
        if (state.rpuInspectionFinalized || state.rpuInspectAttempts >= RPU_INSPECT_SAMPLE_LIMIT) {
            state.felDecisionFinalized = true
            return MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_KEEP_DV
        }
        return MatroskaExtractor.DolbyVisionSampleTransformer.FEL_FALLBACK_CONTINUE
    }

    override fun wantsMoreProfile7FelSamples(trackNumber: Int): Boolean {
        val state = stateFor(trackNumber)
        if (dv7FelFallbackMode == Dv7FelFallbackMode.OFF ||
            stripRpuOnly ||
            state.felFallbackApplied ||
            state.felDecisionFinalized
        ) {
            return false
        }
        if (state.deferredLateFelFallbackReady) return true
        if (needsDolbyVisionRpuInspection(trackNumber)) return true
        return dv7FelFallbackMode == Dv7FelFallbackMode.HDR10_PLUS_ONLY &&
            state.detectedRpuMetadata?.profile == 7 &&
            state.detectedRpuMetadata?.enhancementLayer == DolbyVisionEnhancementLayer.FEL &&
            !state.hdr10PlusSeiDetected &&
            state.felHdr10PlusSamplesChecked < HDR10_PLUS_CONFIRM_SAMPLE_LIMIT
    }

    override fun disarmProfile7FelFallback(trackNumber: Int) {
        val state = stateFor(trackNumber)
        if (!state.felFallbackApplied) {
            state.felDecisionFinalized = true
            state.deferredLateFelFallbackReady = false
            state.pendingFelFallbackFormatDowngrade = false
        }
    }

    override fun resetEarlyProfile7FelInspection(trackNumber: Int) {
        val state = trackStates[trackNumber] ?: return
        if (state.felFallbackApplied || state.felDecisionFinalized) return
        state.felHdr10PlusSamplesChecked = 0
        state.deferredLateFelFallbackReady = false
        if (!state.rpuInspectionFinalized) {
            state.rpuInspectAttempts = 0
            state.rpuInspectSamplesChecked = 0
            state.melSamplesSeen = 0
        }
    }

    override fun consumePendingFelFallbackFormatDowngrade(trackNumber: Int): Boolean {
        val state = trackStates[trackNumber] ?: return false
        if (!state.pendingFelFallbackFormatDowngrade) return false
        state.pendingFelFallbackFormatDowngrade = false
        return true
    }

    override fun needsDolbyVisionIdr(): Boolean = runCatching {
        MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
            .any { it.name == OMX_DV_ST_DECODER }
    }.getOrDefault(false)

    override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean {
        if (stripHdr10PlusSei) return true
        val isDv = isHevcDolbyVision(codecs, dolbyVisionConfigBytes)
        if (stripRpuOnly) return isDv
        if (zeroDoviLevel5 && isDv) return true
        val profile = resolveProfile(codecs, dolbyVisionConfigBytes)
        return config.shouldConvert(profile)
    }

    private fun isHevcDolbyVision(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean {
        val lower = codecs?.trim()?.lowercase()
        if (lower != null && (
                lower.startsWith("dav1.") ||
                lower.startsWith("av01.") ||
                lower.startsWith("dvav.") ||
                lower.startsWith("dva1.")
            )
        ) {
            return false
        }
        return lower?.startsWith("dvhe.") == true ||
            lower?.startsWith("dvh1.") == true ||
            (dolbyVisionConfigBytes != null && dolbyVisionConfigBytes.isNotEmpty())
    }

    override fun onHevcSample(
        sampleSizeBytes: Int,
        blockAdditionalData: ByteArray?,
        dolbyVisionConfigBytes: ByteArray?
    ) {
        // Telemetry-only seam; nothing to do.
    }

    override fun lastTransformedSampleLength(): Int = lastTransformedLength

    override fun transformHevcSample(
        sampleLengthDelimitedData: ByteArray?,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        blockAdditionalData: ByteArray?,
        dolbyVisionConfigBytes: ByteArray?
    ): ByteArray? = transformHevcSample(
        trackNumber = MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
        sampleLengthDelimitedData = sampleLengthDelimitedData,
        sampleLength = sampleLength,
        nalUnitLengthFieldLength = nalUnitLengthFieldLength,
        blockAdditionalData = blockAdditionalData,
        dolbyVisionConfigBytes = dolbyVisionConfigBytes,
        allowLateFelDowngrade = true
    )

    override fun transformHevcSample(
        trackNumber: Int,
        sampleLengthDelimitedData: ByteArray?,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        blockAdditionalData: ByteArray?,
        dolbyVisionConfigBytes: ByteArray?,
        allowLateFelDowngrade: Boolean
    ): ByteArray? {
        val sample = sampleLengthDelimitedData ?: return null
        val state = stateFor(trackNumber)
        val profile = resolveProfile(null, dolbyVisionConfigBytes)

        lastTransformedLength = sampleLength

        var lateHdr10PlusState = HevcHdr10PlusStripper.SEI_STATE_UNKNOWN
        val shouldProbeHdr10PlusForFel = !state.hdr10PlusSeiDetected &&
            dv7FelFallbackMode != Dv7FelFallbackMode.OFF &&
            !stripRpuOnly &&
            profile == 7 &&
            (wantsMoreProfile7FelSamples(trackNumber) ||
                (state.felFallbackApplied &&
                    shouldPreserveHdr10PlusOnFelFallback() &&
                    state.allFelHdr10PlusProbeCount < HDR10_PLUS_CONFIRM_SAMPLE_LIMIT))
        if (shouldProbeHdr10PlusForFel) {
            if (state.felFallbackApplied) {
                state.allFelHdr10PlusProbeCount++
            }
            lateHdr10PlusState = HevcHdr10PlusStripper.inspectHdr10PlusSeiLengthDelimited(
                sample = sample,
                offset = 0,
                length = sampleLength,
                nalLengthFieldLength = nalUnitLengthFieldLength
            )
            if (lateHdr10PlusState == HevcHdr10PlusStripper.SEI_STATE_PRESENT) {
                state.hdr10PlusSeiDetected = true
                if (state.felFallbackApplied &&
                    !state.felFallbackPreservedHdr10Plus &&
                    shouldPreserveHdr10PlusOnFelFallback()
                ) {
                    state.felFallbackPreservedHdr10Plus = true
                    if (isPrimaryStatsTrack(trackNumber)) {
                        onFelFallbackApplied(true)
                    }
                }
            }
        }

        if (needsDolbyVisionRpuInspection(trackNumber)) {
            inspectFirstRpuInLengthDelimitedSample(
                state = state,
                trackNumber = trackNumber,
                sample = sample,
                sampleLength = sampleLength,
                nalUnitLengthFieldLength = nalUnitLengthFieldLength,
                configBytes = dolbyVisionConfigBytes
            )
        }
        if (dv7FelFallbackMode != Dv7FelFallbackMode.OFF &&
            !stripRpuOnly &&
            !state.felFallbackApplied &&
            !state.felDecisionFinalized &&
            profile == 7
        ) {
            val isKeyframeSample = allowLateFelDowngrade &&
                containsHevcIrapNal(sample, sampleLength, nalUnitLengthFieldLength)
            if (state.deferredLateFelFallbackReady) {
                if (isKeyframeSample) {
                    state.deferredLateFelFallbackReady = false
                    activateFelFallback(state, trackNumber, markPendingFormatDowngrade = true)
                }
            } else {
                maybeActivateLateFelFallback(
                    state = state,
                    trackNumber = trackNumber,
                    profile = profile,
                    countHdr10PlusSample = lateHdr10PlusState == HevcHdr10PlusStripper.SEI_STATE_ABSENT,
                    isKeyframeSample = isKeyframeSample
                )
            }
        }

        val stripForFelFallback = isFelFallbackStripActiveFor(state, profile)
        if (stripRpuOnly || stripForFelFallback) {
            if (stripRpuOnly && !stripForFelFallback && profile == 5) {
                if (!shouldStripDv5Rpu(state, sample, sampleLength, nalUnitLengthFieldLength)) {
                    if (zeroDoviLevel5 && zeroLevel5InMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength)) {
                        val sanitized = finishScratch()
                        return stripHdr10PlusIfEnabled(sanitized, lastTransformedLength, nalUnitLengthFieldLength) ?: sanitized
                    }
                    return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
                }
            }
            val allowHdr10PlusStrip = !(stripForFelFallback && dv7FelFallbackMode == Dv7FelFallbackMode.HDR10_PLUS_ONLY)
            // Use the shared ExposedByteArrayOutputStream scratch buffer to avoid GC allocations on every frame
            val changed = HevcDvRpuStripper.stripRpuLengthDelimited(
                sample, sampleLength, nalUnitLengthFieldLength, scratch
            )
            if (changed) {
                val stripped = finishScratch()
                return if (allowHdr10PlusStrip) {
                    stripHdr10PlusIfEnabled(stripped, lastTransformedLength, nalUnitLengthFieldLength) ?: stripped
                } else {
                    stripped
                }
            }
            return if (allowHdr10PlusStrip) {
                stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
            } else {
                sample
            }
        }

        val shouldConvertSample = config.shouldConvert(profile) && !(profile == 5 && !config.convertDv5Rpu)
        if (!shouldConvertSample) {
            val sanitizedChanged = zeroDoviLevel5 &&
                zeroLevel5InMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength)
            if (blockAdditionalData != null && blockAdditionalData.isNotEmpty()) {
                if (!sanitizedChanged) {
                    scratch.reset()
                    scratch.write(sample, 0, sampleLength)
                }
                if (!appendLengthDelimitedNalToScratch(blockAdditionalData, nalUnitLengthFieldLength)) {
                    return null
                }
                val withRpu = finishScratch()
                return stripHdr10PlusIfEnabled(withRpu, lastTransformedLength, nalUnitLengthFieldLength) ?: withRpu
            }
            if (sanitizedChanged) {
                val sanitized = finishScratch()
                return stripHdr10PlusIfEnabled(sanitized, lastTransformedLength, nalUnitLengthFieldLength) ?: sanitized
            }
            return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
        }

        val mode = config.conversionMode(profile)
        val baseChanged = rewriteMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength, mode)

        if (blockAdditionalData == null || blockAdditionalData.isEmpty()) {
            if (!baseChanged) {
                return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
            }
            val dvResult = finishScratch()
            return stripHdr10PlusIfEnabled(dvResult, lastTransformedLength, nalUnitLengthFieldLength) ?: dvResult
        }

        if (!baseChanged) {
            scratch.reset()
            scratch.write(sample, 0, sampleLength)
        }
        // RPU already converted in onDolbyVisionBlockAdditionalData (or left raw on fail).
        if (!appendLengthDelimitedNalToScratch(blockAdditionalData, nalUnitLengthFieldLength)) {
            return null
        }
        val dvResult = finishScratch()
        return stripHdr10PlusIfEnabled(dvResult, lastTransformedLength, nalUnitLengthFieldLength) ?: dvResult
    }

    private fun finishScratch(): ByteArray {
        lastTransformedLength = scratch.size()
        return scratch.backingArray()
    }

    private val av1StripOut = ExposedByteArrayOutputStream(256 * 1024)

    override fun transformAv1Sample(sample: ByteArray, sampleLength: Int): ByteArray? {
        if (!stripHdr10PlusSei) return null
        av1StripOut.reset()
        val written = Av1Hdr10PlusStripper.stripHdr10PlusObus(sample, sampleLength, av1StripOut)
        if (written < 0) return null
        lastTransformedLength = written
        return av1StripOut.backingArray()
    }

    override fun onDolbyVisionCodecString(
        codecs: String?,
        dolbyVisionConfigBytes: ByteArray?
    ): String? = onDolbyVisionCodecString(
        MatroskaExtractor.DolbyVisionSampleTransformer.DEFAULT_TRACK_NUMBER,
        codecs,
        dolbyVisionConfigBytes
    )

    override fun onDolbyVisionCodecString(
        trackNumber: Int,
        codecs: String?,
        dolbyVisionConfigBytes: ByteArray?
    ): String? {
        val state = stateFor(trackNumber)
        val primary = isPrimaryStatsTrack(trackNumber)
        recordBlSignalCompatibilityOnce(state, trackNumber, dolbyVisionConfigBytes)
        if (stripRpuOnly || state.felFallbackApplied) {
            return null
        }
        val profile = resolveProfile(codecs, dolbyVisionConfigBytes)
        if (!config.shouldConvert(profile)) return null
        if (primary) {
            DolbyVisionConversionStats.recordSourceProfile(profile, statsGeneration)
            DolbyVisionConversionStats.recordConversionMode(config.conversionMode(profile), statsGeneration)
        }
        val normalized = normalizeDolbyVisionCodecString(codecs)
        return if (normalized != null && normalized != codecs) {
            if (primary) {
                DolbyVisionConversionStats.recordCodecStringRewrite(statsGeneration)
            }
            normalized
        } else {
            null
        }
    }

    /**
     * Applies HDR10+ SEI stripping to [data] if [stripHdr10PlusSei] is enabled.
     * Returns null when the feature is off or no HDR10+ was found; otherwise
     * returns the stripped bytes and updates [lastTransformedLength].
     */
    private fun stripHdr10PlusIfEnabled(
        data: ByteArray,
        len: Int,
        nalLengthFieldLength: Int
    ): ByteArray? {
        if (!stripHdr10PlusSei) return null
        val stripped = HevcHdr10PlusStripper.stripHdr10PlusLengthDelimited(data, len, nalLengthFieldLength)
        if (stripped != null) {
            lastTransformedLength = stripped.size
            return stripped
        }
        return null
    }

    // ── Conversion + NAL helpers ──

    private fun isFelFallbackStripActiveFor(state: TrackState, profile: Int?): Boolean =
        state.felFallbackApplied && profile == 7

    private fun shouldPreserveHdr10PlusOnFelFallback(): Boolean =
        dv7FelFallbackMode == Dv7FelFallbackMode.HDR10_PLUS_ONLY || !stripHdr10PlusSei

    private fun maybeActivateLateFelFallback(
        state: TrackState,
        trackNumber: Int,
        profile: Int?,
        countHdr10PlusSample: Boolean,
        isKeyframeSample: Boolean
    ): Boolean {
        if (state.felFallbackApplied ||
            state.felDecisionFinalized ||
            dv7FelFallbackMode == Dv7FelFallbackMode.OFF ||
            stripRpuOnly
        ) {
            return false
        }
        if (profile != 7) return false
        val metadata = state.detectedRpuMetadata ?: return false
        if (metadata.profile != 7 || metadata.enhancementLayer != DolbyVisionEnhancementLayer.FEL) {
            if (state.rpuInspectionFinalized) {
                state.felDecisionFinalized = true
            }
            return false
        }
        val shouldFallback = when (dv7FelFallbackMode) {
            Dv7FelFallbackMode.ALL_FEL -> true
            Dv7FelFallbackMode.HDR10_PLUS_ONLY -> {
                if (state.hdr10PlusSeiDetected) {
                    true
                } else {
                    if (countHdr10PlusSample) {
                        state.felHdr10PlusSamplesChecked++
                        if (state.felHdr10PlusSamplesChecked >= HDR10_PLUS_CONFIRM_SAMPLE_LIMIT) {
                            state.felDecisionFinalized = true
                        }
                    }
                    false
                }
            }
            Dv7FelFallbackMode.OFF -> false
        }
        if (!shouldFallback) return false
        if (isKeyframeSample) {
            activateFelFallback(state, trackNumber, markPendingFormatDowngrade = true)
            return true
        }
        // Defer late mime downgrade + strip until the next HEVC IRAP keyframe so we never
        // restart the decoder mid-GOP on a P/B frame.
        state.deferredLateFelFallbackReady = true
        return false
    }

    private fun activateFelFallback(
        state: TrackState,
        trackNumber: Int,
        markPendingFormatDowngrade: Boolean
    ) {
        state.felFallbackApplied = true
        state.felDecisionFinalized = true
        state.deferredLateFelFallbackReady = false
        if (state.detectedRpuMetadata?.cmVersion != null) {
            state.rpuInspectionFinalized = true
        }
        val preservedHdr10Plus = state.hdr10PlusSeiDetected && shouldPreserveHdr10PlusOnFelFallback()
        state.felFallbackPreservedHdr10Plus = preservedHdr10Plus
        if (markPendingFormatDowngrade) {
            state.pendingFelFallbackFormatDowngrade = true
        }
        if (isPrimaryStatsTrack(trackNumber)) {
            onFelFallbackApplied(preservedHdr10Plus)
        }
    }

    private fun containsHevcIrapNal(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4) return false
        var offset = 0
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize <= 0) return false
            offset += nalUnitLengthFieldLength
            if (nalSize > sampleLength - offset) return false
            val nalType = nalUnitTypeAt(sample, offset)
            val layerId = nuhLayerIdAt(sample, offset, nalSize)
            if (layerId == 0 && nalType in NAL_TYPE_BLA_W_LP..NAL_TYPE_CRA_NUT) {
                return true
            }
            offset += nalSize
        }
        return false
    }

    private fun recordBlSignalCompatibilityOnce(
        state: TrackState,
        trackNumber: Int,
        configBytes: ByteArray?
    ) {
        if (state.blSignalCompatibilityRecorded) return
        val id = DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(configBytes) ?: return
        state.blSignalCompatibilityRecorded = true
        if (isPrimaryStatsTrack(trackNumber)) {
            onBlSignalCompatibilityDetected(id)
        }
    }

    private fun inspectRpuNalOnce(
        state: TrackState,
        trackNumber: Int,
        data: ByteArray,
        offset: Int,
        len: Int,
        configBytes: ByteArray?
    ): Boolean {
        recordBlSignalCompatibilityOnce(state, trackNumber, configBytes)
        if (state.rpuInspectionFinalized) return true
        if (state.rpuInspectAttempts >= RPU_INSPECT_SAMPLE_LIMIT || !canInspectRpu()) return false
        state.rpuInspectAttempts++
        val metadata = inspectRpu(data, offset, len) ?: return false

        val previous = state.detectedRpuMetadata
        val merged = if (previous == null) {
            metadata
        } else {
            val upgradingToFel = previous.enhancementLayer != DolbyVisionEnhancementLayer.FEL &&
                metadata.enhancementLayer == DolbyVisionEnhancementLayer.FEL
            val mergedEl = if (previous.enhancementLayer == DolbyVisionEnhancementLayer.FEL || upgradingToFel) {
                DolbyVisionEnhancementLayer.FEL
            } else {
                previous.enhancementLayer ?: metadata.enhancementLayer
            }
            val mergedCm = if (upgradingToFel) {
                metadata.cmVersion ?: previous.cmVersion
            } else {
                previous.cmVersion ?: metadata.cmVersion
            }
            metadata.copy(
                profile = previous.profile,
                enhancementLayer = mergedEl,
                cmVersion = mergedCm
            )
        }
        if (previous == null || merged != previous) {
            state.detectedRpuMetadata = merged
            if (isPrimaryStatsTrack(trackNumber)) {
                onRpuMetadataDetected(merged)
            }
        }

        val effective = state.detectedRpuMetadata ?: merged
        val isMelCandidate = effective.profile == 7 &&
            effective.enhancementLayer == DolbyVisionEnhancementLayer.MEL
        if (isMelCandidate) {
            state.melSamplesSeen++
            if (state.melSamplesSeen >= MEL_CONFIRM_SAMPLE_LIMIT) {
                state.rpuInspectionFinalized = true
                return true
            }
            return false
        }

        // If a Profile 7 FEL RPU lacked a CM version (e.g. black lead-in frame without DM
        // extension block), allow subsequent samples within the inspection budget to populate it.
        if (effective.profile == 7 &&
            effective.enhancementLayer == DolbyVisionEnhancementLayer.FEL &&
            effective.cmVersion == null
        ) {
            return false
        }

        state.rpuInspectionFinalized = true
        return true
    }

    private fun inspectFirstRpuInLengthDelimitedSample(
        state: TrackState,
        trackNumber: Int,
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        configBytes: ByteArray?
    ) {
        if (state.rpuInspectionFinalized || state.rpuInspectSamplesChecked >= RPU_INSPECT_SAMPLE_LIMIT) return
        if (nalUnitLengthFieldLength !in 1..4) return
        state.rpuInspectSamplesChecked++
        var offset = 0
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize < 0) return
            offset += nalUnitLengthFieldLength
            if (nalSize > sampleLength - offset) return
            if (nalSize >= 2 && nalUnitTypeAt(sample, offset) == NAL_TYPE_UNSPEC62) {
                inspectRpuNalOnce(state, trackNumber, sample, offset, nalSize, configBytes)
                return
            }
            offset += nalSize
        }
    }

    private fun convertRpuNal(nal: ByteArray, primaryMode: Int, recordStats: Boolean = true): ByteArray? {
        val outLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
            nal, 0, nal.size, primaryMode, zeroLevel5 = zeroDoviLevel5
        )
        if (outLen > 0) {
            if (recordStats) {
                DolbyVisionConversionStats.recordConversionMode(primaryMode, statsGeneration)
            }
            return DoviBridge.rpuOutBuffer.copyOfRange(0, outLen)
        }
        if (config.allowMode2Fallback && primaryMode == 2) {
            val fallbackLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
                nal, 0, nal.size, 1, zeroLevel5 = zeroDoviLevel5
            )
            if (fallbackLen > 0) {
                if (recordStats) {
                    DolbyVisionConversionStats.recordConversionMode(1, statsGeneration)
                }
                return DoviBridge.rpuOutBuffer.copyOfRange(0, fallbackLen)
            }
        }
        return null
    }

    private fun zeroRpuLevel5Nal(nal: ByteArray): ByteArray? {
        val outLen = zeroLevel5Rpu(nal, 0, nal.size)
        return if (outLen > 0) rpuOutputBuffer().copyOfRange(0, outLen) else null
    }

    /**
     * Rewrites only UNSPEC 62 RPU NALs that carry non-zero Dolby Vision Level 5 offsets,
     * leaving all other NALs (including enhancement layer NALs on native DV7) untouched.
     * Avoids copying into [scratch] unless at least one RPU NAL is actually modified.
     */
    private fun zeroLevel5InMp4HevcSampleInto(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4) return false
        var offset = 0
        var changed = false
        val out = scratch
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalFieldStart = offset
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize < 0) return false
            offset += nalUnitLengthFieldLength
            if (offset + nalSize > sampleLength) return false
            val nalType = if (nalSize >= 1) nalUnitTypeAt(sample, offset) else -1
            if (nalType == NAL_TYPE_UNSPEC62) {
                val outLen = zeroLevel5Rpu(sample, offset, nalSize)
                if (outLen > 0) {
                    if (!changed) {
                        out.reset()
                        if (nalFieldStart > 0) {
                            out.write(sample, 0, nalFieldStart)
                        }
                        changed = true
                    }
                    if (!writeLengthField(out, outLen, nalUnitLengthFieldLength)) return false
                    out.write(rpuOutputBuffer(), 0, outLen)
                } else if (changed) {
                    if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                    out.write(sample, offset, nalSize)
                }
            } else if (changed) {
                if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                out.write(sample, offset, nalSize)
            }
            offset += nalSize
        }
        if (offset != sampleLength || !changed) return false
        return out.size() > 0
    }

    private fun rewriteMp4HevcSampleInto(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        mode: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4) return false
        var offset = 0
        var changed = false
        val out = scratch
        out.reset()
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize < 0) return false
            offset += nalUnitLengthFieldLength
            if (offset + nalSize > sampleLength) return false
            val nalType = if (nalSize >= 1) nalUnitTypeAt(sample, offset) else -1
            val layerId = nuhLayerIdAt(sample, offset, nalSize)
            when {
                // Enhancement-layer NAL that isn't the RPU: drop it.
                layerId > 0 && nalType != NAL_TYPE_UNSPEC62 -> changed = true
                // P7 single-track: EL is in type-63 NALs at layer 0.
                nalType == NAL_TYPE_UNSPEC63 -> changed = true
                // RPU NAL: convert directly from sample buffer without JVM allocations
                nalType == NAL_TYPE_UNSPEC62 -> {
                    val outLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
                        sample, offset, nalSize, mode, zeroLevel5 = zeroDoviLevel5
                    )
                    if (outLen > 0) {
                        changed = true
                        if (!writeLengthField(out, outLen, nalUnitLengthFieldLength)) return false
                        out.write(DoviBridge.rpuOutBuffer, 0, outLen)
                    } else {
                        // Conversion failed: forward the ORIGINAL RPU NAL, normalizing the
                        // 2-byte NAL header in place on the output stream. No allocation:
                        // we copy straight from the sample buffer.
                        if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                        if (nalSize >= 2) {
                            out.write(sample[offset].toInt() and 0xFE)
                            out.write(sample[offset + 1].toInt() and 0x07)
                            if (nalSize > 2) out.write(sample, offset + 2, nalSize - 2)
                            changed = true
                        } else {
                            out.write(sample, offset, nalSize)
                        }
                    }
                }
                // Base-layer NAL: forward straight from the sample buffer, no copy.
                else -> {
                    if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                    out.write(sample, offset, nalSize)
                }
            }
            offset += nalSize
        }
        if (offset != sampleLength) return false
        if (!changed) return false
        return out.size() > 0
    }

    private fun appendLengthDelimitedNalToScratch(
        nalPayload: ByteArray,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4 || nalPayload.isEmpty()) return false
        val maxNalSize = when (nalUnitLengthFieldLength) {
            1 -> 0xFF
            2 -> 0xFFFF
            3 -> 0xFFFFFF
            else -> Int.MAX_VALUE
        }
        if (nalPayload.size > maxNalSize) return false
        if (!writeLengthField(scratch, nalPayload.size, nalUnitLengthFieldLength)) return false
        scratch.write(nalPayload)
        return true
    }

    private fun normalizeDolbyVisionCodecString(codecs: String?): String? {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('.').toMutableList()
        if (parts.size < 2) return null
        val prefix = parts[0].lowercase()
        if (prefix != "dvhe" && prefix != "dvh1") return null
        val profileValue = parts[1].toIntOrNull() ?: return null
        if (profileValue != 5 && profileValue != 7) return null
        val width = parts[1].length.coerceAtLeast(2)
        parts[1] = "8".padStart(width, '0')
        return parts.joinToString(".")
    }

    private fun downgradeDolbyVisionCodecStringToHevc(codecs: String?): String? {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('.').toMutableList()
        if (parts.size < 2) return null
        return when (parts[0].lowercase()) {
            "dvhe" -> { parts[0] = "hvc1"; parts.joinToString(".") }
            "dvh1" -> { parts[0] = "hev1"; parts.joinToString(".") }
            else -> null
        }
    }

    private fun resolveProfile(codecs: String?, configBytes: ByteArray?): Int? {
        if (configBytes != null && configBytes.isNotEmpty()) {
            val parsedProfile = runCatching {
                DolbyVisionConfig.parse(ParsableByteArray(configBytes))?.profile
            }.getOrNull()
            if (parsedProfile != null) return parsedProfile
        }
        return resolveProfileFromCodecString(codecs)
    }

    private fun resolveProfileFromCodecString(codecs: String?): Int? {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('.')
        if (parts.size < 2) return null
        val prefix = parts[0].lowercase()
        if (prefix != "dvhe" && prefix != "dvh1") return null
        return parts[1].toIntOrNull()
    }

    private fun nalUnitTypeAt(sample: ByteArray, offset: Int): Int =
        (sample[offset].toInt() ushr 1) and 0x3F

    private fun nuhLayerIdAt(sample: ByteArray, offset: Int, nalSize: Int): Int {
        if (nalSize < 2) return 0
        val b0 = sample[offset].toInt() and 0x01
        val b1 = sample[offset + 1].toInt() and 0xF8
        return (b0 shl 5) or (b1 ushr 3)
    }

    private fun getNuhLayerId(nalPayload: ByteArray): Int {
        if (nalPayload.size < 2) return 0
        val b0 = nalPayload[0].toInt() and 0x01
        val b1 = nalPayload[1].toInt() and 0xF8
        return (b0 shl 5) or (b1 ushr 3)
    }

    private fun normalizeNuhLayerIdToZero(nalPayload: ByteArray): ByteArray {
        if (nalPayload.size < 2 || getNuhLayerId(nalPayload) == 0) return nalPayload
        val out = nalPayload.copyOf()
        out[0] = (out[0].toInt() and 0xFE).toByte()
        out[1] = (out[1].toInt() and 0x07).toByte()
        return out
    }

    private fun readLengthField(data: ByteArray, offset: Int, lengthBytes: Int): Int {
        var value = 0
        for (i in 0 until lengthBytes) {
            value = (value shl 8) or (data[offset + i].toInt() and 0xFF)
        }
        return value
    }

    private fun writeLengthField(out: ByteArrayOutputStream, value: Int, lengthBytes: Int): Boolean {
        if (value < 0) return false
        val maxNalSize = when (lengthBytes) {
            1 -> 0xFF
            2 -> 0xFFFF
            3 -> 0xFFFFFF
            4 -> Int.MAX_VALUE
            else -> return false
        }
        if (value > maxNalSize) return false
        for (shift in (lengthBytes - 1) downTo 0) {
            out.write((value ushr (shift * 8)) and 0xFF)
        }
        return true
    }

    private companion object {
        const val NAL_TYPE_BLA_W_LP = 16
        const val NAL_TYPE_CRA_NUT = 21
        const val NAL_TYPE_UNSPEC62 = 62
        const val NAL_TYPE_UNSPEC63 = 63
        const val DV5_DETECTION_SAMPLE_LIMIT = 15
        const val RPU_INSPECT_SAMPLE_LIMIT = 5
        // Sample up to 3 leading frames when Profile 7 initially looks like MEL so
        // FEL titles with a minimal/black leading frame still upgrade to FEL.
        const val MEL_CONFIRM_SAMPLE_LIMIT = 3
        // Sample up to 3 leading FEL frames in HDR10_PLUS_ONLY mode before finalizing
        // that a FEL stream does not carry HDR10+ SEI metadata.
        const val HDR10_PLUS_CONFIRM_SAMPLE_LIMIT = 3
    }
}

internal const val OMX_DV_ST_DECODER = "OMX.dolby.vision.dvhe.st.decoder"
