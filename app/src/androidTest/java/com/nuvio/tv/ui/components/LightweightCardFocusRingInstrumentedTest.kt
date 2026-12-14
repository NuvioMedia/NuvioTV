package com.nuvio.tv.ui.components

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.tv.material3.Border
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LightweightCardFocusRingInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun scaledCard_focusRingTouchesPosterWithNoGap_redrawsOnRefocus_andClearsOnUnfocus() {
        val requesterA = FocusRequester()
        val requesterB = FocusRequester()

        setCardsContent(
            focusedScale = 1.02f,
            requesterA = requesterA,
            requesterB = requesterB
        )

        compose.waitForIdle()
        compose.onNodeWithTag(CARD_A_TAG).assertIsNotFocused()
        val unfocusedPosterWidth = posterWidth()
        assertNoRingPixels("scaled initial unfocused")

        focusCardA(requesterA)
        val focusedPosterWidth = posterWidth()
        assertTrue(
            "Card poster must scale when focused (unfocused=$unfocusedPosterWidth, focused=$focusedPosterWidth)",
            focusedPosterWidth > unfocusedPosterWidth + 2.dp
        )
        assertRingTouchesPosterWithNoGap("scaled first focus")

        focusCardB(requesterB)
        assertNoRingPixels("scaled after moving focus to sibling")

        focusCardA(requesterA)
        assertRingTouchesPosterWithNoGap("scaled refocus from sibling")

        focusCardB(requesterB)
        assertNoRingPixels("scaled final unfocus")
    }

    @Test
    fun scaledCard_focusRingRedrawsAfterMovingFocusToSiblingAndBack() {
        val requesterA = FocusRequester()
        val requesterB = FocusRequester()

        setCardsContent(
            focusedScale = 1.02f,
            requesterA = requesterA,
            requesterB = requesterB
        )

        compose.waitForIdle()
        compose.onNodeWithTag(CARD_A_TAG).assertIsNotFocused()
        assertEquals("Expected no ring pixels before focus", 0, ringPixelCount())

        focusCardA(requesterA)
        assertRingPresent("refocus test first focus")

        focusCardB(requesterB)
        assertEquals("Expected no ring pixels after moving focus to sibling", 0, ringPixelCount())

        focusCardA(requesterA)
        assertRingPresent("refocus test after returning from sibling")

        focusCardB(requesterB)
        assertNoRingPixels("refocus test final unfocus")
    }

    @Test
    fun scaledCard_unfocusingWhilePressedAtUnitScale_clearsFocusRing() {
        val requesterA = FocusRequester()
        val requesterB = FocusRequester()

        setCardsContent(
            focusedScale = 1.02f,
            requesterA = requesterA,
            requesterB = requesterB
        )

        compose.waitForIdle()
        compose.onNodeWithTag(CARD_A_TAG).assertIsNotFocused()
        val unfocusedPosterWidth = posterWidth()

        focusCardA(requesterA)
        assertRingPresent("pressed test focused")

        compose.onNodeWithTag(CARD_A_TAG).performKeyInput { keyDown(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onNodeWithTag(CARD_A_TAG).assertIsFocused()
        val pressedPosterWidth = posterWidth()
        assertTrue(
            "Pressed card must return to 1.0x scale (unfocused=$unfocusedPosterWidth, pressed=$pressedPosterWidth)",
            abs((pressedPosterWidth - unfocusedPosterWidth).value) < 0.5f
        )
        assertRingPresent("pressed at 1.0x")

        focusCardB(requesterB)
        assertNoRingPixels("unfocused while pressed at 1.0x")

        compose.onNodeWithTag(CARD_B_TAG).performKeyInput { keyUp(Key.DirectionCenter) }
        compose.waitForIdle()
    }

    @Test
    fun unscaledCard_focusRingDrawsOnFocus_redrawsOnRefocus_andClearsOnUnfocus() {
        val requesterA = FocusRequester()
        val requesterB = FocusRequester()

        setCardsContent(
            focusedScale = 1f,
            requesterA = requesterA,
            requesterB = requesterB
        )

        compose.waitForIdle()
        compose.onNodeWithTag(CARD_A_TAG).assertIsNotFocused()
        val unfocusedPosterWidth = posterWidth()
        assertNoRingPixels("unscaled initial unfocused")

        focusCardA(requesterA)
        val focusedPosterWidth = posterWidth()
        assertTrue(
            "Unscaled card poster width must stay constant (unfocused=$unfocusedPosterWidth, focused=$focusedPosterWidth)",
            abs((focusedPosterWidth - unfocusedPosterWidth).value) < 0.5f
        )
        assertRingTouchesPosterWithNoGap("unscaled first focus")

        focusCardB(requesterB)
        assertNoRingPixels("unscaled after moving focus to sibling")

        focusCardA(requesterA)
        assertRingTouchesPosterWithNoGap("unscaled refocus from sibling")

        focusCardB(requesterB)
        assertNoRingPixels("unscaled final unfocus")
    }

    private fun setCardsContent(
        focusedScale: Float,
        requesterA: FocusRequester,
        requesterB: FocusRequester
    ) {
        val cardShape = RoundedCornerShape(12.dp)
        compose.setContent {
            NuvioTheme {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LightweightCard(
                        onClick = {},
                        shape = cardShape,
                        containerColor = Color.DarkGray,
                        modifier = Modifier
                            .size(60.dp, 100.dp)
                            .focusRequester(requesterB)
                            .testTag(CARD_B_TAG)
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                    Box(
                        modifier = Modifier
                            .testTag(CARD_A_STAGE_TAG)
                            .background(STAGE_BACKGROUND)
                            .padding(16.dp)
                    ) {
                        LightweightCard(
                            onClick = {},
                            shape = cardShape,
                            containerColor = Color.Transparent,
                            focusedBorder = Border(
                                border = BorderStroke(2.dp, RING_COLOR),
                                shape = cardShape
                            ),
                            focusedScale = focusedScale,
                            modifier = Modifier
                                .size(170.dp, 255.dp)
                                .focusRequester(requesterA)
                                .testTag(CARD_A_TAG)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(CARD_A_POSTER_TAG)
                                    .background(POSTER_COLOR)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun focusCardA(requesterA: FocusRequester) {
        compose.runOnIdle { requesterA.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(CARD_A_TAG).assertIsFocused()
    }

    private fun focusCardB(requesterB: FocusRequester) {
        compose.runOnIdle { requesterB.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(CARD_B_TAG).assertIsFocused()
        compose.onNodeWithTag(CARD_A_TAG).assertIsNotFocused()
    }

    private fun posterWidth() =
        compose.onNodeWithTag(CARD_A_POSTER_TAG, useUnmergedTree = true).getBoundsInRoot().width

    private fun ringPixelCount(): Int {
        val stagePixels = compose.onNodeWithTag(CARD_A_STAGE_TAG).captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until stagePixels.height) {
            for (x in 0 until stagePixels.width) {
                if (isSolidRingPixel(stagePixels[x, y])) {
                    count++
                }
            }
        }
        return count
    }

    private fun assertRingPresent(phase: String) {
        val count = ringPixelCount()
        assertTrue(
            "$phase: expected > $MIN_RING_PIXELS solid ring pixels, found $count",
            count > MIN_RING_PIXELS
        )
    }

    private fun assertRingTouchesPosterWithNoGap(phase: String) {
        val stagePixels = compose.onNodeWithTag(CARD_A_STAGE_TAG).captureToImage().toPixelMap()
        val midX = stagePixels.width / 2
        val midY = stagePixels.height / 2
        val center = stagePixels[midX, midY]
        assertTrue(
            "$phase: expected poster color at center (r=${center.red}, g=${center.green}, b=${center.blue})",
            center.blue > 0.85f && center.green < 0.1f && center.red < 0.1f
        )

        assertRayHasNoGapBeforeRing(stagePixels, midX, midY, dx = -1, dy = 0, label = "$phase left")
        assertRayHasNoGapBeforeRing(stagePixels, midX, midY, dx = 1, dy = 0, label = "$phase right")
        assertRayHasNoGapBeforeRing(stagePixels, midX, midY, dx = 0, dy = -1, label = "$phase top")
        assertRayHasNoGapBeforeRing(stagePixels, midX, midY, dx = 0, dy = 1, label = "$phase bottom")

        val posterPixels = compose.onNodeWithTag(CARD_A_POSTER_TAG, useUnmergedTree = true)
            .captureToImage()
            .toPixelMap()
        val posterMidX = posterPixels.width / 2
        val posterMidY = posterPixels.height / 2
        assertEdgeHasRing(posterPixels[0, posterMidY], "$phase poster left edge")
        assertEdgeHasRing(posterPixels[posterPixels.width - 1, posterMidY], "$phase poster right edge")
        assertEdgeHasRing(posterPixels[posterMidX, 0], "$phase poster top edge")
        assertEdgeHasRing(posterPixels[posterMidX, posterPixels.height - 1], "$phase poster bottom edge")
    }

    private fun assertRayHasNoGapBeforeRing(
        pixels: PixelMap,
        startX: Int,
        startY: Int,
        dx: Int,
        dy: Int,
        label: String
    ) {
        var x = startX
        var y = startY
        var step = 0
        var ringFound = false
        while (x in 0 until pixels.width && y in 0 until pixels.height) {
            val c = pixels[x, y]
            if (isSolidRingPixel(c)) {
                ringFound = true
                break
            }
            if (!(c.blue + c.green > 0.7f && c.red < 0.15f)) {
                fail("$label: gap pixel between poster and ring at ($x, $y) step=$step (r=${c.red}, g=${c.green}, b=${c.blue})")
            }
            x += dx
            y += dy
            step++
        }
        assertTrue(
            "$label: expected focus ring pixel along ray from ($startX, $startY) dir=($dx, $dy)",
            ringFound
        )
    }

    private fun assertEdgeHasRing(c: Color, label: String) {
        assertTrue(
            "$label: expected ring coverage just inside poster bounds (r=${c.red}, g=${c.green}, b=${c.blue})",
            c.green > 0.35f && c.red < 0.15f
        )
    }

    private fun assertNoRingPixels(phase: String) {
        val stagePixels = compose.onNodeWithTag(CARD_A_STAGE_TAG).captureToImage().toPixelMap()
        val center = stagePixels[stagePixels.width / 2, stagePixels.height / 2]
        assertTrue(
            "$phase: expected poster color at center (r=${center.red}, g=${center.green}, b=${center.blue})",
            center.blue > 0.85f && center.green < 0.1f && center.red < 0.1f
        )
        for (y in 0 until stagePixels.height) {
            for (x in 0 until stagePixels.width) {
                val c = stagePixels[x, y]
                if (c.green > 0.15f) {
                    fail("$phase: unexpected ring pixel remaining at ($x, $y) (r=${c.red}, g=${c.green}, b=${c.blue})")
                }
            }
        }
    }

    private fun isSolidRingPixel(c: Color): Boolean =
        c.green > 0.6f && c.red < 0.15f && c.blue < 0.4f

    private companion object {
        const val CARD_A_STAGE_TAG = "card_a_stage"
        const val CARD_A_TAG = "card_a"
        const val CARD_A_POSTER_TAG = "card_a_poster"
        const val CARD_B_TAG = "card_b"
        const val MIN_RING_PIXELS = 1000

        val STAGE_BACKGROUND = Color(0xFF000000)
        val POSTER_COLOR = Color(0xFF0000FF)
        val RING_COLOR = Color(0xFF00FF00)
    }
}
