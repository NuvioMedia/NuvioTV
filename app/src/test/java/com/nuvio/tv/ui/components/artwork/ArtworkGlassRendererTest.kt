package com.nuvio.tv.ui.components.artwork

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.nuvio.tv.domain.model.BackgroundMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ArtworkGlassRendererTest {
    private val background = Color(0xFF0D0D0D)
    private val spec = ArtworkBackgroundSpec(
        mode = BackgroundMode.CINEMATIC,
        screenWidth = 960f,
        screenHeight = 540f,
        mediaLeft = 0f,
        mediaWidth = 960f,
        mediaHeight = 540f,
        sideFade = 0.78f,
        bottomFade = 0f,
        isRtl = false,
        hasGlass = true
    )

    @Test
    fun `glass is only rendered for artwork that asks for it`() {
        assertNull(render(spec.copy(hasGlass = false), picture { Color.Gray }).glass)
        assertNull(render(spec, null).glass)
    }

    @Test
    fun `glass has the colour of the picture behind it`() {
        val glass = glassOf(picture { Color(0xFF2050A0) })
        val clear = Color(glass.at(column = EDGE_WIDTH - 1, row = 10))
        assertEquals(0x20 / 255f, clear.red, 0.01f)
        assertEquals(0x50 / 255f, clear.green, 0.01f)
        assertEquals(0xA0 / 255f, clear.blue, 0.01f)
    }

    @Test
    fun `glass fades into the background with the picture`() {
        val palette = render(spec, picture { Color(0xFF2050A0) })
        assertEquals(palette.solid.first() and 0xFFFFFF, palette.glass!!.first() and 0xFFFFFF)
    }

    @Test
    fun `fine detail is blurred away`() {
        val glass = glassOf(picture { index -> if ((index % 160 / 2 + index / 160 / 2) % 2 == 0) Color.Black else Color.Gray })
        val column = EDGE_WIDTH - 20
        val steps = (10 until EDGE_HEIGHT - 10).map { row ->
            abs((glass.at(column, row) and 0xFF) - (glass.at(column, row + 1) and 0xFF))
        }
        assertTrue(steps.max() <= 6)
    }

    @Test
    fun `white icons stay readable on bright artwork`() {
        val brightest = glassOf(picture { Color.White }).maxOf { cell ->
            Color.White.copy(alpha = CONTROL_ALPHA).compositeOver(Color(cell)).luminance()
        }
        assertTrue(1.05f / (brightest + 0.05f) >= 3f)
    }

    private fun glassOf(picture: ArtworkPicture) = render(spec, picture).glass!!

    private fun render(spec: ArtworkBackgroundSpec, picture: ArtworkPicture?) =
        ArtworkPaletteRenderer(spec, background).render(picture)

    private fun picture(color: (Int) -> Color) = ArtworkPicture(IntArray(160 * 90) { color(it).toArgb() }, 160, 90)

    private fun IntArray.at(column: Int, row: Int) = this[row * EDGE_WIDTH + column]
}
