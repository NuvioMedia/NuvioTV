package com.nuvio.tv.ui.components.artwork

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.util.lerp
import androidx.palette.graphics.Palette
import com.nuvio.tv.domain.model.BackgroundMode
import kotlin.math.max
import kotlin.math.pow

private const val GRID_SAMPLES = 3
private const val BLUR_RADIUS = 4
private const val BLUR_PASSES = 3
private const val TARGET_LUMINANCE = 0.03f
private const val MIN_GAIN = 0.05f
private const val MAX_GAIN = 1f
private const val HIGHLIGHT_KNEE = 0.09f
private const val SATURATION = 1.35f
private const val REFLECTION_DEPTH = 0.4f
private const val DOMINANT_BLEND = 0.42f
private const val MAX_DOMINANT_LUMINANCE = 0.06f

internal class ArtworkPicture(val pixels: IntArray, val width: Int, val height: Int)

internal class ArtworkPaletteRenderer(
    private val spec: ArtworkBackgroundSpec,
    private val background: Color
) {
    private val backgroundLinear = floatArrayOf(
        toLinear(background.red),
        toLinear(background.green),
        toLinear(background.blue)
    )
    private val closed = ArtworkOpening(spec, 0f)

    fun render(picture: ArtworkPicture?): ArtworkPalette {
        val grid = when {
            picture == null -> flatGrid(background)
            spec.mode == BackgroundMode.DOMINANT_COLOR -> flatGrid(blendDominant(findDominantColor(picture)))
            else -> sampleGrid(picture).also { grid ->
                repeat(BLUR_PASSES) { blur(grid) }
                applyTone(grid)
            }
        }
        return ArtworkPalette(
            solid = IntArray(GRID_WIDTH * GRID_HEIGHT) { cell ->
                OPAQUE or packColor(grid[cell * 3], grid[cell * 3 + 1], grid[cell * 3 + 2])
            },
            edge = renderEdge(spec, closed) { cell, channel -> grid[cell * 3 + channel] }
        )
    }

    private fun flatGrid(color: Color): FloatArray {
        val channels = floatArrayOf(color.red, color.green, color.blue)
        return FloatArray(GRID_WIDTH * GRID_HEIGHT * 3) { channels[it % 3] }
    }

    private fun findDominantColor(picture: ArtworkPicture): Color {
        val bitmap = Bitmap.createBitmap(picture.pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888)
        return Color(Palette.from(bitmap).generate().getDominantColor(background.toArgb()))
    }

    private fun blendDominant(dominant: Color): Color {
        val red = toLinear(lerp(background.red, dominant.red, DOMINANT_BLEND))
        val green = toLinear(lerp(background.green, dominant.green, DOMINANT_BLEND))
        val blue = toLinear(lerp(background.blue, dominant.blue, DOMINANT_BLEND))
        val gain = (MAX_DOMINANT_LUMINANCE / luminance(red, green, blue)).coerceAtMost(1f)
        return Color(toSrgb(red * gain), toSrgb(green * gain), toSrgb(blue * gain))
    }

    private fun sampleGrid(picture: ArtworkPicture): FloatArray {
        val grid = FloatArray(GRID_WIDTH * GRID_HEIGHT * 3)
        val scale = max(spec.mediaWidth / picture.width, spec.mediaHeight / picture.height)
        val pictureLeft = if (spec.isRtl) {
            spec.mediaLeft
        } else {
            spec.mediaLeft + spec.mediaWidth - picture.width * scale
        }
        val columns = IntArray(GRID_WIDTH * GRID_SAMPLES) { i ->
            val position = (i + 0.5f) / (GRID_WIDTH * GRID_SAMPLES) * spec.screenWidth
            reflectedIndex((position - pictureLeft) / scale, picture.width)
        }
        val rows = IntArray(GRID_HEIGHT * GRID_SAMPLES) { i ->
            val position = (i + 0.5f) / (GRID_HEIGHT * GRID_SAMPLES) * spec.screenHeight
            reflectedIndex(position / scale, picture.height)
        }
        val weight = 1f / (GRID_SAMPLES * GRID_SAMPLES)
        for (sampleY in rows.indices) {
            val rowStart = rows[sampleY] * picture.width
            val cellRow = sampleY / GRID_SAMPLES * GRID_WIDTH
            for (sampleX in columns.indices) {
                val pixel = picture.pixels[rowStart + columns[sampleX]]
                val cell = (cellRow + sampleX / GRID_SAMPLES) * 3
                grid[cell] += LINEAR[pixel shr 16 and 0xFF] * weight
                grid[cell + 1] += LINEAR[pixel shr 8 and 0xFF] * weight
                grid[cell + 2] += LINEAR[pixel and 0xFF] * weight
            }
        }
        return grid
    }

    private fun blur(grid: FloatArray) {
        for (y in 0 until GRID_HEIGHT) blurLine(grid, y * GRID_WIDTH * 3, 3, GRID_WIDTH)
        for (x in 0 until GRID_WIDTH) blurLine(grid, x * 3, GRID_WIDTH * 3, GRID_HEIGHT)
    }

    private fun blurLine(grid: FloatArray, start: Int, step: Int, count: Int) {
        val line = FloatArray(count)
        for (channel in 0 until 3) {
            for (i in 0 until count) line[i] = grid[start + channel + i * step]
            for (i in 0 until count) {
                var sum = 0f
                for (d in -BLUR_RADIUS..BLUR_RADIUS) sum += line[(i + d).coerceIn(0, count - 1)]
                grid[start + channel + i * step] = sum / (BLUR_RADIUS * 2 + 1)
            }
        }
    }

    private fun applyTone(grid: FloatArray) {
        var total = 0f
        for (cell in grid.indices step 3) total += luminance(grid[cell], grid[cell + 1], grid[cell + 2])
        val mean = total / (grid.size / 3)
        val gain = if (mean > 0f) (TARGET_LUMINANCE / mean).coerceIn(MIN_GAIN, MAX_GAIN) else 0f
        for (cell in grid.indices step 3) {
            val index = cell / 3
            val down = (index / GRID_WIDTH + 0.5f) / GRID_HEIGHT
            val across = (index % GRID_WIDTH + 0.5f) / GRID_WIDTH
            val fromStart = if (spec.isRtl) 1f - across else across
            val shade = (1f - 0.3f * smoothStep(down)) * (1f - 0.3f * (1f - smoothStep(fromStart / 0.7f)))
            val light = luminance(grid[cell], grid[cell + 1], grid[cell + 2]) * gain
            val level = gain * shade / (1f + light / HIGHLIGHT_KNEE)
            val grey = light * shade / (1f + light / HIGHLIGHT_KNEE)
            for (channel in 0 until 3) {
                val toned = max(0f, grey + (grid[cell + channel] * level - grey) * SATURATION)
                grid[cell + channel] = toSrgb((backgroundLinear[channel] + toned).coerceIn(0f, 1f))
            }
        }
    }

    private companion object {
        val LINEAR = FloatArray(256) { toLinear(it / 255f) }
    }
}

private fun reflectedIndex(position: Float, count: Int): Int {
    val inside = when {
        position < 0f -> -position * REFLECTION_DEPTH
        position > count -> count - (position - count) * REFLECTION_DEPTH
        else -> position
    }
    return inside.toInt().coerceIn(0, count - 1)
}

private fun luminance(red: Float, green: Float, blue: Float): Float =
    red * 0.2126f + green * 0.7152f + blue * 0.0722f

private fun toLinear(value: Float): Float =
    if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)

private fun toSrgb(value: Float): Float =
    if (value <= 0.0031308f) value * 12.92f else 1.055f * value.pow(1f / 2.4f) - 0.055f
