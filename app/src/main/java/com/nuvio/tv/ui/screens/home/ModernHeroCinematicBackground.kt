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
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import coil3.BitmapImage
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.nuvio.tv.ui.theme.NuvioMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
private const val HERO_HOLD_MS = 1000L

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

    suspend fun startHeroFade(
        model: ImageRequest,
        slots: HeroBackdropSlotController<ImageRequest>,
        requestedAt: Long
    ): TweenSpec<Float> {
        withTimeoutOrNull(HERO_HOLD_MS) {
            snapshotFlow {
                slots.activeModel == null || (slots.loadedImageModel == model && readyUrl == model.data)
            }.first { it }
        }
        return heroCinematicFadeSpec(requestedAt).also { heroFade.value = HeroCinematicFade(model.data, it) }
    }

    fun onHeroChanged(model: ImageRequest) {
        heroFade.compareAndSet(null, HeroCinematicFade(model.data, null))
    }

    suspend fun awaitHeroFade(url: String): TweenSpec<Float>? =
        heroFade.filterNotNull().first { it.url == url }.spec
}

private class HeroCinematicFade(val url: Any, val spec: TweenSpec<Float>?)

private fun heroCinematicFadeSpec(requestedAt: Long): TweenSpec<Float> {
    val motion = NuvioMotion.tokens
    val timeLeft = motion.durations.overlay - (SystemClock.uptimeMillis() - requestedAt).toInt()
    return if (timeLeft < motion.durations.quick) {
        tween(motion.durations.quick, easing = motion.easings.decelerate)
    } else {
        tween(timeLeft, easing = motion.easings.standard)
    }
}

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
                val fade = source.awaitHeroFade(url) ?: heroCinematicFadeSpec(requestedAt)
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

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer()
            .drawBehind {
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
) {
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

    fun draw(canvas: Canvas, left: Float, width: Float, height: Float, unitX: Float, unitY: Float) {
        val (solid, edge) = textures
        val right = left + width
        val mediaBottom = (geometry.mediaHeight * unitY).roundToInt().toFloat()
        solidPaint.shader = solid.shaderOver(left, 0f, right, height)
        canvas.drawRect(left, mediaBottom, right, height, solidPaint)
        if (geometry.isRtl) {
            val mediaRight = left + ((geometry.mediaLeft + geometry.mediaWidth) * unitX).roundToInt()
            canvas.drawRect(mediaRight, 0f, right, mediaBottom, solidPaint)
            edgePaint.shader = edge.shaderOver(left, 0f, mediaRight, mediaBottom)
            canvas.drawRect(left, 0f, mediaRight, mediaBottom, edgePaint)
        } else {
            val mediaLeft = left + (geometry.mediaLeft * unitX).roundToInt()
            canvas.drawRect(left, 0f, mediaLeft, mediaBottom, solidPaint)
            edgePaint.shader = edge.shaderOver(mediaLeft, 0f, right, mediaBottom)
            canvas.drawRect(mediaLeft, 0f, right, mediaBottom, edgePaint)
        }
    }

    private fun Bitmap.shaderOver(left: Float, top: Float, right: Float, bottom: Float): Shader {
        matrix.setScale((right - left) / this.width, (bottom - top) / this.height)
        matrix.postTranslate(left, top)
        return BitmapShader(this, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
    }
}

private fun createTextures(palette: HeroCinematicPalette): Pair<Bitmap, Bitmap> =
    Bitmap.createBitmap(palette.solid, GRID_WIDTH, GRID_HEIGHT, Bitmap.Config.ARGB_8888)
        .apply { setHasAlpha(false) } to
        Bitmap.createBitmap(palette.edge, EDGE_WIDTH, EDGE_HEIGHT, Bitmap.Config.ARGB_8888)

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
    private val visibleMediaLeft = max(0f, geometry.mediaLeft)
    private val visibleMediaWidth = if (geometry.isRtl) {
        geometry.mediaLeft + geometry.mediaWidth
    } else {
        geometry.screenWidth - geometry.mediaLeft
    }
    private val edgeAlpha = IntArray(EDGE_WIDTH * EDGE_HEIGHT) { index ->
        val across = (index % EDGE_WIDTH + 0.5f) / EDGE_WIDTH
        val fromEdge = if (geometry.isRtl) 1f - across else across
        val side = smoothStep(fromEdge * visibleMediaWidth / (geometry.mediaWidth * SIDE_FADE_FRACTION))
        val bottom = smoothStep((1f - (index / EDGE_WIDTH + 0.5f) / EDGE_HEIGHT) / BOTTOM_FADE_FRACTION)
        toByte(1f - side * bottom)
    }

    fun render(picture: HeroCinematicPicture?): HeroCinematicPalette {
        if (picture == null) {
            return HeroCinematicPalette(
                solid = IntArray(GRID_WIDTH * GRID_HEIGHT) { OPAQUE or backgroundColor },
                edge = IntArray(EDGE_WIDTH * EDGE_HEIGHT) { (edgeAlpha[it] shl 24) or backgroundColor }
            )
        }
        val grid = sampleGrid(picture)
        repeat(BLUR_PASSES) { blur(grid) }
        applyTone(grid)
        return HeroCinematicPalette(
            solid = IntArray(GRID_WIDTH * GRID_HEIGHT) { cell ->
                OPAQUE or packColor(grid[cell * 3], grid[cell * 3 + 1], grid[cell * 3 + 2])
            },
            edge = renderEdge(grid)
        )
    }

    private fun renderEdge(grid: FloatArray): IntArray {
        val color = FloatArray(3)
        return IntArray(EDGE_WIDTH * EDGE_HEIGHT) { index ->
            val x = visibleMediaLeft + (index % EDGE_WIDTH + 0.5f) / EDGE_WIDTH * visibleMediaWidth
            val y = (index / EDGE_WIDTH + 0.5f) / EDGE_HEIGHT * geometry.mediaHeight
            val gridX = (x / geometry.screenWidth * GRID_WIDTH - 0.5f).coerceIn(0f, GRID_WIDTH - 1f)
            val gridY = (y / geometry.screenHeight * GRID_HEIGHT - 0.5f).coerceIn(0f, GRID_HEIGHT - 1f)
            val column = gridX.toInt().coerceAtMost(GRID_WIDTH - 2)
            val row = gridY.toInt().coerceAtMost(GRID_HEIGHT - 2)
            val across = gridX - column
            val down = gridY - row
            val top = (row * GRID_WIDTH + column) * 3
            val bottom = top + GRID_WIDTH * 3
            for (channel in 0 until 3) {
                val upper = grid[top + channel] + (grid[top + channel + 3] - grid[top + channel]) * across
                val lower = grid[bottom + channel] + (grid[bottom + channel + 3] - grid[bottom + channel]) * across
                color[channel] = upper + (lower - upper) * down
            }
            (edgeAlpha[index] shl 24) or packColor(color[0], color[1], color[2])
        }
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
