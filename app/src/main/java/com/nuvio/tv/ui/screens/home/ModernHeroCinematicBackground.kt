package com.nuvio.tv.ui.screens.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.util.lerp
import coil3.BitmapImage
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.nuvio.tv.core.player.LocalBackgroundTrailerController
import com.nuvio.tv.core.player.TrailerSurround
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

private const val PICTURE_WIDTH = 160
private const val PICTURE_HEIGHT = 90
private const val GRID_WIDTH = 48
private const val GRID_HEIGHT = 27
private const val GRID_SAMPLES = 3
private const val BLUR_RADIUS = 4
private const val BLUR_PASSES = 3
private const val EDGE_WIDTH = 96
private const val EDGE_HEIGHT = 48
private const val PALETTE_CACHE_SIZE = 96
private const val TARGET_LUMINANCE = 0.03f
private const val MIN_GAIN = 0.05f
private const val MAX_GAIN = 1f
private const val HIGHLIGHT_KNEE = 0.09f
private const val SATURATION = 1.35f
private const val SIDE_FADE_FRACTION = 0.45f
private const val BOTTOM_FADE_FRACTION = 0.3f
private const val REFLECTION_DEPTH = 0.4f

internal data class HeroCinematicGeometry(
    val screenWidth: Float,
    val screenHeight: Float,
    val mediaLeft: Float,
    val mediaWidth: Float,
    val mediaHeight: Float,
    val isRtl: Boolean
)

internal data class HeroCinematicKey(
    val url: String,
    val geometry: HeroCinematicGeometry,
    val background: Color
)

internal class HeroCinematicPalette(val solid: IntArray, val edge: IntArray)

internal object HeroCinematicState {
    val palettes = LruCache<HeroCinematicKey, HeroCinematicPalette>(PALETTE_CACHE_SIZE)

    var reachesUnderSidebar by mutableStateOf(false)
}

@Stable
internal class HeroCinematicSource {
    var url by mutableStateOf<String?>(null)
    var slots by mutableStateOf<HeroBackdropSlotController<ImageRequest>?>(null)
    var readyUrl by mutableStateOf<String?>(null)
    val loadedUrl: String? get() = slots?.loadedImageModel?.data as? String
    private val heroFade = MutableStateFlow<HeroCinematicFade?>(null)

    fun onHeroChanging() {
        heroFade.value = null
    }

    fun onHeroFading(model: ImageRequest, spec: TweenSpec<Float>) {
        heroFade.value = HeroCinematicFade(model.data, spec)
    }

    fun onHeroChanged(model: ImageRequest) {
        heroFade.compareAndSet(null, HeroCinematicFade(model.data, null))
    }

    suspend fun awaitHeroFade(url: String): TweenSpec<Float>? =
        heroFade.filterNotNull().first { it.url == url }.spec
}

private class HeroCinematicFade(val url: Any, val spec: TweenSpec<Float>?)

internal class HeroCinematicPicture(val pixels: IntArray, val width: Int, val height: Int)

@Composable
internal fun ModernHeroCinematicBackground(
    source: HeroCinematicSource,
    geometry: HeroCinematicGeometry,
    startInset: Dp,
    bgColor: Color
) {
    val context = LocalContext.current
    val renderer = remember(geometry, bgColor) { HeroCinematicRenderer(geometry, bgColor) }
    val painter = remember(renderer) {
        val seed = HeroBackdropState.lastDisplayedUrl
            ?.let { HeroCinematicState.palettes.get(HeroCinematicKey(it, geometry, bgColor)) }
        HeroCinematicPainter(geometry, seed ?: renderer.render(null))
    }

    LaunchedEffect(context, painter) {
        snapshotFlow { source.url }
            .filterNotNull()
            .collectLatest { url ->
                val requestedAt = SystemClock.uptimeMillis()
                val key = HeroCinematicKey(url, geometry, bgColor)
                val palette = HeroCinematicState.palettes.get(key) ?: run {
                    val rendered = renderCachedPicture(context, url, renderer) ?: run {
                        snapshotFlow { source.loadedUrl }.first { it == url }
                        renderCachedPicture(context, url, renderer)
                            ?: loadHeroCinematicPicture(context, url)
                                ?.let { withContext(Dispatchers.Default) { renderer.render(it) } }
                    }
                    rendered?.also { HeroCinematicState.palettes.put(key, it) } ?: renderer.render(null)
                }
                source.readyUrl = url
                val from = painter.palette
                if (from === palette) return@collectLatest
                val fade = source.awaitHeroFade(url) ?: heroBackdropFadeSpec(requestedAt)
                animate(0f, 1f, animationSpec = fade) { progress, _ ->
                    painter.show(from, palette, progress)
                }
            }
    }

    if (startInset.value > 0f) {
        DisposableEffect(Unit) {
            HeroCinematicState.reachesUnderSidebar = true
            onDispose { HeroCinematicState.reachesUnderSidebar = false }
        }
    }

    val trailerController = LocalBackgroundTrailerController.current
    if (trailerController != null) {
        DisposableEffect(trailerController, painter) {
            trailerController.registerSurround(painter)
            onDispose { trailerController.unregisterSurround(painter) }
        }
    }

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer()
            .drawBehind {
                if (trailerController?.isDrawing(painter) == true) return@drawBehind
                val inset = startInset.toPx()
                val left = if (geometry.isRtl) 0f else -inset
                val unitX = (size.width + inset) / geometry.screenWidth
                val unitY = size.height / geometry.screenHeight
                drawIntoCanvas { painter.draw(it.nativeCanvas, left, size.width + inset, size.height, unitX, unitY) }
            }
    )
}

private class HeroCinematicPainter(
    private val geometry: HeroCinematicGeometry,
    initialPalette: HeroCinematicPalette
) : TrailerSurround {
    var palette: HeroCinematicPalette = initialPalette
        private set
    private var textures by mutableStateOf(createTextures(initialPalette))
    private val matrix = Matrix()
    private val solidPaint = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    private val edgePaint = Paint(Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun show(from: HeroCinematicPalette, to: HeroCinematicPalette, progress: Float) {
        palette = if (progress >= 1f) {
            to
        } else {
            HeroCinematicPalette(
                solid = mixColors(from.solid, to.solid, progress),
                edge = mixColors(from.edge, to.edge, progress)
            )
        }
        textures = createTextures(palette)
    }

    override fun DrawScope.drawAround(closed: Rect, media: Rect, openFraction: Float) {
        val unitX = size.width / geometry.screenWidth
        val unitY = size.height / geometry.screenHeight
        drawIntoCanvas { draw(it.nativeCanvas, 0f, size.width, size.height, unitX, unitY, openFraction) }
    }

    override fun DrawScope.drawUnder() {
        solidPaint.shader = textures.first.shaderOver(0f, 0f, size.width, size.height)
        drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, solidPaint) }
    }

    fun draw(
        canvas: Canvas,
        left: Float,
        width: Float,
        height: Float,
        unitX: Float,
        unitY: Float,
        openFraction: Float = 0f
    ) {
        val (solid, closedEdge) = textures
        val media = HeroCinematicOpening(geometry, openFraction)
        val edge = if (openFraction > 0f) createEdgeTexture(renderOpenEdge(media)) else closedEdge
        val right = left + width
        val mediaBottom = (media.height * unitY).roundToInt().toFloat()
        solidPaint.shader = solid.shaderOver(left, 0f, right, height)
        canvas.drawRect(left, mediaBottom, right, height, solidPaint)
        if (geometry.isRtl) {
            val mediaRight = left + (media.right * unitX).roundToInt()
            canvas.drawRect(mediaRight, 0f, right, mediaBottom, solidPaint)
            edgePaint.shader = edge.shaderOver(left, 0f, mediaRight, mediaBottom)
            canvas.drawRect(left, 0f, mediaRight, mediaBottom, edgePaint)
        } else {
            val mediaLeft = left + (media.left * unitX).roundToInt()
            canvas.drawRect(left, 0f, mediaLeft, mediaBottom, solidPaint)
            edgePaint.shader = edge.shaderOver(mediaLeft, 0f, right, mediaBottom)
            canvas.drawRect(mediaLeft, 0f, right, mediaBottom, edgePaint)
        }
    }

    private fun renderOpenEdge(media: HeroCinematicOpening): IntArray {
        val solid = palette.solid
        return renderEdge(geometry, media) { cell, channel ->
            (solid[cell] shr (16 - channel * 8) and 0xFF) / 255f
        }
    }

    private fun Bitmap.shaderOver(left: Float, top: Float, right: Float, bottom: Float): Shader {
        matrix.setScale((right - left) / this.width, (bottom - top) / this.height)
        matrix.postTranslate(left, top)
        return BitmapShader(this, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
    }
}

private class HeroCinematicOpening(geometry: HeroCinematicGeometry, openFraction: Float) {
    val left = if (geometry.isRtl) max(0f, geometry.mediaLeft) else lerp(geometry.mediaLeft, 0f, openFraction)
    val right = if (geometry.isRtl) {
        lerp(geometry.mediaLeft + geometry.mediaWidth, geometry.screenWidth, openFraction)
    } else {
        geometry.screenWidth
    }
    val height = lerp(geometry.mediaHeight, geometry.screenHeight, openFraction)
    val sideFade = geometry.mediaWidth * SIDE_FADE_FRACTION * (1f - openFraction)
    val bottomFade = BOTTOM_FADE_FRACTION * (1f - openFraction) * (geometry.mediaHeight / height)
}

private inline fun renderEdge(
    geometry: HeroCinematicGeometry,
    media: HeroCinematicOpening,
    gridColor: (cell: Int, channel: Int) -> Float
): IntArray {
    val left = max(0f, media.left)
    val width = media.right - left
    val color = FloatArray(3)
    return IntArray(EDGE_WIDTH * EDGE_HEIGHT) { index ->
        val across = (index % EDGE_WIDTH + 0.5f) / EDGE_WIDTH
        val down = (index / EDGE_WIDTH + 0.5f) / EDGE_HEIGHT
        val gridX = ((left + across * width) / geometry.screenWidth * GRID_WIDTH - 0.5f)
            .coerceIn(0f, GRID_WIDTH - 1f)
        val gridY = (down * media.height / geometry.screenHeight * GRID_HEIGHT - 0.5f)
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
        val fromEdge = if (geometry.isRtl) 1f - across else across
        val clear = smoothStep(fromEdge * width / media.sideFade) * smoothStep((1f - down) / media.bottomFade)
        (toByte(1f - clear) shl 24) or packColor(color[0], color[1], color[2])
    }
}

private fun createEdgeTexture(colors: IntArray): Bitmap =
    Bitmap.createBitmap(colors, EDGE_WIDTH, EDGE_HEIGHT, Bitmap.Config.ARGB_8888)

private fun createTextures(palette: HeroCinematicPalette): Pair<Bitmap, Bitmap> =
    Bitmap.createBitmap(palette.solid, GRID_WIDTH, GRID_HEIGHT, Bitmap.Config.ARGB_8888)
        .apply { setHasAlpha(false) } to createEdgeTexture(palette.edge)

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

private suspend fun renderCachedPicture(
    context: Context,
    url: String,
    renderer: HeroCinematicRenderer
): HeroCinematicPalette? {
    val image = context.imageLoader.memoryCache?.get(MemoryCache.Key(url))?.image
    val bitmap = (image as? BitmapImage)?.bitmap ?: return null
    if (Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) return null
    return withContext(Dispatchers.Default) { readPicture(bitmap)?.let(renderer::render) }
}

private fun readPicture(bitmap: Bitmap): HeroCinematicPicture? = try {
    val step = max(1, bitmap.width / PICTURE_WIDTH)
    val width = bitmap.width / step
    val height = bitmap.height / step
    val row = IntArray(bitmap.width)
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        bitmap.getPixels(row, 0, bitmap.width, 0, y * step + step / 2, bitmap.width, 1)
        for (x in 0 until width) pixels[y * width + x] = row[x * step + step / 2]
    }
    HeroCinematicPicture(pixels, width, height).takeIf { width > 0 && height > 0 }
} catch (_: Exception) {
    null
}

private suspend fun loadHeroCinematicPicture(context: Context, url: String): HeroCinematicPicture? {
    val request = ImageRequest.Builder(context)
        .data(url)
        .allowHardware(false)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .size(Size(PICTURE_WIDTH, PICTURE_HEIGHT))
        .build()
    return try {
        val image = (context.imageLoader.execute(request) as? SuccessResult)?.image ?: return null
        withContext(Dispatchers.Default) { readPicture(image.toBitmap()) }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
}

internal class HeroCinematicRenderer(
    private val geometry: HeroCinematicGeometry,
    background: Color
) {
    private val backgroundLinear = floatArrayOf(
        toLinear(background.red),
        toLinear(background.green),
        toLinear(background.blue)
    )

    private val backgroundColor = packColor(background.red, background.green, background.blue)
    private val closed = HeroCinematicOpening(geometry, 0f)

    fun render(picture: HeroCinematicPicture?): HeroCinematicPalette {
        if (picture == null) {
            return HeroCinematicPalette(
                solid = IntArray(GRID_WIDTH * GRID_HEIGHT) { OPAQUE or backgroundColor },
                edge = renderEdge(geometry, closed) { _, channel ->
                    (backgroundColor shr (16 - channel * 8) and 0xFF) / 255f
                }
            )
        }
        val grid = sampleGrid(picture)
        repeat(BLUR_PASSES) { blur(grid) }
        applyTone(grid)
        return HeroCinematicPalette(
            solid = IntArray(GRID_WIDTH * GRID_HEIGHT) { cell ->
                OPAQUE or packColor(grid[cell * 3], grid[cell * 3 + 1], grid[cell * 3 + 2])
            },
            edge = renderEdge(geometry, closed) { cell, channel -> grid[cell * 3 + channel] }
        )
    }

    private fun sampleGrid(picture: HeroCinematicPicture): FloatArray {
        val grid = FloatArray(GRID_WIDTH * GRID_HEIGHT * 3)
        val scale = max(geometry.mediaWidth / picture.width, geometry.mediaHeight / picture.height)
        val pictureLeft = if (geometry.isRtl) {
            geometry.mediaLeft
        } else {
            geometry.mediaLeft + geometry.mediaWidth - picture.width * scale
        }
        val columns = IntArray(GRID_WIDTH * GRID_SAMPLES) { i ->
            val position = (i + 0.5f) / (GRID_WIDTH * GRID_SAMPLES) * geometry.screenWidth
            reflectedIndex((position - pictureLeft) / scale, picture.width)
        }
        val rows = IntArray(GRID_HEIGHT * GRID_SAMPLES) { i ->
            val position = (i + 0.5f) / (GRID_HEIGHT * GRID_SAMPLES) * geometry.screenHeight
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
            val fromStart = if (geometry.isRtl) 1f - across else across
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

private const val OPAQUE = 0xFF shl 24

private fun toByte(value: Float): Int = (value * 255f + 0.5f).toInt().coerceIn(0, 255)

private fun packColor(red: Float, green: Float, blue: Float): Int =
    (toByte(red) shl 16) or (toByte(green) shl 8) or toByte(blue)

private fun reflectedIndex(position: Float, count: Int): Int {
    val inside = when {
        position < 0f -> -position * REFLECTION_DEPTH
        position > count -> count - (position - count) * REFLECTION_DEPTH
        else -> position
    }
    return inside.toInt().coerceIn(0, count - 1)
}

private fun smoothStep(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun luminance(red: Float, green: Float, blue: Float): Float =
    red * 0.2126f + green * 0.7152f + blue * 0.0722f

private fun toLinear(value: Float): Float =
    if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)

private fun toSrgb(value: Float): Float =
    if (value <= 0.0031308f) value * 12.92f else 1.055f * value.pow(1f / 2.4f) - 0.055f
