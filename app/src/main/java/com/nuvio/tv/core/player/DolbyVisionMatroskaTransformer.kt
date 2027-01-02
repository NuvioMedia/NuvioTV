package com.nuvio.tv.core.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.DolbyVisionConfig
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor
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
) : MatroskaExtractor.DolbyVisionSampleTransformer {

    private var lastTransformedLength = 0
    private var rpuInspectionFinalized = false
    private var detectedRpuMetadata: DolbyVisionRpuMetadata? = null
    private var rpuInspectAttempts = 0
    private var melSamplesSeen = 0
    private var blSignalCompatibilityRecorded = false
    private var rpuInspectSamplesChecked = 0

    // Reused across samples; grows to the largest frame once.
    private val scratch = ExposedByteArrayOutputStream(64 * 1024)

    // Cached per-stream once resolved. SEI carrying mastering-display/CLL info
    // is typically only sent on keyframes, so we keep checking each sample
    // until we find it or hit the detection window, rather than deciding off
    // just the first frame.
    private var dv5StripDecision: Boolean? = null
    private var dv5DetectionSamplesChecked = 0

    private fun shouldStripDv5Rpu(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        dv5StripDecision?.let { return it }
        val detected = HevcDvRpuStripper.containsHdr10StaticMetadataSei(
            sample, sampleLength, nalUnitLengthFieldLength
        )
        if (detected) {
            dv5StripDecision = true
            android.util.Log.i("DVStrip", "DV5_STRIP_DECISION: hdr10StaticSeiPresent=true -> STRIP")
            return true
        }
        dv5DetectionSamplesChecked++
        if (dv5DetectionSamplesChecked >= DV5_DETECTION_SAMPLE_LIMIT) {
            dv5StripDecision = false
            android.util.Log.i("DVStrip", "DV5_STRIP_DECISION: hdr10StaticSeiPresent=false after $dv5DetectionSamplesChecked samples -> SKIP")
            return false
        }
        return false
    }

    // Reuses the package-private ExposedByteArrayOutputStream from HevcDvRpuStripper.kt

    override fun onDolbyVisionBlockAdditionalData(
        blockAdditionalData: ByteArray?,
        blockAddIdType: Int,
        dolbyVisionConfigBytes: ByteArray?
    ): ByteArray? {
        if (blockAdditionalData == null) return null
        // Inspect the source RPU before any conversion or stripping mutates/drops it.
        inspectRpuNalOnce(blockAdditionalData, 0, blockAdditionalData.size, dolbyVisionConfigBytes)
        val profile = resolveProfile(null, dolbyVisionConfigBytes)
        if (config.shouldStripDv(profile, stripRpuOnly)) return ByteArray(0)
        if (config.shouldConvert(profile)) {
            // Single conversion site for BlockAdditional RPUs; transformHevcSample appends as-is.
            return convertRpuNal(blockAdditionalData, config.conversionMode(profile))
        }
        if (zeroDoviLevel5) {
            return zeroRpuLevel5Nal(blockAdditionalData)
        }
        return null
    }

    override fun needsDolbyVisionRpuInspection(): Boolean =
        !rpuInspectionFinalized && rpuInspectAttempts < RPU_INSPECT_SAMPLE_LIMIT && canInspectRpu()

    override fun onDolbyVisionRpuNal(
        rpuNalData: ByteArray,
        dolbyVisionConfigBytes: ByteArray?
    ): Boolean = inspectRpuNalOnce(rpuNalData, 0, rpuNalData.size, dolbyVisionConfigBytes)

    override fun needsDolbyVisionIdr(): Boolean = runCatching {
        MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
            .any { it.name == OMX_DV_ST_DECODER }
    }.getOrDefault(false)

    override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean {
        if (stripHdr10PlusSei) return true
        val isDv = isHevcDolbyVision(codecs, dolbyVisionConfigBytes)
        val profile = resolveProfile(codecs, dolbyVisionConfigBytes)
        if (config.shouldStripDv(profile, stripRpuOnly)) return isDv
        if (zeroDoviLevel5 && isDv) return true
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
    ): ByteArray? {
        val sample = sampleLengthDelimitedData ?: return null
        val profile = resolveProfile(null, dolbyVisionConfigBytes)

        lastTransformedLength = sampleLength

        if (!rpuInspectionFinalized && rpuInspectAttempts < RPU_INSPECT_SAMPLE_LIMIT && canInspectRpu()) {
            inspectFirstRpuInLengthDelimitedSample(
                sample = sample,
                sampleLength = sampleLength,
                nalUnitLengthFieldLength = nalUnitLengthFieldLength,
                configBytes = dolbyVisionConfigBytes
            )
        }

        // HDR10+ filtering can also route ordinary HEVC tracks through this method.
        if (profile != null && config.shouldStripDv(profile, stripRpuOnly)) {
            if (profile == 5) {
                if (!shouldStripDv5Rpu(sample, sampleLength, nalUnitLengthFieldLength)) {
                    if (zeroDoviLevel5 && zeroLevel5InMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength)) {
                        val sanitized = finishScratch()
                        return stripHdr10PlusIfEnabled(sanitized, lastTransformedLength, nalUnitLengthFieldLength) ?: sanitized
                    }
                    return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
                }
            }
            // Use the shared ExposedByteArrayOutputStream scratch buffer to avoid GC allocations on every frame
            val changed = HevcDvRpuStripper.stripRpuLengthDelimited(
                sample, sampleLength, nalUnitLengthFieldLength, scratch
            )
            if (changed) {
                val stripped = finishScratch()
                return stripHdr10PlusIfEnabled(stripped, lastTransformedLength, nalUnitLengthFieldLength) ?: stripped
            }
            return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
        }

        val shouldConvertSample = config.shouldConvert(profile) && !(profile == 5 && !config.convertDv5Rpu)
        if (!shouldConvertSample) {
            if (zeroDoviLevel5 && zeroLevel5InMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength)) {
                val sanitized = finishScratch()
                return stripHdr10PlusIfEnabled(sanitized, lastTransformedLength, nalUnitLengthFieldLength) ?: sanitized
            }
            return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
        }

        val mode = config.conversionMode(profile)
        val baseChanged = rewriteMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength, mode)

        if (blockAdditionalData == null) {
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
    ): String? {
        recordBlSignalCompatibilityOnce(dolbyVisionConfigBytes)
        val profile = resolveProfile(codecs, dolbyVisionConfigBytes)
        // Keep the original Matroska base-layer mapping for Profile 5.
        if (stripRpuOnly && profile == 5) return null
        config.strippedCodecs(codecs, profile, stripRpuOnly)?.let { return it }
        if (!config.shouldConvert(profile)) return null
        DolbyVisionConversionStats.recordSourceProfile(profile, statsGeneration)
        DolbyVisionConversionStats.recordConversionMode(config.conversionMode(profile), statsGeneration)
        val normalized = normalizeDolbyVisionCodecString(codecs)
        return if (normalized != null && normalized != codecs) {
            DolbyVisionConversionStats.recordCodecStringRewrite(statsGeneration)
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

    private fun recordBlSignalCompatibilityOnce(configBytes: ByteArray?) {
        if (blSignalCompatibilityRecorded) return
        val id = DolbyVisionRpuMetadata.parseBlSignalCompatibilityId(configBytes) ?: return
        blSignalCompatibilityRecorded = true
        onBlSignalCompatibilityDetected(id)
    }

    private fun inspectRpuNalOnce(
        data: ByteArray,
        offset: Int,
        len: Int,
        configBytes: ByteArray?
    ): Boolean {
        recordBlSignalCompatibilityOnce(configBytes)
        if (rpuInspectionFinalized) return true
        if (rpuInspectAttempts >= RPU_INSPECT_SAMPLE_LIMIT || !canInspectRpu()) return false
        rpuInspectAttempts++
        val metadata = inspectRpu(data, offset, len) ?: return false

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
                return true
            }
            return false
        }

        rpuInspectionFinalized = true
        return true
    }

    private fun inspectFirstRpuInLengthDelimitedSample(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        configBytes: ByteArray?
    ) {
        if (rpuInspectionFinalized || rpuInspectSamplesChecked >= RPU_INSPECT_SAMPLE_LIMIT) return
        if (nalUnitLengthFieldLength !in 1..4) return
        rpuInspectSamplesChecked++
        var offset = 0
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize < 0) return
            offset += nalUnitLengthFieldLength
            if (nalSize > sampleLength - offset) return
            if (nalSize >= 2 && nalUnitTypeAt(sample, offset) == NAL_TYPE_UNSPEC62) {
                inspectRpuNalOnce(sample, offset, nalSize, configBytes)
                return
            }
            offset += nalSize
        }
    }

    private fun convertRpuNal(nal: ByteArray, primaryMode: Int): ByteArray? {
        val outLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
            nal, 0, nal.size, primaryMode, zeroLevel5 = zeroDoviLevel5
        )
        if (outLen > 0) {
            DolbyVisionConversionStats.recordConversionMode(primaryMode, statsGeneration)
            return DoviBridge.rpuOutBuffer.copyOfRange(0, outLen)
        }
        if (config.allowMode2Fallback && primaryMode == 2) {
            val fallbackLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
                nal, 0, nal.size, 1, zeroLevel5 = zeroDoviLevel5
            )
            if (fallbackLen > 0) {
                DolbyVisionConversionStats.recordConversionMode(1, statsGeneration)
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
        const val NAL_TYPE_UNSPEC62 = 62
        const val NAL_TYPE_UNSPEC63 = 63
        const val DV5_DETECTION_SAMPLE_LIMIT = 15
        const val RPU_INSPECT_SAMPLE_LIMIT = 5
        // Sample up to 3 leading frames when Profile 7 initially looks like MEL so
        // FEL titles with a minimal/black leading frame still upgrade to FEL.
        const val MEL_CONFIRM_SAMPLE_LIMIT = 3
    }
}

internal const val OMX_DV_ST_DECODER = "OMX.dolby.vision.dvhe.st.decoder"
