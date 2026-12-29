package com.nuvio.tv.ui.screens.detail

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import com.nuvio.tv.domain.model.BackgroundMode
import com.nuvio.tv.ui.components.artwork.ArtworkBackgroundPainter
import com.nuvio.tv.ui.components.artwork.ArtworkBackgroundSpec
import com.nuvio.tv.ui.components.artwork.ArtworkGlass
import com.nuvio.tv.ui.components.artwork.ArtworkPaletteLoader
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.isRtlLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val LEFT_GRADIENT_FADE_FRACTION = 0.78f
private const val SCROLLED_ARTWORK_ALPHA = 0.15f

private class DetailArtwork(val painter: ArtworkBackgroundPainter, val glass: ArtworkGlass)

@Stable
internal class DetailBackground(
    private val color: Color,
    private val loadedUrl: MutableState<String?>,
    val painter: ArtworkBackgroundPainter?,
    val glass: ArtworkGlass?,
    val scrolledArtworkAlpha: Float,
    val blendsWithArtwork: Boolean
) {
    var coveringArtworkAlpha by mutableStateOf<State<Float>?>(null)

    fun onArtworkLoaded(request: ImageRequest) {
        loadedUrl.value = request.data as? String
    }

    fun drawBase(scope: DrawScope) = with(scope) {
        val covered = (coveringArtworkAlpha?.value ?: 0f) > 0f
        if (painter == null) drawRect(color) else with(painter) { if (covered) drawPlainBase() else drawBase() }
    }
}

@Composable
internal fun rememberDetailBackground(mode: BackgroundMode, artworkUrl: String?): DetailBackground {
    val color = NuvioTheme.colors.Background
    val loadedUrl = remember { mutableStateOf<String?>(null) }
    val artwork = if (mode == BackgroundMode.NORMAL) {
        null
    } else {
        rememberDetailArtwork(mode, color, artworkUrl, loadedUrl)
    }
    return remember(mode, color, artwork) {
        DetailBackground(
            color = color,
            loadedUrl = loadedUrl,
            painter = artwork?.painter,
            glass = artwork?.glass,
            scrolledArtworkAlpha = if (mode == BackgroundMode.CINEMATIC) 0f else SCROLLED_ARTWORK_ALPHA,
            blendsWithArtwork = mode == BackgroundMode.CINEMATIC
        )
    }
}

@Composable
private fun rememberDetailArtwork(
    mode: BackgroundMode,
    color: Color,
    artworkUrl: String?,
    loadedUrl: State<String?>
): DetailArtwork {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isRtl = isRtlLayout()
    val spec = remember(mode, configuration, isRtl) {
        val width = configuration.screenWidthDp.toFloat()
        val height = configuration.screenHeightDp.toFloat()
        ArtworkBackgroundSpec(
            mode = mode,
            screenWidth = width,
            screenHeight = height,
            mediaLeft = 0f,
            mediaWidth = width,
            mediaHeight = height,
            sideFade = LEFT_GRADIENT_FADE_FRACTION,
            bottomFade = 0f,
            isRtl = isRtl,
            hasGlass = true
        )
    }
    val loader = remember(context, spec, color) { ArtworkPaletteLoader(context, spec, color) }
    val artwork = remember(loader) {
        val palette = loader.cachedOrEmpty(artworkUrl)
        DetailArtwork(ArtworkBackgroundPainter(spec, palette), ArtworkGlass(spec, palette))
    }
    LaunchedEffect(artwork, artworkUrl) {
        if (artworkUrl.isNullOrBlank()) return@LaunchedEffect
        val palette = loader.load(artworkUrl) { snapshotFlow { loadedUrl.value }.first { it == artworkUrl } }
        val fade = tween<Float>(NuvioMotion.tokens.durations.overlay)
        launch { artwork.glass.fadeTo(palette, fade) }
        artwork.painter.fadeTo(palette, fade)
    }
    return artwork
}

@Composable
internal fun DetailBackdropFade(
    background: DetailBackground,
    blendedArtworkAlpha: State<Float>? = null,
    trailerAlpha: () -> Float? = { null },
    alpha: () -> Float
) {
    val painter = background.painter
    if (painter != null && blendedArtworkAlpha != null) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer()
                .drawBehind {
                    val artworkAlpha = blendedArtworkAlpha.value
                    if (artworkAlpha > 0f) with(painter) { drawOverArtwork(artworkAlpha, alpha()) }
                }
        )
    } else if (painter != null) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    this.alpha = if (trailerAlpha() != null) 1f else alpha()
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .drawBehind {
                    val coveredTrailerAlpha = trailerAlpha()
                    with(painter) {
                        if (coveredTrailerAlpha != null) drawOverArtwork(coveredTrailerAlpha, alpha()) else drawFrame()
                    }
                }
        )
    } else {
        val leftGradient = rememberLeftGradientBitmap(
            backgroundColor = NuvioTheme.colors.Background,
            widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() },
            isRtl = isRtlLayout()
        )
        Spacer(modifier = Modifier.fillMaxSize().drawLeftGradient(leftGradient, alpha))
    }
}

@Composable
private fun rememberLeftGradientBitmap(
    backgroundColor: Color,
    widthPx: Int,
    isRtl: Boolean
): ImageBitmap =
    remember(backgroundColor, widthPx, isRtl) {
        val w = widthPx.coerceAtLeast(1)
        val transparent = backgroundColor.copy(alpha = 0f).toArgb()
        val bmp = android.graphics.Bitmap.createBitmap(w, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val fadeWidth = w * LEFT_GRADIENT_FADE_FRACTION
        val shader = if (isRtl) {
            android.graphics.LinearGradient(
                w.toFloat(), 0f, w - fadeWidth, 0f,
                intArrayOf(
                    backgroundColor.copy(alpha = 1f).toArgb(),
                    backgroundColor.copy(alpha = 0.95f).toArgb(),
                    backgroundColor.copy(alpha = 0.84f).toArgb(),
                    backgroundColor.copy(alpha = 0.70f).toArgb(),
                    backgroundColor.copy(alpha = 0.52f).toArgb(),
                    backgroundColor.copy(alpha = 0.34f).toArgb(),
                    backgroundColor.copy(alpha = 0.18f).toArgb(),
                    backgroundColor.copy(alpha = 0.07f).toArgb(),
                    transparent
                ),
                floatArrayOf(0f, 0.10f, 0.22f, 0.36f, 0.52f, 0.66f, 0.78f, 0.90f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
        } else {
            android.graphics.LinearGradient(
                0f, 0f, fadeWidth, 0f,
                intArrayOf(
                    backgroundColor.copy(alpha = 1f).toArgb(),
                    backgroundColor.copy(alpha = 0.95f).toArgb(),
                    backgroundColor.copy(alpha = 0.84f).toArgb(),
                    backgroundColor.copy(alpha = 0.70f).toArgb(),
                    backgroundColor.copy(alpha = 0.52f).toArgb(),
                    backgroundColor.copy(alpha = 0.34f).toArgb(),
                    backgroundColor.copy(alpha = 0.18f).toArgb(),
                    backgroundColor.copy(alpha = 0.07f).toArgb(),
                    transparent
                ),
                floatArrayOf(0f, 0.10f, 0.22f, 0.36f, 0.52f, 0.66f, 0.78f, 0.90f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), 2f, android.graphics.Paint().apply {
            this.shader = shader
        })
        bmp.asImageBitmap()
    }

private fun Modifier.drawLeftGradient(leftGradient: ImageBitmap, alpha: () -> Float): Modifier = drawBehind {
    val gradientAlpha = alpha()
    if (gradientAlpha <= 0f) return@drawBehind
    val srcWidth = kotlin.math.ceil(leftGradient.width * LEFT_GRADIENT_FADE_FRACTION).toInt()
        .coerceIn(1, leftGradient.width)
    val dstWidth = kotlin.math.ceil(size.width * srcWidth / leftGradient.width).toInt()
    val rtl = layoutDirection == LayoutDirection.Rtl
    drawImage(
        leftGradient,
        srcOffset = androidx.compose.ui.unit.IntOffset(if (rtl) leftGradient.width - srcWidth else 0, 0),
        srcSize = androidx.compose.ui.unit.IntSize(srcWidth, leftGradient.height),
        dstOffset = androidx.compose.ui.unit.IntOffset(if (rtl) size.width.toInt() - dstWidth else 0, 0),
        dstSize = androidx.compose.ui.unit.IntSize(dstWidth, size.height.toInt()),
        alpha = gradientAlpha,
        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low
    )
}
