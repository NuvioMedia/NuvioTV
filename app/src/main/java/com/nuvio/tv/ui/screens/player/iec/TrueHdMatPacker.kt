package com.nuvio.tv.ui.screens.player.iec

import java.util.ArrayDeque

internal class TrueHdMatPacker {

    private val outputQueue = ArrayDeque<ByteArray>()
    private val framePool = ArrayDeque<ByteArray>()
    private var buffer = EMPTY_FRAME
    private var bufferCount = 0
    private val state = MatState()

    fun reset(leadingPaddingBytes: Int = 0) {
        while (outputQueue.isNotEmpty()) recycleFrame(outputQueue.poll())
        recycleFrame(buffer)
        buffer = EMPTY_FRAME
        bufferCount = 0
        state.reset()
        state.padding = leadingPaddingBytes.coerceAtLeast(0)
    }

    fun packAccessUnit(data: ByteArray): Boolean = packAccessUnit(data, 0, data.size)

    fun packAccessUnit(data: ByteArray, offset: Int, length: Int): Boolean {
        if (length < 10 || offset < 0 || offset + length > data.size) return false

        val isMajorSync = isMajorSync(data, offset)
        var info: MajorSyncInfo? = null
        if (isMajorSync) {
            info = parseMajorSync(data, offset, length)
            state.ratebits = info?.ratebits ?: ((data[offset + 8].toInt() and 0xFF) shr 4)
            if (info != null) {
                state.numSubstreams = info.numSubstreams
                state.isAtmos = info.isAtmos
            }
        } else if (!state.prevFrametimeValid) {
            return false
        }

        val frameTime = readU16Be(data, offset + 2)
        var spaceSize = 0
        val frameSamples = 40 shl (state.ratebits and 7)

        state.outputTiming = (state.outputTiming + frameSamples) and 0xFFFF

        if (info?.outputTimingPresent == true) {
            if (state.outputTimingValid && info.outputTiming != state.outputTiming) {
                state.prevFrametimeValid = false
                spaceSize = frameSamples * (64 shr (state.ratebits and 7))
                var prevOutput = (info.outputTiming - frameSamples) and 0xFFFF
                if (prevOutput < frameTime) prevOutput += 0x10000
                val currentOffset = prevOutput - frameTime
                if (state.outputTimeOffset >= currentOffset) {
                    state.padding += (state.outputTimeOffset - currentOffset) *
                        (64 shr (state.ratebits and 7))
                }
            }
            state.outputTiming = info.outputTiming
            state.outputTimingValid = true
        }

        if (state.prevFrametimeValid) {
            spaceSize = ((frameTime - state.prevFrametime) and 0xFFFF) *
                (64 shr (state.ratebits and 7))
        }

        if (spaceSize < state.prevMatFramesize) {
            val align = 64 shr (state.ratebits and 7)
            spaceSize = ((state.prevMatFramesize + align - 1) / align) * align
        }

        state.padding += (spaceSize - state.prevMatFramesize)

        if (state.outputTimingValid) {
            var prevOutput = (state.outputTiming - frameSamples) and 0xFFFF
            if (prevOutput < frameTime) prevOutput += 0x10000
            state.outputTimeOffset = prevOutput - frameTime
        }

        state.prevFrametime = frameTime
        state.prevFrametimeValid = true

        if (bufferCount == 0) {
            writeHeader()
            if (!state.init) {
                state.init = true
                state.matFramesize = 0
            }
        }

        while (state.padding > 0) {
            writePadding()
            if (bufferCount == MAT_BUFFER_SIZE) {
                flushPacket()
                writeHeader()
            }
        }

        var remaining = fillDataBuffer(data, offset, length, Type.DATA)
        if (remaining > 0 || bufferCount == MAT_BUFFER_SIZE) {
            flushPacket()
            if (remaining > 0) {
                writeHeader()
                remaining = fillDataBuffer(data, offset + length - remaining, remaining, Type.DATA)
            }
        }

        state.prevMatFramesize = state.matFramesize
        state.matFramesize = 0
        return outputQueue.isNotEmpty()
    }

    val isSynced: Boolean
        get() = state.prevFrametimeValid

    fun baseSampleRate(): Int = if ((state.ratebits and 8) != 0) 44_100 else 48_000

    fun ratebits(): Int = state.ratebits

    fun encodedSampleRate(): Int = baseSampleRate() shl (state.ratebits and 7).coerceAtMost(2)

    fun numSubstreams(): Int = state.numSubstreams

    fun isAtmos(): Boolean = state.isAtmos

    fun pollFrame(): ByteArray? = outputQueue.poll()

    fun hasFrame(): Boolean = outputQueue.isNotEmpty()

    fun recycleFrame(frame: ByteArray) {
        synchronized(framePool) {
            if (frame.size == MAT_BUFFER_SIZE && framePool.size < FRAME_POOL_LIMIT) {
                framePool.add(frame)
            }
        }
    }

    private fun writeHeader() {
        buffer = synchronized(framePool) { framePool.poll() }?.also { System.arraycopy(ZERO_FRAME, 0, it, 0, MAT_BUFFER_SIZE) } ?: ByteArray(MAT_BUFFER_SIZE)
        val size = BURST_HEADER_SIZE + MAT_START_CODE.size
        System.arraycopy(MAT_START_CODE, 0, buffer, BURST_HEADER_SIZE, MAT_START_CODE.size)
        bufferCount = size
        state.matFramesize += size
        if (state.padding > 0) {
            if (state.padding > size) {
                state.padding -= size
                state.matFramesize = 0
            } else {
                state.matFramesize = size - state.padding
                state.padding = 0
            }
        }
    }

    private fun writePadding() {
        if (state.padding == 0) return
        val remaining = fillDataBuffer(null, 0, state.padding, Type.PADDING)
        if (remaining >= 0) {
            state.padding = remaining
            state.matFramesize = 0
        } else {
            state.padding = 0
            state.matFramesize = -remaining
        }
    }

    private fun appendData(data: ByteArray?, offset: Int, size: Int, type: Type) {
        if (type == Type.DATA && data != null && size > 0) {
            System.arraycopy(data, offset, buffer, bufferCount, size)
        }
        state.matFramesize += size
        bufferCount += size
    }

    private fun fillDataBuffer(data: ByteArray?, offset: Int, size: Int, type: Type): Int {
        if (bufferCount >= MAT_BUFFER_LIMIT) return size
        var remaining = size
        var srcOffset = offset

        if (bufferCount <= MAT_POS_MIDDLE && bufferCount + size > MAT_POS_MIDDLE) {
            val bytesBefore = MAT_POS_MIDDLE - bufferCount
            appendData(data, srcOffset, bytesBefore, type)
            remaining -= bytesBefore
            srcOffset += bytesBefore
            appendData(MAT_MIDDLE_CODE, 0, MAT_MIDDLE_CODE.size, Type.DATA)
            if (type == Type.PADDING) remaining -= MAT_MIDDLE_CODE.size
            if (remaining > 0) {
                remaining = fillDataBuffer(data, srcOffset, remaining, type)
            }
            return remaining
        }

        if (bufferCount + size >= MAT_BUFFER_LIMIT) {
            val bytesBefore = MAT_BUFFER_LIMIT - bufferCount
            appendData(data, srcOffset, bytesBefore, type)
            remaining -= bytesBefore
            appendData(MAT_END_CODE, 0, MAT_END_CODE.size, Type.DATA)
            if (type == Type.PADDING) remaining -= MAT_END_CODE.size
            return remaining
        }

        appendData(data, srcOffset, size, type)
        return 0
    }

    private fun flushPacket() {
        if (bufferCount == 0) return
        outputQueue.add(buffer)
        buffer = EMPTY_FRAME
        bufferCount = 0
    }

    private enum class Type { PADDING, DATA }

    private class MatState {
        var init: Boolean = false
        var ratebits: Int = 0
        var numSubstreams: Int = 0
        var isAtmos: Boolean = false
        var outputTiming: Int = 0
        var outputTimingValid: Boolean = false
        var prevFrametime: Int = 0
        var prevFrametimeValid: Boolean = false
        var matFramesize: Int = 0
        var prevMatFramesize: Int = 0
        var padding: Int = 0
        var outputTimeOffset: Int = 0

        fun reset() {
            init = false
            ratebits = 0
            numSubstreams = 0
            isAtmos = false
            outputTiming = 0
            outputTimingValid = false
            prevFrametime = 0
            prevFrametimeValid = false
            matFramesize = 0
            prevMatFramesize = 0
            padding = 0
            outputTimeOffset = 0
        }
    }

    private class MajorSyncInfo(
        val ratebits: Int,
        val numSubstreams: Int,
        val isAtmos: Boolean,
        val outputTiming: Int,
        val outputTimingPresent: Boolean
    )

    companion object {
        const val MAT_BUFFER_SIZE = 61440
        const val BURST_HEADER_SIZE = 8
        private const val MAT_BUFFER_LIMIT = MAT_BUFFER_SIZE - 24
        private const val MAT_POS_MIDDLE = 30708 + BURST_HEADER_SIZE
        private const val FORMAT_MAJOR_SYNC = 0xF8726FBA.toInt()
        private const val FRAME_POOL_LIMIT = 8
        private val EMPTY_FRAME = ByteArray(0)
        private val ZERO_FRAME = ByteArray(MAT_BUFFER_SIZE)

        val MAT_START_CODE = byteArrayOf(
            0x07, 0x9E.toByte(), 0x00, 0x03, 0x84.toByte(), 0x01, 0x01,
            0x01, 0x80.toByte(), 0x00, 0x56, 0xA5.toByte(), 0x3B, 0xF4.toByte(),
            0x81.toByte(), 0x83.toByte(), 0x49, 0x80.toByte(), 0x77, 0xE0.toByte()
        )
        val MAT_MIDDLE_CODE = byteArrayOf(
            0xC3.toByte(), 0xC1.toByte(), 0x42, 0x49, 0x3B, 0xFA.toByte(),
            0x82.toByte(), 0x83.toByte(), 0x49, 0x80.toByte(), 0x77, 0xE0.toByte()
        )
        val MAT_END_CODE = byteArrayOf(
            0xC3.toByte(), 0xC2.toByte(), 0xC0.toByte(), 0xC4.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x97.toByte(), 0x11, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )

        /**
         * A MAT frame with the start, middle and end codes and nothing else, the same frame the packer
         * emits for a gap in the stream. Written while playback is paused or between seeks it keeps the
         * HDMI bitstream alive without carrying any sound.
         */
        fun paddingOnlyFrame(): ByteArray {
            val frame = ByteArray(MAT_BUFFER_SIZE)
            System.arraycopy(MAT_START_CODE, 0, frame, BURST_HEADER_SIZE, MAT_START_CODE.size)
            System.arraycopy(MAT_MIDDLE_CODE, 0, frame, MAT_POS_MIDDLE, MAT_MIDDLE_CODE.size)
            System.arraycopy(MAT_END_CODE, 0, frame, MAT_BUFFER_LIMIT, MAT_END_CODE.size)
            return frame
        }

        /**
         * Copies [src] into [dst] and replaces every MAT payload byte ahead of the first TrueHD
         * Major Sync access unit with zero padding, leaving the IEC burst header and MAT
         * start/middle/end codes untouched. Prevents orphan split-AU tails or pre-Major-Sync
         * minor AUs from hitting the AVR decoder when content resumes after silence or replay.
         *
         * Returns `true` if a Major Sync AU was found in [src], or `false` if the entire payload
         * was zeroed and sanitization should continue on the following frame.
         */
        fun sanitizeUntilMajorSync(src: ByteArray, dst: ByteArray, iecSwapped: Boolean): Boolean {
            require(src.size == MAT_BUFFER_SIZE && dst.size == MAT_BUFFER_SIZE)
            System.arraycopy(src, 0, dst, 0, MAT_BUFFER_SIZE)
            val firstStart = BURST_HEADER_SIZE + MAT_START_CODE.size
            val halfLen = MAT_POS_MIDDLE - firstStart
            val secondStart = MAT_POS_MIDDLE + MAT_MIDDLE_CODE.size
            val logicalLen = halfLen + (MAT_BUFFER_LIMIT - secondStart)

            fun phys(logical: Int): Int {
                val base = if (logical < halfLen) firstStart + logical else secondStart + (logical - halfLen)
                return if (iecSwapped) base xor 1 else base
            }

            fun u8(logical: Int): Int = src[phys(logical)].toInt() and 0xFF

            var majorAt = -1
            for (pos in 0..logicalLen - 8 step 2) {
                if (u8(pos + 4) == 0xF8 &&
                    u8(pos + 5) == 0x72 &&
                    u8(pos + 6) == 0x6F &&
                    (u8(pos + 7) and 0xFE) == 0xBA
                ) {
                    val word = (u8(pos) shl 8) or u8(pos + 1)
                    val auSize = (word and 0x0FFF) * 2
                    if (auSize >= 10) {
                        majorAt = pos
                        break
                    }
                }
            }

            val zeroEnd = if (majorAt >= 0) majorAt else logicalLen
            for (i in 0 until zeroEnd) {
                dst[phys(i)] = 0
            }
            return majorAt >= 0
        }

        fun trueHdAccessUnitSize(data: ByteArray, offset: Int): Int {
            if (offset + 2 > data.size) return 0
            val word = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            return (word and 0x0FFF) * 2
        }

        fun isMajorSync(data: ByteArray, offset: Int = 0): Boolean {
            if (offset + 8 > data.size) return false
            val sync = readU32Be(data, offset + 4)
            return (sync and 0xFFFFFFFE.toInt()) == (FORMAT_MAJOR_SYNC and 0xFFFFFFFE.toInt())
        }

        private fun parseMajorSync(data: ByteArray, offset: Int, length: Int): MajorSyncInfo? {
            if (offset < 0 || length < 32 || offset + length > data.size) return null
            var majorSyncSize = 28
            if ((data[offset + 29].toInt() and 1) != 0) {
                val extensionSize = (data[offset + 30].toInt() and 0xFF) shr 4
                majorSyncSize += 2 + extensionSize * 2
            }
            if (majorSyncSize > length) return null
            val bits = BitReader(data, offset + 4, offset + length)
            bits.skip(32)
            val ratebits = bits.read(4)
            bits.skip(1 + 1 + 2 + 2 + 2 + 5 + 2 + 13 + 16 + 16 + 16 + 1 + 15)
            val numSubstreams = bits.read(4)
            bits.skip(4)
            val substreamInfo = bits.read(8)
            bits.skip((majorSyncSize - 18) * 8)
            for (i in 0 until numSubstreams) {
                val extra = bits.read(1)
                bits.skip(15)
                if (extra != 0) bits.skip(16)
            }
            var outputTiming = 0
            var present = false
            for (i in 0 until numSubstreams) {
                if (bits.read(1) != 0) {
                    if (bits.read(1) != 0) {
                        bits.skip(14)
                        outputTiming = bits.read(16)
                        present = true
                    }
                }
                break
            }
            val isAtmos = numSubstreams >= 4 || (substreamInfo and 0x80) != 0
            return MajorSyncInfo(ratebits, numSubstreams, isAtmos, outputTiming, present)
        }

        private fun readU16Be(data: ByteArray, offset: Int): Int {
            return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        }

        private fun readU32Be(data: ByteArray, offset: Int): Int {
            return ((data[offset].toInt() and 0xFF) shl 24) or
                ((data[offset + 1].toInt() and 0xFF) shl 16) or
                ((data[offset + 2].toInt() and 0xFF) shl 8) or
                (data[offset + 3].toInt() and 0xFF)
        }
    }

    private class BitReader(
        private val data: ByteArray,
        startByte: Int,
        endByte: Int
    ) {
        private var bitIndex = startByte * 8
        private val endBit = endByte * 8

        fun skip(n: Int) {
            bitIndex += n
        }

        fun read(n: Int): Int {
            var value = 0
            repeat(n) {
                if (bitIndex >= endBit) return value
                val byte = data[bitIndex / 8].toInt() and 0xFF
                val bit = (byte shr (7 - (bitIndex % 8))) and 1
                value = (value shl 1) or bit
                bitIndex++
            }
            return value
        }
    }
}
