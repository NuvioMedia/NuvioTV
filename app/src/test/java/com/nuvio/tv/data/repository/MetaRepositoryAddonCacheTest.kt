package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.MetaDto
import com.nuvio.tv.data.remote.dto.MetaResponseDto
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

class MetaRepositoryAddonCacheTest {

    private val contentId = "tt3711878"

    @Test
    fun `meta from one addon is not served for another addon with the same content id`() = runTest {
        val repository = newRepository(
            "https://cinemeta.example/meta/series/$contentId.json" to "Cinemeta Meta",
            "https://aiometadata.example/meta/series/$contentId.json" to "AioMetadata Meta"
        )

        val first = repository.getMeta("https://cinemeta.example", "series", contentId).last()
        val second = repository.getMeta("https://aiometadata.example", "series", contentId).last()

        assertEquals("Cinemeta Meta", (first as NetworkResult.Success).data.name)
        assertEquals("AioMetadata Meta", (second as NetworkResult.Success).data.name)
    }

    @Test
    fun `repeat request for the same addon is served from cache`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMeta(any()) } returns metaResponse("Cached Meta")
        val repository = newRepository(api)

        val first = repository.getMeta("https://cinemeta.example", "series", contentId).last()
        val second = repository.getMeta("https://cinemeta.example", "series", contentId).last()

        assertEquals("Cached Meta", (first as NetworkResult.Success).data.name)
        assertEquals("Cached Meta", (second as NetworkResult.Success).data.name)
        coVerify(exactly = 1) { api.getMeta(any()) }
    }

    @Test
    fun `trailing slash in addon base url maps to the same cache entry`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMeta(any()) } returns metaResponse("Slash Meta")
        val repository = newRepository(api)

        repository.getMeta("https://cinemeta.example/", "series", contentId).last()
        repository.getMeta("https://cinemeta.example", "series", contentId).last()

        coVerify(exactly = 1) { api.getMeta(any()) }
    }

    @Test
    fun `query-bearing base url maps to the same cache entry regardless of slash placement`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMeta(any()) } returns metaResponse("Query Meta")
        val repository = newRepository(api)

        repository.getMeta("https://addon.example/cfg/?token=abc", "series", contentId).last()
        repository.getMeta("https://addon.example/cfg?token=abc", "series", contentId).last()

        coVerify(exactly = 1) { api.getMeta(any()) }
    }

    @Test
    fun `a catalog addon's meta is not served as the meta addons' answer`() = runTest {
        // Opening a title from a catalog row asks that catalog's addon by name. A later open
        // from Continue Watching or search asks for the best meta addon's answer, which must
        // still be the first meta addon's (here AIOMetadata's), not the catalog addon's.
        val api = mockk<AddonApi>()
        coEvery { api.getMeta("https://catalog.example/meta/series/$contentId.json") } returns metaResponse("Catalog Meta")
        coEvery { api.getMeta("https://aiometadata.example/meta/series/$contentId.json") } returns metaResponse("AioMetadata Meta")
        val repository = newRepository(api, addon("https://aiometadata.example"), addon("https://catalog.example"))

        val fromCatalog = repository.getMeta("https://catalog.example", "series", contentId).last()
        val fromAllAddons = repository.getMetaFromAllAddons("series", contentId).last()

        assertEquals("Catalog Meta", (fromCatalog as NetworkResult.Success).data.name)
        assertEquals("AioMetadata Meta", (fromAllAddons as NetworkResult.Success).data.name)
    }

    private fun addon(baseUrl: String) = Addon(
        id = baseUrl,
        name = baseUrl,
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = baseUrl,
        catalogs = emptyList(),
        types = listOf(ContentType.MOVIE, ContentType.SERIES),
        rawTypes = listOf("movie", "series"),
        resources = listOf(AddonResource(name = "meta", types = listOf("movie", "series"), idPrefixes = null)),
        idPrefixes = listOf("tt")
    )

    private fun newRepository(vararg responsesByUrl: Pair<String, String>): MetaRepositoryImpl {
        val api = mockk<AddonApi>()
        responsesByUrl.forEach { (url, name) ->
            coEvery { api.getMeta(url) } returns metaResponse(name)
        }
        return newRepository(api)
    }

    private fun newRepository(api: AddonApi, vararg addons: Addon): MetaRepositoryImpl {
        val context = mockk<Context> {
            every { getString(any()) } returns "Episode"
        }
        val addonRepository = mockk<AddonRepository>(relaxed = true) {
            every { getInstalledAddons() } returns flowOf(addons.toList())
        }
        return MetaRepositoryImpl(
            context = context,
            api = api,
            addonRepository = addonRepository,
            serverCatalog = mockk(relaxed = true)
        )
    }

    private fun metaResponse(name: String): Response<MetaResponseDto> =
        Response.success(
            MetaResponseDto(
                meta = MetaDto(
                    id = contentId,
                    type = "series",
                    name = name
                )
            )
        )
}
