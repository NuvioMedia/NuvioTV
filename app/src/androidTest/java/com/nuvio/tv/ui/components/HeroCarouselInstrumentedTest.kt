package com.nuvio.tv.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.asStable
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HeroCarouselInstrumentedTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shrinkingItemsWhileOnSecondSlide_doesNotCrashAndClampsToFirstSlide() {
        var heroItems by mutableStateOf(
            listOf(
                testMetaPreview(id = "tt1", name = "First Movie"),
                testMetaPreview(id = "tt2", name = "Second Movie"),
                testMetaPreview(id = "tt3", name = "Third Movie")
            )
        )
        val clickedIds = mutableListOf<String>()
        val focusRequester = FocusRequester()

        composeRule.setContent {
            NuvioTheme {
                HeroCarousel(
                    items = heroItems.asStable(),
                    onItemClick = { clickedIds += it.id },
                    focusRequester = focusRequester,
                    showBackdrop = false,
                    modifier = Modifier.testTag(HERO_TAG)
                )
            }
        }

        composeRule.runOnIdle { focusRequester.requestFocus() }
        composeRule.waitForIdle()

        // Move activeIndex to 1 ("Second Movie"), matching the crash precondition.
        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("First Movie")
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Second Movie")

        // Shrink items to length 1 while activeIndex == 1.
        // Before the fix, applySemantics threw: IndexOutOfBoundsException: Index 1 out of bounds for length 1.
        composeRule.runOnIdle {
            heroItems = listOf(testMetaPreview(id = "tt_only", name = "Only Movie"))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Only Movie")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .performKeyInput {
                pressKey(Key.DirectionRight)
                pressKey(Key.DirectionLeft)
                pressKey(Key.Enter)
            }
        composeRule.waitForIdle()

        assertEquals(listOf("tt_only", "tt_only"), clickedIds)
    }

    @Test
    fun dpadNavigation_movesWithinBoundsAndOpensActiveItem() {
        val heroItems = listOf(
            testMetaPreview(id = "tt1", name = "Movie 1"),
            testMetaPreview(id = "tt2", name = "Movie 2"),
            testMetaPreview(id = "tt3", name = "Movie 3")
        )
        val clickedIds = mutableListOf<String>()
        val focusRequester = FocusRequester()

        composeRule.setContent {
            NuvioTheme {
                HeroCarousel(
                    items = heroItems.asStable(),
                    onItemClick = { clickedIds += it.id },
                    focusRequester = focusRequester,
                    showBackdrop = false,
                    modifier = Modifier.testTag(HERO_TAG)
                )
            }
        }

        composeRule.runOnIdle { focusRequester.requestFocus() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 1")
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 2")
            .performKeyInput {
                pressKey(Key.DirectionRight)
                pressKey(Key.DirectionRight) // At last slide, stays clamped.
            }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 3")
            .performKeyInput {
                pressKey(Key.DirectionLeft)
                pressKey(Key.Enter)
            }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 2")
        assertEquals(listOf("tt2"), clickedIds)
    }

    @Test
    fun shrinkingThenGrowingItems_staysAtClampedIndex() {
        val threeItems = listOf(
            testMetaPreview(id = "tt1", name = "Movie 1"),
            testMetaPreview(id = "tt2", name = "Movie 2"),
            testMetaPreview(id = "tt3", name = "Movie 3")
        )
        var heroItems by mutableStateOf(threeItems)
        val focusRequester = FocusRequester()

        composeRule.setContent {
            NuvioTheme {
                HeroCarousel(
                    items = heroItems.asStable(),
                    onItemClick = {},
                    focusRequester = focusRequester,
                    showBackdrop = false,
                    initialActiveIndex = 2,
                    modifier = Modifier.testTag(HERO_TAG)
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 3")

        composeRule.runOnIdle {
            heroItems = listOf(threeItems.first())
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 1")

        // Growing back should keep index 0 instead of jumping back to stale index 2.
        composeRule.runOnIdle {
            heroItems = threeItems
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(HERO_TAG)
            .assertContentDescriptionEquals("Movie 1")
    }

    private fun testMetaPreview(id: String, name: String) = MetaPreview(
        id = id,
        type = ContentType.MOVIE,
        name = name,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = "2026",
        imdbRating = 8.0f,
        genres = listOf("Drama")
    )

    private companion object {
        const val HERO_TAG = "hero_carousel"
    }
}
