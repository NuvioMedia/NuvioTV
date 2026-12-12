package com.nuvio.tv.core.tracking

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AfterWatchRatingRuleTest {
    @Test
    fun `asks when the service takes ratings and holds none`() = runTest {
        assertTrue(shouldAskForRating(flowOf(unrated), SETTLE_MS))
    }

    @Test
    fun `does not ask when a rating is already there`() = runTest {
        assertFalse(shouldAskForRating(flowOf(rated), SETTLE_MS))
    }

    @Test
    fun `does not ask when a rating arrives while settling`() = runTest {
        val states = flow {
            emit(unrated)
            delay(SETTLE_MS / 2)
            emit(rated)
        }
        assertFalse(shouldAskForRating(states, SETTLE_MS))
    }

    @Test
    fun `does not ask when no service takes the rating`() = runTest {
        // Simkl as the source has no episode ratings, so an episode has no provider.
        assertFalse(shouldAskForRating(flowOf(TrackingRatingState()), SETTLE_MS))
    }

    private companion object {
        const val SETTLE_MS = 1_000L
        val unrated = TrackingRatingState(provider = TrackingProviderId.TRAKT, rating = null)
        val rated = TrackingRatingState(provider = TrackingProviderId.TRAKT, rating = 8.0)
    }
}
