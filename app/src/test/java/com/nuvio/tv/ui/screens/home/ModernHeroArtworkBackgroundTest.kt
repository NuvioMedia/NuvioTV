package com.nuvio.tv.ui.screens.home

import androidx.compose.ui.unit.dp
import com.nuvio.tv.domain.model.BackgroundMode
import com.nuvio.tv.ui.components.artwork.ArtworkBackgroundSpec
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModernHeroArtworkBackgroundTest {
    @Test
    fun `normal mode has no artwork background`() {
        assertNull(specFor(BackgroundMode.NORMAL, fullScreen = true))
        assertNull(specFor(BackgroundMode.NORMAL, fullScreen = false))
    }

    @Test
    fun `fullscreen hero covers everything beside the sidebar`() {
        val spec = specFor(BackgroundMode.CINEMATIC, fullScreen = true)!!
        assertEquals(72f, spec.mediaLeft)
        assertEquals(888f, spec.mediaWidth)
        assertEquals(540f, spec.mediaHeight)
    }

    @Test
    fun `framed hero ends past the screen edge`() {
        val spec = specFor(BackgroundMode.DOMINANT_COLOR, fullScreen = false)!!
        assertEquals(888f * MODERN_HERO_MEDIA_WIDTH_FRACTION, spec.mediaWidth, 0.01f)
        assertEquals(960f + NuvioTheme.spacing.huge.value, spec.mediaLeft + spec.mediaWidth, 0.01f)
        assertEquals(300f, spec.mediaHeight)
    }

    private fun specFor(mode: BackgroundMode, fullScreen: Boolean): ArtworkBackgroundSpec? = heroArtworkSpec(
        mode = mode,
        fullScreen = fullScreen,
        screenWidth = 960.dp,
        screenHeight = 540.dp,
        backdropHeight = 300.dp,
        startInset = 72.dp,
        isRtl = false
    )
}
