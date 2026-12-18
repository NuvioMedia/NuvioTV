package com.nuvio.tv.ui.screens.player

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import com.nuvio.tv.core.player.SubtitleFontStore
import com.nuvio.tv.core.player.SubtitleFonts
import com.nuvio.tv.data.local.SubtitleStyleSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val SUBTITLE_BASE_TEXT_SP = 24f
private const val STYLED_SUBTITLE_PADDING_X = 10f
private const val STYLED_SUBTITLE_PADDING_Y = 5f
private const val LINE_HEIGHT_SAMPLE_TEXT_SIZE = 100f

internal val SubtitleStyleSettings.usesStyledRenderer: Boolean
    get() = fontId != SubtitleFonts.DEFAULT ||
        (backgroundColor ushr 24) > 0 ||
        shadowEnabled ||
        (outlineEnabled && outlineWidth != SubtitleStyleSettings.OUTLINE_WIDTH_DEFAULT)

internal fun styledSubtitlePaddingXPx(textSizePx: Float): Float =
    STYLED_SUBTITLE_PADDING_X * textSizePx / SUBTITLE_BASE_TEXT_SP

@Composable
internal fun rememberSubtitleTypeface(fontId: String): Typeface? {
    val context = LocalContext.current
    val store = remember(context) { SubtitleFontStore.get(context) }
    return key(fontId) {
        produceState(store.cachedTypeface(fontId), store) {
            value = withContext(Dispatchers.IO) { store.typeface(fontId) }
        }.value
    }
}

@Composable
internal fun rememberSubtitleFontFamily(fontId: String): FontFamily {
    val context = LocalContext.current
    val store = remember(context) { SubtitleFontStore.get(context) }
    val fonts by store.fonts.collectAsState()
    return produceState<FontFamily>(builtInSubtitleFontFamily(fontId), fontId, fonts) {
        value = withContext(Dispatchers.IO) {
            val members = if (SubtitleFonts.isCustom(fontId)) store.fontFamilyMembers(fontId) else emptyList()
            if (members.isEmpty()) {
                builtInSubtitleFontFamily(fontId)
            } else {
                FontFamily(members.map { member ->
                    Font(
                        member.file,
                        FontWeight(member.weight),
                        if (member.italic) FontStyle.Italic else FontStyle.Normal
                    )
                })
            }
        }
    }.value
}

@Composable
internal fun rememberSubtitleLineHeightEm(fontId: String): Float {
    val context = LocalContext.current
    val store = remember(context) { SubtitleFontStore.get(context) }
    val typeface = rememberSubtitleTypeface(fontId)
    return key(fontId) {
        produceState(store.cachedLineHeightEm(fontId) ?: paintLineHeightEm(typeface), store, typeface) {
            value = withContext(Dispatchers.IO) { store.lineHeightEm(fontId) } ?: paintLineHeightEm(typeface)
        }.value
    }
}

private fun paintLineHeightEm(typeface: Typeface?): Float {
    val metrics = Paint().apply {
        this.typeface = typeface ?: Typeface.DEFAULT
        textSize = LINE_HEIGHT_SAMPLE_TEXT_SIZE
    }.fontMetrics
    return (metrics.bottom - metrics.top) / LINE_HEIGHT_SAMPLE_TEXT_SIZE
}

private fun builtInSubtitleFontFamily(fontId: String): FontFamily = when (fontId) {
    SubtitleFonts.SERIF -> FontFamily.Serif
    SubtitleFonts.MONO -> FontFamily.Monospace
    else -> FontFamily.Default
}

@Composable
internal fun StyledSubtitleText(
    text: AnnotatedString,
    style: SubtitleStyleSettings,
    textSizePx: Float,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
    horizontal: SubtitleHorizontalPosition = SubtitleHorizontalPosition.CENTER
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val lineHeightEm = rememberSubtitleLineHeightEm(style.fontId)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val unit = textSizePx / SUBTITLE_BASE_TEXT_SP
        val paddingX = STYLED_SUBTITLE_PADDING_X * unit
        val paddingY = STYLED_SUBTITLE_PADDING_Y * unit
        val maxTextWidth = (constraints.maxWidth - paddingX * 2).toInt().coerceAtLeast(1)
        val textStyle = TextStyle(
            fontFamily = fontFamily,
            fontSize = with(density) { textSizePx.toSp() },
            fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Normal,
            lineHeight = with(density) { (textSizePx * lineHeightEm).toSp() },
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, LineHeightStyle.Trim.None),
            textAlign = when (horizontal) {
                SubtitleHorizontalPosition.START -> TextAlign.Left
                SubtitleHorizontalPosition.CENTER -> TextAlign.Center
                SubtitleHorizontalPosition.END -> TextAlign.Right
            },
            textDirection = TextDirection.ContentOrLtr
        )
        val textConstraints = Constraints(maxWidth = maxTextWidth)
        val textAlpha = Color(style.textColor).alpha
        val fillText = text.mapColors { subtitleFileColor(it, style.fileColorBrightness, textAlpha) }
        val layout = measurer.measure(text = fillText, style = textStyle, constraints = textConstraints)
        val outlineLayout = if (text.spanStyles.any { it.item.color.isSpecified }) {
            measurer.measure(text = text.mapColors { Color.Unspecified }, style = textStyle, constraints = textConstraints)
        } else {
            layout
        }
        val lineLeft = (0 until layout.lineCount).minOfOrNull { layout.getLineLeft(it) } ?: 0f
        val lineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
        val lineWidth = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) } ?: 0f
        val blockHeight = layout.size.height + paddingY * 2
        val textColor = Color(style.textColor)
        val outlineColor = Color(style.outlineColor)
        val outline = style.outlineWidth * unit / 2f
        val shadowSize = style.shadowSize * unit
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(with(density) { blockHeight.toDp() })
                .semantics { this.text = text }
        ) {
            val blockWidth = lineWidth + paddingX * 2
            val blockLeft = when (horizontal) {
                SubtitleHorizontalPosition.START -> 0f
                SubtitleHorizontalPosition.CENTER -> (size.width - blockWidth) / 2f
                SubtitleHorizontalPosition.END -> size.width - blockWidth
            }
            drawRoundRect(
                color = Color(style.backgroundColor),
                topLeft = Offset(blockLeft, 0f),
                size = Size(blockWidth, size.height),
                cornerRadius = CornerRadius(style.backgroundRadius * unit)
            )
            val textLeft = when (horizontal) {
                SubtitleHorizontalPosition.START -> paddingX - lineLeft
                SubtitleHorizontalPosition.CENTER -> (size.width - layout.size.width) / 2f
                SubtitleHorizontalPosition.END -> size.width - paddingX - lineRight
            }
            val origin = Offset(textLeft, paddingY)
            if (style.outlineEnabled && outline > 0f) {
                drawText(
                    outlineLayout,
                    color = outlineColor.copy(alpha = outlineColor.alpha * textColor.alpha),
                    topLeft = origin,
                    drawStyle = Stroke(width = outline * 2, join = StrokeJoin.Round),
                    shadow = Shadow.None
                )
            }
            drawText(
                layout,
                color = textColor,
                topLeft = origin,
                drawStyle = Fill,
                shadow = if (style.shadowEnabled) {
                    Shadow(
                        color = Color.Black.copy(alpha = style.shadowOpacity / 100f * textColor.alpha),
                        offset = Offset(shadowSize, shadowSize),
                        blurRadius = shadowSize * 2
                    )
                } else {
                    Shadow.None
                }
            )
        }
    }
}

internal fun subtitleFileColor(color: Color, brightness: Float, textAlpha: Float): Color =
    Color(
        red = color.red * brightness,
        green = color.green * brightness,
        blue = color.blue * brightness,
        alpha = color.alpha * textAlpha
    )

private fun AnnotatedString.mapColors(transform: (Color) -> Color): AnnotatedString = buildAnnotatedString {
    append(this@mapColors.text)
    this@mapColors.spanStyles.forEach { range ->
        val color = range.item.color
        addStyle(
            if (color.isSpecified) range.item.copy(color = transform(color)) else range.item,
            range.start,
            range.end
        )
    }
}
