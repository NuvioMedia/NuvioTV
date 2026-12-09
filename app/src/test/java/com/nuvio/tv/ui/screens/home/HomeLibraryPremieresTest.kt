package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.data.local.CachedPremiereEnrichment
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HomeLibraryPremieresTest {

    private val now = Instant.parse("2026-12-02T12:00:00Z").toEpochMilli()

    @Test
    fun `premieres show from a week before until the window ends`() {
        val cards = cards(
            series("tt-soon", "2026-12-06"),
            series("tt-far", "2026-12-20"),
            series("tt-aired", "2026-11-28"),
            series("tt-old", "2026-11-20"),
            series("tt-no-premiere", "2026-11-30", episode = 2)
        )

        assertEquals(listOf("tt-soon", "tt-aired"), cards.map { it.info.contentId })
        val soon = cards.first()
        assertTrue(soon.info.isPremiere)
        assertFalse(soon.info.hasAired)
        assertEquals("label", soon.info.airDateLabel)
        assertEquals(1, soon.info.seedSeason)
        assertEquals(0, soon.info.seedEpisode)
        val aired = cards.last()
        assertTrue(aired.info.hasAired)
        assertTrue(aired.info.isReleaseAlert)
    }

    @Test
    fun `unaired premieres follow the unaired setting and dismissed premieres stay hidden`() {
        val hidden = libraryPremiereCards(
            series = listOf(series("tt-soon", "2026-12-06"), series("tt-aired", "2026-11-28")),
            nowMs = now,
            dismissedNextUpKeys = setOf(nextUpDismissKey("tt-aired", 1, 0)),
            showUnairedNextUp = false,
            formatAirDate = { "label" }
        )

        assertTrue(hidden.isEmpty())
    }

    @Test
    fun `premieres join the row only for series it does not show`() {
        val premiere = cards(series("tt-premiere", "2026-11-28")).single()
        val duplicate = cards(series("tt-shown", "2026-11-29")).single()
        val shown = nextUpCard("tt-shown", sortTimestamp = now - 1_000L)
        val state = HomeUiState(continueWatchingItems = listOf(shown))

        val result = applyLibraryPremieres(state, listOf(premiere, duplicate), ContinueWatchingSortMode.DEFAULT)

        assertEquals(listOf(shown, premiere), result.continueWatchingItems)
    }

    @Test
    fun `premieres are matched by name to a row item under another namespace`() {
        val premiere = cards(series("mal:63292", "2026-11-28", name = "Sakamoto Days: Part 2")).single()
        val shown = nextUpCard("tt43650265", sortTimestamp = now - 1_000L, name = "Sakamoto Days - Part 2")
        val state = HomeUiState(continueWatchingItems = listOf(shown))

        val result = applyLibraryPremieres(state, listOf(premiere), ContinueWatchingSortMode.DEFAULT)

        assertEquals(listOf(shown), result.continueWatchingItems)
    }

    @Test
    fun `premieres are matched to a row item by its video series id`() {
        val premiere = cards(series("kitsu:51011", "2026-11-28", name = "Romaji title")).single()
        val shown = nextUpCard("tt43650265", sortTimestamp = now - 1_000L, videoId = "kitsu:51011:3")
        val state = HomeUiState(continueWatchingItems = listOf(shown))

        val result = applyLibraryPremieres(state, listOf(premiere), ContinueWatchingSortMode.DEFAULT)

        assertEquals(listOf(shown), result.continueWatchingItems)
    }

    @Test
    fun `a same name series under another id of the same namespace still gets its premiere`() {
        val premiere = cards(series("tt-remake", "2026-11-28", name = "The Show")).single()
        val shown = nextUpCard("tt-original", sortTimestamp = now - 1_000L, name = "The Show")
        val state = HomeUiState(continueWatchingItems = listOf(shown))

        val result = applyLibraryPremieres(state, listOf(premiere), ContinueWatchingSortMode.DEFAULT)

        assertEquals(listOf(shown, premiere), result.continueWatchingItems)
    }

    @Test
    fun `premiere names are compared without case and punctuation`() {
        assertEquals("sakamoto days part 2", normalizePremiereName("  Sakamoto DAYS: Part-2! "))
        assertEquals("pokémon", normalizePremiereName("Pokémon"))
        assertEquals("", normalizePremiereName(null))
    }

    @Test
    fun `premieres stay out when Continue Watching is off`() {
        val premiere = cards(series("tt-premiere", "2026-11-28")).single()
        val state = HomeUiState(continueWatchingEnabled = false)

        assertEquals(state, applyLibraryPremieres(state, listOf(premiere), ContinueWatchingSortMode.DEFAULT))
    }

    @Test
    fun `the next change is the nearest lead start, release or window end`() {
        val lead = 7 * 24 * 3_600_000L
        val window = 7 * 24 * 3_600_000L
        val soon = Instant.parse("2026-12-06T00:00:00Z").toEpochMilli()
        val far = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()

        assertEquals(soon, nextLibraryPremiereChangeMs(listOf(series("tt-soon", "2026-12-06")), now))
        assertEquals(far - lead, nextLibraryPremiereChangeMs(listOf(series("tt-far", "2026-12-20")), now))
        val aired = Instant.parse("2026-11-28T00:00:00Z").toEpochMilli()
        assertEquals(aired + window, nextLibraryPremiereChangeMs(listOf(series("tt-aired", "2026-11-28")), now))
        assertEquals(null, nextLibraryPremiereChangeMs(listOf(series("tt-old", "2026-11-20")), now))
    }

    @Test
    fun `the overlay merges again only when the row or the premieres change`() {
        val overlay = LibraryPremiereOverlay()
        val premieres = cards(series("tt-premiere", "2026-11-28"))
        val shown = listOf<ContinueWatchingItem>(nextUpCard("tt-shown", sortTimestamp = now - 1_000L))
        val state = HomeUiState(continueWatchingItems = shown)

        val first = overlay.apply(state, premieres, ContinueWatchingSortMode.DEFAULT)
        val catalogsChanged = overlay.apply(state.copy(isLoading = !state.isLoading), premieres, ContinueWatchingSortMode.DEFAULT)
        val rowChanged = overlay.apply(state.copy(continueWatchingItems = emptyList()), premieres, ContinueWatchingSortMode.DEFAULT)

        assertTrue(first.continueWatchingItems === catalogsChanged.continueWatchingItems)
        assertEquals(premieres, rowChanged.continueWatchingItems)
    }

    @Test
    fun `enrichment adds the description but keeps the card's own timing`() {
        val card = cards(series("tt-soon", "2026-12-06")).single()
        val enriched = CachedPremiereEnrichment(
            key = "tt-soon|tt-soon:1:1",
            episodeDescription = "Pilot overview",
            genres = listOf("Drama"),
            releaseInfo = "2026"
        )

        val result = card.withPremiereEnrichment(enriched).info

        assertEquals("Pilot overview", result.episodeDescription)
        assertEquals(listOf("Drama"), result.genres)
        assertEquals("2026", result.releaseInfo)
        assertFalse(result.hasAired)
        assertFalse(result.isReleaseAlert)
        assertEquals(card.info.sortTimestamp, result.sortTimestamp)
        assertTrue(result.isPremiere)
    }

    private fun cards(vararg series: CalendarSeries) = libraryPremiereCards(
        series = series.toList(),
        nowMs = now,
        dismissedNextUpKeys = emptySet(),
        showUnairedNextUp = true,
        formatAirDate = { "label" }
    )

    private fun series(id: String, released: String, episode: Int = 1, name: String = id) = CalendarSeries(
        contentId = id,
        contentType = "series",
        name = name,
        episodes = listOf(
            CalendarEpisode(videoId = "$id:1:$episode", season = 1, episode = episode, released = released)
        ),
        fetchedAt = now,
        nextRefreshAt = now
    )

    private fun nextUpCard(
        id: String,
        sortTimestamp: Long,
        name: String = id,
        videoId: String = "$id:1:3"
    ) = ContinueWatchingItem.NextUp(
        NextUpInfo(
            contentId = id,
            contentType = "series",
            name = name,
            poster = null,
            backdrop = null,
            logo = null,
            videoId = videoId,
            season = 1,
            episode = 3,
            episodeTitle = null,
            thumbnail = null,
            lastWatched = sortTimestamp,
            sortTimestamp = sortTimestamp
        )
    )
}
