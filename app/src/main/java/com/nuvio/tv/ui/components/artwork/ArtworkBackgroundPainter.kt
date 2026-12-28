package com.nuvio.tv.ui.components.artwork

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.nuvio.tv.core.player.TrailerSurround
import kotlin.math.roundToInt

internal class ArtworkBackgroundPainter(
    private val spec: ArtworkBackgroundSpec,
    initialPalette: ArtworkPalette
) : TrailerSurround {
    var palette: ArtworkPalette = initialPalette
        private set
    private var textures by mutableStateOf(createTextures(initialPalette))
    private val matrix = Matrix()
    private val replaceMode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    private val solidPaint = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val edgePaint = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)

    suspend fun fadeTo(target: ArtworkPalette, animationSpec: AnimationSpec<Float>) {
        val from = palette
        if (from === target) return
        animate(0f, 1f, animationSpec = animationSpec) { progress, _ ->
            palette = if (progress >= 1f) target else from.mixedWith(target, progress)
            textures = createTextures(palette)
        }
    }

    override fun DrawScope.drawAround(closed: Rect, media: Rect, openFraction: Float) =
        drawFrame(openFraction = openFraction)

    override fun DrawScope.drawUnder() = drawBase()

    fun DrawScope.drawBase(alpha: Float = 1f) {
        if (alpha <= 0f) return
        prepareSolid(0f, 0f, size.width, size.height, alpha)
        drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, solidPaint) }
    }

    fun DrawScope.drawFrame(startInset: Float = 0f, openFraction: Float = 0f) = drawIntoCanvas {
        val canvas = it.nativeCanvas
        val media = ArtworkOpening(spec, openFraction)
        val edge = if (openFraction > 0f) createEdgeTexture(palette.edgeFor(spec, openFraction)) else textures.second
        val height = size.height
        val left = if (spec.isRtl) 0f else -startInset
        val right = left + size.width + startInset
        val unitX = (right - left) / spec.screenWidth
        val mediaBottom = (media.height * height / spec.screenHeight).roundToInt().toFloat()
        prepareSolid(left, 0f, right, height)
        canvas.drawRect(left, mediaBottom, right, height, solidPaint)
        if (spec.isRtl) {
            val mediaRight = left + (media.right * unitX).roundToInt()
            canvas.drawRect(mediaRight, 0f, right, mediaBottom, solidPaint)
            edgePaint.shader = edge.shaderOver(matrix, left, 0f, mediaRight, mediaBottom)
            canvas.drawRect(left, 0f, mediaRight, mediaBottom, edgePaint)
        } else {
            val mediaLeft = left + (media.left * unitX).roundToInt()
            canvas.drawRect(left, 0f, mediaLeft, mediaBottom, solidPaint)
            edgePaint.shader = edge.shaderOver(matrix, mediaLeft, 0f, right, mediaBottom)
            canvas.drawRect(mediaLeft, 0f, right, mediaBottom, edgePaint)
        }
    }

    private fun prepareSolid(left: Float, top: Float, right: Float, bottom: Float, alpha: Float = 1f) {
        solidPaint.shader = textures.first.shaderOver(matrix, left, top, right, bottom)
        solidPaint.alpha = toByte(alpha)
        solidPaint.xfermode = replaceMode.takeIf { alpha >= 1f }
    }
}

internal fun Bitmap.shaderOver(matrix: Matrix, left: Float, top: Float, right: Float, bottom: Float): Shader {
    matrix.setScale((right - left) / width, (bottom - top) / height)
    matrix.postTranslate(left, top)
    return BitmapShader(this, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
}

internal fun createEdgeTexture(colors: IntArray): Bitmap = createTexture(colors, EDGE_WIDTH, EDGE_HEIGHT)

private fun createTexture(colors: IntArray, width: Int, height: Int): Bitmap =
    Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)

private fun createTextures(palette: ArtworkPalette): Pair<Bitmap, Bitmap> =
    createTexture(palette.solid, GRID_WIDTH, GRID_HEIGHT).apply { setHasAlpha(false) } to
        createEdgeTexture(palette.edge)
