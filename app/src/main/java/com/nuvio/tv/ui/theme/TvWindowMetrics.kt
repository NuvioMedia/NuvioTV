package com.nuvio.tv.ui.theme

import android.content.res.Configuration
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt

private const val MAX_SUPPORTED_FONT_SCALE = 1.15f

internal fun tvLayoutDensity(widthPx: Int, heightPx: Int, systemDensity: Float): Float {
    if (heightPx <= 0 || widthPx <= heightPx) return systemDensity
    return minOf(systemDensity, widthPx / 960f, heightPx / 540f)
}

internal class TvWindowMetrics(val density: Density, val configuration: Configuration)

@Composable
internal fun rememberTvWindowMetrics(): TvWindowMetrics {
    val window = LocalWindowInfo.current.containerSize
    val system = LocalDensity.current
    val configuration = LocalConfiguration.current
    return remember(window, system, configuration) {
        val density = tvLayoutDensity(window.width, window.height, system.density)
        val layout = if (density == system.density) configuration else Configuration(configuration).apply {
            densityDpi = (density * DisplayMetrics.DENSITY_DEFAULT).roundToInt()
            screenWidthDp = (window.width / density).roundToInt()
            screenHeightDp = (window.height / density).roundToInt()
            smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
        }
        TvWindowMetrics(Density(density, system.fontScale.coerceAtMost(MAX_SUPPORTED_FONT_SCALE)), layout)
    }
}
