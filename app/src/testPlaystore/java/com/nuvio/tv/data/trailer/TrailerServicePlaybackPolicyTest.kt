package com.nuvio.tv.data.trailer

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TrailerApi
import com.nuvio.tv.domain.model.TmdbSettings
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Test

class TrailerServicePlaybackPolicyTest {
    @Test
    fun `YouTube playback skips lookups even when trailers are enabled`() = runTest {
        val trailerApi = mockk<TrailerApi>()
        val tmdbApi = mockk<TmdbApi>()
        val extractor = mockk<InAppYouTubeExtractor>()
        val tmdbService = mockk<TmdbService>()
        val settingsStore = mockk<TmdbSettingsDataStore> {
            every { settings } returns MutableStateFlow(TmdbSettings(enabled = true, useTrailers = true))
        }
        val service = TrailerService(trailerApi, tmdbApi, extractor, settingsStore, tmdbService)

        assertNull(service.getTrailerPlaybackSource("Some Movie", tmdbId = "123", type = "movie"))
        assertNull(service.getTrailerPlaybackSourceFromYouTubeUrl("https://youtu.be/abcdefghijk"))
        verify { listOf(trailerApi, tmdbApi, extractor, tmdbService) wasNot Called }
    }
}
