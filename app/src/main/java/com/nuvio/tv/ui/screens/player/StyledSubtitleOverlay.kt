package com.nuvio.tv.ui.screens.player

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

/**
 * Color matrix that tints and dims bitmap subtitles (e.g. PGS/VobSub) according to the effective
 * text color (including user color, text opacity, and HDR brightness scaling). Multiplying RGB
 * preserves black outlines and transparent backgrounds while tinting white/light glyphs.
 * Returns null when the color is opaque white (#FFFFFFFF) so no color filter is applied.
 */
internal fun bitmapSubtitleColorMatrix(textColor: Int): FloatArray? {
    val color = Color(textColor)
    if (color.red == 1f && color.green == 1f && color.blue == 1f && color.alpha == 1f) {
        return null
    }
    return floatArrayOf(
        color.red, 0f, 0f, 0f, 0f,
        0f, color.green, 0f, 0f, 0f,
        0f, 0f, color.blue, 0f, 0f,
        0f, 0f, 0f, color.alpha, 0f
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
    val colorFilter = remember(style.textColor) {
        bitmapSubtitleColorMatrix(style.textColor)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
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
                colorFilter = colorFilter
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
