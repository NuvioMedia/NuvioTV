package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.util.isEpisodeReleaseAired
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.MetaDto
import com.nuvio.tv.data.remote.dto.MetaResponseDto
import com.nuvio.tv.data.remote.dto.MetaScheduleDto
import com.nuvio.tv.data.remote.dto.MetaScheduleResponseDto
import com.nuvio.tv.data.remote.dto.ScheduleVideoDto
import com.nuvio.tv.data.remote.dto.VideoDto
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.EpisodeScheduleResult
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MetaRepositoryEpisodeScheduleTest {

    private val contentId = "tt11280740"

    @Test
    fun `tmdb season marker uses local midnight in schedules and full metadata`() = runTest {
        val api = mockk<AddonApi>()
        val url = "https://first.example/meta/series/$contentId.json"
        val markedDate = "2026-12-16T00:00:00.003Z"
        val season = 3
        val videoId = "$contentId:$season:1"
        coEvery { api.getMetaSchedule(url) } returns Response.success(
            MetaScheduleResponseDto(
                MetaScheduleDto(
                    name = "Show",
                    videos = listOf(ScheduleVideoDto(id = videoId, released = markedDate, season = season, episode = 1))
                )
            )
        )
        coEvery { api.getMeta(url) } returns Response.success(
            MetaResponseDto(
                MetaDto(
                    id = contentId,
                    type = "series",
                    name = "Show",
                    videos = listOf(VideoDto(id = videoId, released = markedDate, season = season, episode = 1))
                )
            )
        )
        val repository = newRepository(api, addon("first").copy(id = "tmdb-addon"))
        val schedule = repository.getEpisodeSchedule("series", contentId) as EpisodeScheduleResult.Found
        val fullMeta = repository.getMetaFromPrimaryAddon("series", contentId).last() as NetworkResult.Success<Meta>
        val released = schedule.schedule.episodes.single().released
        val saoPaulo = ZoneId.of("America/Sao_Paulo")

        assertEquals(released, fullMeta.data.videos.single().released)
        assertEquals(LocalDate.of(2026, 12, 16), parseEpisodeReleaseLocalDate(released, saoPaulo))
        assertFalse(isEpisodeReleaseAired(released, Clock.fixed(Instant.parse("2026-12-16T02:59:59Z"), saoPaulo))!!)
        assertTrue(isEpisodeReleaseAired(released, Clock.fixed(Instant.parse("2026-12-16T03:00:00Z"), saoPaulo))!!)
    }

    @Test
    fun `other addons and explicit tmdb timestamps retain their release values`() = runTest {
        val api = mockk<AddonApi>()
        val marked = "2026-12-16T00:00:00.003Z"
        val exactMidnight = "2026-12-16T00:00:00.000Z"
        val exactTime = "2026-12-16T02:00:00Z"
        coEvery { api.getMetaSchedule("https://first.example/meta/series/$contentId.json") } returns
            Response.success(
                MetaScheduleResponseDto(
                    MetaScheduleDto(
                        name = "Show",
                        videos = listOf(marked, exactMidnight, exactTime).mapIndexed { index, released ->
                            val episode = index + 1
                            ScheduleVideoDto(id = "$contentId:3:$episode", released = released, season = 3, episode = episode)
                        }
                    )
                )
            )
        val other = newRepository(api, addon("first"))
        val tmdb = newRepository(api, addon("first").copy(id = "tmdb-addon"))

        val otherSchedule = other.getEpisodeSchedule("series", contentId) as EpisodeScheduleResult.Found
        val tmdbSchedule = tmdb.getEpisodeSchedule("series", contentId) as EpisodeScheduleResult.Found

        assertEquals(listOf(marked, exactMidnight, exactTime), otherSchedule.schedule.episodes.map { it.released })
        assertEquals(listOf("2026-12-16T00:00", exactMidnight, exactTime), tmdbSchedule.schedule.episodes.map { it.released })
    }

    @Test
    fun `returns slim episodes from the first addon that has the meta`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule("https://first.example/meta/series/$contentId.json") } returns notFound()
        coEvery { api.getMetaSchedule("https://second.example/meta/series/$contentId.json") } returns Response.success(
            MetaScheduleResponseDto(
                MetaScheduleDto(
                    name = "Severance",
                    poster = " https://img.example/poster.jpg ",
                    videos = listOf(
                        ScheduleVideoDto(id = "$contentId:2:1", name = "Hello", released = "2026-12-01T02:00:00.000Z", season = 2, episode = 1),
                        ScheduleVideoDto(id = "$contentId:0:5", name = "Special", released = "2026-12-02T02:00:00.000Z", season = 0, episode = 5)
                    )
                )
            )
        )
        val repository = newRepository(api, addon("first"), addon("second"))

        val result = repository.getEpisodeSchedule("series", contentId)

        val schedule = (result as EpisodeScheduleResult.Found).schedule
        assertEquals("Severance", schedule.name)
        assertEquals("https://img.example/poster.jpg", schedule.poster)
        assertEquals(listOf("$contentId:2:1"), schedule.episodes.map { it.videoId })
    }

    @Test
    fun `an empty meta moves on to the next addon like the details page`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule("https://first.example/meta/series/$contentId.json") } returns
            Response.success(MetaScheduleResponseDto(MetaScheduleDto()))
        coEvery { api.getMetaSchedule("https://second.example/meta/series/$contentId.json") } returns Response.success(
            MetaScheduleResponseDto(
                MetaScheduleDto(
                    name = "Severance",
                    videos = listOf(
                        ScheduleVideoDto(id = "$contentId:2:1", released = "2026-12-01T02:00:00.000Z", season = 2, episode = 1)
                    )
                )
            )
        )
        val repository = newRepository(api, addon("first"), addon("second"))

        val result = repository.getEpisodeSchedule("series", contentId)

        assertEquals("Severance", (result as EpisodeScheduleResult.Found).schedule.name)
    }

    @Test
    fun `tv requests go out as series`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule(any()) } returns Response.success(MetaScheduleResponseDto(MetaScheduleDto(name = "Show")))
        val repository = newRepository(api, addon("first"))

        repository.getEpisodeSchedule("tv", contentId)

        coVerify(exactly = 1) { api.getMetaSchedule("https://first.example/meta/series/$contentId.json") }
    }

    @Test
    fun `every addon answering not found is missing`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule(any()) } returns notFound()
        val repository = newRepository(api, addon("first"), addon("second"))

        assertEquals(EpisodeScheduleResult.Missing, repository.getEpisodeSchedule("series", contentId))
        coVerify(exactly = 2) { api.getMetaSchedule(any()) }
    }

    @Test
    fun `a network error is a retryable failure`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule(any()) } throws IOException("timeout")
        val repository = newRepository(api, addon("first"))

        assertEquals(EpisodeScheduleResult.Failed, repository.getEpisodeSchedule("series", contentId))
    }

    @Test
    fun `a server error after a not found stays retryable`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule("https://first.example/meta/series/$contentId.json") } returns Response.error(503, "".toResponseBody())
        coEvery { api.getMetaSchedule("https://second.example/meta/series/$contentId.json") } returns notFound()
        val repository = newRepository(api, addon("first"), addon("second"))

        assertEquals(EpisodeScheduleResult.Failed, repository.getEpisodeSchedule("series", contentId))
    }

    @Test
    fun `addons that do not serve the id prefix are skipped`() = runTest {
        val api = mockk<AddonApi>()
        coEvery { api.getMetaSchedule(any()) } returns Response.success(MetaScheduleResponseDto(MetaScheduleDto(name = "Show")))
        val repository = newRepository(api, addon("kitsu", idPrefixes = listOf("kitsu:")), addon("imdb"))

        val result = repository.getEpisodeSchedule("series", contentId)

        assertTrue(result is EpisodeScheduleResult.Found)
        coVerify(exactly = 0) { api.getMetaSchedule(match { it.startsWith("https://kitsu.example") }) }
    }

    @Test
    fun `media server items never hit addons`() = runTest {
        val api = mockk<AddonApi>()
        val repository = newRepository(api, addon("first"))

        assertEquals(EpisodeScheduleResult.Missing, repository.getEpisodeSchedule("series", "srv1:connection:item"))
        coVerify(exactly = 0) { api.getMetaSchedule(any()) }
    }

    private fun notFound(): Response<MetaScheduleResponseDto> = Response.error(404, "".toResponseBody())

    private fun addon(name: String, idPrefixes: List<String> = listOf("tt")) = Addon(
        id = "$name.addon",
        name = name,
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://$name.example",
        catalogs = emptyList(),
        types = listOf(ContentType.SERIES),
        rawTypes = listOf("series"),
        resources = listOf(AddonResource(name = "meta", types = listOf("series"), idPrefixes = null)),
        idPrefixes = idPrefixes
    )

    private fun newRepository(api: AddonApi, vararg addons: Addon): MetaRepositoryImpl {
        val context = mockk<Context>(relaxed = true) {
            every { getString(any()) } returns "Episode"
        }
        val addonRepository = mockk<AddonRepository>(relaxed = true) {
            every { getInstalledAddons() } returns flowOf(addons.toList())
        }
        return MetaRepositoryImpl(context = context, api = api, addonRepository = addonRepository, serverCatalog = mockk(relaxed = true))
    }
}
