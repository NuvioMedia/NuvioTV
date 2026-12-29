package com.nuvio.tv.ui.components.artwork

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.util.lerp
import androidx.palette.graphics.Palette
import com.nuvio.tv.domain.model.BackgroundMode
import kotlin.math.max

private const val GRID_SAMPLES = 3
private const val BLUR_RADIUS = 4
private const val BLUR_PASSES = 3
private const val TARGET_LUMINANCE = 0.03f
private const val MIN_GAIN = 0.05f
private const val MAX_GAIN = 1f
private const val HIGHLIGHT_KNEE = 0.09f
private const val SATURATION = 1.35f
private const val DOMINANT_BLEND = 0.42f
private const val MAX_DOMINANT_LUMINANCE = 0.06f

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
            else -> tonedGrid(picture)
        }
        val edge = renderEdge(spec, closed) { cell, channel -> grid[cell * 3 + channel] }
        return ArtworkPalette(
            solid = IntArray(GRID_WIDTH * GRID_HEIGHT) { cell ->
                OPAQUE or packColor(grid[cell * 3], grid[cell * 3 + 1], grid[cell * 3 + 2])
            },
            edge = edge,
            glass = if (spec.hasGlass && picture != null) renderGlass(spec, picture, edge) else null
        )
    }

    private fun tonedGrid(picture: ArtworkPicture): FloatArray {
        val screen = Rect(0f, 0f, spec.screenWidth, spec.screenHeight)
        val grid = picture.sample(spec, screen, GRID_WIDTH, GRID_HEIGHT, GRID_SAMPLES)
        grid.blur(BLUR_RADIUS, BLUR_PASSES)
        applyTone(grid.channels)
        return grid.channels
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
}
