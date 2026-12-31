package com.nuvio.tv.ui.components.artwork

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import coil3.BitmapImage
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

private const val PICTURE_WIDTH = 160
private const val PICTURE_HEIGHT = 90
private const val PALETTE_CACHE_SIZE = 96

private data class ArtworkPaletteKey(
    val url: String,
    val spec: ArtworkBackgroundSpec,
    val background: Color
)

private val palettes = LruCache<ArtworkPaletteKey, ArtworkPalette>(PALETTE_CACHE_SIZE)

internal class ArtworkPaletteLoader(
    private val context: Context,
    private val spec: ArtworkBackgroundSpec,
    private val background: Color
) {
    private val renderer = ArtworkPaletteRenderer(spec, background)
    private val empty by lazy { renderer.render(null) }

    fun cachedOrEmpty(url: String?): ArtworkPalette {
        if (url == null) return empty
        return palettes.get(keyFor(url)) ?: fromOtherLayout(url) ?: empty
    }

    suspend fun load(url: String, awaitArtwork: suspend () -> Unit): ArtworkPalette {
        palettes.get(keyFor(url))?.let { return it }
        val bitmap = cachedBitmap(url) ?: run {
            awaitArtwork()
            cachedBitmap(url) ?: loadBitmap(url)
        } ?: return empty
        return withContext(Dispatchers.Default) {
            readPicture(bitmap)?.let(renderer::render)?.also { palettes.put(keyFor(url), it) } ?: empty
        }
    }

    private fun keyFor(url: String) = ArtworkPaletteKey(url, spec, background)

    private fun fromOtherLayout(url: String): ArtworkPalette? =
        palettes.snapshot().entries
            .lastOrNull { (key) -> key.url == url && key.background == background }
            ?.let { (_, palette) -> ArtworkPalette(palette.solid, palette.edgeFor(spec, 0f)) }

    private fun cachedBitmap(url: String): Bitmap? {
        val image = context.imageLoader.memoryCache?.get(MemoryCache.Key(url))?.image
        return (image as? BitmapImage)?.bitmap
            ?.takeUnless { Build.VERSION.SDK_INT >= 26 && it.config == Bitmap.Config.HARDWARE }
    }

    private suspend fun loadBitmap(url: String): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(url)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .size(Size(PICTURE_WIDTH, PICTURE_HEIGHT))
            .build()
        return try {
            (context.imageLoader.execute(request) as? SuccessResult)?.image?.toBitmap()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }
    }
}

private fun readPicture(bitmap: Bitmap): ArtworkPicture? = try {
    val step = max(1, bitmap.width / PICTURE_WIDTH)
    val width = bitmap.width / step
    val height = bitmap.height / step
    val row = IntArray(bitmap.width)
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        bitmap.getPixels(row, 0, bitmap.width, 0, y * step + step / 2, bitmap.width, 1)
        for (x in 0 until width) pixels[y * width + x] = row[x * step + step / 2]
    }
    ArtworkPicture(pixels, width, height).takeIf { width > 0 && height > 0 }
} catch (_: Exception) {
    null
}
