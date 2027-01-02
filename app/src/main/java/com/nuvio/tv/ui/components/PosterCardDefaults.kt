package com.nuvio.tv.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.theme.NuvioComponents

val LocalLandscapePosterMode = staticCompositionLocalOf { false }
val LocalAlwaysBackdropWithLogo = staticCompositionLocalOf { false }

@Immutable
data class PosterCardStyle(
    val width: Dp = NuvioComponents.tokens.posterCard.width,
    val height: Dp = NuvioComponents.tokens.posterCard.height,
    val cornerRadius: Dp = NuvioComponents.tokens.posterCard.cornerRadius,
    val focusedBorderWidth: Dp = NuvioComponents.tokens.posterCard.focusedBorderWidth,
    val focusedScale: Float = NuvioComponents.tokens.posterCard.focusedScale
) {
    val aspectRatio: Float
        get() = width.value / height.value

    fun rowCardSize(shape: PosterShape, globalLandscape: Boolean): DpSize {
        val effectiveShape = if (globalLandscape) PosterShape.LANDSCAPE else shape
        return when (effectiveShape) {
            PosterShape.POSTER -> DpSize(width, height)
            PosterShape.LANDSCAPE -> DpSize(height, height / PosterShape.LANDSCAPE.aspectRatio())
            PosterShape.SQUARE -> DpSize(170.dp, 170.dp)
        }
    }

    fun gridCardHeight(shape: PosterShape, globalLandscape: Boolean): Dp {
        if (globalLandscape) return height / PosterShape.LANDSCAPE.aspectRatio()
        return when (shape) {
            PosterShape.POSTER -> height
            PosterShape.LANDSCAPE -> width / PosterShape.LANDSCAPE.aspectRatio()
            PosterShape.SQUARE -> width
        }
    }
}

object PosterCardDefaults {
    val Style = PosterCardStyle()
}
