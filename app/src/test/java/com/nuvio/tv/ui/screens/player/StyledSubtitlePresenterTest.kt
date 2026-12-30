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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `bitmap color matrix skips opaque white and applies normalized tint, opacity and HDR dimming`() {
        assertNull(bitmapSubtitleColorMatrix(Color.White.toArgb()))

        val yellow = bitmapSubtitleColorMatrix(Color.Yellow.copy(alpha = 0.6f).toArgb(), peakLuminance = 1f)
        assertNotNull(yellow)
        // Applied to white (1, 1, 1), luminance-weighted yellow yields (1, 1, 0, 0.6)
        assertEquals(1f, yellow!![0] + yellow[1] + yellow[2], 0.01f)
        assertEquals(1f, yellow[5] + yellow[6] + yellow[7], 0.01f)
        assertEquals(0f, yellow[10] + yellow[11] + yellow[12], 0.01f)
        assertEquals(0.6f, yellow[18], 0.01f)

        // Light-grey Blu-ray PGS (~75% luminance) tinted yellow lifts to full (1, 1, 0) while black outline stays (0, 0, 0)
        val lightGrey = 0.75f
        val normalizedYellow = bitmapSubtitleColorMatrix(Color.Yellow.toArgb(), peakLuminance = lightGrey)!!
        val outR = (normalizedYellow[0] + normalizedYellow[1] + normalizedYellow[2]) * lightGrey
        val outG = (normalizedYellow[5] + normalizedYellow[6] + normalizedYellow[7]) * lightGrey
        val outB = (normalizedYellow[10] + normalizedYellow[11] + normalizedYellow[12]) * lightGrey
        assertEquals(1f, outR, 0.01f)
        assertEquals(1f, outG, 0.01f)
        assertEquals(0f, outB, 0.01f)
        // Black outline (0, 0, 0) stays pure black (matrix translation offsets are 0)
        assertEquals(0f, normalizedYellow[4], 0.001f)
        assertEquals(0f, normalizedYellow[9], 0.001f)
        assertEquals(0f, normalizedYellow[14], 0.001f)

        // Semi-transparent light-grey PGS (e.g. 63% alpha, 75% luma) lifts both RGB and alpha to full vibrancy
        val semiAlpha = 160f / 255f
        val semiYellow = bitmapSubtitleColorMatrix(
            textColor = Color.Yellow.toArgb(),
            peakLuminance = lightGrey,
            peakAlpha = semiAlpha
        )!!
        assertEquals(1f, (semiYellow[0] + semiYellow[1] + semiYellow[2]) * lightGrey, 0.01f)
        assertEquals(1f, (semiYellow[5] + semiYellow[6] + semiYellow[7]) * lightGrey, 0.01f)
        assertEquals(1f, semiYellow[18] * semiAlpha, 0.01f)
        // User 50% opacity still scales cleanly on top of semi-transparent PGS
        val halfYellow = bitmapSubtitleColorMatrix(
            textColor = Color.Yellow.copy(alpha = 0.5f).toArgb(),
            peakLuminance = lightGrey,
            peakAlpha = semiAlpha
        )!!
        assertEquals(0.5f, halfYellow[18] * semiAlpha, 0.01f)

        // Achromatic HDR dimming stays diagonal so native multi-color cues keep their hues
        val hdrDimmed = SubtitleStyleSettings(hdrStyleEnabled = true, hdrBrightness = 0)
            .forVideo(isHdrVideo = true)
        val hdrMatrix = bitmapSubtitleColorMatrix(hdrDimmed.textColor)
        assertNotNull(hdrMatrix)
        assertTrue(hdrMatrix!![0] < 1f)
        assertEquals(0f, hdrMatrix[1], 0.001f)
        assertEquals(1f, hdrMatrix[18], 0.01f)
    }

    @Test
    fun `estimateGlyphFillProfile measures light-grey and semi-transparent PGS fills while ignoring outlines`() {
        val transparent = 0x00000000
        val blackOutline = 0xFF000000.toInt()
        val lightGreyFill = 0xFFBFBFBF.toInt() // 191 / 255 = ~0.749
        val samples = IntArray(100) { idx ->
            when {
                idx < 60 -> transparent
                idx < 80 -> blackOutline
                else -> lightGreyFill
            }
        }
        assertEquals(191f / 255f, estimatePeakGlyphLuminance(samples), 0.01f)
        assertEquals(1f, estimatePeakGlyphLuminance(IntArray(20) { transparent }), 0.001f)
        assertEquals(1f, estimatePeakGlyphLuminance(IntArray(20) { blackOutline }), 0.001f)

        // Semi-transparent Blu-ray PGS (alpha = 160 < 180, RGB = 220) is measured instead of ignored
        val semiTransparentGrey = (160 shl 24) or (220 shl 16) or (220 shl 8) or 220
        val semiSamples = IntArray(100) { idx ->
            when {
                idx < 60 -> transparent
                idx < 75 -> blackOutline
                else -> semiTransparentGrey
            }
        }
        val profile = estimateGlyphFillProfile(semiSamples)
        assertEquals(220f / 255f, profile.peakLuminance, 0.01f)
        assertEquals(160f / 255f, profile.peakAlpha, 0.01f)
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
}
