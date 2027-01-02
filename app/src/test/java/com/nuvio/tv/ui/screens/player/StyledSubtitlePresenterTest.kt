package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.text.Cue
import com.nuvio.tv.core.player.SubtitleFonts
import com.nuvio.tv.data.local.SubtitleStyleSettings
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StyledSubtitlePresenterTest {

    private val caption = Cue.Builder().setText("First caption").build()
    private val sign = Cue.Builder().setText("Sign").setLine(0.08f, Cue.LINE_TYPE_FRACTION).build()

    @Test
    fun `native rendering keeps text cues on the subtitle view`() {
        val presenter = StyledSubtitlePresenter()

        assertEquals(listOf(caption), presenter.present(listOf(caption), styled = false))
        assertTrue(presenter.cues.value.isEmpty)
    }

    @Test
    fun `bitmap cues route to the overlay in both native and styled modes`() {
        val presenter = StyledSubtitlePresenter()
        val rawBitmap = mockk<Bitmap>(relaxed = true)
        val bitmapCue = Cue.Builder()
            .setBitmap(rawBitmap)
            .setPosition(0.25f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(0.8f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(0.5f)
            .setBitmapHeight(0.1f)
            .build()

        assertEquals(listOf(caption), presenter.present(listOf(caption, bitmapCue), styled = false))
        assertEquals(1, presenter.cues.value.bitmaps.size)
        assertEquals(rawBitmap, presenter.cues.value.bitmaps.single().bitmap)
        assertFalse(presenter.cues.value.isEmpty)

        assertTrue(presenter.present(listOf(caption, bitmapCue), styled = true).isEmpty())
        assertEquals("First caption", presenter.cues.value.bottomText.text)
        assertEquals(1, presenter.cues.value.bitmaps.size)
    }

    @Test
    fun `top positioned cues render at the top`() {
        val presenter = StyledSubtitlePresenter()

        presenter.present(listOf(caption, sign), styled = true)

        assertEquals("Sign", presenter.cues.value.topText.text)
        assertEquals("First caption", presenter.cues.value.bottomText.text)
    }

    @Test
    fun `srt alignment positions keep their row and column`() {
        val presenter = StyledSubtitlePresenter()
        val topLeft = Cue.Builder().setText("Top left")
            .setLine(0.08f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setPosition(0.08f).setPositionAnchor(Cue.ANCHOR_TYPE_START).build()
        val middle = Cue.Builder().setText("Middle")
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE).build()

        presenter.present(listOf(topLeft, middle, caption), styled = true)

        assertEquals(
            listOf(
                Triple("Top left", SubtitleVerticalPosition.TOP, SubtitleHorizontalPosition.START),
                Triple("Middle", SubtitleVerticalPosition.MIDDLE, SubtitleHorizontalPosition.CENTER),
                Triple("First caption", SubtitleVerticalPosition.BOTTOM, SubtitleHorizontalPosition.CENTER)
            ),
            presenter.cues.value.blocks.map { Triple(it.text.text, it.vertical, it.horizontal) }
        )
    }

    @Test
    fun `line number cues use the top for non-negative lines`() {
        val presenter = StyledSubtitlePresenter()
        val top = Cue.Builder().setText("Top row").setLine(0f, Cue.LINE_TYPE_NUMBER).build()
        val bottom = Cue.Builder().setText("Bottom row").setLine(-1f, Cue.LINE_TYPE_NUMBER).build()

        presenter.present(listOf(top, bottom), styled = true)

        assertEquals("Top row", presenter.cues.value.topText.text)
        assertEquals("Bottom row", presenter.cues.value.bottomText.text)
    }

    @Test
    fun `file colors follow the hdr brightness and the text opacity`() {
        val dimmed = subtitleFileColor(Color.Yellow, brightness = 0.5f, textAlpha = 0.8f)

        assertEquals(0.5f, dimmed.red, 0.01f)
        assertEquals(0.5f, dimmed.green, 0.01f)
        assertEquals(0f, dimmed.blue, 0.01f)
        assertEquals(0.8f, dimmed.alpha, 0.01f)
    }

    @Test
    fun `hdr style passes its brightness to file colors`() {
        val style = SubtitleStyleSettings(hdrStyleEnabled = true, hdrBrightness = 0)

        assertEquals(1f, style.forVideo(isHdrVideo = false).fileColorBrightness, 0f)
        assertTrue(style.forVideo(isHdrVideo = true).fileColorBrightness < 1f)
    }

    @Test
    fun `switching styling re-routes the cues already on screen`() {
        val presenter = StyledSubtitlePresenter()
        presenter.present(listOf(caption), styled = false)

        assertTrue(presenter.refresh(styled = true).isEmpty())
        assertEquals("First caption", presenter.cues.value.bottomText.text)
        assertEquals(listOf(caption), presenter.refresh(styled = false))
        assertTrue(presenter.cues.value.isEmpty)
    }

    @Test
    fun `cleared cues empty the overlay`() {
        val presenter = StyledSubtitlePresenter()
        presenter.present(listOf(caption), styled = true)

        presenter.present(emptyList(), styled = true)

        assertTrue(presenter.cues.value.isEmpty)
    }

    @Test
    fun `mpv text is shown at the bottom`() {
        val presenter = StyledSubtitlePresenter()

        presenter.showMpvText(" Hello\nthere ")
        assertEquals("Hello\nthere", presenter.cues.value.bottomText.text)
        presenter.showMpvText(null)
        assertTrue(presenter.cues.value.isEmpty)
    }

    @Test
    fun `styled renderer is only used for fonts, backgrounds and shadows`() {
        val defaults = SubtitleStyleSettings()

        assertFalse(defaults.usesStyledRenderer)
        assertTrue(defaults.copy(fontId = SubtitleFonts.SERIF).usesStyledRenderer)
        assertTrue(defaults.copy(backgroundColor = Color.Black.copy(alpha = 0.5f).toArgb()).usesStyledRenderer)
        assertTrue(defaults.copy(shadowEnabled = true).usesStyledRenderer)
        assertFalse(defaults.copy(backgroundRadius = 12, outlineEnabled = false).usesStyledRenderer)
    }

    @Test
    fun `bitmap subtitle layout scales around center and bottom without distorting aspect ratio`() {
        val cue = StyledBitmapCue(
            bitmap = mockk(relaxed = true),
            position = 460f / 1920f,
            positionAnchor = Cue.ANCHOR_TYPE_START,
            line = 880f / 1080f,
            lineType = Cue.LINE_TYPE_FRACTION,
            lineAnchor = Cue.ANCHOR_TYPE_START,
            size = 1000f / 1920f,
            bitmapHeight = 120f / 1080f,
            bitmapWidthPx = 1000,
            bitmapHeightPx = 120
        )

        val nativeRect = computeBitmapSubtitleRects(
            bitmaps = listOf(cue),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 100),
            liftPx = 0f
        ).single()!!
        assertEquals(460f, nativeRect.left, 0.5f)
        assertEquals(880f, nativeRect.top, 0.5f)
        assertEquals(1000f, nativeRect.width, 0.5f)
        assertEquals(120f, nativeRect.height, 0.5f)

        val smallRect = computeBitmapSubtitleRects(
            bitmaps = listOf(cue),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 50),
            liftPx = 0f
        ).single()!!
        assertEquals(500f, smallRect.width, 0.5f)
        assertEquals(60f, smallRect.height, 0.5f)
        assertEquals(710f, smallRect.left, 0.5f)
        assertEquals(1000f, smallRect.bottom, 0.5f)

        val largeRect = computeBitmapSubtitleRects(
            bitmaps = listOf(cue),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 200),
            liftPx = 0f
        ).single()!!
        assertTrue(largeRect.width <= 1920f * 0.96f + 0.5f)
        assertEquals(1000f / 120f, largeRect.width / largeRect.height, 0.01f)
    }

    @Test
    fun `multi-object bottom PGS cues scale together without overlapping`() {
        val upperLine = StyledBitmapCue(
            bitmap = mockk(relaxed = true),
            position = 560f / 1920f,
            positionAnchor = Cue.ANCHOR_TYPE_START,
            line = 800f / 1080f,
            lineType = Cue.LINE_TYPE_FRACTION,
            lineAnchor = Cue.ANCHOR_TYPE_START,
            size = 800f / 1920f,
            bitmapHeight = 60f / 1080f,
            bitmapWidthPx = 800,
            bitmapHeightPx = 60
        )
        val lowerLine = upperLine.copy(line = 870f / 1080f)

        val rects = computeBitmapSubtitleRects(
            bitmaps = listOf(upperLine, lowerLine),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 150),
            liftPx = 0f
        )
        val topRect = rects[0]!!
        val bottomRect = rects[1]!!

        assertEquals(930f, bottomRect.bottom, 0.5f)
        assertTrue("Scaled PGS lines must not overlap", topRect.bottom < bottomRect.top)
        assertEquals(15f, bottomRect.top - topRect.bottom, 0.5f)
    }

    @Test
    fun `vertical offset and UI lift move bottom PGS cues while keeping top signs in place`() {
        val bottomCue = StyledBitmapCue(
            bitmap = mockk(relaxed = true),
            position = 460f / 1920f,
            positionAnchor = Cue.ANCHOR_TYPE_START,
            line = 880f / 1080f,
            lineType = Cue.LINE_TYPE_FRACTION,
            lineAnchor = Cue.ANCHOR_TYPE_START,
            size = 1000f / 1920f,
            bitmapHeight = 100f / 1080f,
            bitmapWidthPx = 1000,
            bitmapHeightPx = 100
        )
        val topCue = bottomCue.copy(line = 60f / 1080f)

        val raised = computeBitmapSubtitleRects(
            bitmaps = listOf(bottomCue, topCue),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 100, verticalOffset = 25),
            liftPx = 0f
        )
        assertTrue(raised[0]!!.bottom < 980f)
        assertEquals(60f, raised[1]!!.top, 0.5f)

        val lowered = computeBitmapSubtitleRects(
            bitmaps = listOf(bottomCue),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 100, verticalOffset = -15),
            liftPx = 0f
        )
        assertTrue(lowered[0]!!.bottom > 980f)

        val lifted = computeBitmapSubtitleRects(
            bitmaps = listOf(bottomCue, topCue),
            containerWidth = 1920f,
            containerHeight = 1080f,
            style = SubtitleStyleSettings(size = 100),
            liftPx = 220f
        )
        assertEquals(1080f - 220f, lifted[0]!!.bottom, 0.5f)
        assertEquals(60f, lifted[1]!!.top, 0.5f)
    }

    @Test
    fun `lines on either side of a region boundary scale together without overlapping`() {
        // 615px and 680px centers: the first line is in the middle region, the second in the bottom one
        val lines = listOf(pgsCue(560, 585, 800, 60), pgsCue(560, 650, 800, 60))

        for (size in 50..200 step 10) {
            val (upper, lower) = layout(lines, SubtitleStyleSettings(size = size)).map { it!! }
            val scale = size / 100f
            assertEquals("gap at $size%", 5f * scale, lower.top - upper.bottom, 0.01f)
            assertEquals("bottom at $size%", 710f, lower.bottom, 0.01f)
        }
    }

    @Test
    fun `bitmap cues never start overlapping and stay on screen at any size, offset or lift`() {
        val random = Random(5342)
        repeat(300) {
            val cues = List(random.nextInt(1, 6)) {
                val width = random.nextInt(20, 1900)
                val height = random.nextInt(10, 260)
                Rect4(random.nextInt(0, 1920 - width), random.nextInt(0, 1080 - height), width, height)
            }
            for (size in 50..200 step 10) {
                val style = SubtitleStyleSettings(size = size, verticalOffset = random.nextInt(-20, 51))
                val lift = if (random.nextBoolean()) random.nextInt(0, 500).toFloat() else 0f
                val drawn = layout(cues.map { pgsCue(it.x, it.y, it.width, it.height) }, style, lift)
                    .map { it!!.toPixels() }
                val context = "$cues at $size%, offset ${style.verticalOffset}, lift $lift gives $drawn"

                drawn.forEach {
                    assertTrue(context, it.left >= 0 && it.top >= 0 && it.right <= 1920 && it.bottom <= 1080)
                }
                for (a in cues.indices) for (b in 0 until a) {
                    if (!cues[a].overlaps(cues[b])) assertFalse(context, drawn[a].overlaps(drawn[b]))
                }
            }
        }
    }

    @Test
    fun `size gives way only when separate blocks cannot all fit`() {
        val sign = pgsCue(560, 40, 800, 250)
        val dialogue = pgsCue(560, 790, 800, 250)
        val cues = listOf(sign, dialogue)

        layout(cues, SubtitleStyleSettings(size = 190)).forEach { assertEquals(475f, it!!.height, 0.5f) }

        val (top, bottom) = layout(cues, SubtitleStyleSettings(size = 200)).map { it!! }
        assertEquals(top.height, bottom.height, 0.01f)
        assertTrue(top.height < 500f)
        assertEquals(1080f * 0.9f, top.height + bottom.height + 1080f * 0.02f, 0.5f)
        assertTrue(top.bottom < bottom.top)
    }

    @Test
    fun `bitmap color matrix skips opaque white and applies color, opacity and HDR dimming`() {
        assertNull(bitmapSubtitleColorMatrix(Color.White.toArgb()))

        // Achromatic HDR dimming stays diagonal so native multi-color cues keep their hues
        val hdrDimmed = SubtitleStyleSettings(hdrStyleEnabled = true, hdrBrightness = 0)
            .forVideo(isHdrVideo = true)
        assertFalse(isChromaticSubtitleColor(hdrDimmed.textColor))
        val hdrMatrix = bitmapSubtitleColorMatrix(hdrDimmed.textColor)!!
        assertTrue(hdrMatrix[0] < 1f)
        assertEquals(0f, hdrMatrix[1], 0.001f)
        assertEquals(1f, hdrMatrix[18], 0.01f)
    }

    @Test
    fun `chromatic tint lifts light grey fills to the chosen color and keeps black outlines`() {
        for (color in SubtitleTextColorPresets.filter { isChromaticSubtitleColor(it.toArgb()) }) {
            for (fill in listOf(0.5f, 0.75f, 0.92f, 1f)) {
                val tinted = tint(fill, alpha = 1f, color)
                assertEquals(color.red, tinted[0], 0.01f)
                assertEquals(color.green, tinted[1], 0.01f)
                assertEquals(color.blue, tinted[2], 0.01f)
            }
            assertEquals(listOf(0f, 0f, 0f, 1f), tint(grey = 0f, alpha = 1f, color).toList())
        }
    }

    @Test
    fun `tinted bitmaps are never more opaque than authored and fades stay smooth`() {
        val gold = Color(0xFFFFD700)
        for (opacity in listOf(0.3f, 0.5f, 1f)) {
            val color = Color(gold.copy(alpha = opacity).toArgb())
            val fade = (255 downTo 0).map { tint(grey = 0.75f, alpha = it / 255f, color) }

            fade.forEachIndexed { step, pixel ->
                assertEquals((255 - step) / 255f * color.alpha, pixel[3], 0.0001f)
                assertEquals("the color must not shift during a fade", fade.first().take(3), pixel.take(3))
            }
        }
    }

    @Test
    fun `isBitmapSubtitleCodec recognises PGS, VobSub and DVB tracks and ignores text tracks`() {
        assertTrue(isBitmapSubtitleCodec("application/pgs"))
        assertTrue(isBitmapSubtitleCodec("hdmv_pgs_subtitle"))
        assertTrue(isBitmapSubtitleCodec("pgssub"))
        assertTrue(isBitmapSubtitleCodec("application/vobsub"))
        assertTrue(isBitmapSubtitleCodec("dvd_subtitle"))
        assertTrue(isBitmapSubtitleCodec("application/dvbsubs"))
        assertFalse(isBitmapSubtitleCodec("application/x-subrip"))
        assertFalse(isBitmapSubtitleCodec("text/x-ssa"))
        assertFalse(isBitmapSubtitleCodec("subrip"))
        assertFalse(isBitmapSubtitleCodec(null))
    }

    @Test
    fun `isBitmapTextOnlyStyleFocusKey matches font, bold, outline and shadow keys only`() {
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.FontDecrease))
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.FontIncrease))
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.Bold))
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.OutlineToggle))
        assertTrue(isBitmapTextOnlyStyleFocusKey("${StyleFocusKey.OutlineColorPrefix}:0"))
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.ShadowToggle))
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.ShadowOpacityDecrease))
        assertTrue(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.ShadowSizeIncrease))

        assertFalse(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.DelaySet))
        assertFalse(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.FontSizeDecrease))
        assertFalse(isBitmapTextOnlyStyleFocusKey("${StyleFocusKey.TextColorPrefix}:1"))
        assertFalse(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.OpacityDecrease))
        assertFalse(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.HdrBrightnessIncrease))
        assertFalse(isBitmapTextOnlyStyleFocusKey("${StyleFocusKey.BackgroundColorPrefix}:0"))
        assertFalse(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.OffsetIncrease))
        assertFalse(isBitmapTextOnlyStyleFocusKey(StyleFocusKey.Reset))
    }

    private data class Rect4(val x: Int, val y: Int, val width: Int, val height: Int) {
        fun overlaps(other: Rect4): Boolean =
            x < other.x + other.width && other.x < x + width && y < other.y + other.height && other.y < y + height
    }

    private fun pgsCue(x: Int, y: Int, width: Int, height: Int) = StyledBitmapCue(
        bitmap = mockk(relaxed = true),
        position = x / 1920f,
        positionAnchor = Cue.ANCHOR_TYPE_START,
        line = y / 1080f,
        lineType = Cue.LINE_TYPE_FRACTION,
        lineAnchor = Cue.ANCHOR_TYPE_START,
        size = width / 1920f,
        bitmapHeight = height / 1080f,
        bitmapWidthPx = width,
        bitmapHeightPx = height
    )

    private fun layout(cues: List<StyledBitmapCue>, style: SubtitleStyleSettings, liftPx: Float = 0f) =
        computeBitmapSubtitleRects(cues, containerWidth = 1920f, containerHeight = 1080f, style, liftPx)

    /** A grey pixel as drawn: through the mask, then through the color, each clamped like the real filters. */
    private fun tint(grey: Float, alpha: Float, color: Color): FloatArray =
        listOf(bitmapSubtitleMaskMatrix, bitmapSubtitleColorMatrix(color.toArgb())!!)
            .fold(floatArrayOf(grey, grey, grey, alpha)) { pixel, matrix ->
                FloatArray(4) { row ->
                    val sum = (0 until 4).sumOf { (matrix[row * 5 + it] * pixel[it]).toDouble() } + matrix[row * 5 + 4]
                    sum.toFloat().coerceIn(0f, 1f)
                }
            }
}
