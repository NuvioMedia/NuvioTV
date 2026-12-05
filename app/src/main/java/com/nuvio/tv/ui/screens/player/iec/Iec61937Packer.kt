package com.nuvio.tv.ui.screens.player.iec

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class DtsHdPackResult {
    PACKED,
    PACKED_CORE_ONLY,
    DROPPED_OVERFLOW
}

internal object Iec61937Packer {
    const val PREAMBLE1: Short = 0xF872.toShort()
    const val PREAMBLE2: Short = 0x4E1F
    const val TYPE_AC3 = 0x01
    const val TYPE_DTS1 = 0x0B
    const val TYPE_DTS2 = 0x0C
    const val TYPE_DTS3 = 0x0D
    const val TYPE_DTSHD = 0x11
    const val TYPE_EAC3 = 0x15
    const val TYPE_TRUEHD = 0x16
    const val TYPE_PAUSE = 0x03
    const val PAUSE_LENGTH_FIELD = 32
    const val TRUEHD_PAUSE_REP_PERIOD = 4
    const val DATA_OFFSET = 8
    const val TRUEHD_IEC_SIZE = 61440
    const val TRUEHD_LENGTH_FIELD = 61424
    const val DTSHD_START_CODE_SIZE = 12

    private val dtsHdStartCode = byteArrayOf(
        0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xFE.toByte(), 0xFE.toByte()
    )

    fun packTrueHd(matFrame: ByteArray): ByteArray {
        require(matFrame.size == TRUEHD_IEC_SIZE) {
            "MAT frame must be $TRUEHD_IEC_SIZE bytes, was ${matFrame.size}"
        }
        return packTrueHdInPlace(matFrame.copyOf())
    }

    fun packTrueHdInPlace(matFrame: ByteArray): ByteArray {
        require(matFrame.size == TRUEHD_IEC_SIZE) {
            "MAT frame must be $TRUEHD_IEC_SIZE bytes, was ${matFrame.size}"
        }
        val header = ByteBuffer.wrap(matFrame).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0, PREAMBLE1)
        header.putShort(2, PREAMBLE2)
        header.putShort(4, TYPE_TRUEHD.toShort())
        header.putShort(6, TRUEHD_LENGTH_FIELD.toShort())
        swapEndian16(matFrame, DATA_OFFSET, matFrame.size - DATA_OFFSET)
        return matFrame
    }

    /**
     * IEC 61937-9 Clause 5.2 pause bursts for TrueHD/Atmos keep-alive on [HbrPayload.IEC_BURST]
     * carriers. Each `TRUEHD_PAUSE_REP_PERIOD * carrierFrameBytes` period is a complete pause
     * packet (`Pc = TYPE_PAUSE`, `Pd = 32` bits, payload word 0 = gap in encoded-rate samples),
     * letting the AVR hold its Dolby Atmos lock and mute cleanly without changing decoder mode.
     */
    fun packTrueHdPauseBurst(
        carrierFrameBytes: Int,
        carrierSampleRate: Int,
        encodedSampleRate: Int,
        periods: Int
    ): ByteArray {
        val periodBytes = TRUEHD_PAUSE_REP_PERIOD * carrierFrameBytes
        if (periodBytes <= DATA_OFFSET || periods <= 0 || carrierSampleRate <= 0 || encodedSampleRate <= 0) {
            return ByteArray(0)
        }
        val gap = (periods.toLong() * TRUEHD_PAUSE_REP_PERIOD * encodedSampleRate / carrierSampleRate)
            .coerceIn(0, 0xFFFF)
            .toInt()
        val out = ByteArray(periods * periodBytes)
        val header = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until periods) {
            val base = i * periodBytes
            header.putShort(base, PREAMBLE1)
            header.putShort(base + 2, PREAMBLE2)
            header.putShort(base + 4, TYPE_PAUSE.toShort())
            header.putShort(base + 6, PAUSE_LENGTH_FIELD.toShort())
            header.putShort(base + DATA_OFFSET, gap.toShort())
        }
        return out
    }

    fun packDtsHd(accessUnit: ByteArray, iecPeriod: Int): ByteArray {
        val out = ByteArray(iecPeriod shl 2)
        packDtsHdInto(ByteBuffer.wrap(accessUnit), iecPeriod, out)
        return out
    }

    fun packDtsHdInto(accessUnit: ByteBuffer, iecPeriod: Int, out: ByteArray) {
        val burstSize = iecPeriod shl 2
        require(out.size == burstSize) {
            "DTS-HD burst must be $burstSize bytes, was ${out.size}"
        }
        out.fill(0)
        val accessUnitSize = accessUnit.remaining()
        val wrappedSize = DTSHD_START_CODE_SIZE + accessUnitSize

        val subtype = dtsHdBurstSubtype(iecPeriod)
        val header = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0, PREAMBLE1)
        header.putShort(2, PREAMBLE2)
        header.putShort(4, (TYPE_DTSHD or (subtype shl 8)).toShort())
        val length = ((wrappedSize + 0x17) and 0xFFFFFFF0.toInt()) - 0x08
        header.putShort(6, length.toShort())
        val payloadBytes = wrappedSize + (wrappedSize and 1)
        val copy = payloadBytes.coerceAtMost(burstSize - DATA_OFFSET)
        val wrappedCopy = copy.coerceAtMost(wrappedSize)
        System.arraycopy(
            dtsHdStartCode, 0, out, DATA_OFFSET, wrappedCopy.coerceAtMost(dtsHdStartCode.size)
        )
        if (wrappedCopy > 10) out[DATA_OFFSET + 10] = ((accessUnitSize shr 8) and 0xFF).toByte()
        if (wrappedCopy > 11) out[DATA_OFFSET + 11] = (accessUnitSize and 0xFF).toByte()
        val accessUnitCopy = (wrappedCopy - DTSHD_START_CODE_SIZE).coerceAtLeast(0)
        accessUnit.get(out, DATA_OFFSET + DTSHD_START_CODE_SIZE, accessUnitCopy)
        accessUnit.position(accessUnit.limit())
        swapEndian16(out, DATA_OFFSET, copy)
    }

    /** Maximum raw DTS-HD access-unit bytes that fit cleanly inside an IEC 61937 burst of [iecPeriod] frames. */
    fun dtsHdMaxAccessUnitBytes(iecPeriod: Int): Int {
        val burstSize = iecPeriod shl 2
        return (burstSize - DATA_OFFSET - DTSHD_START_CODE_SIZE).coerceAtLeast(0)
    }

    /**
     * Primary DTS core frame size in bytes from a big-endian core header (`0x7FFE8001`),
     * or 0 if [data] does not start with a valid big-endian DTS core frame.
     */
    fun dtsCoreFrameSize(data: ByteBuffer): Int {
        val pos = data.position()
        if (data.limit() - pos < 8) return 0
        if (bigEndianWordAt(data, pos) != DTS_CORE_SYNC) return 0
        val b5 = data.get(pos + 5).toInt() and 0xFF
        val b6 = data.get(pos + 6).toInt() and 0xFF
        val b7 = data.get(pos + 7).toInt() and 0xFF
        val size = (((b5 and 0x03) shl 12) or (b6 shl 4) or (b7 ushr 4)) + 1
        return if (size >= 96) size else 0
    }

    /**
     * Packs one DTS-HD access unit without emitting a malformed IEC length when a peak frame
     * exceeds the burst capacity: strips to the DTS core substream when present and fitting, or
     * drops the overflowing frame cleanly.
     */
    fun packDtsHdCheckedInto(accessUnit: ByteBuffer, iecPeriod: Int, out: ByteArray): DtsHdPackResult {
        val maxAu = dtsHdMaxAccessUnitBytes(iecPeriod)
        val remaining = accessUnit.remaining()
        if (remaining <= maxAu) {
            packDtsHdInto(accessUnit, iecPeriod, out)
            return DtsHdPackResult.PACKED
        }
        val coreSize = dtsCoreFrameSize(accessUnit)
        if (coreSize in 96..minOf(remaining, maxAu)) {
            val coreSlice = accessUnit.duplicate()
            coreSlice.limit(coreSlice.position() + coreSize)
            packDtsHdInto(coreSlice, iecPeriod, out)
            accessUnit.position(accessUnit.limit())
            return DtsHdPackResult.PACKED_CORE_ONLY
        }
        accessUnit.position(accessUnit.limit())
        return DtsHdPackResult.DROPPED_OVERFLOW
    }

    /** Burst size in bytes for a plain DTS frame of this many samples, 0 when IEC 61937 has no burst type for it. */
    fun dtsCoreBurstBytes(sampleCount: Int): Int = if (dtsCoreBurstType(sampleCount) != null) sampleCount shl 2 else 0

    fun dtsCoreBurstType(sampleCount: Int): Int? = when (sampleCount) {
        512 -> TYPE_DTS1
        1024 -> TYPE_DTS2
        2048 -> TYPE_DTS3
        else -> null
    }

    /**
     * Packs one plain DTS frame into a stereo IEC 61937 burst. A frame that fills the burst exactly goes without a
     * header, as in IEC 61937-5. False when the frame does not fit, or the sample count has no burst type.
     */
    fun packDtsCoreInto(frame: ByteBuffer, sampleCount: Int, littleEndian: Boolean, out: ByteArray): Boolean {
        val type = dtsCoreBurstType(sampleCount) ?: return false
        val burstSize = sampleCount shl 2
        require(out.size == burstSize) {
            "DTS burst must be $burstSize bytes, was ${out.size}"
        }
        val size = frame.remaining()
        val dataStart = when {
            size == burstSize -> 0
            size <= burstSize - DATA_OFFSET -> DATA_OFFSET
            else -> return false
        }
        out.fill(0)
        if (dataStart == DATA_OFFSET) {
            val header = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            header.putShort(0, PREAMBLE1)
            header.putShort(2, PREAMBLE2)
            header.putShort(4, type.toShort())
            header.putShort(6, (size shl 3).toShort())
        }
        frame.get(out, dataStart, size)
        if (!littleEndian) swapEndian16(out, dataStart, size + (size and 1))
        return true
    }

    fun dtsHdIecPeriod(channelCount: Int, coreSampleCount: Int): Int {
        val samples = if (coreSampleCount > 0) coreSampleCount else 512
        return if (channelCount > 2) samples * 16 else samples * 4
    }

    fun dtsHdChannelMask(channelCount: Int): Int {
        return if (channelCount > 2) 8 else 2
    }

    /**
     * The HDMI carrier a DTS-HD unit needs, from its size or the first component of its extension
     * substream: frames larger than a 2-channel HRA burst or carrying XLL require 8 channels;
     * High Resolution takes 2. Null when the unit does not say.
     */
    fun dtsHdCarrierChannels(accessUnit: ByteBuffer, maxTwoChannelBytes: Int = Int.MAX_VALUE): Int? {
        if (accessUnit.remaining() > maxTwoChannelBytes) return 8
        val end = accessUnit.limit()
        var carrier: Int? = null
        var i = accessUnit.position()
        while (i + DTS_EXSS_MIN_SIZE <= end) {
            if (accessUnit.get(i) == DTS_EXSS_FIRST_BYTE && bigEndianWordAt(accessUnit, i) == DTS_EXSS_SYNC) {
                val component = i + dtsExssHeaderSize(accessUnit, i)
                if (component + 4 <= end) {
                    when (bigEndianWordAt(accessUnit, component)) {
                        DTS_XLL_SYNC -> return 8
                        DTS_XBR_SYNC, DTS_XXCH_SYNC, DTS_X96_SYNC, DTS_XCH_SYNC -> carrier = 2
                    }
                }
            }
            i++
        }
        return carrier
    }

    private fun dtsExssHeaderSize(data: ByteBuffer, exss: Int): Int {
        val bits = ((data.get(exss + 5).toInt() and 0xFF) shl 16) or
            ((data.get(exss + 6).toInt() and 0xFF) shl 8) or
            (data.get(exss + 7).toInt() and 0xFF)
        val wideSizeFields = bits and (1 shl 21) != 0
        return (if (wideSizeFields) (bits shr 9) and 0xFFF else (bits shr 13) and 0xFF) + 1
    }

    private fun bigEndianWordAt(data: ByteBuffer, index: Int): Int =
        ((data.get(index).toInt() and 0xFF) shl 24) or
            ((data.get(index + 1).toInt() and 0xFF) shl 16) or
            ((data.get(index + 2).toInt() and 0xFF) shl 8) or
            (data.get(index + 3).toInt() and 0xFF)

    fun dtsHdBurstSubtype(iecPeriod: Int): Int = when (iecPeriod) {
        512 -> 0
        1024 -> 1
        2048 -> 2
        4096 -> 3
        8192 -> 4
        16384 -> 5
        32768 -> 6
        65536 -> 7
        else -> 4
    }

    private fun swapEndian16(data: ByteArray, offset: Int, length: Int) {
        val end = (offset + (length and 0x7FFFFFFE)).coerceAtMost(data.size)
        var i = offset
        val wordEnd = end - ((end - i) % Long.SIZE_BYTES)
        if (wordEnd > i) {
            val words = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            while (i < wordEnd) {
                val v = words.getLong(i)
                words.putLong(
                    i,
                    ((v and LOW_BYTE_OF_EACH_SHORT) shl 8) or ((v ushr 8) and LOW_BYTE_OF_EACH_SHORT)
                )
                i += Long.SIZE_BYTES
            }
        }
        while (i + 1 < end) {
            val tmp = data[i]
            data[i] = data[i + 1]
            data[i + 1] = tmp
            i += 2
        }
    }

    private const val LOW_BYTE_OF_EACH_SHORT = 0x00FF00FF00FF00FFL
    private const val DTS_CORE_SYNC = 0x7FFE8001
    private const val DTS_EXSS_MIN_SIZE = 8
    private const val DTS_EXSS_FIRST_BYTE: Byte = 0x64
    private const val DTS_EXSS_SYNC = 0x64582025
    private const val DTS_XLL_SYNC = 0x41A29547
    private const val DTS_XBR_SYNC = 0x655E315E
    private const val DTS_XXCH_SYNC = 0x47004A03
    private const val DTS_X96_SYNC = 0x1D95F262
    private const val DTS_XCH_SYNC = 0x5A5A5A5A
}
