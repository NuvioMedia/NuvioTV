package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingNextUpReconciliationTest {
    @Test
    fun `transient resolution failure retains the existing next up`() {
        val existing = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(existing),
            resolvedItems = emptyList(),
            conclusivelyProcessedContentIds = emptySet(),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = emptyMap(),
            nextUpFromFurthestEpisode = true
        )

        assertEquals(listOf(existing), result)
    }

    @Test
    fun `conclusive completion removes stale next up and preserves unrelated items`() {
        val stale = nextUp("completed", season = 3, episode = 2, seedSeason = 3, seedEpisode = 1)
        val unrelated = nextUp("watching", season = 2, episode = 4, seedSeason = 2, seedEpisode = 3)
        val inProgress = inProgress("movie")

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(stale, unrelated, inProgress),
            resolvedItems = emptyList(),
            conclusivelyProcessedContentIds = setOf("completed"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = emptyMap(),
            nextUpFromFurthestEpisode = true
        )

        assertFalse(result.contains(stale))
        assertTrue(result.contains(unrelated))
        assertTrue(result.contains(inProgress))
    }

    @Test
    fun `conclusive resolution replaces stale episode for the same series`() {
        val stale = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)
        val resolved = nextUp("series", season = 5, episode = 17, seedSeason = 5, seedEpisode = 16)

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(stale),
            resolvedItems = listOf(resolved),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = completedSeedsByContent(resolved),
            nextUpFromFurthestEpisode = true
        )

        assertEquals(listOf(resolved), result)
    }

    @Test
    fun `in progress episode continues to suppress resolved next up`() {
        val inProgress = inProgress("series")
        val resolved = nextUp("series", season = 2, episode = 4, seedSeason = 2, seedEpisode = 3)

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(inProgress),
            resolvedItems = listOf(resolved),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = completedSeedsByContent(resolved),
            nextUpFromFurthestEpisode = true
        )

        assertEquals(listOf(inProgress), result)
    }

    @Test
    fun `older seed resolution replaces stale unfinished episode`() {
        val staleResume = inProgress("series", lastWatched = 100L)
        val resolved = nextUp(
            contentId = "series",
            season = 1,
            episode = 4,
            seedSeason = 1,
            seedEpisode = 3,
            lastWatched = 200L,
            sortTimestamp = 50L
        )

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(staleResume),
            resolvedItems = listOf(resolved),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = completedSeedsByContent(resolved),
            nextUpFromFurthestEpisode = true
        )

        assertEquals(listOf(resolved), result)
    }

    @Test
    fun `older seed resolution preserves a newer unfinished episode`() {
        val activeResume = inProgress("series", lastWatched = 300L)
        val resolved = nextUp(
            contentId = "series",
            season = 1,
            episode = 4,
            seedSeason = 1,
            seedEpisode = 3,
            lastWatched = 200L
        )

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(activeResume),
            resolvedItems = listOf(resolved),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = completedSeedsByContent(resolved),
            nextUpFromFurthestEpisode = true
        )

        assertEquals(listOf(activeResume), result)
    }

    @Test
    fun `older seed resolution preserves later episode resume`() {
        val laterResume = inProgress(
            contentId = "series",
            season = 1,
            episode = 5,
            lastWatched = 100L
        )
        val resolvedFromEarlierCompletion = nextUp(
            contentId = "series",
            season = 1,
            episode = 5,
            seedSeason = 1,
            seedEpisode = 4,
            lastWatched = 200L
        )

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(laterResume),
            resolvedItems = listOf(resolvedFromEarlierCompletion),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = completedSeedsByContent(resolvedFromEarlierCompletion),
            nextUpFromFurthestEpisode = true
        )

        assertEquals(listOf(laterResume), result)
    }

    @Test
    fun `dismissed older seed resolution still removes stale unfinished episode`() {
        val staleResume = inProgress("series", lastWatched = 100L)
        val resolved = nextUp(
            contentId = "series",
            season = 1,
            episode = 4,
            seedSeason = 1,
            seedEpisode = 3,
            lastWatched = 200L
        )

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(staleResume),
            resolvedItems = listOf(resolved),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = setOf(nextUpDismissKey("series", 1, 3)),
            completedSeedsByContent = completedSeedsByContent(resolved),
            nextUpFromFurthestEpisode = true
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `conclusive older seed without next up removes stale unfinished episode`() {
        val staleResume = inProgress("series", lastWatched = 100L)

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(staleResume),
            resolvedItems = emptyList(),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = mapOf(
                "series" to listOf(CompletedEpisodeSeed(season = 1, episode = 2, completedAt = 200L))
            ),
            nextUpFromFurthestEpisode = true
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `newer completed episode next up replaces older unfinished episode`() {
        val staleResume = inProgress("series", lastWatched = 100L)
        val next = nextUp(
            contentId = "series",
            season = 1,
            episode = 4,
            seedSeason = 1,
            seedEpisode = 3,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(staleResume),
            nextUpItems = listOf(next)
        )

        assertEquals(listOf(next), result)
    }

    @Test
    fun `newer unfinished episode continues to suppress older next up`() {
        val activeResume = inProgress("series", lastWatched = 300L)
        val next = nextUp(
            contentId = "series",
            season = 1,
            episode = 4,
            seedSeason = 1,
            seedEpisode = 3,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(activeResume),
            nextUpItems = listOf(next)
        )

        assertEquals(listOf(activeResume), result)
    }

    @Test
    fun `newer completion on an earlier episode preserves a later resume`() {
        val laterResume = inProgress(
            contentId = "series",
            season = 1,
            episode = 5,
            lastWatched = 100L
        )
        val nextFromEarlierCompletion = nextUp(
            contentId = "series",
            season = 1,
            episode = 5,
            seedSeason = 1,
            seedEpisode = 4,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(laterResume),
            nextUpItems = listOf(nextFromEarlierCompletion)
        )

        assertEquals(listOf(laterResume), result)
    }

    @Test
    fun `a newer completion of the same episode replaces its resume`() {
        val finishedElsewhere = inProgress(contentId = "series", season = 1, episode = 5, lastWatched = 100L)
        val next = nextUp(
            contentId = "series",
            season = 1,
            episode = 6,
            seedSeason = 1,
            seedEpisode = 5,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(finishedElsewhere),
            nextUpItems = listOf(next)
        )

        assertEquals(listOf(next), result)
    }

    @Test
    fun `without furthest episode a newer completion of any episode replaces the resume`() {
        val laterResume = inProgress(contentId = "series", season = 1, episode = 5, lastWatched = 100L)
        val nextFromRewatch = nextUp(
            contentId = "series",
            season = 1,
            episode = 2,
            seedSeason = 1,
            seedEpisode = 1,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(laterResume),
            nextUpItems = listOf(nextFromRewatch),
            nextUpFromFurthestEpisode = false
        )

        assertEquals(listOf(nextFromRewatch), result)
    }

    @Test
    fun `newer completion in a later season replaces an older resume`() {
        val staleResume = inProgress(
            contentId = "series",
            season = 1,
            episode = 10,
            lastWatched = 100L
        )
        val next = nextUp(
            contentId = "series",
            season = 2,
            episode = 2,
            seedSeason = 2,
            seedEpisode = 1,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(staleResume),
            nextUpItems = listOf(next)
        )

        assertEquals(listOf(next), result)
    }

    @Test
    fun `equal completion timestamp preserves the resume`() {
        val activeResume = inProgress(
            contentId = "series",
            season = 1,
            episode = 1,
            lastWatched = 200L
        )
        val next = nextUp(
            contentId = "series",
            season = 1,
            episode = 4,
            seedSeason = 1,
            seedEpisode = 3,
            lastWatched = 200L
        )

        val result = mergeContinueWatchingItems(
            inProgressItems = listOf(activeResume),
            nextUpItems = listOf(next)
        )

        assertEquals(listOf(activeResume), result)
    }

    @Test
    fun `dismissed resolved next up removes the existing card without adding another`() {
        val stale = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)
        val resolved = nextUp("series", season = 1, episode = 3, seedSeason = 1, seedEpisode = 2)

        val result = reconcileConclusiveNextUpItems(
            currentItems = listOf(stale),
            resolvedItems = listOf(resolved),
            conclusivelyProcessedContentIds = setOf("series"),
            dismissedNextUpKeys = setOf(nextUpDismissKey("series", 1, 2)),
            completedSeedsByContent = completedSeedsByContent(resolved),
            nextUpFromFurthestEpisode = true
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `late enrichment does not resurrect a removed stale card`() {
        val stale = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)
        val enrichedStale = stale.copy(info = stale.info.copy(name = "Enriched stale"))
        val unrelated = nextUp("other", season = 1, episode = 3, seedSeason = 1, seedEpisode = 2)

        val result = mergeConcurrentContinueWatchingEnrichment(
            currentItems = listOf(unrelated),
            originalItems = listOf(stale),
            enrichedItems = listOf(enrichedStale)
        )

        assertEquals(listOf(unrelated), result)
    }

    @Test
    fun `late enrichment preserves a newer replacement for the same series`() {
        val stale = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)
        val enrichedStale = stale.copy(info = stale.info.copy(name = "Enriched stale"))
        val replacement = nextUp("series", season = 8, episode = 7, seedSeason = 8, seedEpisode = 6)

        val result = mergeConcurrentContinueWatchingEnrichment(
            currentItems = listOf(replacement),
            originalItems = listOf(stale),
            enrichedItems = listOf(enrichedStale)
        )

        assertEquals(listOf(replacement), result)
    }

    @Test
    fun `persisted snapshot excludes rejected items and broken thumbnails`() {
        val stale = nextUp("completed", season = 3, episode = 2, seedSeason = 3, seedEpisode = 1)
        val retained = nextUp(
            contentId = "watching",
            season = 2,
            episode = 4,
            seedSeason = 2,
            seedEpisode = 3,
            thumbnail = "broken"
        )
        val reconciled = reconcileConclusiveNextUpItems(
            currentItems = listOf(stale, retained, inProgress("movie")),
            resolvedItems = emptyList(),
            conclusivelyProcessedContentIds = setOf("completed"),
            dismissedNextUpKeys = emptySet(),
            completedSeedsByContent = emptyMap(),
            nextUpFromFurthestEpisode = true
        )

        val snapshot = reconciled.toCachedNextUpSnapshot(setOf("broken"))

        assertEquals(listOf("watching"), snapshot.map { item -> item.contentId })
        assertEquals(null, snapshot.single().thumbnail)
    }

    @Test
    fun `finished episode keeps its card until the series is placed again`() {
        val finished = inProgress("series")
        val other = nextUp("other", season = 2, episode = 4, seedSeason = 2, seedEpisode = 3)

        val result = continueWatchingCardsAwaitingNextUp(
            shownItems = listOf(finished, other),
            placedContentIds = setOf("other"),
            seededContentIds = setOf("series", "other"),
            dismissedNextUpKeys = emptySet()
        )

        assertEquals(listOf(finished), result)
    }

    @Test
    fun `placed or unseeded cards are not kept`() {
        val result = continueWatchingCardsAwaitingNextUp(
            shownItems = listOf(inProgress("series"), inProgress("movie")),
            placedContentIds = setOf("series"),
            seededContentIds = setOf("series"),
            dismissedNextUpKeys = emptySet()
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `dismissed next up is not kept`() {
        val dismissed = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)

        val result = continueWatchingCardsAwaitingNextUp(
            shownItems = listOf(dismissed),
            placedContentIds = emptySet(),
            seededContentIds = setOf("series"),
            dismissedNextUpKeys = setOf(nextUpDismissKey("series", 1, 1))
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `card key stays with the series when its card moves to the next episode`() {
        val finished = inProgress("series")
        val next = nextUp("series", season = 1, episode = 2, seedSeason = 1, seedEpisode = 1)

        assertEquals(continueWatchingItemKey(finished), continueWatchingItemKey(next))
        assertNotEquals(continueWatchingItemKey(finished), continueWatchingItemKey(inProgress("other")))
    }

    private fun nextUp(
        contentId: String,
        season: Int,
        episode: Int,
        seedSeason: Int,
        seedEpisode: Int,
        thumbnail: String? = null,
        lastWatched: Long = 100L,
        sortTimestamp: Long = lastWatched
    ) = ContinueWatchingItem.NextUp(
        NextUpInfo(
            contentId = contentId,
            contentType = "series",
            name = contentId,
            poster = null,
            backdrop = null,
            logo = null,
            videoId = "$contentId:$season:$episode",
            season = season,
            episode = episode,
            episodeTitle = null,
            thumbnail = thumbnail,
            lastWatched = lastWatched,
            sortTimestamp = sortTimestamp,
            seedSeason = seedSeason,
            seedEpisode = seedEpisode
        )
    )

    private fun completedSeedsByContent(
        vararg items: ContinueWatchingItem.NextUp
    ): Map<String, List<CompletedEpisodeSeed>> = items
        .mapNotNull { item ->
            val season = item.info.seedSeason ?: return@mapNotNull null
            val episode = item.info.seedEpisode ?: return@mapNotNull null
            item.info.contentId to CompletedEpisodeSeed(
                season = season,
                episode = episode,
                completedAt = item.info.lastWatched
            )
        }
        .groupBy(keySelector = { it.first }, valueTransform = { it.second })

    private fun inProgress(
        contentId: String,
        season: Int = 1,
        episode: Int = 1,
        lastWatched: Long = 100L
    ) = ContinueWatchingItem.InProgress(
        WatchProgress(
            contentId = contentId,
            contentType = "series",
            name = contentId,
            poster = null,
            backdrop = null,
            logo = null,
            videoId = "$contentId:$season:$episode",
            season = season,
            episode = episode,
            episodeTitle = null,
            position = 40L,
            duration = 100L,
            lastWatched = lastWatched
        )
    )
}
