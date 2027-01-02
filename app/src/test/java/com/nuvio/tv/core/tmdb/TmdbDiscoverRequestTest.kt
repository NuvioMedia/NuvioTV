package com.nuvio.tv.core.tmdb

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
import java.time.LocalDate

class TmdbDiscoverRequestTest {

    private val today = LocalDate.of(2026, 12, 19)

    @Test
    fun `default movie request sorts by popularity and leaves anime out`() {
        val request = buildTmdbDiscoverRequest(TmdbDiscoverTab.MOVIES, TmdbDiscoverFilters(), today)
        assertEquals(TmdbDiscoverRequest(sortBy = "popularity.desc", withoutKeywords = "210024"), request)
    }

    @Test
    fun `anime keyword is excluded on movies and shows only`() {
        val shows = buildTmdbDiscoverRequest(TmdbDiscoverTab.SHOWS, TmdbDiscoverFilters(), today)
        assertEquals("210024", shows.withoutKeywords)

        val anime = buildTmdbDiscoverRequest(TmdbDiscoverTab.ANIME, TmdbDiscoverFilters(), today)
        assertNull(anime.withoutKeywords)

        // Picking the "anime" theme on purpose must not be cancelled out.
        val asked = TmdbDiscoverFilters(keywords = listOf(TmdbDiscoverEntity(210024, "anime")))
        val askedRequest = buildTmdbDiscoverRequest(TmdbDiscoverTab.SHOWS, asked, today)
        assertEquals("210024", askedRequest.withKeywords)
        assertNull(askedRequest.withoutKeywords)
    }

    @Test
    fun `show filters map to tv only params`() {
        val filters = TmdbDiscoverFilters(
            sort = TmdbDiscoverSort.TOP_RATED,
            minRatingTenths = 80,
            minVotes = 500,
            statuses = setOf(TmdbShowStatus.CANCELED, TmdbShowStatus.ENDED),
            showTypes = setOf(TmdbShowType.MINISERIES),
            runtimeMin = 15,
            runtimeMax = 30,
            yearFrom = 2015,
            airedWithinDays = 30,
            networks = listOf(TmdbDiscoverEntity(213, "Netflix"), TmdbDiscoverEntity(49, "HBO")),
            people = listOf(TmdbDiscoverEntity(1, "Ignored for TV")),
            certifications = setOf("R")
        )
        val request = buildTmdbDiscoverRequest(TmdbDiscoverTab.SHOWS, filters, today)

        assertEquals("vote_average.desc", request.sortBy)
        assertEquals(8.0, request.voteAverageGte!!, 0.0)
        assertEquals(500, request.voteCountGte)
        assertEquals("3|4", request.withStatus)
        assertEquals("2", request.withType)
        assertEquals(15, request.runtimeGte)
        assertEquals(30, request.runtimeLte)
        assertEquals("2015-01-01", request.dateGte)
        assertNull(request.dateLte)
        assertEquals("2026-11-19", request.airDateGte)
        assertEquals("2026-12-19", request.airDateLte)
        assertEquals("213|49", request.withNetworks)
        assertNull(request.withPeople)
        assertNull(request.certification)
    }

    @Test
    fun `genres support match all, match any and exclusion`() {
        val all = TmdbDiscoverFilters(includedGenres = linkedSetOf(10765, 9648), excludedGenres = setOf(10762))
        val allRequest = buildTmdbDiscoverRequest(TmdbDiscoverTab.SHOWS, all, today)
        assertEquals("10765,9648", allRequest.withGenres)
        assertEquals("10762", allRequest.withoutGenres)

        val anyRequest = buildTmdbDiscoverRequest(TmdbDiscoverTab.SHOWS, all.copy(matchAllGenres = false), today)
        assertEquals("10765|9648", anyRequest.withGenres)
    }

    @Test
    fun `anime forces animation and japanese and keeps match all`() {
        val filters = TmdbDiscoverFilters(
            includedGenres = setOf(10765),
            matchAllGenres = false,
            originalLanguage = "en"
        )
        val request = buildTmdbDiscoverRequest(TmdbDiscoverTab.ANIME, filters, today)
        assertEquals("16,10765", request.withGenres)
        assertEquals("ja", request.originalLanguage)
        assertEquals("popularity.desc", request.sortBy)

        val movies = buildTmdbDiscoverRequest(TmdbDiscoverTab.ANIME, filters.copy(animeMovies = true), today)
        assertNull(movies.withStatus)
        assertEquals("16,10765", movies.withGenres)
    }

    @Test
    fun `movie filters map people, certification, release type and exclusions`() {
        val filters = TmdbDiscoverFilters(
            sort = TmdbDiscoverSort.NEWEST,
            people = listOf(TmdbDiscoverEntity(31, "Tom Hanks"), TmdbDiscoverEntity(488, "Steven Spielberg")),
            companies = listOf(
                TmdbDiscoverEntity(3, "Pixar"),
                TmdbDiscoverEntity(2, "Disney", TmdbIncludeMode.EXCLUDE)
            ),
            keywords = listOf(
                TmdbDiscoverEntity(4379, "time travel"),
                TmdbDiscoverEntity(9715, "superhero", TmdbIncludeMode.EXCLUDE)
            ),
            certifications = setOf("R", "PG-13"),
            releaseTypes = setOf(TmdbReleaseType.THEATRICAL, TmdbReleaseType.DIGITAL),
            statuses = setOf(TmdbShowStatus.ENDED)
        )
        val request = buildTmdbDiscoverRequest(TmdbDiscoverTab.MOVIES, filters, today)

        assertEquals("primary_release_date.desc", request.sortBy)
        assertEquals("2026-12-19", request.dateLte)
        assertEquals("31,488", request.withPeople)
        assertEquals("3", request.withCompanies)
        assertEquals("2", request.withoutCompanies)
        assertEquals("4379", request.withKeywords)
        assertEquals("9715,210024", request.withoutKeywords)
        assertEquals("US", request.certificationCountry)
        assertEquals("PG-13|R", request.certification)
        assertEquals("3|4", request.withReleaseType)
        assertNull(request.withStatus)
        assertNull(request.airDateGte)
    }

    @Test
    fun `active count ignores sort`() {
        assertEquals(0, TmdbDiscoverFilters(sort = TmdbDiscoverSort.OLDEST).activeCount())
        assertEquals(
            2,
            TmdbDiscoverFilters(minRatingTenths = 70, includedGenres = setOf(1), excludedGenres = setOf(2)).activeCount()
        )
    }
}
