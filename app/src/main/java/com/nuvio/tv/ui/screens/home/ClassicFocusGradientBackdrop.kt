package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.ui.theme.NuvioTheme

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as DrawSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import coil3.BitmapImage
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.util.LinkedHashMap
import kotlin.math.max

private const val CLASSIC_FOCUS_GRADIENT_DEBOUNCE_MS = 140L
private const val CLASSIC_FOCUS_GRADIENT_CACHE_RETRY_MS = 360L
private const val CLASSIC_FOCUS_GRADIENT_COLOR_CACHE_SIZE = 256

internal data class ClassicFocusArtwork(
    val imageUrl: String?,
    val seed: String,
    val fallbackImageUrl: String? = null
)

@Composable
internal fun ClassicFocusGradientBackdrop(
    artworkProvider: () -> ClassicFocusArtwork?,
    enabled: Boolean,
    visibleProvider: () -> Boolean = { true },
    updatesPausedProvider: () -> Boolean = { false },
    modifier: Modifier = Modifier
) {
    if (!enabled) return

    val context = LocalContext.current
    val fallbackColor = NuvioTheme.colors.FocusBackground
    val colorCache = remember(fallbackColor) { classicFocusGradientColorCache() }
    val durations = NuvioTheme.motion.durations

    // Two-slot crossfade: slot 0 and slot 1 alternate as "incoming" layer.
    var slotColors by remember { mutableStateOf(Color.Transparent to Color.Transparent) }
    var activeSlot by remember { mutableIntStateOf(0) }
    // crossfadeProgress: 0 = slot 0 fully visible, 1 = slot 1 fully visible
    var crossfadeTarget by remember { mutableFloatStateOf(0f) }
    var crossfadeDuration by remember { mutableIntStateOf(durations.overlay) }
    val crossfadeProgress = animateFloatAsState(
        targetValue = crossfadeTarget,
        animationSpec = tween(durationMillis = crossfadeDuration),
        label = "classicFocusGradientCrossfade"
    )

    LaunchedEffect(context, fallbackColor) {
        var changedAt = 0L
        androidx.compose.runtime.snapshotFlow {
            Triple(artworkProvider(), visibleProvider(), updatesPausedProvider())
        }.collectLatest { (artwork, visible, updatesPaused) ->
            if (!visible || updatesPaused) return@collectLatest
            val previousChangeAt = changedAt
            changedAt = SystemClock.uptimeMillis()
            val currentActiveColor = if (activeSlot == 0) slotColors.first else slotColors.second
            if (artwork == null) {
                if (currentActiveColor == Color.Transparent) return@collectLatest
                // Fade to transparent: put transparent on the incoming slot
                val nextSlot = 1 - activeSlot
                slotColors = if (nextSlot == 0) {
                    Color.Transparent to slotColors.second
                } else {
                    slotColors.first to Color.Transparent
                }
                activeSlot = nextSlot
                crossfadeDuration = durations.overlay
                crossfadeTarget = if (nextSlot == 1) 1f else 0f
                return@collectLatest
            }

            if (changedAt - previousChangeAt < CLASSIC_FOCUS_GRADIENT_DEBOUNCE_MS) {
                delay(CLASSIC_FOCUS_GRADIENT_DEBOUNCE_MS)
            }

            val color = colorCache[artwork] ?: run {
                var resolved = resolveArtworkColor(context, artwork, fallbackColor)
                if (!resolved.cacheable) {
                    delay(CLASSIC_FOCUS_GRADIENT_CACHE_RETRY_MS)
                    resolved = resolveArtworkColor(context, artwork, fallbackColor)
                }
                if (resolved.cacheable) colorCache[artwork] = resolved.color
                resolved.color
            }

            if (color == currentActiveColor) return@collectLatest

            // Place new color on the inactive slot, then animate towards it.
            val nextSlot = 1 - activeSlot
            slotColors = if (nextSlot == 0) {
                color to slotColors.second
            } else {
                slotColors.first to color
            }
            activeSlot = nextSlot
            crossfadeDuration = max(
                durations.overlay - (SystemClock.uptimeMillis() - changedAt).toInt(),
                durations.quick
            )
            crossfadeTarget = if (nextSlot == 1) 1f else 0f
        }
    }

    val color0 = slotColors.first
    val color1 = slotColors.second
    val showSlot0 by remember(color0) {
        derivedStateOf { color0 != Color.Transparent && (1f - crossfadeProgress.value) >= 0.005f }
    }
    val showSlot1 by remember(color1) {
        derivedStateOf { color1 != Color.Transparent && crossfadeProgress.value >= 0.005f }
    }

    // Skip compositing entirely when both layers are invisible.
    if (!showSlot0 && !showSlot1) return

    Box(modifier = modifier.fillMaxSize()) {
        if (showSlot0) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = 1f - crossfadeProgress.value
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
            ) {
                drawFocusGradient(color0)
            }
        }
        if (showSlot1) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = crossfadeProgress.value
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
            ) {
                drawFocusGradient(color1)
            }
        }
    }
}

private fun DrawScope.drawFocusGradient(color: Color) {
    if (color == Color.Transparent) return
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val firstVisibleX = size.width * 0.29f
    val brush = Brush.linearGradient(
        colorStops = arrayOf(
            0f to Color.Transparent,
            0.42f to Color.Transparent,
            0.66f to color.copy(alpha = 0.16f),
            0.84f to color.copy(alpha = 0.30f),
            1f to color.copy(alpha = 0.44f)
        ),
        start = Offset(if (isRtl) size.width * 0.88f else size.width * 0.12f, 0f),
        end = Offset(if (isRtl) 0f else size.width, size.height * 0.82f)
    )
    drawRect(
        brush = brush,
        topLeft = Offset(if (isRtl) 0f else firstVisibleX, 0f),
        size = DrawSize(size.width - firstVisibleX, size.height)
    )
}

private data class ResolvedArtworkColor(
    val color: Color,
    val cacheable: Boolean
)

private fun classicFocusGradientColorCache(): MutableMap<ClassicFocusArtwork, Color> {
    return object : LinkedHashMap<ClassicFocusArtwork, Color>(
        CLASSIC_FOCUS_GRADIENT_COLOR_CACHE_SIZE,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ClassicFocusArtwork, Color>?): Boolean {
            return size > CLASSIC_FOCUS_GRADIENT_COLOR_CACHE_SIZE
        }
    }
}

private suspend fun resolveArtworkColor(
    context: Context,
    artwork: ClassicFocusArtwork,
    fallbackColor: Color
): ResolvedArtworkColor {
    val fallback = deriveSeedColor(artwork.seed, fallbackColor)
    val imageUrls = listOfNotNull(artwork.imageUrl, artwork.fallbackImageUrl)
        .filter { it.isNotBlank() }
        .distinct()
    if (imageUrls.isEmpty()) return ResolvedArtworkColor(fallback, cacheable = true)
    return withContext(Dispatchers.IO) {
        val bitmap = imageUrls.firstNotNullOfOrNull { cachedArtworkBitmap(context, it) }
            ?: return@withContext ResolvedArtworkColor(fallback, cacheable = false)
        ResolvedArtworkColor(
            color = sampledProminentColor(bitmap) ?: fallback,
            cacheable = true
        )
    }
}

private suspend fun cachedArtworkBitmap(context: Context, imageUrl: String): Bitmap? {
    val request = ImageRequest.Builder(context)
        .data(imageUrl)
        .allowHardware(false)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.ENABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .size(Size(72, 72))
        .build()
    val result = try {
        context.imageLoader.execute(request)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
    return ((result as? SuccessResult)?.image as? BitmapImage)?.bitmap
}

private fun sampledProminentColor(bitmap: Bitmap): Color? {
    if (bitmap.width <= 0 || bitmap.height <= 0) return null

    val stepX = max(1, bitmap.width / 14)
    val stepY = max(1, bitmap.height / 14)
    val hsv = FloatArray(3)
    var weightedRed = 0f
    var weightedGreen = 0f
    var weightedBlue = 0f
    var totalWeight = 0f

    for (y in 0 until bitmap.height step stepY) {
        for (x in 0 until bitmap.width step stepX) {
            val pixel = bitmap.getPixel(x, y)
            val alpha = android.graphics.Color.alpha(pixel) / 255f
            if (alpha < 0.35f) continue
            android.graphics.Color.colorToHSV(pixel, hsv)
            if (hsv[2] < 0.08f) continue
            val saturation = hsv[1].coerceIn(0f, 1f)
            val value = hsv[2].coerceIn(0f, 1f)
            val weight = alpha * (0.35f + saturation * 1.65f) * (0.50f + value)
            weightedRed += android.graphics.Color.red(pixel) * weight
            weightedGreen += android.graphics.Color.green(pixel) * weight
            weightedBlue += android.graphics.Color.blue(pixel) * weight
            totalWeight += weight
        }
    }

    if (totalWeight <= 0f) return null

    return stabilizeBackdropColor(
        Color(
            red = (weightedRed / totalWeight) / 255f,
            green = (weightedGreen / totalWeight) / 255f,
            blue = (weightedBlue / totalWeight) / 255f,
            alpha = 1f
        )
    )
}

private fun deriveSeedColor(seed: String, fallbackColor: Color): Color {
    if (seed.isBlank()) return stabilizeBackdropColor(fallbackColor)
    val hue = ((seed.hashCode().toLong() and 0xffffffffL) % 360L).toFloat()
    return stabilizeBackdropColor(
        lerp(
            fallbackColor,
            Color.hsv(hue = hue, saturation = 0.58f, value = 0.82f),
            0.58f
        )
    )
}

private fun stabilizeBackdropColor(color: Color): Color {
    val opaque = color.copy(alpha = 1f)
    val balanced = when {
        opaque.luminance() < 0.16f -> lerp(opaque, Color.White, 0.34f)
        opaque.luminance() > 0.72f -> lerp(opaque, Color.Black, 0.32f)
        else -> opaque
    }
    return balanced.copy(alpha = 1f)
}
