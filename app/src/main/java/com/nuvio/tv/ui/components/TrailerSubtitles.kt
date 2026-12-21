package com.nuvio.tv.ui.components

import android.util.TypedValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.media3.common.text.Cue
import com.nuvio.tv.core.player.TrailerPlayerPool
import com.nuvio.tv.core.player.TrailerSubtitlePlacement
import com.nuvio.tv.data.local.SubtitleStyleSettings
import com.nuvio.tv.ui.screens.player.StyledSubtitleBlock
import com.nuvio.tv.ui.screens.player.StyledSubtitleOverlay
import com.nuvio.tv.ui.screens.player.SubtitleVerticalPosition
import com.nuvio.tv.ui.screens.player.SUBTITLE_BASE_TEXT_SP
import com.nuvio.tv.ui.screens.player.styledSubtitleCues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

@Composable
internal fun rememberTrailerSubtitleStyle(pool: TrailerPlayerPool?): State<SubtitleStyleSettings> =
    remember(pool) { pool?.subtitleStyle ?: MutableStateFlow(SubtitleStyleSettings()) }.collectAsState()

/**
 * Trailer subtitles drawn as their own layer over the visible trailer area, with the player's subtitle
 * renderer and size. The video itself is often zoomed or cropped to fill its space; subtitles drawn inside
 * it would grow with it and be pushed past the clipped edge.
 */
@Composable
internal fun TrailerSubtitleOverlay(
    cues: List<Cue>,
    style: SubtitleStyleSettings,
    placement: TrailerSubtitlePlacement,
    modifier: Modifier = Modifier,
    /** Relative to the player's subtitle size, for trailers shown in a smaller area such as the home hero. */
    textScale: Float = 1f
) {
    val context = LocalContext.current
    val textSizePx = remember(context, style.size, textScale) {
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            SUBTITLE_BASE_TEXT_SP * style.size / 100f,
            context.resources.displayMetrics
        ) * textScale
    }
    val vertical = when (placement) {
        TrailerSubtitlePlacement.BOTTOM -> SubtitleVerticalPosition.BOTTOM
        TrailerSubtitlePlacement.TOP -> SubtitleVerticalPosition.TOP
    }
    val styledCues = remember(cues, vertical) {
        // YouTube caption tracks ship their own colours and positions; plain text in the chosen place reads
        // better over a trailer than the source's own boxes.
        styledSubtitleCues(
            cues.mapNotNull { cue ->
                cue.text?.toString()?.takeIf { it.isNotBlank() }?.let { StyledSubtitleBlock(AnnotatedString(it), vertical) }
            }
        )
    }
    StyledSubtitleOverlay(
        cues = styledCues,
        style = style,
        textSizePx = textSizePx,
        liftPx = 0f,
        modifier = if (placement == TrailerSubtitlePlacement.TOP) modifier.raisedBy(TOP_RAISE_FRACTION) else modifier
    )
}

/**
 * How far [TrailerSubtitlePlacement.TOP] subtitles sit above the player's top position (8% of the height down),
 * as a share of the height: placed 3% down, they keep a natural gap at the top, clear of most TVs' overscan,
 * and more room above the page's logo.
 */
private const val TOP_RAISE_FRACTION = 0.05f

/** Draws the content [fraction] of its own height higher, without changing its size. */
private fun Modifier.raisedBy(fraction: Float): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        placeable.place(0, -(placeable.height * fraction).roundToInt())
    }
}
