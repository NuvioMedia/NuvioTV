package com.nuvio.tv.ui.components.artwork

import androidx.compose.ui.util.lerp
import kotlin.math.max
import kotlin.math.roundToInt

internal const val GRID_WIDTH = 48
internal const val GRID_HEIGHT = 27
internal const val EDGE_WIDTH = 96
internal const val EDGE_HEIGHT = 48
internal const val OPAQUE = 0xFF shl 24

internal class ArtworkPalette(val solid: IntArray, val edge: IntArray, val glass: IntArray? = null) {
    fun edgeFor(spec: ArtworkBackgroundSpec, openFraction: Float): IntArray =
        renderEdge(spec, ArtworkOpening(spec, openFraction)) { cell, channel ->
            (solid[cell] shr (16 - channel * 8) and 0xFF) / 255f
        }

    fun coverFor(artworkAlpha: Float, edgeAlpha: Float): IntArray = IntArray(edge.size) { index ->
        val pixel = edge[index]
        val covered = (pixel ushr 24) / 255f * edgeAlpha
        (toByte(1f - artworkAlpha * (1f - covered)) shl 24) or (pixel and OPAQUE.inv())
    }

    fun mixedWith(target: ArtworkPalette, progress: Float): ArtworkPalette = ArtworkPalette(
        solid = mixColors(solid, target.solid, progress),
        edge = mixColors(edge, target.edge, progress)
    )
}

internal class ArtworkOpening(spec: ArtworkBackgroundSpec, openFraction: Float) {
    val left = if (spec.isRtl) max(0f, spec.mediaLeft) else lerp(spec.mediaLeft, 0f, openFraction)
    val right = if (spec.isRtl) {
        lerp(spec.mediaLeft + spec.mediaWidth, spec.screenWidth, openFraction)
    } else {
        spec.screenWidth
    }
    val height = lerp(spec.mediaHeight, spec.screenHeight, openFraction)
    val sideFade = spec.mediaWidth * spec.sideFade * (1f - openFraction)
    val bottomFade = spec.bottomFade * (1f - openFraction) * (spec.mediaHeight / height)
}

internal inline fun renderEdge(
    spec: ArtworkBackgroundSpec,
    media: ArtworkOpening,
    gridColor: (cell: Int, channel: Int) -> Float
): IntArray {
    val left = max(0f, media.left)
    val width = media.right - left
    val color = FloatArray(3)
    return IntArray(EDGE_WIDTH * EDGE_HEIGHT) { index ->
        val across = (index % EDGE_WIDTH + 0.5f) / EDGE_WIDTH
        val down = (index / EDGE_WIDTH + 0.5f) / EDGE_HEIGHT
        val gridX = ((left + across * width) / spec.screenWidth * GRID_WIDTH - 0.5f)
            .coerceIn(0f, GRID_WIDTH - 1f)
        val gridY = (down * media.height / spec.screenHeight * GRID_HEIGHT - 0.5f)
            .coerceIn(0f, GRID_HEIGHT - 1f)
        val column = gridX.toInt().coerceAtMost(GRID_WIDTH - 2)
        val row = gridY.toInt().coerceAtMost(GRID_HEIGHT - 2)
        val top = row * GRID_WIDTH + column
        val bottom = top + GRID_WIDTH
        for (channel in 0 until 3) {
            val upper = lerp(gridColor(top, channel), gridColor(top + 1, channel), gridX - column)
            val lower = lerp(gridColor(bottom, channel), gridColor(bottom + 1, channel), gridX - column)
            color[channel] = lerp(upper, lower, gridY - row)
        }
        val fromEdge = if (spec.isRtl) 1f - across else across
        val clear = smoothStep(fromEdge * width / media.sideFade) * smoothStep((1f - down) / media.bottomFade)
        (toByte(1f - clear) shl 24) or packColor(color[0], color[1], color[2])
    }
}

internal fun toByte(value: Float): Int = (value * 255f + 0.5f).toInt().coerceIn(0, 255)

internal fun packColor(red: Float, green: Float, blue: Float): Int =
    (toByte(red) shl 16) or (toByte(green) shl 8) or toByte(blue)

internal fun smoothStep(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun mixColors(from: IntArray, to: IntArray, progress: Float): IntArray {
    val share = (progress * 256f).roundToInt()
    return IntArray(to.size) { index ->
        val start = from[index]
        val end = to[index]
        var mixed = end and OPAQUE
        for (shift in 16 downTo 0 step 8) {
            val channel = start shr shift and 0xFF
            mixed = mixed or (channel + (((end shr shift and 0xFF) - channel) * share + 128 shr 8) shl shift)
        }
        mixed
    }
}
