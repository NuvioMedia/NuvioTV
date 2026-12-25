package com.nuvio.tv.ui.screens.player.iec

import com.nuvio.tv.ui.screens.player.iec.IecAudioTimestampClock.Companion.framesToUs

/**
 * Frames written to the IEC track that carry no content (keep-alive filler). The media clock skips
 * over them, so a pause or a seek leaves the picture in step with the sound that follows.
 * Positions are absolute track frames since the track was opened.
 */
internal class IecKeepAliveLedger {
    private val starts = LongArray(INITIAL_CAPACITY).let { ArrayListLong(it) }
    private val ends = LongArray(INITIAL_CAPACITY).let { ArrayListLong(it) }

    /** Filler written from [startFrame] (inclusive) to [endFrame] (exclusive). Adjacent runs merge. */
    fun add(startFrame: Long, endFrame: Long) {
        if (endFrame <= startFrame) return
        val last = starts.size - 1
        if (last >= 0 && ends[last] == startFrame) {
            ends[last] = endFrame
        } else {
            starts.add(startFrame)
            ends.add(endFrame)
        }
    }

    /** Map a projected track time to content time, counting only filler after the last seek. */
    fun contentDurationUs(anchorFrame: Long, playedUs: Long, sampleRate: Int): Long {
        var skipped = 0L
        for (i in 0 until starts.size) {
            val end = ends[i] - anchorFrame
            if (end <= 0L) continue
            val start = (starts[i] - anchorFrame).coerceAtLeast(0L)
            if (playedUs < framesToUs(start, sampleRate)) break
            if (playedUs <= framesToUs(end, sampleRate)) {
                return framesToUs(start - skipped, sampleRate)
            }
            skipped += end - start
        }
        return playedUs - framesToUs(skipped, sampleRate)
    }

    fun clear() {
        starts.clear()
        ends.clear()
    }

    fun markFiller(startFrame: Long, endFrame: Long) {
        if (endFrame <= startFrame) return
        val ranges = ArrayList<LongArray>(starts.size + 1)
        for (i in 0 until starts.size) ranges.add(longArrayOf(starts[i], ends[i]))
        ranges.add(longArrayOf(startFrame, endFrame))
        ranges.sortBy { it[0] }
        starts.clear()
        ends.clear()
        for (range in ranges) {
            val last = starts.size - 1
            if (last >= 0 && range[0] <= ends[last]) {
                if (range[1] > ends[last]) ends[last] = range[1]
            } else {
                starts.add(range[0])
                ends.add(range[1])
            }
        }
    }

    private class ArrayListLong(private var values: LongArray) {
        var size: Int = 0
            private set

        operator fun get(index: Int): Long = values[index]

        operator fun set(index: Int, value: Long) {
            values[index] = value
        }

        fun add(value: Long) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }

        fun clear() {
            size = 0
        }
    }

    private companion object {
        const val INITIAL_CAPACITY = 8
    }
}
