package com.nuvio.tv.ui.components

import android.os.Build
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.tv.material3.Border
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
@OptIn(ExperimentalFoundationApi::class, ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LightweightCardFocusGeometryInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun scaledCards_horizontalDpadNavigation_doesNotNudgePivotLazyColumn() {
        lateinit var columnListState: LazyListState
        val firstCardRequester = FocusRequester()
        var trackingHorizontalMoves = false
        val observedPositions = mutableListOf<Pair<Int, Int>>()

        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                NuvioTheme {
                    columnListState = rememberLazyListState()
                    val density = LocalDensity.current
                    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
                    val verticalPivotSpec = remember(density, defaultBringIntoViewSpec, columnListState) {
                        val topInsetPx = with(density) { PIVOT_TOP_INSET_DP.dp.toPx() }
                        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                        object : BringIntoViewSpec {
                            override val scrollAnimationSpec: AnimationSpec<Float> =
                                defaultBringIntoViewSpec.scrollAnimationSpec

                            override fun calculateScrollDistance(
                                offset: Float,
                                size: Float,
                                containerSize: Float
                            ): Float {
                                val distance = offset - topInsetPx
                                if (abs(distance) < 1f) return 0f
                                if (distance < 0f && !columnListState.canScrollBackward) return 0f
                                return distance
                            }
                        }
                    }

                    LaunchedEffect(columnListState) {
                        snapshotFlow {
                            columnListState.firstVisibleItemIndex to columnListState.firstVisibleItemScrollOffset
                        }.collect { pos ->
                            if (trackingHorizontalMoves) {
                                observedPositions.add(pos)
                            }
                        }
                    }

                    val cardShape = RoundedCornerShape(12.dp)
                    val focusBorder = Border(
                        border = BorderStroke(2.dp, Color.White),
                        shape = cardShape
                    )

                    CompositionLocalProvider(LocalBringIntoViewSpec provides verticalPivotSpec) {
                        LazyColumn(
                            state = columnListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            items(ROW_COUNT) { rowIndex ->
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Box(
                                        modifier = Modifier
                                            .height(28.dp)
                                            .fillMaxWidth()
                                            .testTag(rowTitleTag(rowIndex))
                                    )
                                    // Inner LazyRows keep the default horizontal BringIntoViewSpec
                                    // instead of inheriting the outer vertical pivot spec.
                                    CompositionLocalProvider(
                                        LocalBringIntoViewSpec provides defaultBringIntoViewSpec
                                    ) {
                                        LazyRow(
                                            contentPadding = PaddingValues(horizontal = 32.dp),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                                        ) {
                                            items(CARDS_PER_ROW) { colIndex ->
                                                val baseModifier = Modifier
                                                    .size(140.dp, 210.dp)
                                                    .testTag(cardTag(rowIndex, colIndex))
                                                val cardModifier = if (rowIndex == 0 && colIndex == 0) {
                                                    baseModifier.focusRequester(firstCardRequester)
                                                } else {
                                                    baseModifier
                                                }
                                                LightweightCard(
                                                    onClick = {},
                                                    shape = cardShape,
                                                    containerColor = Color.DarkGray,
                                                    focusedBorder = focusBorder,
                                                    focusedScale = 1.02f,
                                                    modifier = cardModifier
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .testTag(posterTag(rowIndex, colIndex))
                                                            .background(Color(0xFF224466))
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.runOnIdle { firstCardRequester.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(cardTag(0, 0)).assertIsFocused()

        // Move down to row 2 so the LazyColumn scrolls to the pivot inset and can scroll both ways.
        compose.onNodeWithTag(cardTag(0, 0)).performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        compose.onNodeWithTag(cardTag(1, 0)).assertIsFocused()

        compose.onNodeWithTag(cardTag(1, 0)).performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        compose.onNodeWithTag(cardTag(2, 0)).assertIsFocused()

        val (canScrollBack, canScrollFwd, baselineIndex, baselineOffset) = compose.runOnIdle {
            Quad(
                columnListState.canScrollBackward,
                columnListState.canScrollForward,
                columnListState.firstVisibleItemIndex,
                columnListState.firstVisibleItemScrollOffset
            )
        }
        assertTrue("Expected LazyColumn to be able to scroll backward from row 2", canScrollBack)
        assertTrue("Expected LazyColumn to be able to scroll forward from row 2", canScrollFwd)

        val row2Card0TopDp = compose.onNodeWithTag(cardTag(2, 0)).getBoundsInRoot().top.value
        assertTrue(
            "Expected row 2 card 0 to reach pivot inset ~$PIVOT_TOP_INSET_DP dp before horizontal moves, was $row2Card0TopDp dp",
            abs(row2Card0TopDp - PIVOT_TOP_INSET_DP) < 5f
        )

        val focusedPosterWidth = compose
            .onNodeWithTag(posterTag(2, 0), useUnmergedTree = true)
            .getBoundsInRoot()
            .width
        val unfocusedPosterWidth = compose
            .onNodeWithTag(posterTag(2, 1), useUnmergedTree = true)
            .getBoundsInRoot()
            .width
        assertTrue(
            "Expected focused card poster to scale at 1.02x (focused=$focusedPosterWidth, unfocused=$unfocusedPosterWidth)",
            focusedPosterWidth > unfocusedPosterWidth + 1.5.dp
        )

        val baselineTitleTop = compose
            .onNodeWithTag(rowTitleTag(2), useUnmergedTree = true)
            .getBoundsInRoot()
            .top
            .value

        compose.runOnIdle {
            observedPositions.clear()
            trackingHorizontalMoves = true
        }

        for (col in 1..5) {
            compose.onNodeWithTag(cardTag(2, col - 1)).performKeyInput { pressKey(Key.DirectionRight) }
            compose.waitForIdle()
            compose.onNodeWithTag(cardTag(2, col)).assertIsFocused()

            val (curIndex, curOffset, curObserved) = compose.runOnIdle {
                Triple(
                    columnListState.firstVisibleItemIndex,
                    columnListState.firstVisibleItemScrollOffset,
                    observedPositions.toList()
                )
            }
            assertEquals(
                "firstVisibleItemIndex changed after Right press to col=$col",
                baselineIndex,
                curIndex
            )
            assertEquals(
                "firstVisibleItemScrollOffset changed after Right press to col=$col (observed=$curObserved)",
                baselineOffset,
                curOffset
            )
            val currentTitleTop = compose
                .onNodeWithTag(rowTitleTag(2), useUnmergedTree = true)
                .getBoundsInRoot()
                .top
                .value
            assertTrue(
                "Row title Y nudged after Right press to col=$col (baseline=$baselineTitleTop, current=$currentTitleTop)",
                abs(currentTitleTop - baselineTitleTop) < 0.5f
            )
        }

        val finalObserved = compose.runOnIdle {
            trackingHorizontalMoves = false
            observedPositions.toList()
        }
        val driftedPositions = finalObserved.filter { it != (baselineIndex to baselineOffset) }
        assertTrue(
            "Expected zero intermediate LazyColumn vertical nudges during horizontal navigation, but observed=$finalObserved",
            driftedPositions.isEmpty()
        )
    }

    @Test
    fun scaledCard_onFocusedBoundsChanged_reportsUnscaledRect_whilePosterScales() {
        val requester = FocusRequester()
        var focusedCoords: LayoutCoordinates? = null
        var expectedUnscaledWidthPx = 0f
        var expectedUnscaledHeightPx = 0f

        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                NuvioTheme {
                    val density = LocalDensity.current
                    expectedUnscaledWidthPx = with(density) { 170.dp.toPx() }
                    expectedUnscaledHeightPx = with(density) { 255.dp.toPx() }
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .padding(32.dp)
                            .onFocusedBoundsChanged { coords -> focusedCoords = coords }
                    ) {
                        LightweightCard(
                            onClick = {},
                            shape = shape,
                            containerColor = Color.DarkGray,
                            focusedBorder = Border(
                                border = BorderStroke(2.dp, RING_COLOR),
                                shape = shape
                            ),
                            focusedScale = 1.02f,
                            modifier = Modifier
                                .size(170.dp, 255.dp)
                                .focusRequester(requester)
                                .testTag(BOUNDS_CARD_TAG)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(BOUNDS_POSTER_TAG)
                                    .background(POSTER_COLOR)
                            )
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        val unfocusedPosterBounds = compose
            .onNodeWithTag(BOUNDS_POSTER_TAG, useUnmergedTree = true)
            .getBoundsInRoot()

        compose.runOnIdle { requester.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(BOUNDS_CARD_TAG).assertIsFocused()

        val focusRect = compose.runOnIdle { focusedCoords?.boundsInRoot() }
        assertNotNull("Expected onFocusedBoundsChanged to report LayoutCoordinates", focusRect)
        assertTrue(
            "Expected FocusableNode rect width to remain unscaled (expected=$expectedUnscaledWidthPx px, actual=${focusRect!!.width} px)",
            abs(focusRect.width - expectedUnscaledWidthPx) < 1f
        )
        assertTrue(
            "Expected FocusableNode rect height to remain unscaled (expected=$expectedUnscaledHeightPx px, actual=${focusRect.height} px)",
            abs(focusRect.height - expectedUnscaledHeightPx) < 1f
        )

        val focusedPosterBounds = compose
            .onNodeWithTag(BOUNDS_POSTER_TAG, useUnmergedTree = true)
            .getBoundsInRoot()
        assertTrue(
            "Expected inner poster width to scale at 1.02x (unfocused=${unfocusedPosterBounds.width}, focused=${focusedPosterBounds.width})",
            focusedPosterBounds.width > unfocusedPosterBounds.width + 2.dp
        )
        assertTrue(
            "Expected inner poster height to scale at 1.02x (unfocused=${unfocusedPosterBounds.height}, focused=${focusedPosterBounds.height})",
            focusedPosterBounds.height > unfocusedPosterBounds.height + 3.dp
        )
    }

    @Test
    fun scaledCard_lazyRowReuse_drawsFocusRingOnReusedSlot() {
        lateinit var rowListState: LazyListState
        lateinit var scope: CoroutineScope
        val outsideRequester = FocusRequester()
        val requesters = List(REUSE_ITEM_COUNT) { FocusRequester() }
        val probeTracker = ReuseProbeTracker()

        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                NuvioTheme {
                    rowListState = rememberLazyListState()
                    scope = rememberCoroutineScope()
                    val noScrollBringIntoViewSpec = remember {
                        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                        object : BringIntoViewSpec {
                            override fun calculateScrollDistance(
                                offset: Float,
                                size: Float,
                                containerSize: Float
                            ): Float = 0f
                        }
                    }
                    val cardShape = RoundedCornerShape(12.dp)
                    val focusBorder = Border(
                        border = BorderStroke(2.dp, RING_COLOR),
                        shape = cardShape
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .focusRequester(outsideRequester)
                                .focusable()
                                .testTag(REUSE_OUTSIDE_TAG)
                        )
                        Box(
                            modifier = Modifier
                                .testTag(REUSE_STAGE_TAG)
                                .background(Color.Black)
                                .padding(16.dp)
                        ) {
                            // Exact width for two 220dp cards + 16dp spacing, with a non-scrolling
                            // BringIntoViewSpec so focusing items 0..1 does not shift the row.
                            CompositionLocalProvider(LocalBringIntoViewSpec provides noScrollBringIntoViewSpec) {
                                LazyRow(
                                    state = rowListState,
                                    modifier = Modifier.width(REUSE_ROW_WIDTH_DP.dp),
                                    horizontalArrangement = Arrangement.spacedBy(REUSE_CARD_SPACING_DP.dp)
                                ) {
                                    items(
                                        count = REUSE_ITEM_COUNT,
                                        key = { "reuse_item_$it" },
                                        contentType = { "scaled_card" }
                                    ) { index ->
                                        LightweightCard(
                                            onClick = {},
                                            shape = cardShape,
                                            containerColor = Color.Transparent,
                                            focusedBorder = focusBorder,
                                            focusedScale = 1.02f,
                                            modifier = Modifier
                                                .size(REUSE_CARD_WIDTH_DP.dp, 255.dp)
                                                .then(ReuseProbeElement(index, probeTracker))
                                                .focusRequester(requesters[index])
                                                .testTag(reuseCardTag(index))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .testTag(reusePosterTag(index))
                                                    .background(POSTER_COLOR)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        // Focus both initially visible cards so every slot deactivated into the reuse pool
        // was focused and created a 1.02x scale layer.
        val initialVisibleIndices = compose.runOnIdle {
            rowListState.layoutInfo.visibleItemsInfo.map { it.index }
        }
        assertEquals("Expected exact 2-card viewport initially", listOf(0, 1), initialVisibleIndices)
        for (idx in initialVisibleIndices) {
            compose.runOnIdle { requesters[idx].requestFocus() }
            compose.waitForIdle()
            compose.onNodeWithTag(reuseCardTag(idx)).assertIsFocused()
            assertTrue(
                "Initial card $idx should draw focus ring pixels",
                countSolidRingPixels(REUSE_STAGE_TAG) > MIN_RING_PIXELS
            )
        }

        // Unfocus the row and verify ring clears.
        compose.runOnIdle { outsideRequester.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(REUSE_OUTSIDE_TAG).assertIsFocused()
        assertEquals(
            "Expected no ring pixels while row is unfocused",
            0,
            countSolidRingPixels(REUSE_STAGE_TAG)
        )

        // Two-step scroll: scrollToItem(10) deactivates items 0..1 into the reuse pool after
        // composing 10..11; scrollToItem(20) then pops those deactivated slots for items 20..21.
        compose.runOnIdle { scope.launch { rowListState.scrollToItem(10) } }
        compose.waitForIdle()

        compose.runOnIdle { scope.launch { rowListState.scrollToItem(20) } }
        compose.waitForIdle()

        val reusedIndex = 20
        val reusedProbe = compose.runOnIdle { probeTracker.recordByIndex[reusedIndex] }
        assertNotNull("Expected reuse probe record for item $reusedIndex", reusedProbe)
        assertTrue(
            "Expected item $reusedIndex to reuse a deactivated node (resetCount=${reusedProbe!!.resetCount})",
            reusedProbe.resetCount > 0
        )
        assertTrue(
            "Expected item $reusedIndex's reused node to have been previously focused before reset",
            reusedProbe.hadPriorFocusBeforeReset
        )

        val unfocusedReusedWidth = compose
            .onNodeWithTag(reusePosterTag(reusedIndex), useUnmergedTree = true)
            .getBoundsInRoot()
            .width

        compose.runOnIdle { requesters[reusedIndex].requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(reuseCardTag(reusedIndex)).assertIsFocused()

        val focusedReusedWidth = compose
            .onNodeWithTag(reusePosterTag(reusedIndex), useUnmergedTree = true)
            .getBoundsInRoot()
            .width
        assertTrue(
            "Reused card poster should scale at 1.02x (unfocused=$unfocusedReusedWidth, focused=$focusedReusedWidth)",
            focusedReusedWidth > unfocusedReusedWidth + 2.dp
        )

        val reusedRingPixels = countSolidRingPixels(REUSE_STAGE_TAG)
        assertTrue(
            "Expected > $MIN_RING_PIXELS solid ring pixels on reused scaled card, found $reusedRingPixels",
            reusedRingPixels > MIN_RING_PIXELS
        )

        compose.runOnIdle { outsideRequester.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(reuseCardTag(reusedIndex)).assertIsNotFocused()
        assertEquals(
            "Expected ring pixels to clear after unfocusing reused card",
            0,
            countSolidRingPixels(REUSE_STAGE_TAG)
        )
    }

    @Test
    fun scaledFocusedCard_drawsAboveFollowingSibling_viaZIndex() {
        val requesterA = FocusRequester()
        val requesterC = FocusRequester()
        var overlapSampleOffsetPx = 0

        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                NuvioTheme {
                    overlapSampleOffsetPx = with(LocalDensity.current) { 3.dp.toPx().roundToInt() }.coerceAtLeast(2)
                    val shape = RoundedCornerShape(0.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(
                            modifier = Modifier
                                .testTag(Z_STAGE_TAG)
                                .background(Color.Black)
                                .padding(24.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                                LightweightCard(
                                    onClick = {},
                                    shape = shape,
                                    containerColor = Color.Red,
                                    focusedScale = 1.2f,
                                    modifier = Modifier
                                        .size(100.dp, 100.dp)
                                        .focusRequester(requesterA)
                                        .testTag(Z_CARD_A_TAG)
                                ) {
                                    Box(Modifier.fillMaxSize().background(Color.Red))
                                }
                                LightweightCard(
                                    onClick = {},
                                    shape = shape,
                                    containerColor = Color.Blue,
                                    focusedScale = 1f,
                                    modifier = Modifier
                                        .size(100.dp, 100.dp)
                                        .testTag(Z_CARD_B_TAG)
                                ) {
                                    Box(Modifier.fillMaxSize().background(Color.Blue))
                                }
                            }
                        }
                        LightweightCard(
                            onClick = {},
                            shape = shape,
                            containerColor = Color.DarkGray,
                            modifier = Modifier
                                .size(60.dp, 40.dp)
                                .focusRequester(requesterC)
                                .testTag(Z_CARD_C_TAG)
                        ) {
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.runOnIdle { requesterA.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(Z_CARD_A_TAG).assertIsFocused()

        val focusedStage = compose.onNodeWithTag(Z_STAGE_TAG).captureToImage().toPixelMap()
        val sampleX = focusedStage.width / 2 + overlapSampleOffsetPx
        val sampleY = focusedStage.height / 2
        val focusedPixel = focusedStage[sampleX, sampleY]
        assertTrue(
            "Expected focused Card A's scaled overhang to draw above sibling Card B at ($sampleX,$sampleY), got r=${focusedPixel.red}, g=${focusedPixel.green}, b=${focusedPixel.blue}",
            focusedPixel.red > 0.85f && focusedPixel.blue < 0.15f
        )

        compose.runOnIdle { requesterC.requestFocus() }
        compose.waitForIdle()
        compose.onNodeWithTag(Z_CARD_C_TAG).assertIsFocused()

        val unfocusedStage = compose.onNodeWithTag(Z_STAGE_TAG).captureToImage().toPixelMap()
        val unfocusedPixel = unfocusedStage[sampleX, sampleY]
        assertTrue(
            "Expected sibling Card B to be visible again after Card A unfocuses at ($sampleX,$sampleY), got r=${unfocusedPixel.red}, g=${unfocusedPixel.green}, b=${unfocusedPixel.blue}",
            unfocusedPixel.blue > 0.85f && unfocusedPixel.red < 0.15f
        )
    }

    private fun countSolidRingPixels(stageTag: String): Int {
        val pixels = compose.onNodeWithTag(stageTag).captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                val c = pixels[x, y]
                if (c.green > 0.6f && c.red < 0.15f && c.blue < 0.4f) {
                    count++
                }
            }
        }
        return count
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private class ReuseProbeRecord(
        var currentIndex: Int,
        var hadPriorFocusBeforeReset: Boolean = false,
        var resetCount: Int = 0
    )

    private class ReuseProbeTracker {
        val recordByIndex = mutableMapOf<Int, ReuseProbeRecord>()
    }

    private data class ReuseProbeElement(
        val index: Int,
        val tracker: ReuseProbeTracker
    ) : ModifierNodeElement<ReuseProbeNode>() {
        override fun create() = ReuseProbeNode(index, tracker)

        override fun update(node: ReuseProbeNode) {
            node.update(index, tracker)
        }

        override fun InspectorInfo.inspectableProperties() {
            name = "reuseProbe"
        }
    }

    private class ReuseProbeNode(
        private var index: Int,
        private var tracker: ReuseProbeTracker
    ) : FocusEventModifierNode, Modifier.Node() {
        private var everFocused: Boolean = false
        private val record = ReuseProbeRecord(currentIndex = index)

        init {
            tracker.recordByIndex[index] = record
        }

        fun update(index: Int, tracker: ReuseProbeTracker) {
            this.index = index
            this.tracker = tracker
            record.currentIndex = index
            tracker.recordByIndex[index] = record
        }

        override fun onFocusEvent(focusState: FocusState) {
            if (focusState.isFocused) {
                everFocused = true
            }
        }

        override fun onReset() {
            record.resetCount++
            if (everFocused) {
                record.hadPriorFocusBeforeReset = true
            }
        }
    }

    private companion object {
        const val PIVOT_TOP_INSET_DP = 85
        const val ROW_COUNT = 8
        const val CARDS_PER_ROW = 8
        const val REUSE_ITEM_COUNT = 30
        const val REUSE_CARD_WIDTH_DP = 220
        const val REUSE_CARD_SPACING_DP = 16
        const val REUSE_ROW_WIDTH_DP = REUSE_CARD_WIDTH_DP * 2 + REUSE_CARD_SPACING_DP
        const val MIN_RING_PIXELS = 1000

        const val BOUNDS_CARD_TAG = "bounds_card"
        const val BOUNDS_POSTER_TAG = "bounds_poster"
        const val REUSE_OUTSIDE_TAG = "reuse_outside"
        const val REUSE_STAGE_TAG = "reuse_stage"
        const val Z_STAGE_TAG = "z_stage"
        const val Z_CARD_A_TAG = "z_card_a"
        const val Z_CARD_B_TAG = "z_card_b"
        const val Z_CARD_C_TAG = "z_card_c"

        val POSTER_COLOR = Color(0xFF0000FF)
        val RING_COLOR = Color(0xFF00FF00)

        fun rowTitleTag(row: Int) = "row_title_$row"
        fun cardTag(row: Int, col: Int) = "card_${row}_$col"
        fun posterTag(row: Int, col: Int) = "poster_${row}_$col"
        fun reuseCardTag(index: Int) = "reuse_card_$index"
        fun reusePosterTag(index: Int) = "reuse_poster_$index"
    }
}
