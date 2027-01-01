package com.nuvio.tv.core.usenet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsenetQueryTest {
    @Test fun `a free-text search's video id names only its query`() {
        val id = UsenetQuery.videoId("  UFC 310: Pantoja vs. Asakura ")
        assertEquals("UFC 310: Pantoja vs. Asakura", UsenetQuery.of(id))
        // A catalog's ids, and an empty query, are not free-text searches.
        assertNull(UsenetQuery.of("tt0816692"))
        assertNull(UsenetQuery.of("tmdb:1:2:3"))
        assertNull(UsenetQuery.of(UsenetQuery.videoId("   ")))
        assertNull(UsenetQuery.of(null))
    }
}
