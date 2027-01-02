package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.ui.util.StableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModernHomePlaceholderShimmerTest {

    @Test
    fun `a loading row of placeholder cards draws the shimmer`() {
        assertTrue(showsPlaceholderShimmer(isLoading = true, firstItemImageUrl = PLACEHOLDER_IMAGE_URL))
    }

    @Test
    fun `a loaded row draws no shimmer even while its cards are still placeholders`() {
        assertFalse(showsPlaceholderShimmer(isLoading = false, firstItemImageUrl = PLACEHOLDER_IMAGE_URL))
    }

    @Test
    fun `a loading row with real posters draws no shimmer`() {
        assertFalse(showsPlaceholderShimmer(isLoading = true, firstItemImageUrl = "https://example.test/poster.jpg"))
    }

    @Test
    fun `an empty row draws no shimmer`() {
        assertFalse(showsPlaceholderShimmer(isLoading = true, firstItemImageUrl = null))
    }

    @Test
    fun `a row still loading placeholders drives the shared shimmer`() {
        assertTrue(row(key = "loading", isLoading = true, imageUrl = PLACEHOLDER_IMAGE_URL).showsPlaceholderShimmer())
    }

    @Test
    fun `a loaded row does not drive the shared shimmer`() {
        assertFalse(row(key = "movies", isLoading = false, imageUrl = "https://example.test/a.jpg").showsPlaceholderShimmer())
    }

    @Test
    fun `a row with no items does not drive the shared shimmer`() {
        assertFalse(emptyRow(key = "empty", isLoading = true).showsPlaceholderShimmer())
    }

    @Test
    fun `shimmer offset parks off-card when motion duration scale is zero or non-positive`() {
        assertEquals(
            2f,
            computePlaceholderShimmerOffset(
                elapsedNanos = 400_000_000L,
                durationScale = 0f
            ),
            0f
        )
        assertEquals(
            2f,
            computePlaceholderShimmerOffset(
                elapsedNanos = 400_000_000L,
                durationScale = -1f
            ),
            0f
        )
        assertEquals(
            2f,
            computePlaceholderShimmerOffset(
                elapsedNanos = 400_000_000L,
                durationScale = Float.NaN
            ),
            0f
        )
    }

    @Test
    fun `shimmer offset divides elapsed time by motion duration scale and wraps per cycle`() {
        // scale 1x: 0ms -> -1f, 800ms -> 0.5f, 1600ms -> wraps to -1f
        assertEquals(-1f, computePlaceholderShimmerOffset(0L, durationScale = 1f), 1e-6f)
        assertEquals(0.5f, computePlaceholderShimmerOffset(800_000_000L, durationScale = 1f), 1e-6f)
        assertEquals(-1f, computePlaceholderShimmerOffset(1_600_000_000L, durationScale = 1f), 1e-6f)

        // scale 2x (half speed): 800ms elapsed acts like 400ms (fraction 0.25 -> -0.25f)
        assertEquals(-0.25f, computePlaceholderShimmerOffset(800_000_000L, durationScale = 2f), 1e-6f)
        assertEquals(0.5f, computePlaceholderShimmerOffset(1_600_000_000L, durationScale = 2f), 1e-6f)

        // scale 0.5x (double speed): 400ms elapsed acts like 800ms (fraction 0.5 -> 0.5f)
        assertEquals(0.5f, computePlaceholderShimmerOffset(400_000_000L, durationScale = 0.5f), 1e-6f)

        // negative elapsed clamps to start
        assertEquals(-1f, computePlaceholderShimmerOffset(-100L, durationScale = 1f), 1e-6f)
    }

    @Test
    fun `shimmer clock resets phase to -1 on positive motion duration scale change`() {
        val clock = PlaceholderShimmerClock()
        val t0 = 1_000_000_000L

        assertEquals(-1f, clock.onFrame(t0, durationScale = 1f), 1e-6f)
        assertEquals(0.5f, clock.onFrame(t0 + 800_000_000L, durationScale = 1f), 1e-6f)

        // Switching 1x -> 2x resets startNanos on the first observed frame at 2x (restarts at -1f,
        // matching pre-stack InfiniteTransition rather than reinterpreting prior elapsed time).
        assertEquals(-1f, clock.onFrame(t0 + 1_000_000_000L, durationScale = 2f), 1e-6f)
        assertEquals(-0.25f, clock.onFrame(t0 + 1_800_000_000L, durationScale = 2f), 1e-6f)

        // Scale dropping to 0 parks at 2f and resets; resuming > 0 restarts at -1f.
        assertEquals(2f, clock.onFrame(t0 + 2_000_000_000L, durationScale = 0f), 1e-6f)
        assertEquals(-1f, clock.onFrame(t0 + 4_000_000_000L, durationScale = 1f), 1e-6f)
    }

    private fun emptyRow(key: String, isLoading: Boolean): HeroCarouselRow =
        HeroCarouselRow(
            key = key,
            title = key,
            globalRowIndex = 0,
            items = StableList(emptyList()),
            isLoading = isLoading
        )

    private fun row(key: String, isLoading: Boolean, imageUrl: String?): HeroCarouselRow =
        HeroCarouselRow(
            key = key,
            title = key,
            globalRowIndex = 0,
            items = StableList(listOf(item(key = key, imageUrl = imageUrl))),
            isLoading = isLoading
        )

    private fun item(key: String, imageUrl: String?): ModernCarouselItem =
        ModernCarouselItem(
            key = key,
            title = key,
            subtitle = null,
            imageUrl = imageUrl,
            heroPreview = HeroPreview(
                title = key,
                logo = null,
                description = null,
                contentTypeText = null,
                yearText = null,
                imdbText = null,
                genres = StableList(emptyList()),
                poster = imageUrl,
                backdrop = null,
                imageUrl = imageUrl
            ),
            payload = ModernPayload.Catalog(
                focusKey = key,
                itemId = key,
                itemType = "movie",
                addonBaseUrl = "https://example.test/manifest.json",
                trailerTitle = key,
                trailerReleaseInfo = null,
                trailerApiType = "movie"
            )
        )
}
