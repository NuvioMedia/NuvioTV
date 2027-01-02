package com.nuvio.tv.ui.components.artwork

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

internal val LocalArtworkGlass = compositionLocalOf<ArtworkGlass?> { null }

@Stable
internal class ArtworkGlass(spec: ArtworkBackgroundSpec, initialPalette: ArtworkPalette) {
    var artworkAlpha by mutableStateOf<State<Float>?>(null)
    private val area = spec.glassArea
    private var pixels = initialPalette.glass
    private var texture by mutableStateOf(pixels?.let(::createEdgeTexture))
    private var textureAlpha by mutableFloatStateOf(1f)
    private var previousTexture: Bitmap? = null
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)

    suspend fun fadeTo(palette: ArtworkPalette, animationSpec: AnimationSpec<Float>) {
        if (palette.glass === pixels) return
        pixels = palette.glass
        previousTexture = texture
        textureAlpha = 0f
        texture = pixels?.let(::createEdgeTexture)
        animate(0f, 1f, animationSpec = animationSpec) { progress, _ -> textureAlpha = progress }
        previousTexture = null
    }

    fun DrawScope.drawAt(position: Offset, tint: Color) {
        val alpha = artworkAlpha?.value ?: 1f
        if (alpha > 0f) {
            previousTexture?.let { drawTexture(it, position, alpha) }
            texture?.let { drawTexture(it, position, alpha * textureAlpha) }
        }
        drawRoundRect(tint, cornerRadius = CornerRadius(size.minDimension / 2f))
    }

    private fun DrawScope.drawTexture(texture: Bitmap, position: Offset, alpha: Float) {
        paint.alpha = toByte(alpha)
        paint.shader = texture.shaderOver(
            matrix = matrix,
            left = area.left * density - position.x,
            top = area.top * density - position.y,
            right = area.right * density - position.x,
            bottom = area.bottom * density - position.y
        )
        val radius = size.minDimension / 2f
        drawIntoCanvas {
            it.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, radius, radius, paint)
        }
    }
}

@Composable
internal fun Modifier.artworkGlass(tint: Color = artworkControlColor()): Modifier {
    val glass = LocalArtworkGlass.current ?: return this
    val position = remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { position.value = it.positionInRoot() }
        .graphicsLayer()
        .drawBehind { with(glass) { drawAt(position.value, tint) } }
}
