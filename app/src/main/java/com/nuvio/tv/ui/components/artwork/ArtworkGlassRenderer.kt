package com.nuvio.tv.ui.components.artwork

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import kotlin.math.max

private const val GLASS_SAMPLES = 2
private const val GLASS_BLUR_RADIUS = 1
private const val GLASS_BLUR_PASSES = 2
private const val MAX_GLASS_LUMINANCE = 0.22f

internal val ArtworkBackgroundSpec.glassArea: Rect
    get() = ArtworkOpening(this, 0f).let { Rect(max(0f, it.left), 0f, it.right, it.height) }

internal fun renderGlass(spec: ArtworkBackgroundSpec, picture: ArtworkPicture, edge: IntArray): IntArray {
    val grid = picture.sample(spec, spec.glassArea, EDGE_WIDTH, EDGE_HEIGHT, GLASS_SAMPLES)
    grid.blur(GLASS_BLUR_RADIUS, GLASS_BLUR_PASSES)
    return IntArray(edge.size) { cell -> limitLight(coverCell(grid, cell, edge[cell])) }
}

private fun coverCell(grid: ArtworkGrid, cell: Int, cover: Int): Int {
    val alpha = (cover ushr 24) / 255f
    fun channel(index: Int) =
        lerp(toSrgb(grid.channels[cell * 3 + index]), (cover shr (16 - index * 8) and 0xFF) / 255f, alpha)
    return packColor(channel(0), channel(1), channel(2))
}

private fun limitLight(color: Int): Int {
    val red = linearChannel(color, 0)
    val green = linearChannel(color, 1)
    val blue = linearChannel(color, 2)
    val gain = MAX_GLASS_LUMINANCE / luminance(red, green, blue)
    if (gain >= 1f) return OPAQUE or color
    return OPAQUE or packColor(toSrgb(red * gain), toSrgb(green * gain), toSrgb(blue * gain))
}
