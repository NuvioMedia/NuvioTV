package com.nuvio.tv.core.tmdb

import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.mdblist.MdbListRatingsClient
import com.nuvio.tv.data.mdblist.MdbListRatingsLoader
import com.nuvio.tv.data.mdblist.MdbListTestHarness
import com.nuvio.tv.data.remote.api.MDBListApi
import com.nuvio.tv.data.remote.dto.mdblist.MDBListMediaRatingDto
import com.nuvio.tv.data.remote.dto.mdblist.MDBListMediaResponseDto
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

class MetaPreviewEnricherTest {
    private val api = mockk<MDBListApi>()
    private val tmdbService = mockk<TmdbService>()
    private val settings = MDBListSettings(
        enabled = true,
        apiKey = "test-key",
        showOnHero = true,
        showTrakt = false,
        showImdb = false,
        showTmdb = false,
        showLetterboxd = false,
        showTomatoes = false,
        showAudience = false,
        showMetacritic = false,
        showMal = true
    )

    @Test
    fun `hero ratings resolve a kitsu catalog item through its imdb_id`() = runTest {
        coEvery { tmdbService.ensureTmdbId(any(), any(), any()) } returns null
        coEvery { api.getMedia("imdb", "show", "tt2560140", "test-key", "keyword") } returns Response.success(
            MDBListMediaResponseDto(ratings = listOf(MDBListMediaRatingDto("myanimelist", 8.5)))
        )
        val store = mockk<MDBListSettingsDataStore>()
        every { store.settings } returns MutableStateFlow(settings)
        val client = MdbListRatingsClient(
            api,
            MdbListTestHarness().api,
            MdbListTestHarness().store,
            Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        )
        val repository = MDBListRepository(client, store, tmdbService, MdbListRatingsLoader(client, scope = backgroundScope))
        val enricher = MetaPreviewEnricher(tmdbService, mockk(), repository)

        val enriched = enricher.enrich(listOf(kitsuPreview()), TmdbSettings(), settings).single()

        assertEquals(8.5, enriched.mdbListRatings?.mal)
    }

    private fun kitsuPreview() = MetaPreview(
        id = "kitsu:7442",
        type = ContentType.SERIES,
        name = "Attack on Titan",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        imdbId = "tt2560140"
    )
}
