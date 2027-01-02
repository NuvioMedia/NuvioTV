package com.nuvio.tv.core.player

import androidx.media3.common.util.CodecSpecificDataUtil
import java.math.BigInteger

/**
 * Resolves the Dolby Vision level (01 to 13) of a converted Profile 8.1 stream from its
 * width and Matroska `DefaultDuration`, using the same table as FFmpeg's `dovi_isom`
 * (max width + max pixels per second, no bitrate term).
 *
 * The frame duration is first snapped to the canonical cadence with the smallest relative
 * error within ±0.05 % (so 16 666 666 ns is exactly 60 fps), then the pixel rate is computed
 * exactly (rounded down) and the first level whose limits are greater than or equal to it is
 * chosen (inclusive comparison: 4K60 = 497 664 000 px/s is level 09).
 */
internal object DolbyVisionLevelResolver {

    const val MAX_WIDTH = 7680
    const val PROFILE_8 = 8

    /** Frame durations above this (under 1 fps) are not a usable video cadence. */
    private const val MAX_FRAME_DURATION_NS = 1_000_000_000L

    private val NANOS_PER_SECOND: BigInteger = BigInteger.valueOf(1_000_000_000L)

    private class Level(val number: Int, val maxWidth: Int, val maxPixelsPerSecond: Long)

    private val LEVELS = arrayOf(
        Level(1, 1280, 22_118_400L),
        Level(2, 1280, 27_648_000L),
        Level(3, 1920, 49_766_400L),
        Level(4, 2560, 62_208_000L),
        Level(5, 3840, 124_416_000L),
        Level(6, 3840, 199_065_600L),
        Level(7, 3840, 248_832_000L),
        Level(8, 3840, 398_131_200L),
        Level(9, 3840, 497_664_000L),
        Level(10, 3840, 995_328_000L),
        Level(11, 7680, 995_328_000L),
        Level(12, 7680, 1_990_656_000L),
        Level(13, 7680, 3_981_312_000L),
    )

    /** A frame rate as an exact rational number. */
    data class Cadence(val numerator: Long, val denominator: Long) {
        val framesPerSecond: Float get() = (numerator.toDouble() / denominator).toFloat()
    }

    private val CANONICAL_CADENCES = listOf(
        Cadence(24_000, 1_001), Cadence(24, 1), Cadence(25, 1),
        Cadence(30_000, 1_001), Cadence(30, 1),
        Cadence(48_000, 1_001), Cadence(48, 1), Cadence(50, 1),
        Cadence(60_000, 1_001), Cadence(60, 1),
        Cadence(120_000, 1_001), Cadence(120, 1),
    )

    /**
     * Returns the canonical cadence with the smallest relative error within ±0.05 % of
     * [frameDurationNs], or `null` when none is close enough.
     */
    fun snapCadence(frameDurationNs: Long): Cadence? {
        if (frameDurationNs <= 0L) return null
        val duration = BigInteger.valueOf(frameDurationNs)
        var best: Cadence? = null
        // Relative error of cadence c: |d * num - 1e9 * den| / (1e9 * den).
        var bestErrorNumerator: BigInteger? = null
        var bestErrorDenominator: BigInteger? = null
        for (cadence in CANONICAL_CADENCES) {
            val num = BigInteger.valueOf(cadence.numerator)
            val den = BigInteger.valueOf(cadence.denominator)
            val errorNumerator = duration.multiply(num).subtract(NANOS_PER_SECOND.multiply(den)).abs()
            val errorDenominator = NANOS_PER_SECOND.multiply(den)
            // Within ±0.05 %: errorNumerator / errorDenominator <= 5 / 10 000.
            if (errorNumerator.multiply(BigInteger.valueOf(10_000L)) >
                errorDenominator.multiply(BigInteger.valueOf(5L))
            ) {
                continue
            }
            val better = bestErrorNumerator == null ||
                errorNumerator.multiply(bestErrorDenominator) < bestErrorNumerator.multiply(errorDenominator)
            if (better) {
                best = cadence
                bestErrorNumerator = errorNumerator
                bestErrorDenominator = errorDenominator
            }
        }
        return best
    }

    /** Frame rate used to verify decoder capabilities (snapped when possible). */
    fun verifiedFrameRate(frameDurationNs: Long): Float {
        if (frameDurationNs <= 0L || frameDurationNs > MAX_FRAME_DURATION_NS) return -1f
        snapCadence(frameDurationNs)?.let { return it.framesPerSecond }
        return (1_000_000_000.0 / frameDurationNs).toFloat()
    }

    /**
     * Returns the Dolby Vision level (1 to 13), or `-1` when the dimensions or the cadence are
     * unusable or no level is large enough.
     */
    fun resolveLevel(width: Int, height: Int, frameDurationNs: Long): Int {
        if (width <= 0 || height <= 0 || width > MAX_WIDTH) return -1
        if (frameDurationNs <= 0L || frameDurationNs > MAX_FRAME_DURATION_NS) return -1
        val pixels = BigInteger.valueOf(width.toLong()).multiply(BigInteger.valueOf(height.toLong()))
        val cadence = snapCadence(frameDurationNs)
        val pixelsPerSecond = if (cadence != null) {
            pixels.multiply(BigInteger.valueOf(cadence.numerator))
                .divide(BigInteger.valueOf(cadence.denominator))
        } else {
            pixels.multiply(NANOS_PER_SECOND).divide(BigInteger.valueOf(frameDurationNs))
        }
        for (level in LEVELS) {
            if (pixelsPerSecond <= BigInteger.valueOf(level.maxPixelsPerSecond) && width <= level.maxWidth) {
                return level.number
            }
        }
        return -1
    }

    /** `dvhe.08.LL` codec string for a resolved level. */
    fun codecsString(level: Int): String {
        require(level in 1..13) { "Invalid Dolby Vision level $level" }
        return CodecSpecificDataUtil.buildDolbyVisionCodecString(PROFILE_8, level)
    }
}
