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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toRect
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
private const val BITMAP_BLOCK_GAP_FRACTION = 0.02f
private const val BITMAP_FULL_TINT_LUMA = 0.5f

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

    /** Rounds edges rather than sizes, so cues that only touch never share a pixel row or column. */
    fun toPixels(): IntRect = IntRect(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt())
}

internal fun isChromaticSubtitleColor(textColor: Int): Boolean {
    val color = Color(textColor)
    return color.red != color.green || color.green != color.blue
}

/**
 * Turns bitmap subtitles into a grey mask for a chromatic tint: every pixel from [BITMAP_FULL_TINT_LUMA]
 * up becomes white, so the light grey fills common on Blu-ray PGS take the full chosen color, while black
 * outlines stay black. The curve is fixed rather than measured per bitmap, and leaves alpha alone, so
 * consecutive cues of a fade can only differ by what was authored.
 */
internal val bitmapSubtitleMaskMatrix: FloatArray = run {
    val red = LUMA_RED / BITMAP_FULL_TINT_LUMA
    val green = LUMA_GREEN / BITMAP_FULL_TINT_LUMA
    val blue = LUMA_BLUE / BITMAP_FULL_TINT_LUMA
    floatArrayOf(
        red, green, blue, 0f, 0f,
        red, green, blue, 0f, 0f,
        red, green, blue, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )
}

/**
 * Scales bitmap subtitles by the effective text color (user color, text opacity and HDR brightness).
 * Returns null for opaque white, which leaves the authored colors untouched.
 */
internal fun bitmapSubtitleColorMatrix(textColor: Int): FloatArray? {
    val color = Color(textColor)
    if (color == Color.White) return null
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

/** Cues that are scaled and moved as one, so their relative layout is the authored one. */
private class BitmapCueBlock(first: IndexedBitmapRect) {
    val cues = mutableListOf(first)
    var region = first.region
        private set
    val left: Float get() = cues.minOf { it.rect.left }
    val right: Float get() = cues.maxOf { it.rect.right }
    val top: Float get() = cues.minOf { it.rect.top }
    val bottom: Float get() = cues.maxOf { it.rect.bottom }

    fun accepts(cue: IndexedBitmapRect): Boolean =
        cue.region <= region || cue.rect.top - bottom <= minOf(cue.rect.height, cues.last().rect.height)

    fun add(cue: IndexedBitmapRect) {
        cues += cue
        region = maxOf(region, cue.region)
    }
}

/**
 * Splits cues into vertically disjoint blocks, from top to bottom. Cues of one region share a block, and
 * so do neighbouring lines (less than a line apart) that merely fall on either side of a region boundary.
 */
private fun bitmapCueBlocks(cues: List<IndexedBitmapRect>): List<BitmapCueBlock> {
    val blocks = mutableListOf<BitmapCueBlock>()
    cues.sortedBy { it.rect.top }.forEach { cue ->
        val block = blocks.lastOrNull()
        if (block != null && block.accepts(cue)) block.add(cue) else blocks += BitmapCueBlock(cue)
    }
    return blocks
}

/**
 * Scales and places bitmap cues on screen. Cues that do not overlap as authored never do here: blocks
 * that would meet are pushed apart, and if they cannot all fit at the requested size, the size gives way.
 */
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

    val blocks = bitmapCueBlocks(rawRects)
    if (blocks.isEmpty()) return result.toList()
    val gaps = blocks.zipWithNext { upper, lower ->
        minOf(lower.top - upper.bottom, containerHeight * BITMAP_BLOCK_GAP_FRACTION)
    } + 0f
    val widthScales = blocks.map { minOf(requestedScale, maxWidth / (it.right - it.left)) }
    val stackedHeight = blocks.indices.map { (blocks[it].bottom - blocks[it].top) * widthScales[it] }.sum()
    val heightFit = ((maxHeight - gaps.sum()) / stackedHeight).coerceAtMost(1f)
    val scales = widthScales.map { it * heightFit }
    val heights = blocks.mapIndexed { i, block -> (block.bottom - block.top) * scales[i] }

    val tops = FloatArray(blocks.size) { i ->
        val block = blocks[i]
        val top = when (block.region) {
            SubtitleVerticalPosition.TOP -> block.top
            SubtitleVerticalPosition.MIDDLE -> (block.top + block.bottom - heights[i]) / 2f
            SubtitleVerticalPosition.BOTTOM -> {
                val shiftedBottom = block.bottom - bottomOffsetShift
                val bottom = if (liftPx > 0f) minOf(shiftedBottom, containerHeight - liftPx) else shiftedBottom
                bottom - heights[i]
            }
        }
        top.coerceIn(0f, containerHeight - heights[i])
    }
    for (i in blocks.lastIndex - 1 downTo 0) {
        tops[i] = minOf(tops[i], tops[i + 1] - gaps[i] - heights[i])
    }
    var minTop = 0f
    for (i in blocks.indices) {
        tops[i] = maxOf(tops[i], minTop)
        minTop = tops[i] + heights[i] + gaps[i]
    }

    blocks.forEachIndexed { i, block ->
        val scale = scales[i]
        val width = (block.right - block.left) * scale
        val left = ((block.left + block.right - width) / 2f)
            .coerceAtMost(containerWidth - marginX - width)
            .coerceAtLeast(marginX)
        block.cues.forEach { (index, rect) ->
            result[index] = BitmapSubtitleRect(
                left = left + (rect.left - block.left) * scale,
                top = tops[i] + (rect.top - block.top) * scale,
                width = rect.width * scale,
                height = rect.height * scale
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
    val rects = remember(bitmaps, containerWidth, containerHeight, style.size, style.verticalOffset, liftPx) {
        computeBitmapSubtitleRects(bitmaps, containerWidth, containerHeight, style, liftPx)
    }
    val backgroundColor = Color(style.backgroundColor)
    val cornerRadiusPx = style.backgroundRadius * (textSizePx / SUBTITLE_BASE_TEXT_SP)

    Canvas(modifier = modifier) {
        drawBitmapSubtitles(bitmaps, rects, style.textColor, backgroundColor, cornerRadiusPx)
    }
}

internal fun DrawScope.drawBitmapSubtitles(
    bitmaps: List<StyledBitmapCue>,
    rects: List<BitmapSubtitleRect?>,
    textColor: Int,
    backgroundColor: Color,
    cornerRadiusPx: Float
) {
    val visible = bitmaps.zip(rects).mapNotNull { (cue, rect) ->
        val bitmap = cue.bitmap
        if (rect == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) null else bitmap to rect
    }
    if (visible.isEmpty()) return
    if (backgroundColor.alpha > 0f) {
        visible.forEach { (_, rect) ->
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
    }
    val colorFilter = bitmapSubtitleColorMatrix(textColor)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
    val drawCues = { filter: ColorFilter? ->
        visible.forEach { (bitmap, rect) ->
            val pixels = rect.toPixels()
            drawImage(
                image = bitmap.asImageBitmap(),
                dstOffset = pixels.topLeft,
                dstSize = pixels.size,
                filterQuality = FilterQuality.Medium,
                colorFilter = filter
            )
        }
    }
    if (isChromaticSubtitleColor(textColor)) {
        // The mask has to saturate before the color is applied, or the channels of a mixed color such as
        // gold would saturate at different levels and shift its hue.
        val bounds = visible.map { it.second.toPixels().toRect() }.reduce { a, b ->
            Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
        }
        drawContext.canvas.withSaveLayer(bounds, Paint().apply { this.colorFilter = colorFilter }) {
            drawCues(ColorFilter.colorMatrix(ColorMatrix(bitmapSubtitleMaskMatrix)))
        }
    } else {
        drawCues(colorFilter)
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
