package com.nuvio.tv.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.screens.home.GridHomeContent
import com.nuvio.tv.ui.screens.home.GridItem
import com.nuvio.tv.ui.screens.home.HomeScreenFocusState
import com.nuvio.tv.ui.screens.home.HomeUiState
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CatalogCardSizeTest {
    @get:Rule val compose = createComposeRule()

    private val item = MetaPreview(
        id = "live", type = ContentType.TV, name = "Live", poster = null,
        posterShape = PosterShape.LANDSCAPE, background = null, logo = null,
        description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
    )
    private val row = CatalogRow(
        addonId = "sports", addonName = "Sports", addonBaseUrl = "", catalogId = "live",
        catalogName = "Live Now", type = ContentType.TV, items = listOf(item)
    )

    private fun showRow(catalog: CatalogRow, globalLandscape: Boolean = false): LazyListState {
        val state = LazyListState()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalLandscapePosterMode provides globalLandscape) {
                    CatalogRowSection(
                        catalog,
                        onItemClick = { _, _, _ -> },
                        showPosterLabels = false,
                        listState = state
                    )
                }
            }
        }
        return state
    }

    @Test
    fun seeAllMatchesLastCardInMixedRow() {
        val poster = item.copy(id = "poster", posterShape = PosterShape.POSTER)
        showRow(row.copy(items = listOf(poster, item)))
        val (first, last, seeAll) = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue(first.size.height > first.size.width)
        assertTrue(last.size.width > last.size.height)
        assertEquals(last.size, seeAll.size)
    }

    @Test
    fun loadingTileMatchesSquareCard() {
        val square = item.copy(posterShape = PosterShape.SQUARE)
        val state = showRow(row.copy(items = listOf(square), hasMore = false, isLoading = true))
        compose.runOnIdle {
            val (content, loading) = state.layoutInfo.visibleItemsInfo
            assertEquals(content.size, loading.size)
            assertEquals(content.size, state.layoutInfo.viewportSize.height)
        }
    }

    @Test
    fun globalLandscapeOverridesSquareCardsAndSeeAll() {
        val square = item.copy(posterShape = PosterShape.SQUARE)
        showRow(row.copy(items = listOf(square)), globalLandscape = true)
        val (content, seeAll) = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue(content.size.width > content.size.height)
        assertEquals(content.size, seeAll.size)
    }

    @Test
    fun gridSeeAllMatchesLandscapeCard() {
        val items = listOf(
            GridItem.SectionDivider("Live Now", "live", "", "sports", "tv"),
            GridItem.Content(item, "", "live", "Live Now", "sports"),
            GridItem.SeeAll("live", "sports", "", "tv")
        )
        compose.setContent {
            NuvioTheme {
                GridHomeContent(
                    uiState = HomeUiState(gridItems = items),
                    gridFocusState = HomeScreenFocusState(),
                    onNavigateToDetail = { _, _, _ -> },
                    onContinueWatchingClick = {},
                    onContinueWatchingDetails = {},
                    onNavigateToCatalogSeeAll = { _, _, _ -> },
                    onRemoveContinueWatching = { _, _, _, _ -> },
                    onSaveGridFocusState = { _, _, _ -> }
                )
            }
        }
        val (content, seeAll) = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertEquals(content.size, seeAll.size)
    }
}
