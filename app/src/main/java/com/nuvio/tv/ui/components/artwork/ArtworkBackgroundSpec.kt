package com.nuvio.tv.ui.components.artwork

import com.nuvio.tv.domain.model.BackgroundMode

internal data class ArtworkBackgroundSpec(
    val mode: BackgroundMode,
    val screenWidth: Float,
    val screenHeight: Float,
    val mediaLeft: Float,
    val mediaWidth: Float,
    val mediaHeight: Float,
    val sideFade: Float,
    val bottomFade: Float,
    val isRtl: Boolean,
    val hasGlass: Boolean = false
)
