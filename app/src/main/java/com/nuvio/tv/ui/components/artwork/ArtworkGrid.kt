package com.nuvio.tv.ui.components.artwork

import androidx.compose.ui.geometry.Rect
import kotlin.math.max
import kotlin.math.pow

private const val REFLECTION_DEPTH = 0.4f

private val LINEAR = FloatArray(256) { toLinear(it / 255f) }

internal class ArtworkPicture(val pixels: IntArray, val width: Int, val height: Int)

internal class ArtworkGrid(private val width: Int, private val height: Int) {
    val channels = FloatArray(width * height * 3)

    fun blur(radius: Int, passes: Int) = repeat(passes) {
        for (y in 0 until height) blurLine(y * width * 3, 3, width, radius)
        for (x in 0 until width) blurLine(x * 3, width * 3, height, radius)
    }

    private fun blurLine(start: Int, step: Int, count: Int, radius: Int) {
        val line = FloatArray(count)
        for (channel in 0 until 3) {
            for (i in 0 until count) line[i] = channels[start + channel + i * step]
            for (i in 0 until count) {
                var sum = 0f
                for (d in -radius..radius) sum += line[(i + d).coerceIn(0, count - 1)]
                channels[start + channel + i * step] = sum / (radius * 2 + 1)
            }
        }
    }
}

internal fun ArtworkPicture.sample(
    spec: ArtworkBackgroundSpec,
    area: Rect,
    gridWidth: Int,
    gridHeight: Int,
    samples: Int
): ArtworkGrid {
    val grid = ArtworkGrid(gridWidth, gridHeight)
    val scale = max(spec.mediaWidth / width, spec.mediaHeight / height)
    val pictureLeft = if (spec.isRtl) spec.mediaLeft else spec.mediaLeft + spec.mediaWidth - width * scale
    val columns = IntArray(gridWidth * samples) { i ->
        val position = area.left + (i + 0.5f) / (gridWidth * samples) * area.width
        reflectedIndex((position - pictureLeft) / scale, width)
    }
    val rows = IntArray(gridHeight * samples) { i ->
        val position = area.top + (i + 0.5f) / (gridHeight * samples) * area.height
        reflectedIndex(position / scale, height)
    }
    val weight = 1f / (samples * samples)
    for (sampleY in rows.indices) {
        val rowStart = rows[sampleY] * width
        val cellRow = sampleY / samples * gridWidth
        for (sampleX in columns.indices) {
            val pixel = pixels[rowStart + columns[sampleX]]
            val cell = (cellRow + sampleX / samples) * 3
            for (channel in 0 until 3) grid.channels[cell + channel] += linearChannel(pixel, channel) * weight
        }
    }
    return grid
}

private fun reflectedIndex(position: Float, count: Int): Int {
    val inside = when {
        position < 0f -> -position * REFLECTION_DEPTH
        position > count -> count - (position - count) * REFLECTION_DEPTH
        else -> position
    }
    return inside.toInt().coerceIn(0, count - 1)
}

internal fun linearChannel(color: Int, channel: Int): Float = LINEAR[color shr (16 - channel * 8) and 0xFF]

internal fun luminance(red: Float, green: Float, blue: Float): Float =
    red * 0.2126f + green * 0.7152f + blue * 0.0722f

internal fun toLinear(value: Float): Float =
    if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)

internal fun toSrgb(value: Float): Float =
    if (value <= 0.0031308f) value * 12.92f else 1.055f * value.pow(1f / 2.4f) - 0.055f
