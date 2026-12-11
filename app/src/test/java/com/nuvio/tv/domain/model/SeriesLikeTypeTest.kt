package com.nuvio.tv.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesLikeTypeTest {

    @Test
    fun `every episodic type is series-like`() {
        listOf("series", "tv", "show", "tvshow", " TVShow ", "anime").forEach { type ->
            assertTrue("'$type' should be series-like", isSeriesLikeType(type))
        }
    }

    @Test
    fun `anime can be left out`() {
        assertFalse(isSeriesLikeType("anime", includeAnime = false))
        assertTrue(isSeriesLikeType("tvshow", includeAnime = false))
    }

    @Test
    fun `movies and unknown types are not series-like`() {
        listOf("movie", "youtube", "", null).forEach { type ->
            assertFalse("'$type' should not be series-like", isSeriesLikeType(type))
        }
    }
}
