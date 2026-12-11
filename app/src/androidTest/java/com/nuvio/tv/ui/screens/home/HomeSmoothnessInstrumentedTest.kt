package com.nuvio.tv.ui.screens.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.Border
import com.nuvio.tv.core.image.ImageInvalidationBus
import com.nuvio.tv.core.image.rememberImageRevalidationKey
import com.nuvio.tv.ui.components.LightweightCard
import com.nuvio.tv.ui.components.placeholderCardShimmer
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HomeSmoothnessInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun lightweightCardFocusAppliesScaleAndDoesNotRecomposeContentDuringZIndexOrScaleAnimation() {
        val requesterA = FocusRequester()
        val requesterB = FocusRequester()
        var clicksA = 0
        var contentCompositionsA = 0
        var contentMeasuresA = 0

        compose.setContent {
            NuvioTheme {
                Row {
                    LightweightCard(
                        onClick = { clicksA++ },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = Color.DarkGray,
                        focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = RoundedCornerShape(12.dp)),
                        focusedScale = 1.10f,
                        modifier = Modifier
                            .size(120.dp, 180.dp)
                            .focusRequester(requesterA)
                            .testTag("card_a")
                    ) {
                        SideEffect { contentCompositionsA++ }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("card_a_content")
                                .layout { measurable, constraints ->
                                    contentMeasuresA++
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                                }
                        )
                    }
                    LightweightCard(
                        onClick = {},
                        shape = RoundedCornerShape(12.dp),
                        containerColor = Color.DarkGray,
                        modifier = Modifier
                            .size(120.dp, 180.dp)
                            .focusRequester(requesterB)
                            .testTag("card_b")
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }

        compose.waitForIdle()
        val initialCompositions = contentCompositionsA
        val initialMeasures = contentMeasuresA
        val unfocusedContentWidth = compose.onNodeWithTag("card_a_content", useUnmergedTree = true).getBoundsInRoot().width

        // Focus card A, drive animation frames, verify scale applied on first focus, press Enter, then unfocus to card B.
        compose.runOnIdle { requesterA.requestFocus() }
        compose.waitForIdle()
        val focusedContentWidth = compose.onNodeWithTag("card_a_content", useUnmergedTree = true).getBoundsInRoot().width
        assertTrue(
            "Card content must visually scale on first focus (unfocused=$unfocusedContentWidth, focused=$focusedContentWidth)",
            focusedContentWidth > unfocusedContentWidth + 4.dp
        )

        compose.onNodeWithTag("card_a").performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.runOnIdle { requesterB.requestFocus() }
        compose.waitForIdle()
        val resetContentWidth = compose.onNodeWithTag("card_a_content", useUnmergedTree = true).getBoundsInRoot().width
        assertTrue(
            "Card content must return to 1.0x scale after unfocus (unfocused=$unfocusedContentWidth, reset=$resetContentWidth)",
            (resetContentWidth - unfocusedContentWidth).value < 1f && (unfocusedContentWidth - resetContentWidth).value < 1f
        )

        assertEquals(1, clicksA)
        assertEquals("Card content should not recompose during focus/scale/z-index animations", initialCompositions, contentCompositionsA)
        assertEquals("Card content should not remeasure during focus/scale/z-index animations", initialMeasures, contentMeasuresA)
    }

    @Test
    fun placeholderCardShimmerMatchesDirectGradientPixelsWithoutRecompositionOrRemeasure() {
        val shimmerOffset = mutableFloatStateOf(-0.2f)
        var compositions = 0
        var measures = 0
        val stops = arrayOf(
            0.0f to Color.Transparent,
            0.4f to Color.White.copy(alpha = 0.07f),
            0.5f to Color.White.copy(alpha = 0.13f),
            0.6f to Color.White.copy(alpha = 0.07f),
            1.0f to Color.Transparent
        )

        compose.setContent {
            SideEffect { compositions++ }
            Row {
                Box(
                    modifier = Modifier
                        .size(160.dp, 80.dp)
                        .testTag("cached_shimmer")
                        .layout { measurable, constraints ->
                            measures++
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                        }
                        .placeholderCardShimmer(shimmerOffset, backgroundColor = Color(0xFF181818))
                )
                Box(
                    modifier = Modifier
                        .size(160.dp, 80.dp)
                        .testTag("reference_shimmer")
                        .drawBehind {
                            drawRect(Color(0xFF181818))
                            val offset = shimmerOffset.floatValue
                            drawRect(
                                brush = Brush.linearGradient(
                                    colorStops = stops,
                                    start = Offset(offset * 1000f, 0f),
                                    end = Offset((offset + 0.6f) * 1000f, 0f)
                                )
                            )
                        }
                )
            }
        }

        compose.waitForIdle()
        val initialCompositions = compositions
        val initialMeasures = measures

        for (offset in listOf(-0.5f, 0.0f, 0.25f, 0.6f, 1.4f)) {
            compose.runOnIdle { shimmerOffset.floatValue = offset }
            compose.waitForIdle()

            val cachedPixels = compose.onNodeWithTag("cached_shimmer").captureToImage().toPixelMap()
            val refPixels = compose.onNodeWithTag("reference_shimmer").captureToImage().toPixelMap()
            assertEquals(refPixels.width, cachedPixels.width)
            assertEquals(refPixels.height, cachedPixels.height)

            val midY = cachedPixels.height / 2
            for (x in 0 until cachedPixels.width step 4) {
                val c = cachedPixels[x, midY]
                val r = refPixels[x, midY]
                assertEquals("Red mismatch at offset=$offset x=$x", r.red, c.red, 0.015f)
                assertEquals("Green mismatch at offset=$offset x=$x", r.green, c.green, 0.015f)
                assertEquals("Blue mismatch at offset=$offset x=$x", r.blue, c.blue, 0.015f)
            }
        }

        assertEquals(initialCompositions, compositions)
        assertEquals(initialMeasures, measures)
    }

    @Test
    fun rememberImageRevalidationKeyRecomposesOnlyTheInvalidatedCard() {
        val urlA = "https://example.com/card_a_${System.nanoTime()}.jpg"
        val urlB = "https://example.com/card_b_${System.nanoTime()}.jpg"
        var compositionsA = 0
        var compositionsB = 0
        var latestKeyA = -1
        var latestKeyB = -1

        compose.setContent {
            Row {
                RevalidationProbe(
                    url = urlA,
                    onComposed = { key ->
                        latestKeyA = key
                        compositionsA++
                    }
                )
                RevalidationProbe(
                    url = urlB,
                    onComposed = { key ->
                        latestKeyB = key
                        compositionsB++
                    }
                )
            }
        }

        compose.waitForIdle()
        val initialA = compositionsA
        val initialB = compositionsB
        assertEquals(0, latestKeyA)
        assertEquals(0, latestKeyB)

        ImageInvalidationBus.notifyInvalidated(urlA)
        compose.waitForIdle()

        assertEquals(1, latestKeyA)
        assertEquals(0, latestKeyB)
        assertEquals(initialA + 1, compositionsA)
        assertEquals("Unrelated card must not recompose on another URL invalidation", initialB, compositionsB)
    }
}

@Composable
private fun RevalidationProbe(
    url: String,
    onComposed: (Int) -> Unit
) {
    val key = rememberImageRevalidationKey(url)
    SideEffect { onComposed(key) }
    Box(Modifier.size(40.dp))
}
