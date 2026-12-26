package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.ui.components.NextUpBadgeKind
import com.nuvio.tv.ui.components.resolveNextUpBadgeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingSeasonFinaleTest {

    private fun nextUpInfo(
        season: Int = 1,
        episode: Int = 8,
        hasAired: Boolean = true,
        isReleaseAlert: Boolean = false,
        isNewSeasonRelease: Boolean = false,
        isPremiere: Boolean = false,
        isSeasonFinale: Boolean = false
    ) = NextUpInfo(
        contentId = "tt1234567",
        contentType = "series",
        name = "Test Show",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "tt1234567:$season:$episode",
        season = season,
        episode = episode,
        episodeTitle = "Episode $episode",
        thumbnail = null,
        hasAired = hasAired,
        lastWatched = 1_000L,
        sortTimestamp = 1_000L,
        isReleaseAlert = isReleaseAlert,
        isNewSeasonRelease = isNewSeasonRelease,
        isPremiere = isPremiere,
        isSeasonFinale = isSeasonFinale
    )

    @Test
    fun `newly aired season finale overrides new episode badge`() {
        val info = nextUpInfo(hasAired = true, isReleaseAlert = true, isSeasonFinale = true)
        assertEquals(NextUpBadgeKind.SEASON_FINALE, resolveNextUpBadgeKind(info))
    }

    @Test
    fun `aired season finale shows season finale badge when not a release alert`() {
        val info = nextUpInfo(hasAired = true, isReleaseAlert = false, isSeasonFinale = true)
        assertEquals(NextUpBadgeKind.SEASON_FINALE, resolveNextUpBadgeKind(info))
    }

    @Test
    fun `regular new episode stays new episode when not season finale`() {
        val info = nextUpInfo(hasAired = true, isReleaseAlert = true, isSeasonFinale = false)
        assertEquals(NextUpBadgeKind.NEW_EPISODE, resolveNextUpBadgeKind(info))
    }

    @Test
    fun `unaired season finale shows upcoming badge`() {
        val info = nextUpInfo(hasAired = false, isReleaseAlert = false, isSeasonFinale = true)
        assertEquals(NextUpBadgeKind.UPCOMING, resolveNextUpBadgeKind(info))
    }

    @Test
    fun `premiere and new season take precedence over season finale`() {
        val premiereFinale = nextUpInfo(hasAired = true, isPremiere = true, isSeasonFinale = true)
        val newSeasonFinale = nextUpInfo(
            hasAired = true,
            isReleaseAlert = true,
            isNewSeasonRelease = true,
            isSeasonFinale = true
        )
        assertEquals(NextUpBadgeKind.PREMIERE, resolveNextUpBadgeKind(premiereFinale))
        assertEquals(NextUpBadgeKind.NEW_SEASON, resolveNextUpBadgeKind(newSeasonFinale))
    }

    @Test
    fun `resolveIsSeasonFinale matches finale case-insensitively with trimming`() {
        assertTrue(resolveIsSeasonFinale("finale"))
        assertTrue(resolveIsSeasonFinale("FINALE"))
        assertTrue(resolveIsSeasonFinale(" finale "))
    }

    @Test
    fun `resolveIsSeasonFinale returns false for non-finale or blank types`() {
        assertFalse(resolveIsSeasonFinale("standard"))
        assertFalse(resolveIsSeasonFinale("mid_season"))
        assertFalse(resolveIsSeasonFinale(""))
        assertFalse(resolveIsSeasonFinale("   "))
        assertFalse(resolveIsSeasonFinale(null))
    }

    @Test
    fun `cached next up snapshot preserves isSeasonFinale`() {
        val items = listOf(
            ContinueWatchingItem.NextUp(nextUpInfo(isSeasonFinale = true))
        )
        val snapshot = items.toCachedNextUpSnapshot(emptySet())
        assertEquals(1, snapshot.size)
        assertTrue(snapshot.single().isSeasonFinale)
    }
}
