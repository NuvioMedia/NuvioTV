package com.nuvio.tv

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.tv.domain.model.SidebarGlass
import com.nuvio.tv.ui.components.artwork.CONTROL_ALPHA
import com.nuvio.tv.ui.theme.NuvioTheme
import dev.chrisbanes.haze.HazeEffectScope
import dev.chrisbanes.haze.HazeTint

private val LIGHT_GLASS_BLUR = 44.dp
private val LIGHT_GLASS_DIM = Color(0xFFC7C7C7)
private val LIGHT_GLASS_LIMIT = Color(0xFF818181)

internal fun HazeEffectScope.applySidebarGlass(glass: SidebarGlass, behind: Color, progress: Float = 1f) {
    noiseFactor = 0f
    if (glass == SidebarGlass.LIGHT) {
        backgroundColor = behind
        tints = listOf(
            HazeTint(lerp(Color.White, LIGHT_GLASS_DIM, progress), BlendMode.Modulate),
            HazeTint(lerp(Color.White, LIGHT_GLASS_LIMIT, progress), BlendMode.Darken)
        )
    } else {
        backgroundColor = Color.Unspecified
        tints = emptyList()
    }
}

internal fun sidebarPanelBlur(glass: SidebarGlass, default: Dp): Dp =
    if (glass == SidebarGlass.LIGHT) LIGHT_GLASS_BLUR else default

@Composable
internal fun sidebarGlassColor(glass: SidebarGlass, default: Color): Color =
    if (glass == SidebarGlass.LIGHT) NuvioTheme.colors.TextPrimary.copy(alpha = CONTROL_ALPHA) else default
