package com.nuvio.tv.core.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes

/**
 * Everything the early peek knows about one HEVC Matroska track that may be promoted from
 * HDR10+ to Dolby Vision Profile 8.1. Filled by the extractor from its `Track`; the
 * container-level checks run on construction ([rejectReason]).
 */
internal class Hdr10PlusDv81Candidate(
    val trackNumber: Int,
    val nalUnitLengthFieldLength: Int,
    val baseFormat: Format,
    val initializationData: List<ByteArray>,
    val width: Int,
    val height: Int,
    val frameDurationNs: Long,
    val hevcBitdepthLuma: Int,
    val hevcBitdepthChroma: Int,
    /** Raw ISO/IEC 23091-2 values from the Matroska Colour element, -1 when absent. */
    val ebmlColorPrimaries: Int,
    val ebmlColorTransfer: Int,
    val ebmlColorRange: Int,
    val ebmlMatrixCoefficients: Int,
    val staticInput: Hdr10StaticMetadataInput,
    isHevc: Boolean,
    hasContentEncryption: Boolean,
    hasContentCompression: Boolean,
    hasStrippedHeaderBytes: Boolean,
    maxBlockAdditionId: Long,
    hasOriginalDolbyVisionSignaling: Boolean,
) {
    var rejectReason: String? = null
        private set
    var decided: Boolean = false
    var blocksScanned: Int = 0
    var firstAccessUnitSeen: Boolean = false

    internal val validatedSps = ArrayList<ByteArray>()
    internal var spsWidth = -1
    internal var spsHeight = -1
    internal var pqSignalled = false
    internal var hvcCEvidence = false
    internal var hvcCSeed: Hdr10PlusDynamicMetadata? = null
    internal var accessUnitEvidence: Hdr10PlusDynamicMetadata? = null
    internal var masteringDisplay: Hdr10MasteringDisplayLuminance? = null
    internal var contentLightLevel: Hdr10ContentLightLevel? = null
    internal var level = -1

    init {
        val reason = when {
            !isHevc -> "not HEVC"
            baseFormat.sampleMimeType != MimeTypes.VIDEO_H265 -> "not plain HEVC (${baseFormat.sampleMimeType})"
            hasOriginalDolbyVisionSignaling -> "native Dolby Vision signalling"
            hasContentEncryption -> "encrypted"
            hasContentCompression -> "content compression"
            hasStrippedHeaderBytes -> "header stripping"
            maxBlockAdditionId != 0L -> "MaxBlockAdditionID $maxBlockAdditionId"
            nalUnitLengthFieldLength !in 1..4 -> "invalid NAL length size"
            width !in 1..DolbyVisionLevelResolver.MAX_WIDTH || height <= 0 -> "unsupported dimensions ${width}x$height"
            frameDurationNs <= 0L -> "unknown cadence (no DefaultDuration)"
            baseFormat.codecs?.startsWith("hvc1.2.") != true &&
                baseFormat.codecs?.startsWith("hev1.2.") != true -> "not Main 10 (${baseFormat.codecs})"
            hevcBitdepthLuma != 10 || hevcBitdepthChroma != 10 -> "not 10-bit"
            !isAllowedIso(ebmlColorPrimaries, HevcSpsColorParser.ISO_PRIMARIES_BT2020) -> "container primaries $ebmlColorPrimaries"
            !isAllowedIso(ebmlColorTransfer, HevcSpsColorParser.ISO_TRANSFER_PQ) -> "container transfer $ebmlColorTransfer"
            !isAllowedIso(ebmlMatrixCoefficients, HevcSpsColorParser.ISO_MATRIX_BT2020_NCL) -> "container matrix $ebmlMatrixCoefficients"
            ebmlColorRange > 1 -> "container range $ebmlColorRange"
            else -> null
        }
        if (reason != null) reject(reason)
        pqSignalled = ebmlColorTransfer == HevcSpsColorParser.ISO_TRANSFER_PQ
    }

    fun reject(reason: String) {
        if (rejectReason == null) rejectReason = reason
    }

    val isRejected: Boolean get() = rejectReason != null

    val hasEvidence: Boolean get() = accessUnitEvidence != null || hvcCEvidence

    private fun isAllowedIso(value: Int, compatible: Int): Boolean =
        value < 0 || value == HevcSpsColorParser.ISO_UNSPECIFIED || value == compatible
}

/** Persisted per-track decision, kept in the extractor across `TrackEntry` re-reads and seeks. */
internal class Hdr10PlusDv81TrackDecision private constructor(
    val trackNumber: Int,
    val session: Hdr10PlusDv81TrackSession?,
    val reason: String?,
) {
    val isPromoted: Boolean get() = session != null

    companion object {
        fun promoted(session: Hdr10PlusDv81TrackSession) =
            Hdr10PlusDv81TrackDecision(session.trackNumber, session, null)

        fun rejected(trackNumber: Int, reason: String) =
            Hdr10PlusDv81TrackDecision(trackNumber, null, reason)
    }
}

/** Early-peek inspection and promotion of HDR10+ HEVC tracks. */
internal object Hdr10PlusDv81Promoter {

    private const val TAG = "Hdr10PlusDv81"

    const val MAX_EARLY_BLOCKS_TO_SCAN = 2
    const val MAX_VALIDATED_SPS = 16

    const val NAL_VPS = 32
    const val NAL_SPS = 33
    const val NAL_EOS = 36
    const val NAL_EOB = 37
    const val NAL_PREFIX_SEI = 39
    const val NAL_SUFFIX_SEI = 40
    const val NAL_UNSPEC62 = 62
    const val NAL_UNSPEC63 = 63

    fun nalType(header0: Byte): Int = (header0.toInt() ushr 1) and 0x3F

    fun nalLayerId(header0: Byte, header1: Byte): Int =
        ((header0.toInt() and 0x01) shl 5) or ((header1.toInt() ushr 3) and 0x1F)

    /** Inspects every NAL unit of the `hvcC` CSD (Annex-B buffers). */
    fun inspectCodecSpecificData(candidate: Hdr10PlusDv81Candidate) {
        if (candidate.isRejected) return
        val scan = SeiEnvelopeScan()
        var sawSps = false
        var seedPayload: Hdr10PlusDynamicMetadata? = null
        var seedConflict = false
        for (buffer in candidate.initializationData) {
            val nals = splitAnnexB(buffer)
            if (nals == null) {
                candidate.reject("unparseable hvcC CSD")
                return
            }
            for (range in nals) {
                val off = range.first
                val len = range.second
                if (len < 2) {
                    candidate.reject("empty NAL in hvcC")
                    return
                }
                val type = nalType(buffer[off])
                val layer = nalLayerId(buffer[off], buffer[off + 1])
                if (layer > 0) {
                    candidate.reject("hvcC NAL type $type with nuh_layer_id $layer")
                    return
                }
                when (type) {
                    NAL_UNSPEC62, NAL_UNSPEC63 -> {
                        candidate.reject("hvcC carries NAL $type")
                        return
                    }
                    NAL_SPS -> {
                        if (!validateNewSps(candidate, buffer, off, len, "hvcC")) return
                        sawSps = true
                    }
                    NAL_PREFIX_SEI, NAL_SUFFIX_SEI -> {
                        if (!scanSei(candidate, buffer, off, len, scan, "hvcC")) return
                        if (scan.validDynamicCount > 0) candidate.hvcCEvidence = true
                        if (scan.conflictingDynamic) seedConflict = true
                        val dynamic = scan.dynamic
                        if (dynamic != null) {
                            if (seedPayload == null) {
                                seedPayload = dynamic
                            } else if (!sameDynamic(seedPayload, dynamic)) {
                                seedConflict = true
                            }
                        }
                    }
                }
            }
        }
        if (!sawSps) {
            candidate.reject("hvcC without SPS")
            return
        }
        candidate.hvcCSeed = if (seedConflict) null else seedPayload
    }

    /**
     * Inspects one length-delimited access unit from the early peek. Returns `false` when the
     * track must be rejected ([Hdr10PlusDv81Candidate.rejectReason] set).
     */
    fun inspectAccessUnit(candidate: Hdr10PlusDv81Candidate, data: ByteArray, off: Int, len: Int): Boolean {
        if (candidate.isRejected) return false
        val lengthSize = candidate.nalUnitLengthFieldLength
        val scan = SeiEnvelopeScan()
        val end = off + len
        var pos = off
        var sawVcl = false
        while (pos < end) {
            if (end - pos < lengthSize) {
                candidate.reject("truncated NAL length in first blocks")
                return false
            }
            var nalSize = 0L
            for (i in 0 until lengthSize) nalSize = (nalSize shl 8) or (data[pos + i].toLong() and 0xFF)
            pos += lengthSize
            if (nalSize == 0L) continue
            if (nalSize == 1L || nalSize > end - pos) {
                candidate.reject("invalid NAL length $nalSize in first blocks")
                return false
            }
            val n = nalSize.toInt()
            val type = nalType(data[pos])
            val layer = nalLayerId(data[pos], data[pos + 1])
            if (layer > 0) {
                candidate.reject("NAL type $type with nuh_layer_id $layer")
                return false
            }
            when {
                type == NAL_UNSPEC62 || type == NAL_UNSPEC63 -> {
                    candidate.reject("NAL $type in first blocks")
                    return false
                }
                type < 32 -> sawVcl = true
                type == NAL_SPS -> {
                    if (n > Hdr10PlusSeiParser.MAX_SEI_NAL_BYTES) {
                        candidate.reject("oversized SPS")
                        return false
                    }
                    if (!isKnownSps(candidate.validatedSps, data, pos, n) &&
                        !validateNewSps(candidate, data, pos, n, "in-band")
                    ) {
                        return false
                    }
                }
                type == NAL_PREFIX_SEI || type == NAL_SUFFIX_SEI -> {
                    if (!scanSei(candidate, data, pos, n, scan, "first blocks")) return false
                    val dynamic = scan.dynamic
                    if (dynamic != null && candidate.accessUnitEvidence == null) {
                        candidate.accessUnitEvidence = dynamic
                    }
                }
            }
            pos += n
        }
        val firstAccessUnit = !candidate.firstAccessUnitSeen
        candidate.firstAccessUnitSeen = true
        if (!sawVcl && firstAccessUnit) {
            candidate.reject("first access unit without a base-layer VCL NAL")
            return false
        }
        return true
    }

    private fun scanSei(
        candidate: Hdr10PlusDv81Candidate,
        data: ByteArray,
        off: Int,
        len: Int,
        scan: SeiEnvelopeScan,
        where: String,
    ): Boolean {
        if (len > Hdr10PlusSeiParser.MAX_SEI_NAL_BYTES) {
            candidate.reject("$where SEI larger than 64 KiB")
            return false
        }
        val rbsp = ByteArray(len)
        val rbspLen = Hdr10PlusSeiParser.unescapeNal(data, off, len, rbsp)
        if (!Hdr10PlusSeiParser.scanSeiRbsp(rbsp, rbspLen, scan)) {
            candidate.reject("$where SEI envelope: ${scan.malformedReason}")
            return false
        }
        if (scan.alternativeTransferIncompatible) {
            candidate.reject("$where alternative transfer SEI is not PQ")
            return false
        }
        scan.masteringDisplay?.let { if (candidate.masteringDisplay == null) candidate.masteringDisplay = it }
        scan.contentLightLevel?.let { if (candidate.contentLightLevel == null) candidate.contentLightLevel = it }
        return true
    }

    private fun validateNewSps(
        candidate: Hdr10PlusDv81Candidate,
        data: ByteArray,
        off: Int,
        len: Int,
        where: String,
    ): Boolean {
        val sps = HevcSpsColorParser.parse(data, off, len)
        if (sps == null) {
            candidate.reject("$where SPS not parseable")
            return false
        }
        if (sps.generalProfileIdc != 2 || !sps.isCompatibleHdr10BaseLayer()) {
            candidate.reject(
                "$where SPS incompatible (profile ${sps.generalProfileIdc}, chroma ${sps.chromaFormatIdc}, " +
                    "${sps.bitDepthLuma}/${sps.bitDepthChroma} bit, primaries ${sps.colourPrimaries}, " +
                    "transfer ${sps.transferCharacteristics}, matrix ${sps.matrixCoeffs}, " +
                    "fullRange ${sps.videoFullRangeFlag}, fieldSeq ${sps.fieldSeqFlag})"
            )
            return false
        }
        if (candidate.spsWidth < 0) {
            candidate.spsWidth = sps.width
            candidate.spsHeight = sps.height
        } else if (candidate.spsWidth != sps.width || candidate.spsHeight != sps.height) {
            candidate.reject("$where SPS dimensions ${sps.width}x${sps.height} differ")
            return false
        }
        if (sps.transferCharacteristics == HevcSpsColorParser.ISO_TRANSFER_PQ) candidate.pqSignalled = true
        if (candidate.validatedSps.size >= MAX_VALIDATED_SPS) {
            candidate.reject("too many distinct SPS")
            return false
        }
        candidate.validatedSps += data.copyOfRange(off, off + len)
        return true
    }

    fun isKnownSps(known: List<ByteArray>, data: ByteArray, off: Int, len: Int): Boolean {
        for (sps in known) {
            if (sps.size != len) continue
            var equal = true
            for (i in 0 until len) {
                if (sps[i] != data[off + i]) {
                    equal = false
                    break
                }
            }
            if (equal) return true
        }
        return false
    }

    private fun sameDynamic(a: Hdr10PlusDynamicMetadata, b: Hdr10PlusDynamicMetadata): Boolean =
        a.applicationVersion == b.applicationVersion &&
            a.averageMaxRgb == b.averageMaxRgb &&
            a.maxScl.contentEquals(b.maxScl) &&
            a.distributionPercentages.contentEquals(b.distributionPercentages) &&
            a.distributionPercentiles.contentEquals(b.distributionPercentiles)

    /** Splits an Annex-B buffer into `(offset, length)` NAL ranges; `null` when it has no start code. */
    fun splitAnnexB(data: ByteArray): List<Pair<Int, Int>>? {
        val starts = ArrayList<Pair<Int, Int>>() // (startCodeOffset, nalBegin)
        var i = 0
        while (i + 2 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                val startCode = if (i > 0 && data[i - 1].toInt() == 0) i - 1 else i
                starts += startCode to i + 3
                i += 3
            } else {
                i++
            }
        }
        if (starts.isEmpty() || starts[0].first != 0) return null
        return starts.mapIndexed { index, (_, begin) ->
            val end = if (index + 1 < starts.size) starts[index + 1].first else data.size
            begin to (end - begin)
        }
    }

    /**
     * Promotes [candidate] (which must carry HDR10+ evidence) or rejects it. Builds the frozen
     * static metadata, cleans every `hvcC` buffer, pre-serializes the static RPU, builds the
     * promoted `video/dolby-vision` format and runs the DV-only decoder pre-check.
     */
    fun promote(candidate: Hdr10PlusDv81Candidate, config: Hdr10PlusToDv81Config): Hdr10PlusDv81TrackDecision {
        val trackNumber = candidate.trackNumber
        candidate.rejectReason?.let { return Hdr10PlusDv81TrackDecision.rejected(trackNumber, it) }
        if (!candidate.hasEvidence) {
            return Hdr10PlusDv81TrackDecision.rejected(trackNumber, "no valid HDR10+ metadata in the first blocks")
        }
        if (!candidate.pqSignalled) {
            return Hdr10PlusDv81TrackDecision.rejected(trackNumber, "PQ transfer not signalled")
        }
        // The coded picture from the SPS (not the container display size) drives the level and the
        // decoder probe, so letterboxed or cropped containers are judged on what is decoded.
        val width = if (candidate.spsWidth > 0) candidate.spsWidth else candidate.width
        val height = if (candidate.spsHeight > 0) candidate.spsHeight else candidate.height
        val level = DolbyVisionLevelResolver.resolveLevel(width, height, candidate.frameDurationNs)
        if (level !in 1..13) {
            return Hdr10PlusDv81TrackDecision.rejected(
                trackNumber,
                "no Dolby Vision level for ${width}x$height at ${candidate.frameDurationNs} ns"
            )
        }
        val staticMetadata = Hdr10PlusToDolbyVisionMapper.resolveStatic(
            candidate.staticInput.copy(
                seiMasteringDisplay = candidate.masteringDisplay,
                seiContentLightLevel = candidate.contentLightLevel,
            )
        )
        val cleanedCsd = try {
            candidate.initializationData.map { HevcHdr10PlusStripper.stripSt2094_40AnnexBStrict(it) ?: it }
        } catch (e: IllegalArgumentException) {
            return Hdr10PlusDv81TrackDecision.rejected(trackNumber, "hvcC cleanup failed: ${e.message}")
        }
        val encoder = DolbyVisionProfile81RpuEncoder()
        val staticRpu = try {
            encoder.encode(
                staticMetadata.staticL1,
                staticMetadata.l6,
                staticMetadata.sourceMinPq,
                staticMetadata.sourceMaxPq,
                sceneRefresh = true,
            )
        } catch (e: IllegalArgumentException) {
            return Hdr10PlusDv81TrackDecision.rejected(trackNumber, "static RPU serialization failed: ${e.message}")
        }
        val seedL1 = candidate.hvcCSeed?.let {
            Hdr10PlusToDolbyVisionMapper.mapDynamic(it, staticMetadata, staticMetadata.staticL1.maxPq)?.l1
        }
        val verifiedFrameRate = DolbyVisionLevelResolver.verifiedFrameRate(candidate.frameDurationNs)
        val marker = Hdr10PlusPromotedFormatMarker(
            statsGeneration = config.statsGeneration,
            trackNumber = trackNumber,
            verifiedFrameRate = verifiedFrameRate,
            verifiedWidth = width,
            verifiedHeight = height,
        )
        val base = candidate.baseFormat
        val existingColor = base.colorInfo
        val colorInfo = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setHdrStaticInfo(existingColor?.hdrStaticInfo)
            .setLumaBitdepth(10)
            .setChromaBitdepth(10)
            .build()
        val promotedFormat = base.buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs(DolbyVisionLevelResolver.codecsString(level))
            .setInitializationData(cleanedCsd)
            .setColorInfo(colorInfo)
            .setCustomData(marker)
            .build()
        val preCheck = try {
            config.decoderPreCheck.check(marker.probeFormat(promotedFormat))
        } catch (e: Exception) {
            Hdr10PlusDv81PreCheckResult(supported = false, reason = "decoder query failed: ${e.javaClass.simpleName}")
        }
        if (!preCheck.supported) {
            return Hdr10PlusDv81TrackDecision.rejected(
                trackNumber,
                "DV decoder pre-check failed: ${preCheck.reason ?: "no promotable decoder"}" +
                    (preCheck.decoderName?.let { " ($it)" } ?: "")
            )
        }
        val session = Hdr10PlusDv81TrackSession(
            trackNumber = trackNumber,
            statsGeneration = config.statsGeneration,
            nalUnitLengthFieldLength = candidate.nalUnitLengthFieldLength,
            staticMetadata = staticMetadata,
            staticFallbackRpu = staticRpu,
            validatedSps = ArrayList(candidate.validatedSps),
            spsWidth = candidate.spsWidth,
            spsHeight = candidate.spsHeight,
            hvcCSeedL1 = seedL1,
            marker = marker,
            level = level,
            preCheck = preCheck,
        )
        session.lastPublishedFormat = promotedFormat
        Log.i(
            TAG,
            "HDR10PLUS_DV81 PROMOTED track=$trackNumber codecs=${promotedFormat.codecs} " +
                "level=$level fps=$verifiedFrameRate decoder=${preCheck.decoderName} " +
                "mime=${preCheck.decoderMimeType} codecMime=${preCheck.decoderCodecMimeType} " +
                "probe=${width}x$height L6=${staticMetadata.l6} " +
                "sourcePq=${staticMetadata.sourceMinPq}/${staticMetadata.sourceMaxPq} " +
                "maxSrc=${staticMetadata.maxMasteringSource} minSrc=${staticMetadata.minMasteringSource} " +
                "seed=${seedL1 != null}"
        )
        return Hdr10PlusDv81TrackDecision.promoted(session)
    }

    fun logRejected(trackNumber: Int, reason: String) {
        Log.i(TAG, "HDR10PLUS_DV81 REJECTED_HEVC track=$trackNumber reason=$reason")
    }
}

/**
 * Runtime state of one promoted track: frozen static metadata and fallback RPU, validated SPS,
 * DTS-order L1 continuity and the reusable buffers of the zero-copy write path. Every RPU is
 * emitted with `scene_refresh_flag = 1`.
 */
internal class Hdr10PlusDv81TrackSession(
    val trackNumber: Int,
    val statsGeneration: Long,
    val nalUnitLengthFieldLength: Int,
    val staticMetadata: Dv81StaticMetadata,
    val staticFallbackRpu: ByteArray,
    private val validatedSps: MutableList<ByteArray>,
    private val spsWidth: Int,
    private val spsHeight: Int,
    /** Initial dynamic L1 from `hvcC`, used only before the first seek. */
    val hvcCSeedL1: DolbyVisionL1?,
    val marker: Hdr10PlusPromotedFormatMarker,
    val level: Int,
    val preCheck: Hdr10PlusDv81PreCheckResult,
) {
    var lastPublishedFormat: Format? = null

    var lastDynamicL1: DolbyVisionL1? = null
        private set
    var hasSeeked: Boolean = false
        private set

    // Per access unit observation (reset with the extractor's per-sample state).
    private var auDynamic: Hdr10PlusDynamicMetadata? = null
    private var auDynamicPayload: ByteArray? = null
    private var auConflicting = false

    // Diagnostics.
    var invalidPayloadCount: Long = 0
        private set
    var conflictingPayloadCount: Long = 0
        private set
    var lastMethod: Dv81L1Method = Dv81L1Method.STATIC_FALLBACK
        private set
    var v0RepairCount: Long = 0
        private set
    var rpuCount: Long = 0
        private set

    /** Holds `L + n` bytes of an atomically read SPS / SEI NAL (length field included). */
    var nalBuffer: ByteArray = ByteArray(Hdr10PlusSeiParser.INITIAL_SEI_BUFFER_BYTES)
        private set
    private var rbsp = ByteArray(Hdr10PlusSeiParser.INITIAL_SEI_BUFFER_BYTES)
    var filteredBuffer: ByteArray =
        ByteArray(HevcHdr10PlusStripper.strictFilterOutputCapacity(Hdr10PlusSeiParser.INITIAL_SEI_BUFFER_BYTES))
        private set
    private val scan = SeiEnvelopeScan()
    private val encoder = DolbyVisionProfile81RpuEncoder()
    private var rpuBuffer: ByteArray = staticFallbackRpu
    private var lastEncodedL1: DolbyVisionL1? = null
    private var lastEncodedRpu: ByteArray? = null

    fun ensureNalBufferCapacity(total: Int): ByteArray {
        if (nalBuffer.size < total) {
            var size = nalBuffer.size
            while (size < total) size *= 2
            nalBuffer = ByteArray(size)
        }
        return nalBuffer
    }

    fun onSeek() {
        lastDynamicL1 = null
        hasSeeked = true
        resetAccessUnit()
    }

    fun resetAccessUnit() {
        auDynamic = null
        auDynamicPayload = null
        auConflicting = false
    }

    fun failure(message: String, cause: Throwable? = null): Hdr10PlusConversionException =
        Hdr10PlusConversionException(
            "HDR10+ to DV8.1 track $trackNumber: $message",
            cause,
            statsGeneration,
            trackNumber
        )

    /** Validates an in-band base-layer SPS at `data[off, off + len)`. */
    @Throws(Hdr10PlusConversionException::class)
    fun checkInBandSps(data: ByteArray, off: Int, len: Int) {
        if (Hdr10PlusDv81Promoter.isKnownSps(validatedSps, data, off, len)) return
        val sps = HevcSpsColorParser.parse(data, off, len) ?: throw failure("unparseable in-band SPS")
        if (sps.generalProfileIdc != 2 || !sps.isCompatibleHdr10BaseLayer()) {
            throw failure("incompatible in-band SPS")
        }
        if (sps.width != spsWidth || sps.height != spsHeight) {
            throw failure("in-band SPS changed dimensions to ${sps.width}x${sps.height}")
        }
        if (validatedSps.size >= Hdr10PlusDv81Promoter.MAX_VALIDATED_SPS) {
            throw failure("too many distinct SPS")
        }
        validatedSps += data.copyOfRange(off, off + len)
    }

    /**
     * Processes a base-layer SEI NAL at `data[off, off + len)`: walks every message, records the
     * access unit's HDR10+ observation and strips ST 2094-40.
     *
     * @return [HevcHdr10PlusStripper.STRICT_FILTER_KEEP] (write the NAL verbatim),
     *     [HevcHdr10PlusStripper.STRICT_FILTER_DROP] (omit it) or the length of the filtered NAL
     *     in [filteredBuffer].
     */
    @Throws(Hdr10PlusConversionException::class)
    fun processSeiNal(data: ByteArray, off: Int, len: Int): Int {
        if (len > Hdr10PlusSeiParser.MAX_SEI_NAL_BYTES) throw failure("SEI larger than 64 KiB")
        if (rbsp.size < len) rbsp = ByteArray(maxOf(len, rbsp.size * 2))
        val rbspLen = Hdr10PlusSeiParser.unescapeNal(data, off, len, rbsp)
        if (!Hdr10PlusSeiParser.scanSeiRbsp(rbsp, rbspLen, scan)) {
            throw failure("malformed SEI envelope: ${scan.malformedReason}")
        }
        if (scan.alternativeTransferIncompatible) throw failure("alternative transfer SEI is not PQ")
        invalidPayloadCount += scan.invalidDynamicCount
        if (scan.conflictingDynamic) {
            auConflicting = true
            conflictingPayloadCount++
        }
        val dynamic = scan.dynamic
        if (dynamic != null && !auConflicting) {
            val payload = rbsp.copyOfRange(scan.firstValidPayloadOffset, scan.firstValidPayloadOffset + scan.firstValidPayloadLength)
            val previous = auDynamicPayload
            if (previous == null) {
                auDynamic = dynamic
                auDynamicPayload = payload
            } else if (!previous.contentEquals(payload)) {
                auConflicting = true
                conflictingPayloadCount++
            }
        }
        if (scan.st2094MessageCount == 0) return HevcHdr10PlusStripper.STRICT_FILTER_KEEP
        val capacity = HevcHdr10PlusStripper.strictFilterOutputCapacity(rbspLen)
        if (filteredBuffer.size < capacity) filteredBuffer = ByteArray(capacity)
        val result = HevcHdr10PlusStripper.filterUnescapedSeiStrictInto(rbsp, rbspLen, filteredBuffer)
        if (result == HevcHdr10PlusStripper.STRICT_FILTER_MALFORMED) throw failure("SEI filter failed")
        return result
    }

    /** Chooses the L1 of the current access unit and updates the DTS-order continuity. */
    fun currentAccessUnitL1(): Dv81L1Decision {
        val inherited = lastDynamicL1 ?: (if (!hasSeeked) hvcCSeedL1 else null)
        val dynamic = auDynamic
        if (dynamic != null && !auConflicting) {
            val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(
                dynamic,
                staticMetadata,
                inheritedMaxPq = (inherited ?: staticMetadata.staticL1).maxPq,
            )
            if (decision != null) {
                lastDynamicL1 = decision.l1
                if (decision.v0DistributionRepaired) onV0DistributionRepaired()
                return decision
            }
        }
        if (inherited != null) return Dv81L1Decision(inherited, Dv81L1Method.INHERITED)
        return Dv81L1Decision(staticMetadata.staticL1, Dv81L1Method.STATIC_FALLBACK)
    }

    /**
     * Builds the RPU NAL (no start code) of the current access unit; returns its length in
     * [rpuBuffer]. Always `scene_refresh_flag = 1`.
     */
    fun buildAccessUnitRpu(): Int {
        val decision = currentAccessUnitL1()
        if (rpuCount == 0L || decision.method != lastMethod) {
            DolbyVisionConversionStats.recordHdr10PlusL1Method(statsGeneration, decision.method.label)
        }
        lastMethod = decision.method
        rpuCount++
        if (decision.method == Dv81L1Method.STATIC_FALLBACK) {
            rpuBuffer = staticFallbackRpu
            return staticFallbackRpu.size
        }
        val cached = lastEncodedRpu
        if (cached != null && lastEncodedL1 == decision.l1) {
            rpuBuffer = cached
            return cached.size
        }
        val encoded = encoder.encode(
            decision.l1,
            staticMetadata.l6,
            staticMetadata.sourceMinPq,
            staticMetadata.sourceMaxPq,
            sceneRefresh = true,
        )
        lastEncodedL1 = decision.l1
        lastEncodedRpu = encoded
        rpuBuffer = encoded
        return encoded.size
    }

    fun rpuBuffer(): ByteArray = rpuBuffer

    private fun onV0DistributionRepaired() {
        v0RepairCount++
        if (v0RepairCount == 1L || v0RepairCount % V0_REPAIR_REPORT_INTERVAL == 0L) {
            if (v0RepairCount == 1L) {
                Log.i(
                    "Hdr10PlusDv81",
                    "HDR10PLUS_DV81 track=$trackNumber v0 distribution repaired (reserved nodes 1/2 skipped)"
                )
            }
            DolbyVisionConversionStats.recordHdr10PlusV0Repairs(statsGeneration, v0RepairCount)
        }
    }

    private companion object {
        const val V0_REPAIR_REPORT_INTERVAL = 240L
    }
}
