package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.MetaDto
import com.nuvio.tv.data.remote.dto.MetaResponseDto
import com.nuvio.tv.data.remote.dto.VideoDto
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class MetaRepositorySeriesEpisodeFallbackTest {

    private val contentId = "tt0944947"
    private val episode = VideoDto(id = "$contentId:1:1", name = "Pilot", season = 1, episode = 1)
    private val withoutEpisodes = MetaDto(
        id = contentId,
        type = "series",
        name = "Localized",
        poster = "poster",
        description = "Localized description"
    )
    private val withEpisodes = MetaDto(
        id = contentId,
        type = "series",
        name = "Original",
        poster = "other",
        background = "background",
        description = "Original description",
        videos = listOf(episode)
    )

    @Test
    fun `series without episodes takes episodes from the next addon and keeps its own metadata`() = runTest {
        val api = apiAnswering(mapOf("a" to withoutEpisodes, "b" to withEpisodes))

        val meta = success(newRepository(api, addon("a"), addon("b")).getMetaFromAllAddons("series", contentId).last())

        assertEquals("Localized", meta.name)
        assertEquals("poster", meta.poster)
        assertEquals("Localized description", meta.description)
        assertEquals("background", meta.background)
        assertEquals(listOf(1 to 1), meta.videos.map { it.season to it.episode })
    }

    @Test
    fun `series with episodes from the first addon does not ask the next one`() = runTest {
        val api = apiAnswering(mapOf("a" to withEpisodes, "b" to withEpisodes))

        val meta = success(newRepository(api, addon("a"), addon("b")).getMetaFromAllAddons("series", contentId).last())

        assertEquals("Original", meta.name)
        coVerify(exactly = 0) { api.getMeta(match { it.startsWith("https://b.") }) }
    }

    @Test
    fun `movie without episodes does not ask the next addon`() = runTest {
        val movie = withoutEpisodes.copy(type = "movie")
        val api = apiAnswering(mapOf("a" to movie, "b" to movie.copy(name = "Other")))

        val meta = success(newRepository(api, addon("a"), addon("b")).getMetaFromAllAddons("movie", contentId).last())

        assertEquals("Localized", meta.name)
        coVerify(exactly = 0) { api.getMeta(match { it.startsWith("https://b.") }) }
    }

    @Test
    fun `series without episodes anywhere keeps the first response`() = runTest {
        val api = apiAnswering(mapOf("a" to withoutEpisodes, "b" to withoutEpisodes.copy(name = "Other")))

        val meta = success(newRepository(api, addon("a"), addon("b")).getMetaFromAllAddons("series", contentId).last())

        assertEquals("Localized", meta.name)
        assertTrue(meta.videos.isEmpty())
    }

    private fun success(result: NetworkResult<Meta>): Meta = (result as NetworkResult.Success).data

    private fun apiAnswering(metaByAddon: Map<String, MetaDto?>): AddonApi = mockk<AddonApi>().also { api ->
        coEvery { api.getMeta(any()) } coAnswers {
            val key = firstArg<String>().removePrefix("https://").substringBefore('.')
            metaByAddon[key]?.let { Response.success(MetaResponseDto(meta = it)) }
                ?: Response.error(404, "".toResponseBody("application/json".toMediaType()))
        }
    }

    private fun addon(key: String) = Addon(
        id = "test.addon.$key",
        name = "Test Addon $key",
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://$key.addon.example",
        catalogs = emptyList(),
        types = listOf(ContentType.MOVIE, ContentType.SERIES),
        rawTypes = listOf("movie", "series"),
        resources = listOf(AddonResource(name = "meta", types = listOf("movie", "series"), idPrefixes = null)),
        idPrefixes = listOf("tt")
    )

    private fun newRepository(api: AddonApi, vararg addons: Addon): MetaRepositoryImpl {
        val context = mockk<Context>(relaxed = true) {
            every { getString(any()) } returns "Episode"
            every { getString(any(), *anyVararg()) } returns "No supported addon"
        }
        val addonRepository = mockk<AddonRepository>(relaxed = true) {
            every { getInstalledAddons() } returns flowOf(addons.toList())
        }
        return MetaRepositoryImpl(context = context, api = api, addonRepository = addonRepository, serverCatalog = mockk(relaxed = true))
    }
}
