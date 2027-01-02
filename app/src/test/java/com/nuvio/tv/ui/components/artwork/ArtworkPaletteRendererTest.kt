package com.nuvio.tv.ui.components.artwork

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.nuvio.tv.domain.model.BackgroundMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPaletteRendererTest {
    private val background = Color(0xFF0D0D0D)
    private val spec = ArtworkBackgroundSpec(
        mode = BackgroundMode.CINEMATIC,
        screenWidth = 960f,
        screenHeight = 540f,
        mediaLeft = 0f,
        mediaWidth = 960f,
        mediaHeight = 540f,
        sideFade = 0.9f,
        bottomFade = 0.43f,
        isRtl = false
    )

    @Test
    fun `missing artwork leaves the theme background`() {
        BackgroundMode.entries.forEach { mode ->
            val palette = render(spec.copy(mode = mode), null)
            assertTrue(palette.solid.all { it == background.toArgb() })
        }
    }

    @Test
    fun `bright artwork stays dark enough for text`() {
        val palette = render(spec, solidPicture(Color.White))
        assertTrue(palette.solid.maxOf { Color(it).luminance() } < 0.06f)
    }

    @Test
    fun `artwork keeps its hue`() {
        val color = Color(render(spec, solidPicture(Color(0xFF2050C0))).solid.first())
        assertTrue(color.blue > color.green && color.green > color.red)
    }

    @Test
    fun `picture is clear away from the faded edges`() {
        val edge = render(spec, solidPicture(Color.Gray)).edge
        assertEquals(255, edge.alphaAt(column = 0, row = 0))
        assertEquals(0, edge.alphaAt(column = EDGE_WIDTH - 1, row = 0))
        assertTrue(edge.alphaAt(column = EDGE_WIDTH - 1, row = EDGE_HEIGHT - 1) > 250)
    }

    @Test
    fun `side fade is mirrored for right to left`() {
        val edge = render(spec.copy(isRtl = true), solidPicture(Color.Gray)).edge
        assertEquals(0, edge.alphaAt(column = 0, row = 0))
        assertEquals(255, edge.alphaAt(column = EDGE_WIDTH - 1, row = 0))
    }

    @Test
    fun `picture reaches the bottom without a bottom fade`() {
        val edge = render(spec.copy(bottomFade = 0f), solidPicture(Color.Gray)).edge
        assertEquals(0, edge.alphaAt(column = EDGE_WIDTH - 1, row = EDGE_HEIGHT - 1))
    }

    private fun render(spec: ArtworkBackgroundSpec, picture: ArtworkPicture?) =
        ArtworkPaletteRenderer(spec, background).render(picture)

    private fun solidPicture(color: Color) = ArtworkPicture(IntArray(160 * 90) { color.toArgb() }, 160, 90)

    private fun IntArray.alphaAt(column: Int, row: Int) = this[row * EDGE_WIDTH + column] ushr 24
}
