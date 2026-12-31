package com.nuvio.tv.ui.components.artwork

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.nuvio.tv.core.player.TrailerSurround
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val SMOOTH_WIDTH = 960
private const val SMOOTH_HEIGHT = 540

internal class ArtworkBackgroundPainter(
    private val spec: ArtworkBackgroundSpec,
    initialPalette: ArtworkPalette
) : TrailerSurround {
    var palette: ArtworkPalette = initialPalette
        private set
    private var textures by mutableStateOf(ArtworkTextures(initialPalette))
    private var smoothPalette: ArtworkPalette? = null
    private val matrix = Matrix()
    private val replaceMode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    private val solidPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val edgePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    suspend fun fadeTo(target: ArtworkPalette, animationSpec: AnimationSpec<Float>) {
        val from = palette
        if (from !== target) {
            animate(0f, 1f, animationSpec = animationSpec) { progress, _ ->
                palette = if (progress >= 1f) target else from.mixedWith(target, progress)
                textures = ArtworkTextures(palette)
            }
        }
        smoothTextures()
    }

    suspend fun smoothTextures() {
        val current = palette
        if (smoothPalette === current) return
        val coarse = textures
        textures = withContext(Dispatchers.Default) { coarse.smoothed() }
        smoothPalette = current
    }

    override fun DrawScope.drawAround(closed: Rect, media: Rect, openFraction: Float) =
        drawFrame(openFraction = openFraction)

    override fun DrawScope.drawUnder() = drawBase()

    fun DrawScope.drawBase(alpha: Float = 1f) {
        if (alpha <= 0f) return
        prepareSolid(0f, 0f, size.width, size.height, alpha)
        drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, solidPaint) }
    }

    fun DrawScope.drawPlainBase() = drawRect(Color(palette.solid[palette.solid.size / 2]))

    fun DrawScope.drawOverArtwork(artworkAlpha: Float, edgeAlpha: Float) {
        if (artworkAlpha >= 1f && edgeAlpha >= 1f) {
            drawFrame()
            return
        }
        val cover = createEdgeTexture(palette.coverFor(artworkAlpha, edgeAlpha))
        edgePaint.shader = cover.shaderOver(matrix, 0f, 0f, size.width, size.height)
        edgePaint.isFilterBitmap = true
        drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, edgePaint) }
    }

    fun DrawScope.drawFrame(startInset: Float = 0f, openFraction: Float = 0f) = drawIntoCanvas {
        val canvas = it.nativeCanvas
        val media = ArtworkOpening(spec, openFraction)
        val edge = if (openFraction > 0f) createEdgeTexture(palette.edgeFor(spec, openFraction)) else textures.edge
        val height = size.height
        val left = if (spec.isRtl) 0f else -startInset
        val right = left + size.width + startInset
        val unitX = (right - left) / spec.screenWidth
        val mediaBottom = (media.height * height / spec.screenHeight).roundToInt().toFloat()
        prepareSolid(left, 0f, right, height)
        edgePaint.isFilterBitmap = openFraction > 0f || !textures.isSmooth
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
        val flatColor = textures.flatColor
        solidPaint.shader = if (flatColor == null) textures.solid.shaderOver(matrix, left, top, right, bottom) else null
        solidPaint.color = flatColor ?: OPAQUE
        solidPaint.isFilterBitmap = !textures.isSmooth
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

private class ArtworkTextures(val solid: Bitmap, val edge: Bitmap, val flatColor: Int?, val isSmooth: Boolean = false) {
    constructor(palette: ArtworkPalette) : this(
        solid = createTexture(palette.solid, GRID_WIDTH, GRID_HEIGHT).apply { setHasAlpha(false) },
        edge = createEdgeTexture(palette.edge),
        flatColor = palette.solid[0].takeIf { color -> palette.solid.all { it == color } }
    )

    fun smoothed() = ArtworkTextures(
        solid = if (flatColor == null) solid.smoothed() else solid,
        edge = edge.smoothed(),
        flatColor = flatColor,
        isSmooth = true
    )
}

private fun Bitmap.smoothed(): Bitmap {
    val smooth = Bitmap.createBitmap(SMOOTH_WIDTH, SMOOTH_HEIGHT, Bitmap.Config.ARGB_8888)
    val right = SMOOTH_WIDTH.toFloat()
    val bottom = SMOOTH_HEIGHT.toFloat()
    val paint = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.shader = shaderOver(Matrix(), 0f, 0f, right, bottom)
    paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    Canvas(smooth).drawRect(0f, 0f, right, bottom, paint)
    smooth.setHasAlpha(hasAlpha())
    return smooth
}
