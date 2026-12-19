package com.nuvio.tv.ui.screens.player.iec

import java.util.concurrent.ConcurrentHashMap

/**
 * Pure algorithmic generator for spec-compliant Dolby TrueHD silence access units across all 18
 * standard TrueHD profiles (`44.1 / 48 / 88.2 / 96 / 176.4 / 192 kHz` × `2.0 / 5.1 / 7.1`),
 * wrapped into properly paced Dolby MAT 2.0 frames via [TrueHdMatPacker].
 *
 * Every Major Sync header (with dynamic CRC-16 poly `0x002D`), substream restart header (`0x31ea`
 * for <=6ch, `0x31eb` for 8ch/7.1), restart CRC-8 (`0x1D`), substream parity (`0xA9`) + CRC-8
 * (`0x63`), and AU header check nibble is synthesized from first principles — zero binary `.thd`
 * assets, zero hardcoded hex blobs, zero wrap discontinuities.
 */
internal object TrueHdSilence {

    const val MAJOR_SYNC_PERIOD = 16
    private const val MAJOR_SYNC_SIGNATURE = 0xB752
    private const val FORMAT_SYNC_TRUEHD = 0xF8726FBA.toInt()
    private const val RESTART_SYNC_NOISE0 = 0x31EA
    private const val RESTART_SYNC_NOISE1 = 0x31EB
    private const val MLP_PARITY_INIT = 0xA9
    private const val MLP_CRC8_INIT = 0x3C

    enum class Layout(val channels: Int, val substreamCount: Int) {
        STEREO(channels = 2, substreamCount = 1),
        SURROUND_51(channels = 6, substreamCount = 2),
        SURROUND_71(channels = 8, substreamCount = 3)
    }

    internal data class SubstreamSpec(
        val start: Int,
        val end: Int,
        val restartCrcBit: Int
    )

    internal class Profile(
        val ratebits: Int,
        val layout: Layout,
        val auSamples: Int,
        val majorTemplate: ByteArray,
        val minorTemplate: ByteArray,
        val substreams: List<SubstreamSpec>
    )

    private val crc63Table = IntArray(256) { i ->
        var c = i
        repeat(8) {
            c = if ((c and 0x80) != 0) ((c shl 1) xor 0x63) and 0xFF else (c shl 1) and 0xFF
        }
        c
    }

    private val crc2dTable = IntArray(256) { i ->
        var c = i shl 8
        repeat(8) {
            c = if ((c and 0x8000) != 0) ((c shl 1) xor 0x002D) and 0xFFFF else (c shl 1) and 0xFFFF
        }
        c
    }

    private val profileCache = ConcurrentHashMap<Int, Profile>()

    fun ratebitsForSampleRate(sampleRate: Int): Int = when (sampleRate) {
        44_100 -> 8
        88_200 -> 9
        176_400 -> 10
        96_000 -> 1
        192_000 -> 2
        else -> 0
    }

    fun normalizeRatebits(ratebits: Int): Int = (ratebits and 8) or (ratebits and 7).coerceIn(0, 2)

    fun auSamplesForRatebits(ratebits: Int): Int = 40 shl (ratebits and 7).coerceIn(0, 2)

    fun layoutForChannels(channelCount: Int): Layout = when {
        channelCount in 1..2 -> Layout.STEREO
        channelCount >= 7 -> Layout.SURROUND_71
        else -> Layout.SURROUND_51
    }

    fun layoutForSubstreams(numSubstreams: Int): Layout? = when (numSubstreams) {
        1 -> Layout.STEREO
        2 -> Layout.SURROUND_51
        3, 4 -> Layout.SURROUND_71
        else -> null
    }

    fun profileFor(sampleRate: Int, channelCount: Int): Profile =
        profileFor(ratebitsForSampleRate(sampleRate), layoutForChannels(channelCount))

    fun profileFor(ratebits: Int, layout: Layout): Profile {
        val norm = normalizeRatebits(ratebits)
        val key = (norm shl 4) or layout.ordinal
        return profileCache.computeIfAbsent(key) { buildProfile(norm, layout) }
    }

    internal fun patchAccessUnit(
        profile: Profile,
        auIndex: Long,
        majorBuf: ByteArray,
        minorBuf: ByteArray
    ): ByteArray {
        val phase = ((auIndex % MAJOR_SYNC_PERIOD) + MAJOR_SYNC_PERIOD).toInt() % MAJOR_SYNC_PERIOD
        val step = profile.auSamples.toLong()
        val initialInputTiming = (65536L - step) and 0xFFFFL
        val inputTiming = ((initialInputTiming + auIndex * step) and 0xFFFFL).toInt()
        return if (phase == 0) {
            val outputTiming = ((auIndex * step) and 0xFFFFL).toInt()
            for (sub in profile.substreams) {
                patchSubstream(majorBuf, sub, outputTiming)
            }
            patchHeader(majorBuf, inputTiming, profile.substreams.size, hasMajorSync = true)
            majorBuf
        } else {
            patchHeader(minorBuf, inputTiming, profile.substreams.size, hasMajorSync = false)
            minorBuf
        }
    }

    private fun buildProfile(ratebits: Int, layout: Layout): Profile {
        val blocksize = auSamplesForRatebits(ratebits)
        val majorSync = buildMajorSyncHeader(ratebits, layout)
        val subDefs = when (layout) {
            Layout.STEREO -> listOf(Triple(0, 1, RESTART_SYNC_NOISE0))
            Layout.SURROUND_51 -> listOf(
                Triple(0, 1, RESTART_SYNC_NOISE0),
                Triple(2, 5, RESTART_SYNC_NOISE0)
            )
            Layout.SURROUND_71 -> listOf(
                Triple(0, 1, RESTART_SYNC_NOISE0),
                Triple(2, 5, RESTART_SYNC_NOISE0),
                Triple(6, 7, RESTART_SYNC_NOISE1)
            )
        }
        val builtSubs = subDefs.map { (minCh, maxCh, sync) ->
            buildMajorSubstream(minCh, maxCh, blocksize, sync)
        }
        val nsub = builtSubs.size
        val dirSize = nsub * 2
        val subsStart = 4 + majorSync.size + dirSize
        val subsTotalBytes = builtSubs.sumOf { it.first.size }
        val majorAu = ByteArray(subsStart + subsTotalBytes)
        val totalWords = majorAu.size / 2
        majorAu[0] = ((totalWords ushr 8) and 0x0F).toByte()
        majorAu[1] = (totalWords and 0xFF).toByte()
        System.arraycopy(majorSync, 0, majorAu, 4, majorSync.size)

        val specs = ArrayList<SubstreamSpec>(nsub)
        var accWords = 0
        var writePos = subsStart
        for (i in 0 until nsub) {
            val (subBytes, rcrcBit) = builtSubs[i]
            accWords += subBytes.size / 2
            val dirPos = 4 + majorSync.size + i * 2
            // restart_nonexistent=0, crc_present=1 -> 0x2000 | end_in_words
            majorAu[dirPos] = (0x20 or ((accWords ushr 8) and 0x0F)).toByte()
            majorAu[dirPos + 1] = (accWords and 0xFF).toByte()
            System.arraycopy(subBytes, 0, majorAu, writePos, subBytes.size)
            specs.add(SubstreamSpec(start = writePos, end = writePos + subBytes.size, restartCrcBit = rcrcBit))
            writePos += subBytes.size
        }

        val minorSub = buildMinorSubstream()
        val minorSubsStart = 4 + dirSize
        val minorAu = ByteArray(minorSubsStart + nsub * minorSub.size)
        val minorWords = minorAu.size / 2
        minorAu[0] = ((minorWords ushr 8) and 0x0F).toByte()
        minorAu[1] = (minorWords and 0xFF).toByte()
        var minorAccWords = 0
        var minorWritePos = minorSubsStart
        for (i in 0 until nsub) {
            minorAccWords += minorSub.size / 2
            val dirPos = 4 + i * 2
            // restart_nonexistent=1, crc_present=1 -> 0x6000 | end_in_words
            minorAu[dirPos] = (0x60 or ((minorAccWords ushr 8) and 0x0F)).toByte()
            minorAu[dirPos + 1] = (minorAccWords and 0xFF).toByte()
            System.arraycopy(minorSub, 0, minorAu, minorWritePos, minorSub.size)
            minorWritePos += minorSub.size
        }

        val profile = Profile(
            ratebits = ratebits,
            layout = layout,
            auSamples = blocksize,
            majorTemplate = majorAu,
            minorTemplate = minorAu,
            substreams = specs
        )
        // Initialize template timing/check fields cleanly at AU 0 and AU 1.
        patchAccessUnit(profile, 0L, majorAu, minorAu)
        patchAccessUnit(profile, 1L, majorAu, minorAu)
        return profile
    }

    private fun buildMajorSyncHeader(ratebits: Int, layout: Layout): ByteArray {
        val bw = BitWriter(28 * 8)
        bw.put(FORMAT_SYNC_TRUEHD, 32)
        bw.put(ratebits, 4)
        bw.put(0, 4)
        val (chStream1, chStream2, substreamInfo) = when (layout) {
            Layout.STEREO -> Triple(0x01, 0x0001, 0x14)
            Layout.SURROUND_51 -> Triple(0x0F, 0x000F, 0x3C)
            Layout.SURROUND_71 -> Triple(0x0F, 0x004F, 0x7C)
        }
        bw.put(0, 4)
        bw.put(chStream1, 5)
        bw.put(0, 2)
        bw.put(chStream2, 13)
        bw.put(MAJOR_SYNC_SIGNATURE, 16)
        bw.put(0, 16) // flags
        bw.put(0, 16) // reserved
        bw.put(1, 1) // is_vbr
        bw.put(if ((ratebits and 8) != 0) 3482 else 3199, 15) // peak_data_rate
        bw.put(layout.substreamCount, 4)
        bw.put(0, 4) // extended_substream_info(2) + reserved(2)
        bw.put(substreamInfo, 8)
        bw.put(0, 64) // reserved bytes before CRC-16
        val ms = bw.toByteArray(28)
        val crc16 = mlpChecksum16(ms, 26)
        ms[26] = ((crc16 ushr 8) and 0xFF).toByte()
        ms[27] = (crc16 and 0xFF).toByte()
        return ms
    }

    private fun buildMajorSubstream(
        minChannel: Int,
        maxChannel: Int,
        blocksize: Int,
        restartSync: Int
    ): Pair<ByteArray, Int> {
        val bw = BitWriter(512)
        bw.put(1, 1) // params_present
        bw.put(1, 1) // restart_header_present
        bw.put(restartSync, 14)
        bw.put(0, 16) // output_timing (patched per AU)
        bw.put(minChannel, 4)
        bw.put(maxChannel, 4)
        bw.put(maxChannel, 4) // max_matrix_channel
        bw.put(0, 4) // noise_shift
        bw.put(0, 23) // noisegen_seed
        // 19-bit reserved + data_check_present + lossless_check + 16-bit reserved (44 bits)
        bw.put(0x008420, 24)
        bw.put(0, 20)
        for (ch in 0..maxChannel) {
            bw.put(ch, 6) // ch_assign
        }
        val restartCrcBit = bw.bitPos
        bw.put(0, 8) // restart_header_checksum (patched per AU)
        // Decoding params: single block of `blocksize` zero-residual samples
        bw.put(0, 1) // param_presence_flags_present = 0 (all 0xFF)
        bw.put(1, 1) // blocksize_present = 1
        bw.put(blocksize, 9)
        bw.put(0, 1) // matrix_params_present = 0
        bw.put(0, 1) // output_shift_present = 0
        bw.put(0, 1) // quant_step_size_present = 0
        for (ch in minChannel..maxChannel) {
            bw.put(1, 1) // channel_params_present = 1
            bw.put(0, 1) // fir_filter_present = 0
            bw.put(0, 1) // iir_filter_present = 0
            bw.put(0, 1) // huff_offset_present = 0
            bw.put(0, 2) // codebook = 0
            bw.put(0, 5) // huff_lsbs = 0 -> zero residual bits for all samples
        }
        bw.put(1, 1) // end_of_substream = 1
        val out = bw.finishSubstreamBytes()
        finalizeSubstreamChecks(out, restartCrcBit)
        return out to restartCrcBit
    }

    private fun buildMinorSubstream(): ByteArray {
        val bw = BitWriter(32)
        bw.put(0, 1) // params_present = 0 (reuse blocksize/codebook/lsbs)
        bw.put(1, 1) // end_of_substream = 1
        val out = bw.finishSubstreamBytes()
        finalizeSubstreamChecks(out, restartCrcBit = -1)
        return out
    }

    private fun finalizeSubstreamChecks(sub: ByteArray, restartCrcBit: Int) {
        if (restartCrcBit >= 0) {
            val restartCrc = crc1dBits(sub, 0, 2, restartCrcBit - 10) xor
                getBits(sub, 0, restartCrcBit - 8, 8)
            putBits(sub, 0, restartCrcBit, 8, restartCrc)
        }
        var parity = MLP_PARITY_INIT
        for (i in 0 until sub.size - 2) {
            parity = parity xor (sub[i].toInt() and 0xFF)
        }
        sub[sub.size - 2] = parity.toByte()

        var crc = MLP_CRC8_INIT
        for (i in 0 until sub.size - 3) {
            crc = crc63Table[crc xor (sub[i].toInt() and 0xFF)]
        }
        sub[sub.size - 1] = (crc xor (sub[sub.size - 3].toInt() and 0xFF)).toByte()
    }

    private fun mlpChecksum16(buf: ByteArray, length: Int): Int {
        var c = 0
        for (i in 0 until length - 2) {
            c = ((c shl 8) and 0xFFFF) xor crc2dTable[(c ushr 8) xor (buf[i].toInt() and 0xFF)]
        }
        val lastTwo = ((buf[length - 2].toInt() and 0xFF) shl 8) or (buf[length - 1].toInt() and 0xFF)
        return c xor lastTwo
    }

    private fun patchHeader(
        au: ByteArray,
        inputTiming: Int,
        numSubstreams: Int,
        hasMajorSync: Boolean
    ) {
        au[2] = ((inputTiming ushr 8) and 0xFF).toByte()
        au[3] = (inputTiming and 0xFF).toByte()
        var xor = (au[0].toInt() and 0x0F) xor
            (au[1].toInt() and 0xFF) xor
            (au[2].toInt() and 0xFF) xor
            (au[3].toInt() and 0xFF)
        var dirOffset = if (hasMajorSync) 32 else 4
        repeat(numSubstreams) {
            val w0 = au[dirOffset].toInt() and 0xFF
            val w1 = au[dirOffset + 1].toInt() and 0xFF
            xor = xor xor w0 xor w1
            dirOffset += 2
            if ((w0 and 0x80) != 0) {
                xor = xor xor (au[dirOffset].toInt() and 0xFF) xor (au[dirOffset + 1].toInt() and 0xFF)
                dirOffset += 2
            }
        }
        val checkNibble = (((xor ushr 4) xor xor) and 0x0F) xor 0x0F
        au[0] = ((checkNibble shl 4) or (au[0].toInt() and 0x0F)).toByte()
    }

    private fun patchSubstream(au: ByteArray, sub: SubstreamSpec, outputTiming: Int) {
        val start = sub.start
        val end = sub.end
        au[start + 2] = ((outputTiming ushr 8) and 0xFF).toByte()
        au[start + 3] = (outputTiming and 0xFF).toByte()

        val crcBit = sub.restartCrcBit
        val restartCrc = crc1dBits(au, start, 2, crcBit - 10) xor getBits(au, start, crcBit - 8, 8)
        putBits(au, start, crcBit, 8, restartCrc)

        var parity = MLP_PARITY_INIT
        for (i in start until end - 2) {
            parity = parity xor (au[i].toInt() and 0xFF)
        }
        au[end - 2] = parity.toByte()

        var crc = MLP_CRC8_INIT
        for (i in start until end - 3) {
            crc = crc63Table[crc xor (au[i].toInt() and 0xFF)]
        }
        au[end - 1] = (crc xor (au[end - 3].toInt() and 0xFF)).toByte()
    }

    private fun crc1dBits(buf: ByteArray, baseByte: Int, startBit: Int, bitCount: Int): Int {
        var c = 0
        for (bitPos in startBit until startBit + bitCount) {
            val byteVal = buf[baseByte + (bitPos ushr 3)].toInt() and 0xFF
            val bit = (byteVal ushr (7 - (bitPos and 7))) and 1
            val top = (c ushr 7) and 1
            c = ((c shl 1) and 0xFF) xor (if ((top xor bit) != 0) 0x1D else 0)
        }
        return c
    }

    private fun getBits(buf: ByteArray, baseByte: Int, startBit: Int, bitCount: Int): Int {
        var value = 0
        for (k in 0 until bitCount) {
            val bitPos = startBit + k
            val byteVal = buf[baseByte + (bitPos ushr 3)].toInt() and 0xFF
            value = (value shl 1) or ((byteVal ushr (7 - (bitPos and 7))) and 1)
        }
        return value
    }

    private fun putBits(buf: ByteArray, baseByte: Int, startBit: Int, bitCount: Int, value: Int) {
        for (k in 0 until bitCount) {
            val bitPos = startBit + k
            val byteIndex = baseByte + (bitPos ushr 3)
            val mask = 1 shl (7 - (bitPos and 7))
            val bit = (value ushr (bitCount - 1 - k)) and 1
            buf[byteIndex] = if (bit != 0) {
                (buf[byteIndex].toInt() or mask).toByte()
            } else {
                (buf[byteIndex].toInt() and mask.inv()).toByte()
            }
        }
    }

    private class BitWriter(capacityBits: Int) {
        private val bytes = ByteArray((capacityBits + 7) / 8)
        var bitPos: Int = 0
            private set

        fun put(value: Int, count: Int) {
            for (k in count - 1 downTo 0) {
                if (((value ushr k) and 1) != 0) {
                    val idx = bitPos ushr 3
                    bytes[idx] = (bytes[idx].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
                }
                bitPos++
            }
        }

        fun toByteArray(size: Int): ByteArray = bytes.copyOf(size)

        /** Pads to a 16-bit boundary and reserves 2 trailing bytes for parity + CRC-8. */
        fun finishSubstreamBytes(): ByteArray {
            val paddedBits = (bitPos + 15) and 15.inv()
            return bytes.copyOf(paddedBits / 8 + 2)
        }
    }
}

/**
 * Produces spec-compliant 61440-byte MAT frames containing properly paced TrueHD silence access
 * units via [TrueHdMatPacker]. Calling [resetToMajorSync] between pauses ensures every new hold
 * begins with a 5120-byte MAT zero-padding guard followed cleanly by a Major Sync AU at
 * [FIRST_MAJOR_SYNC_OFFSET], while keeping `input_timing` advancing monotonically.
 */
internal class TrueHdSilenceFeeder(
    ratebits: Int,
    layout: TrueHdSilence.Layout
) {
    constructor(sampleRate: Int, channelCount: Int) : this(
        ratebits = TrueHdSilence.ratebitsForSampleRate(sampleRate),
        layout = TrueHdSilence.layoutForChannels(channelCount)
    )

    private val profile = TrueHdSilence.profileFor(ratebits, layout)
    val ratebits: Int get() = profile.ratebits
    val layout: TrueHdSilence.Layout get() = profile.layout
    private val packer = TrueHdMatPacker()
    private val majorBuf = profile.majorTemplate.copyOf()
    private val minorBuf = profile.minorTemplate.copyOf()
    private var auIndex = 0L

    init {
        packer.reset(leadingPaddingBytes = LEADING_GUARD_PADDING_BYTES)
    }

    /** Produces the next 61440-byte raw MAT silence frame. */
    fun nextFrame(): ByteArray {
        var attempts = 0
        while (!packer.hasFrame() && attempts < MAX_AUS_PER_FRAME) {
            val au = TrueHdSilence.patchAccessUnit(profile, auIndex++, majorBuf, minorBuf)
            packer.packAccessUnit(au, 0, au.size)
            attempts++
        }
        return packer.pollFrame() ?: TrueHdMatPacker.paddingOnlyFrame()
    }

    /**
     * Resets MAT packing state so the next [nextFrame] starts with a zero-padding guard
     * (flushing any split content AU left in the AudioTrack) followed cleanly by a Major Sync AU
     * at [FIRST_MAJOR_SYNC_OFFSET], while keeping `input_timing` advancing forward.
     */
    fun resetToMajorSync() {
        packer.reset(leadingPaddingBytes = LEADING_GUARD_PADDING_BYTES)
        val rem = (auIndex % TrueHdSilence.MAJOR_SYNC_PERIOD).toInt()
        if (rem != 0) auIndex += TrueHdSilence.MAJOR_SYNC_PERIOD - rem
    }

    fun recycleFrame(frame: ByteArray) {
        packer.recycleFrame(frame)
    }

    companion object {
        /**
         * 28-byte header + 5120 bytes (2 × 2560-byte AU slots = 1.67 ms) of leading MAT zero
         * padding before the first silence Major Sync AU. Exceeds the 4094-byte theoretical
         * maximum TrueHD AU length so a split content AU ending the preceding frame cannot
         * consume or corrupt the first silence Major Sync.
         */
        const val FIRST_MAJOR_SYNC_OFFSET = 5148
        private const val LEADING_GUARD_PADDING_BYTES = FIRST_MAJOR_SYNC_OFFSET
        private const val MAX_AUS_PER_FRAME = 64
    }
}
