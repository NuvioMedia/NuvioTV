package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalPlaybackCompletionRulesTest {

    @Test
    fun `real episode end is treated as natural completion`() {
        assertTrue(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 2_400_000L,
                durationMs = 2_400_000L // 40 min
            )
        )
    }

    @Test
    fun `short debrid placeholder is not natural completion`() {
        // Comet-style cache-sync / error clips are a few seconds long.
        assertFalse(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 5_000L,
                durationMs = 5_000L
            )
        )
        assertFalse(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 30_000L,
                durationMs = 30_000L
            )
        )
        assertFalse(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 120_999L,
                durationMs = 120_999L
            )
        )
    }

    @Test
    fun `just over placeholder threshold is natural completion`() {
        assertTrue(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 121_000L,
                durationMs = 121_000L
            )
        )
    }

    @Test
    fun `no first frame is not natural completion`() {
        assertFalse(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = false,
                hasFatalError = false,
                positionMs = 2_400_000L,
                durationMs = 2_400_000L
            )
        )
    }

    @Test
    fun `fatal error is not natural completion`() {
        assertFalse(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = true,
                positionMs = 2_400_000L,
                durationMs = 2_400_000L
            )
        )
    }

    @Test
    fun `zero or unknown duration is still allowed when first frame rendered`() {
        // Match external-player behavior: missing duration is left to the normal path.
        assertTrue(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 0L,
                durationMs = 0L
            )
        )
    }

    @Test
    fun `an end reported mid-way is not natural completion`() {
        assertFalse(
            shouldTreatAsNaturalPlaybackCompletion(
                hasRenderedFirstFrame = true,
                hasFatalError = false,
                positionMs = 840_000L, // 35 %
                durationMs = 2_400_000L
            )
        )
    }

    @Test
    fun `the playback end starts at the completion bar`() {
        assertFalse(hasReachedPlaybackEnd(positionMs = 1_919_999L, durationMs = 2_400_000L))
        assertTrue(hasReachedPlaybackEnd(positionMs = 1_920_000L, durationMs = 2_400_000L))
        assertTrue(hasReachedPlaybackEnd(positionMs = 2_401_000L, durationMs = 2_400_000L))
        assertTrue(hasReachedPlaybackEnd(positionMs = 840_000L, durationMs = 0L))
    }

    @Test
    fun `isShortPlaceholderDuration covers error and cache-sync clips`() {
        assertTrue(isShortPlaceholderDuration(1L))
        assertTrue(isShortPlaceholderDuration(5_000L))
        assertTrue(isShortPlaceholderDuration(120_999L))
        assertFalse(isShortPlaceholderDuration(0L))
        assertFalse(isShortPlaceholderDuration(121_000L))
        assertFalse(isShortPlaceholderDuration(2_400_000L))
    }
}
