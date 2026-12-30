package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.media3.common.text.Cue
import com.nuvio.tv.data.local.SubtitleStyleSettings
import kotlin.math.roundToInt

private const val TOP_SUBTITLE_INSET_FRACTION = 0.08f
private const val SIDE_SUBTITLE_INSET_FRACTION = 0.05f
private const val BITMAP_TOP_REGION_FRACTION = 1f / 3f
private const val BITMAP_BOTTOM_REGION_FRACTION = 0.6f
private const val BITMAP_MIN_SCALE = 0.5f
private const val BITMAP_MAX_SCALE = 3.0f
private const val BITMAP_MAX_WIDTH_FRACTION = 0.96f
private const val BITMAP_MAX_HEIGHT_FRACTION = 0.90f
private const val BITMAP_HORIZONTAL_MARGIN_FRACTION = 0.02f
private const val BITMAP_DEFAULT_LINE_FRACTION = 0.85f
private val BITMAP_DEFAULT_VERTICAL_OFFSET = SubtitleStyleSettings().verticalOffset
private const val LUMA_RED = 0.2126f
private const val LUMA_GREEN = 0.7152f
private const val LUMA_BLUE = 0.0722f
private const val BITMAP_GLYPH_ALPHA_THRESHOLD = 80
private const val BITMAP_MIN_GLYPH_LUMA = 0.25f
private const val BITMAP_MIN_GLYPH_ALPHA = 0.31f
private const val BITMAP_MAX_NORMALIZED_CHANNEL = 0.98f
private const val BITMAP_MAX_TINT_GAIN = 2.5f
private const val BITMAP_SAMPLE_GRID_X = 96
private const val BITMAP_SAMPLE_GRID_Y = 48

internal data class SubtitleBottomPlacement(val paddingPx: Int, val fraction: Float) {
    fun insetPx(heightPx: Int): Float = paddingPx + (heightPx - paddingPx) * fraction
}

internal fun subtitleBottomPlacement(heightPx: Int, verticalOffset: Int, liftPx: Float): SubtitleBottomPlacement {
    val paddingPx = (heightPx * (verticalOffset / 400f)).toInt().coerceAtLeast(0)
    val baseFraction = (0.06f + verticalOffset / 250f).coerceIn(0f, 0.4f)
    val availableHeight = heightPx - paddingPx
    val fraction = if (liftPx > 0f && availableHeight > 0) {
        maxOf(baseFraction, (liftPx - paddingPx) / availableHeight).coerceIn(0f, 0.5f)
    } else {
        baseFraction
    }
    return SubtitleBottomPlacement(paddingPx, fraction)
}

internal data class BitmapSubtitleRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

internal data class BitmapGlyphProfile(
    val peakLuminance: Float = 1f,
    val peakAlpha: Float = 1f
)

internal fun isChromaticSubtitleColor(textColor: Int): Boolean {
    val color = Color(textColor)
    return color.red != color.green || color.green != color.blue
}

/**
 * Estimates the foreground glyph fill luminance and native alpha (80th percentile of non-outline
 * glyph pixels) from ARGB samples. Blu-ray PGS bitmaps commonly appear light grey either through
 * lower RGB luminance (~70-80%), lower palette alpha (~55-80%), or both; measuring both lets
 * chromatic tinting lift glyphs to full text-subtitle vibrancy while keeping black outlines and
 * transparent backgrounds intact.
 */
internal fun estimateGlyphFillProfile(argbSamples: IntArray): BitmapGlyphProfile {
    val lumas = FloatArray(argbSamples.size)
    val alphas = FloatArray(argbSamples.size)
    var count = 0
    for (pixel in argbSamples) {
        val alphaInt = (pixel ushr 24) and 0xFF
        if (alphaInt < BITMAP_GLYPH_ALPHA_THRESHOLD) continue
        val r = ((pixel ushr 16) and 0xFF) / 255f
        val g = ((pixel ushr 8) and 0xFF) / 255f
        val b = (pixel and 0xFF) / 255f
        val luma = LUMA_RED * r + LUMA_GREEN * g + LUMA_BLUE * b
        if (luma >= BITMAP_MIN_GLYPH_LUMA) {
            lumas[count] = luma
            alphas[count] = alphaInt / 255f
            count++
        }
    }
    if (count == 0) return BitmapGlyphProfile()
    lumas.sort(0, count)
    alphas.sort(0, count)
    val index = ((count - 1) * 0.80f).roundToInt().coerceIn(0, count - 1)
    return BitmapGlyphProfile(
        peakLuminance = lumas[index].coerceIn(BITMAP_MIN_GLYPH_LUMA, 1f),
        peakAlpha = alphas[index].coerceIn(BITMAP_MIN_GLYPH_ALPHA, 1f)
    )
}

internal fun estimatePeakGlyphLuminance(argbSamples: IntArray): Float =
    estimateGlyphFillProfile(argbSamples).peakLuminance

private fun sampleBitmapGlyphProfile(bitmap: Bitmap): BitmapGlyphProfile {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return BitmapGlyphProfile()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) {
        return BitmapGlyphProfile()
    }
    return try {
        val stepX = (bitmap.width / BITMAP_SAMPLE_GRID_X).coerceAtLeast(1)
        val stepY = (bitmap.height / BITMAP_SAMPLE_GRID_Y).coerceAtLeast(1)
        val cols = (bitmap.width + stepX - 1) / stepX
        val rows = (bitmap.height + stepY - 1) / stepY
        val samples = IntArray(cols * rows)
        var i = 0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                samples[i++] = bitmap.getPixel(x, y)
                x += stepX
            }
            y += stepY
        }
        estimateGlyphFillProfile(if (i == samples.size) samples else samples.copyOf(i))
    } catch (_: IllegalStateException) {
        BitmapGlyphProfile()
    }
}

/**
 * Color matrix that tints and dims bitmap subtitles (e.g. PGS/VobSub) according to the effective
 * text color (including user color, text opacity, and HDR brightness scaling).
 *
 * - Opaque white (#FFFFFFFF): returns null so native PGS authoring is untouched.
 * - Achromatic dimming/opacity (e.g. HDR brightness or grey): scales RGB directly so any
 *   multi-color native cues keep their original hues while dimming.
 * - Chromatic tints (e.g. yellow, cyan): maps Rec.709 luminance into the target hue and normalises
 *   against both [peakLuminance] and [peakAlpha] so light-grey or semi-transparent Blu-ray PGS
 *   glyphs reach full vibrancy while black outlines and transparent backgrounds remain intact.
 */
internal fun bitmapSubtitleColorMatrix(
    textColor: Int,
    peakLuminance: Float = 1f,
    peakAlpha: Float = 1f
): FloatArray? {
    val color = Color(textColor)
    if (color.red == 1f && color.green == 1f && color.blue == 1f && color.alpha == 1f) {
        return null
    }
    if (!isChromaticSubtitleColor(textColor)) {
        return floatArrayOf(
            color.red, 0f, 0f, 0f, 0f,
            0f, color.green, 0f, 0f, 0f,
            0f, 0f, color.blue, 0f, 0f,
            0f, 0f, 0f, color.alpha, 0f
        )
    }
    val lumaGain = if (peakLuminance in BITMAP_MIN_GLYPH_LUMA..BITMAP_MAX_NORMALIZED_CHANNEL) {
        (1f / peakLuminance).coerceIn(1f, BITMAP_MAX_TINT_GAIN)
    } else {
        1f
    }
    val alphaGain = if (peakAlpha in BITMAP_MIN_GLYPH_ALPHA..BITMAP_MAX_NORMALIZED_CHANNEL) {
        (1f / peakAlpha).coerceIn(1f, BITMAP_MAX_TINT_GAIN)
    } else {
        1f
    }
    val r = color.red * lumaGain
    val g = color.green * lumaGain
    val b = color.blue * lumaGain
    return floatArrayOf(
        r * LUMA_RED, r * LUMA_GREEN, r * LUMA_BLUE, 0f, 0f,
        g * LUMA_RED, g * LUMA_GREEN, g * LUMA_BLUE, 0f, 0f,
        b * LUMA_RED, b * LUMA_GREEN, b * LUMA_BLUE, 0f, 0f,
        0f, 0f, 0f, color.alpha * alphaGain, 0f
    )
}

private data class IndexedBitmapRect(
    val index: Int,
    val rect: BitmapSubtitleRect,
    val region: SubtitleVerticalPosition
)

internal fun computeBitmapSubtitleRects(
    bitmaps: List<StyledBitmapCue>,
    containerWidth: Float,
    containerHeight: Float,
    style: SubtitleStyleSettings,
    liftPx: Float
): List<BitmapSubtitleRect?> {
    if (bitmaps.isEmpty() || containerWidth <= 0f || containerHeight <= 0f) {
        return List(bitmaps.size) { null }
    }

    val rawRects = bitmaps.mapIndexedNotNull { index, cue ->
        val baseWidth = when {
            cue.size != Cue.DIMEN_UNSET && cue.size > 0f -> containerWidth * cue.size
            cue.bitmapWidthPx > 0 -> cue.bitmapWidthPx.toFloat().coerceAtMost(containerWidth)
            else -> return@mapIndexedNotNull null
        }
        val baseHeight = when {
            cue.bitmapHeight != Cue.DIMEN_UNSET && cue.bitmapHeight > 0f -> containerHeight * cue.bitmapHeight
            cue.bitmapWidthPx > 0 && cue.bitmapHeightPx > 0 ->
                baseWidth * (cue.bitmapHeightPx.toFloat() / cue.bitmapWidthPx.toFloat())
            else -> return@mapIndexedNotNull null
        }
        if (baseWidth <= 0f || baseHeight <= 0f) return@mapIndexedNotNull null

        val rawX = if (cue.position != Cue.DIMEN_UNSET) containerWidth * cue.position else containerWidth * 0.5f
        val baseLeft = when (cue.positionAnchor) {
            Cue.ANCHOR_TYPE_END -> rawX - baseWidth
            Cue.ANCHOR_TYPE_MIDDLE -> rawX - baseWidth / 2f
            Cue.ANCHOR_TYPE_START -> rawX
            else -> if (cue.position != Cue.DIMEN_UNSET) rawX else rawX - baseWidth / 2f
        }
        val rawY = if (cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION) {
            containerHeight * cue.line
        } else {
            containerHeight * BITMAP_DEFAULT_LINE_FRACTION
        }
        val baseTop = when (cue.lineAnchor) {
            Cue.ANCHOR_TYPE_END -> rawY - baseHeight
            Cue.ANCHOR_TYPE_MIDDLE -> rawY - baseHeight / 2f
            Cue.ANCHOR_TYPE_START -> rawY
            else -> rawY
        }
        val baseCenterY = baseTop + baseHeight / 2f
        val region = when {
            baseCenterY >= containerHeight * BITMAP_BOTTOM_REGION_FRACTION -> SubtitleVerticalPosition.BOTTOM
            baseCenterY < containerHeight * BITMAP_TOP_REGION_FRACTION -> SubtitleVerticalPosition.TOP
            else -> SubtitleVerticalPosition.MIDDLE
        }
        IndexedBitmapRect(index, BitmapSubtitleRect(baseLeft, baseTop, baseWidth, baseHeight), region)
    }

    val result = arrayOfNulls<BitmapSubtitleRect>(bitmaps.size)
    val requestedScale = (style.size / 100f).coerceIn(BITMAP_MIN_SCALE, BITMAP_MAX_SCALE)
    val maxWidth = containerWidth * BITMAP_MAX_WIDTH_FRACTION
    val maxHeight = containerHeight * BITMAP_MAX_HEIGHT_FRACTION
    val marginX = containerWidth * BITMAP_HORIZONTAL_MARGIN_FRACTION
    val heightInt = containerHeight.roundToInt().coerceAtLeast(1)
    val defaultBottomInset = subtitleBottomPlacement(heightInt, BITMAP_DEFAULT_VERTICAL_OFFSET, 0f).insetPx(heightInt)
    val targetBottomInset = subtitleBottomPlacement(heightInt, style.verticalOffset, 0f).insetPx(heightInt)
    val bottomOffsetShift = targetBottomInset - defaultBottomInset

    rawRects.groupBy { it.region }.forEach { (region, group) ->
        val groupLeft = group.minOf { it.rect.left }
        val groupRight = group.maxOf { it.rect.right }
        val groupTop = group.minOf { it.rect.top }
        val groupBottom = group.maxOf { it.rect.bottom }
        val groupWidth = (groupRight - groupLeft).coerceAtLeast(1f)
        val groupHeight = (groupBottom - groupTop).coerceAtLeast(1f)

        val maxFitScale = minOf(maxWidth / groupWidth, maxHeight / groupHeight)
        val scale = minOf(requestedScale, maxFitScale).coerceAtLeast(0f)

        val anchorX = (groupLeft + groupRight) / 2f
        val anchorY = when (region) {
            SubtitleVerticalPosition.TOP -> groupTop
            SubtitleVerticalPosition.MIDDLE -> (groupTop + groupBottom) / 2f
            SubtitleVerticalPosition.BOTTOM -> groupBottom
        }

        val scaled = group.map { item ->
            val r = item.rect
            item.index to BitmapSubtitleRect(
                left = anchorX + (r.left - anchorX) * scale,
                top = anchorY + (r.top - anchorY) * scale,
                width = r.width * scale,
                height = r.height * scale
            )
        }

        val scaledLeft = scaled.minOf { it.second.left }
        val scaledRight = scaled.maxOf { it.second.right }
        val scaledTop = scaled.minOf { it.second.top }
        val scaledBottom = scaled.maxOf { it.second.bottom }
        val scaledGroupHeight = scaledBottom - scaledTop

        val dx = when {
            scaledLeft < marginX -> marginX - scaledLeft
            scaledRight > containerWidth - marginX -> (containerWidth - marginX) - scaledRight
            else -> 0f
        }

        val dy = when (region) {
            SubtitleVerticalPosition.BOTTOM -> {
                val shiftedBottom = scaledBottom - bottomOffsetShift
                val liftedBottom = if (liftPx > 0f) {
                    minOf(shiftedBottom, containerHeight - liftPx)
                } else {
                    shiftedBottom
                }
                val clampedBottom = liftedBottom.coerceIn(scaledGroupHeight, containerHeight)
                clampedBottom - scaledBottom
            }
            SubtitleVerticalPosition.TOP, SubtitleVerticalPosition.MIDDLE -> when {
                scaledTop < 0f -> -scaledTop
                scaledBottom > containerHeight -> containerHeight - scaledBottom
                else -> 0f
            }
        }

        scaled.forEach { (index, r) ->
            result[index] = BitmapSubtitleRect(
                left = r.left + dx,
                top = r.top + dy,
                width = r.width,
                height = r.height
            )
        }
    }

    return result.toList()
}

@Composable
internal fun StyledSubtitleOverlay(
    cues: StyledSubtitleCues,
    style: SubtitleStyleSettings,
    textSizePx: Float,
    liftPx: Float,
    modifier: Modifier = Modifier
) {
    val fontFamily = rememberSubtitleFontFamily(style.fontId)
    if (cues.isEmpty) return
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        if (cues.bitmaps.isNotEmpty() && widthPx > 0 && heightPx > 0) {
            StyledBitmapSubtitleLayer(
                bitmaps = cues.bitmaps,
                style = style,
                textSizePx = textSizePx,
                liftPx = liftPx,
                containerWidth = widthPx.toFloat(),
                containerHeight = heightPx.toFloat(),
                modifier = Modifier.fillMaxSize()
            )
        }
        if (cues.blocks.isNotEmpty()) {
            val sideInset = with(density) { (widthPx * SIDE_SUBTITLE_INSET_FRACTION).toDp() }
            val bottomInset = with(density) {
                subtitleBottomPlacement(heightPx, style.verticalOffset, liftPx).insetPx(heightPx).toDp()
            }
            val topInset = with(density) { (heightPx * TOP_SUBTITLE_INSET_FRACTION).toDp() }
            cues.blocks.forEach { block ->
                val sidePadding = if (block.horizontal == SubtitleHorizontalPosition.CENTER) 0.dp else sideInset
                StyledSubtitleText(
                    text = block.text,
                    style = style,
                    textSizePx = textSizePx,
                    fontFamily = fontFamily,
                    horizontal = block.horizontal,
                    modifier = Modifier
                        .align(block.alignment())
                        .padding(
                            start = sidePadding,
                            end = sidePadding,
                            top = if (block.vertical == SubtitleVerticalPosition.TOP) topInset else 0.dp,
                            bottom = if (block.vertical == SubtitleVerticalPosition.BOTTOM) bottomInset else 0.dp
                        )
                )
            }
        }
    }
}

@Composable
private fun StyledBitmapSubtitleLayer(
    bitmaps: List<StyledBitmapCue>,
    style: SubtitleStyleSettings,
    textSizePx: Float,
    liftPx: Float,
    containerWidth: Float,
    containerHeight: Float,
    modifier: Modifier = Modifier
) {
    val colorFilters = remember(bitmaps, style.textColor) {
        val chromatic = isChromaticSubtitleColor(style.textColor)
        if (!chromatic) {
            val shared = bitmapSubtitleColorMatrix(style.textColor)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
            List(bitmaps.size) { shared }
        } else {
            bitmaps.map { cue ->
                val profile = sampleBitmapGlyphProfile(cue.bitmap)
                bitmapSubtitleColorMatrix(
                    textColor = style.textColor,
                    peakLuminance = profile.peakLuminance,
                    peakAlpha = profile.peakAlpha
                )?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
            }
        }
    }
    val rects = remember(bitmaps, containerWidth, containerHeight, style.size, style.verticalOffset, liftPx) {
        computeBitmapSubtitleRects(bitmaps, containerWidth, containerHeight, style, liftPx)
    }
    val hasBackground = (style.backgroundColor ushr 24) > 0
    val backgroundColor = Color(style.backgroundColor)
    val cornerRadiusPx = style.backgroundRadius * (textSizePx / SUBTITLE_BASE_TEXT_SP)

    Canvas(modifier = modifier) {
        bitmaps.forEachIndexed { index, cue ->
            val rect = rects.getOrNull(index) ?: return@forEachIndexed
            val bitmap = cue.bitmap
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@forEachIndexed
            val dstWidth = rect.width.roundToInt().coerceAtLeast(1)
            val dstHeight = rect.height.roundToInt().coerceAtLeast(1)
            if (hasBackground) {
                val padX = (rect.height * 0.14f).coerceIn(4f, 16f)
                val padY = (rect.height * 0.08f).coerceIn(2f, 10f)
                val bgLeft = (rect.left - padX).coerceAtLeast(0f)
                val bgTop = (rect.top - padY).coerceAtLeast(0f)
                val bgRight = (rect.right + padX).coerceAtMost(size.width)
                val bgBottom = (rect.bottom + padY).coerceAtMost(size.height)
                drawRoundRect(
                    color = backgroundColor,
                    topLeft = Offset(bgLeft, bgTop),
                    size = Size((bgRight - bgLeft).coerceAtLeast(0f), (bgBottom - bgTop).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(cornerRadiusPx)
                )
            }
            drawImage(
                image = bitmap.asImageBitmap(),
                dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                dstSize = IntSize(dstWidth, dstHeight),
                filterQuality = FilterQuality.Medium,
                colorFilter = colorFilters.getOrNull(index)
            )
        }
    }
}

private fun StyledSubtitleBlock.alignment(): Alignment = when (vertical) {
    SubtitleVerticalPosition.TOP -> when (horizontal) {
        SubtitleHorizontalPosition.START -> Alignment.TopStart
        SubtitleHorizontalPosition.CENTER -> Alignment.TopCenter
        SubtitleHorizontalPosition.END -> Alignment.TopEnd
    }
    SubtitleVerticalPosition.MIDDLE -> when (horizontal) {
        SubtitleHorizontalPosition.START -> Alignment.CenterStart
        SubtitleHorizontalPosition.CENTER -> Alignment.Center
        SubtitleHorizontalPosition.END -> Alignment.CenterEnd
    }
    SubtitleVerticalPosition.BOTTOM -> when (horizontal) {
        SubtitleHorizontalPosition.START -> Alignment.BottomStart
        SubtitleHorizontalPosition.CENTER -> Alignment.BottomCenter
        SubtitleHorizontalPosition.END -> Alignment.BottomEnd
    }
}
