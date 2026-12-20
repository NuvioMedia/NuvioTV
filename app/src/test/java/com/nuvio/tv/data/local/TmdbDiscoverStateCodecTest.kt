package com.nuvio.tv.data.local

import com.nuvio.tv.domain.model.TmdbDiscoverEntity
import com.nuvio.tv.domain.model.TmdbDiscoverFilters
import com.nuvio.tv.domain.model.TmdbDiscoverSort
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.domain.model.TmdbIncludeMode
import com.nuvio.tv.domain.model.TmdbReleaseType
import com.nuvio.tv.domain.model.TmdbShowStatus
import com.nuvio.tv.domain.model.TmdbShowType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TmdbDiscoverStateCodecTest {

    @Test
    fun `saved tab and filters come back unchanged`() {
        val movies = TmdbDiscoverFilters(
            sort = TmdbDiscoverSort.TOP_RATED,
            minRatingTenths = 75,
            minVotes = 250,
            includedGenres = setOf(28, 12),
            excludedGenres = setOf(27),
            matchAllGenres = false,
            runtimeMin = 90,
            runtimeMax = 120,
            yearFrom = 1995,
            yearTo = 2003,
            originalLanguage = "pt",
            originCountry = "PT",
            companies = listOf(TmdbDiscoverEntity(420, "Marvel Studios"), TmdbDiscoverEntity(2, "Disney", TmdbIncludeMode.EXCLUDE)),
            people = listOf(TmdbDiscoverEntity(525, "Christopher Nolan · Directing", imagePath = "/nolan.jpg")),
            keywords = listOf(TmdbDiscoverEntity(9715, "superhero", TmdbIncludeMode.EXCLUDE)),
            certifications = setOf("PG-13", "R"),
            releaseTypes = setOf(TmdbReleaseType.THEATRICAL)
        )
        val shows = TmdbDiscoverFilters(
            statuses = setOf(TmdbShowStatus.ENDED),
            showTypes = setOf(TmdbShowType.MINISERIES),
            airedWithinDays = 30,
            networks = listOf(TmdbDiscoverEntity(213, "Netflix"))
        )
        val anime = TmdbDiscoverFilters(animeMovies = true)
        val state = TmdbDiscoverSavedState(
            tab = TmdbDiscoverTab.SHOWS,
            filtersByTab = mapOf(TmdbDiscoverTab.MOVIES to movies, TmdbDiscoverTab.SHOWS to shows, TmdbDiscoverTab.ANIME to anime)
        )

        assertEquals(state, TmdbDiscoverStateCodec.decode(TmdbDiscoverStateCodec.encode(state)))
    }

    @Test
    fun `unknown or missing values fall back to defaults`() {
        val json = """{"tab":"ANIME","tabs":{"MOVIES":{"sort":"SOMETHING_NEW","statuses":["ENDED","GONE"],"companies":[{"id":1}]}}}"""
        val decoded = TmdbDiscoverStateCodec.decode(json)!!

        assertEquals(TmdbDiscoverTab.ANIME, decoded.tab)
        val movies = decoded.filtersByTab.getValue(TmdbDiscoverTab.MOVIES)
        assertEquals(TmdbDiscoverSort.POPULAR, movies.sort)
        assertEquals(setOf(TmdbShowStatus.ENDED), movies.statuses)
        assertEquals(emptyList<TmdbDiscoverEntity>(), movies.companies)
        assertEquals(TmdbDiscoverFilters(), decoded.filtersByTab.getValue(TmdbDiscoverTab.SHOWS))
    }

    @Test
    fun `broken or unknown saves are ignored`() {
        assertNull(TmdbDiscoverStateCodec.decode("not json"))
        assertNull(TmdbDiscoverStateCodec.decode("""{"tab":"MUSIC"}"""))
    }
}
