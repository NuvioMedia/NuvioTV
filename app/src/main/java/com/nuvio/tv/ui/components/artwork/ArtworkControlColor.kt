package com.nuvio.tv.ui.components.artwork

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.nuvio.tv.ui.theme.NuvioTheme

internal const val CONTROL_ALPHA = 0.12f

@Composable
internal fun artworkControlColor(default: Color = NuvioTheme.colors.BackgroundCard): Color =
    if (LocalArtworkGlass.current != null) {
        NuvioTheme.colors.TextPrimary.copy(alpha = CONTROL_ALPHA)
    } else {
        default
    }

@Composable
internal fun artworkContainerColor(): Color =
    if (LocalArtworkGlass.current != null) Color.Transparent else NuvioTheme.colors.BackgroundCard

@Composable
internal fun artworkTabColor(selected: Boolean, selectedColor: Color): Color =
    if (selected) artworkControlColor(selectedColor) else artworkContainerColor()
