package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.LocalDebridAvailabilityService
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.streams.*
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.usenet.BuiltInUsenetService
import com.nuvio.tv.core.usenet.BuiltInUsenetResult
import com.nuvio.tv.core.usenet.UsenetProvider
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.UsenetSourceSettings
import com.nuvio.tv.core.usenet.NewznabProtocol
import com.nuvio.tv.core.usenet.UsenetRelease
import com.nuvio.tv.data.mediaserver.ServerStreamSource
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.StreamDto
import com.nuvio.tv.data.remote.dto.StreamResponseDto
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.LocalScraperResult
import com.nuvio.tv.domain.model.pluginBingeGroup
import com.nuvio.tv.domain.model.PluginRepository
import com.nuvio.tv.domain.model.RepositoryType
import com.nuvio.tv.domain.model.ScraperInfo
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class StreamRepositoryPluginIsolationTest {
    @Test
    fun `addon results arrive while plugin TMDB lookup is pending`() = runBlocking {
        val harness = newHarness(listOf(compatibleScraper()))
        val tmdbResult = CompletableDeferred<String?>()
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } coAnswers {
            tmdbResult.await()
        }

        val result = withTimeout(1_000) {
            harness.repository.getStreamsFromAllAddons(
                type = "movie",
                videoId = "tt1341338",
                season = null,
                episode = null
            ).first { it is NetworkResult.Success }
        }

        val groups = (result as NetworkResult.Success).data
        assertEquals(listOf("Fast Addon"), groups.map { it.addonName })
        assertEquals(1, groups.single().streams.size)
        assertTrue(tmdbResult.isActive)
        coVerify(exactly = 1) { harness.api.getStreams(any()) }
        tmdbResult.complete(null)
        Unit
    }

    @Test
    fun `TMDB lookup is skipped when no compatible plugin is enabled`() = runTest {
        val harness = newHarness(emptyList())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null
        ).toList()

        assertTrue(results.last() is NetworkResult.Success)
        coVerify(exactly = 0) { harness.tmdbService.ensureTmdbId(any(), any()) }
        coVerify(exactly = 1) { harness.api.getStreams(any()) }
    }

    /**
     * The stream path must read addon display info from the installed [Addon] it was given, not
     * refetch the manifest. fetchAddon is deliberately left stubbed on the harness so this asserts
     * the call is available and still not made, rather than merely un-stubbed.
     */
    @Test
    fun `stream lookup issues no manifest request`() = runTest {
        val harness = newHarness(emptyList())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null
        ).toList()

        val success = results.last() as NetworkResult.Success
        assertEquals(listOf("Fast Addon"), success.data.map { it.addonName })
        // Pins the URL too: the regression is not merely "one call happened", it is that the
        // stream request is the only request, built from the addon's own baseUrl.
        coVerify(exactly = 1) { harness.api.getStreams("https://addon.example/stream/movie/tt1341338.json") }
        coVerify(exactly = 0) { harness.addonRepository.fetchAddon(any()) }
    }

    @Test
    fun `streams carry the installed addon name and logo`() = runTest {
        val harness = newHarness(emptyList())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null
        ).toList()

        val success = results.last() as NetworkResult.Success
        val groups = success.data
        assertEquals(listOf("Fast Addon"), groups.map { it.addonName })
        assertEquals(listOf(ADDON_LOGO), groups.map { it.addonLogo })
        assertTrue(groups.single().streams.all { it.addonName == "Fast Addon" })
        assertTrue(groups.single().streams.all { it.addonLogo == ADDON_LOGO })
        coVerify(exactly = 0) { harness.addonRepository.fetchAddon(any()) }
    }

    @Test fun `built in and server sources complete without addons and replace sorted incremental results`() = runTest {
        val source = MutableStateFlow(UsenetSourceConfiguration(enabled = true,
            providers = listOf(UsenetProvider(name = "News", host = "news.test")),
            indexers = listOf(UsenetIndexer(name = "Indexer", apiUrl = "https://indexer.test/api"))))
        fun stream(title: String, addonName: String) = Stream(name = title, title = title, description = null,
            url = null, ytId = null, infoHash = null, fileIdx = null, externalUrl = null, behaviorHints = null,
            addonName = addonName, addonLogo = null, nzbUrl = "https://indexer.test/$title",
            servers = listOf("nntps://news.test:563/20"))
        val low = stream("720p", "Other Indexer")
        val high = stream("2160p", "Indexer")
        var searches = 0
        val results = flow {
            searches++
            emit(BuiltInUsenetResult(groups = listOf(AddonStreams(low.addonName, null, listOf(low)))))
            emit(BuiltInUsenetResult(groups = listOf(AddonStreams(high.addonName, null, listOf(high)))))
        }
        val serverStream = low.copy(addonName = "Server", url = "https://server.test/video", nzbUrl = null)
        val serverSource = ServerStreamSource("Server", preferred = false) {
            kotlinx.coroutines.yield()
            listOf(serverStream)
        }
        val harness = newHarness(emptyList(), source, results, emptyList(), listOf(serverSource))
        suspend fun load() = harness.repository.getStreamsFromAllAddons("movie", "tt123", null, null).toList()
        val last = (load().last() as NetworkResult.Success).data
        assertEquals(setOf(high.addonName, "Server"), last.map { it.addonName }.toSet())
        assertEquals(listOf(high), last.single { it.addonName == high.addonName }.streams)
        assertEquals(listOf(serverStream), last.single { it.addonName == "Server" }.streams)
        load()
        assertEquals(1, searches)
        source.value = source.value.copy(addonNameFormat = "nuvio usenet")
        load()
        assertEquals(2, searches)
        coVerify(exactly = 0) { harness.api.getStreams(any()) }
    }

    @Test fun `failing built in search does not cancel addon results`() = runTest {
        val source = MutableStateFlow(UsenetSourceConfiguration(enabled = true,
            providers = listOf(UsenetProvider(name = "News", host = "news.test")),
            indexers = listOf(UsenetIndexer(name = "Indexer", apiUrl = "https://indexer.test/api"))))
        val harness = newHarness(emptyList(), source, flow { throw IllegalStateException("secret-api-key") })
        val success = harness.repository.getStreamsFromAllAddons("movie", "tt123", null, null).toList()
            .last() as NetworkResult.Success
        assertEquals(listOf("Fast Addon"), success.data.map { it.addonName })
    }

    @Test fun `changing native ranking preserves addon NZB and media server stream order`() = runTest {
        val custom = StreamRankingProfile(preferredLanguages = listOf("nl"), topPerBucket = 0,
            sort = listOf(StreamRankingSort(StreamRankingKey.LANGUAGE)), rules = listOf(
                StreamRankingRule("Native results only", action = StreamRankingAction.REQUIRE,
                    conditions = listOf(StreamRankingCondition(StreamRankingField.TITLE, StreamRankingOperator.CONTAINS, "Native")))))
        val source = MutableStateFlow(UsenetSourceConfiguration(enabled = true,
            providers = listOf(UsenetProvider(name = "News", host = "news.test")),
            indexers = listOf(UsenetIndexer(name = "Indexer", apiUrl = "https://indexer.test/api")),
            ranking = StreamRankingSettings(StreamRankingPreset.CUSTOM, custom)))
        val high = UsenetRelease("Native.2160p.BluRay.REMUX.English-FraMeSToR", "https://indexer.test/high")
        val low = UsenetRelease("Native.1080p.WEB-DL.Dutch-Other", "https://indexer.test/low")
        fun serverStream(title: String) = Stream(name = title, title = title, description = null,
            url = "https://server.test/$title", ytId = null, infoHash = null, fileIdx = null, externalUrl = null,
            behaviorHints = null, addonName = "Server", addonLogo = null)
        val serverStreams = listOf(serverStream("720p"), serverStream("2160p"))
        val nativeResults = flow {
            val streams = NewznabProtocol.arrange(listOf(high, low), source.value).mapIndexed { rank, release ->
                serverStream(release.title).copy(addonName = BuiltInUsenetService.GROUP_NAME, url = null,
                    nzbUrl = release.nzbUrl, builtInUsenetRank = rank)
            }
            emit(BuiltInUsenetResult(groups = listOf(AddonStreams(BuiltInUsenetService.GROUP_NAME, null, streams))))
        }
        val harness = newHarness(emptyList(), source, nativeResults,
            serverSources = listOf(ServerStreamSource("Server", preferred = false) { serverStreams }))
        // Even addon-provided NZBs stay in the addon's order; only the native source is ranked.
        coEvery { harness.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = listOf(
            StreamDto(name = "Addon 720p", nzbUrl = "https://addon.test/low"),
            StreamDto(name = "Addon 2160p", nzbUrl = "https://addon.test/high"))))
        suspend fun load() = (harness.repository.getStreamsFromAllAddons("movie", "tt123", null, null)
            .toList().last() as NetworkResult.Success).data
        val before = load()
        assertEquals(listOf(low.title, high.title), before.single { it.addonName == BuiltInUsenetService.GROUP_NAME }.streams.map { it.title })
        source.value = source.value.copy(ranking = StreamRankingSettings(StreamRankingPreset.BEST_QUALITY))
        val after = load()
        assertEquals(listOf(high.title, low.title), after.single { it.addonName == BuiltInUsenetService.GROUP_NAME }.streams.map { it.title })
        for (groups in listOf(before, after)) {
            assertEquals(serverStreams, groups.single { it.addonName == "Server" }.streams)
            assertEquals(listOf("Addon 720p", "Addon 2160p"), groups.single { it.addonName == "Fast Addon" }.streams.map { it.name })
        }
        assertEquals(before.single { it.addonName == "Fast Addon" }, after.single { it.addonName == "Fast Addon" })
    }

    @Test
    fun `plugin continuation does not query addons`() = runTest {
        val scraper = compatibleScraper()
        val harness = newHarness(listOf(scraper))
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } returns "123"
        every {
            harness.pluginManager.executeScrapersStreaming(
                "123",
                "movie",
                null,
                null,
                "local-plugin-plugin",
                true
            )
        } returns flowOf(
            scraper to listOf(
                LocalScraperResult(
                    title = "Episode",
                    url = "https://stream.example/ep.m3u8"
                )
            )
        )

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null,
            priorityBingeGroup = "local-plugin-plugin",
            preferredPluginOnly = true,
            continuePluginOnly = true
        ).toList()

        val groups = (results.last() as NetworkResult.Success).data
        assertEquals(listOf("Plugin"), groups.map { it.addonName })
        coVerify(exactly = 0) { harness.api.getStreams(any()) }
    }

    @Test
    fun `a binge group priority alone reuses the finished search`() = runTest {
        val harness = newHarness(emptyList())

        harness.repository.getStreamsFromAllAddons(
            type = "movie", videoId = "tt1341338", season = null, episode = null
        ).toList()
        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null,
            priorityBingeGroup = "addon-release-group"
        ).toList()

        val groups = (results.last() as NetworkResult.Success).data
        assertEquals(listOf("Fast Addon"), groups.map { it.addonName })
        coVerify(exactly = 1) { harness.api.getStreams(any()) }
    }

    @Test
    fun `a full search does not reuse a plugin continuation`() = runTest {
        val scraper = compatibleScraper()
        val harness = newHarness(listOf(scraper))
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } returns "123"
        every {
            harness.pluginManager.executeScrapersStreaming("123", "movie", null, null, "local-plugin-plugin", any())
        } returns flowOf(
            scraper to listOf(
                LocalScraperResult(
                    title = "Episode",
                    url = "https://stream.example/ep.m3u8"
                )
            )
        )

        harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null,
            priorityBingeGroup = "local-plugin-plugin",
            preferredPluginOnly = true,
            continuePluginOnly = true
        ).toList()
        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null,
            priorityBingeGroup = "local-plugin-plugin"
        ).toList()

        val groups = (results.last() as NetworkResult.Success).data
        assertEquals(setOf("Fast Addon", "Plugin"), groups.map { it.addonName }.toSet())
        coVerify(exactly = 1) { harness.api.getStreams(any()) }
    }

    @Test
    fun `cumulative plugin updates replace stale entries and an empty final clears only its provider`() = runTest {
        val first = compatibleScraper()
        val second = first.copy(id = "other", name = "Other")
        val harness = newHarness(listOf(first, second), addons = emptyList())
        every { harness.pluginManager.groupStreamsByRepository } returns flowOf(true)
        every { harness.pluginManager.repositories } returns flowOf(
            listOf(PluginRepository(id = "repo", name = "Repository", url = "https://repo.example"))
        )
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } returns "123"
        val early = LocalScraperResult(title = "Early", url = "https://stream.example/one")
        val revised = early.copy(title = "Revised")
        val removed = LocalScraperResult(title = "Removed", url = "https://stream.example/two")
        every {
            harness.pluginManager.executeScrapersStreaming("123", "movie", null, null, null, false)
        } returns flowOf(
            first to listOf(early),
            second to listOf(removed),
            first to listOf(revised),
            second to emptyList()
        )

        val results = harness.repository.getStreamsFromAllAddons("movie", "tt1341338", null, null).toList()
        val group = (results.last() as NetworkResult.Success).data.single()
        assertEquals("Repository", group.addonName)
        assertEquals(listOf("Revised"), group.streams.map { it.title })
        assertEquals(listOf(first.name), group.streams.map { it.pluginSourceName })
    }

    @Test
    fun `repository grouping preserves each plugin provider name`() = runTest {
        assertPluginProviderNames(groupByRepository = true)
    }

    @Test
    fun `ungrouped plugins retain their existing group names`() = runTest {
        assertPluginProviderNames(groupByRepository = false)
    }

    private suspend fun assertPluginProviderNames(groupByRepository: Boolean) {
        val scrapers = listOf(
            compatibleScraper().copy(id = "first", name = "First provider", logo = ADDON_LOGO),
            compatibleScraper().copy(id = "second", name = "Second provider")
        )
        val harness = newHarness(scrapers)
        every { harness.pluginManager.groupStreamsByRepository } returns flowOf(groupByRepository)
        every { harness.pluginManager.repositories } returns flowOf(
            listOf(PluginRepository(id = "repo", name = "Repository", url = "https://repo.example"))
        )
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } returns "123"
        every {
            harness.pluginManager.executeScrapersStreaming("123", "movie", null, null, null, false)
        } returns
            flowOf(*scrapers.map { scraper ->
                scraper to listOf(LocalScraperResult(
                    title = "Shared title",
                    url = "https://stream.example/${scraper.id}.m3u8"
                ))
            }.toTypedArray())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie", videoId = "tt1341338", season = null, episode = null
        ).toList()
        val groups = (results.last() as NetworkResult.Success).data
        val pluginGroups = groups.filter { it.addonName != "Fast Addon" }
        assertEquals(
            if (groupByRepository) listOf("Repository") else scrapers.map { it.name },
            pluginGroups.map { it.addonName }
        )
        val streams = pluginGroups.flatMap { it.streams }
        assertEquals(scrapers.map { it.name }, streams.map { it.pluginSourceName })
        assertEquals(listOf(ADDON_LOGO, null), streams.map { it.addonLogo })
        assertEquals(scrapers.map { pluginBingeGroup(scraperId = it.id, url = "https://stream.example/" + it.id + ".m3u8", title = "Shared title") }, streams.map { it.behaviorHints?.bingeGroup })
        assertEquals(listOf("Shared title", "Shared title"), streams.map { it.title })
        assertTrue(streams.all { stream ->
            stream.addonName == if (groupByRepository) "Repository" else stream.pluginSourceName
        })
        assertTrue(groups.single { it.addonName == "Fast Addon" }.streams.all { it.pluginSourceName == null })
    }

    private fun newHarness(enabledScrapers: List<ScraperInfo>,
        sources: MutableStateFlow<UsenetSourceConfiguration> = MutableStateFlow(UsenetSourceConfiguration()),
        usenetResults: Flow<BuiltInUsenetResult> = emptyFlow(),
        addons: List<Addon> = listOf(compatibleAddon()),
        serverSources: List<ServerStreamSource> = emptyList()
    ): Harness {
        val addon = compatibleAddon()
        val api = mockk<AddonApi>()
        coEvery { api.getStreams(any()) } returns Response.success(
            StreamResponseDto(
                streams = listOf(
                    StreamDto(
                        name = "Fast Stream",
                        url = "https://stream.example/video.m3u8"
                    )
                )
            )
        )

        val addonRepository = mockk<AddonRepository>()
        every { addonRepository.getInstalledAddons() } returns flowOf(addons)
        coEvery { addonRepository.fetchAddon(addon.baseUrl) } returns NetworkResult.Success(addon)

        val pluginManager = mockk<PluginManager>(relaxed = true)
        every { pluginManager.enabledScrapers } returns flowOf(enabledScrapers)
        every { pluginManager.pluginsEnabled } returns flowOf(enabledScrapers.isNotEmpty())
        every { pluginManager.groupStreamsByRepository } returns flowOf(false)
        every { pluginManager.repositories } returns flowOf(emptyList())

        val profileManager = mockk<ProfileManager>(relaxed = true)
        every { profileManager.activeProfileId } returns MutableStateFlow(1)

        val tmdbService = mockk<TmdbService>(relaxed = true)
        val debridSettingsDataStore = mockk<DebridSettingsDataStore>()
        every { debridSettingsDataStore.settings } returns flowOf(DebridSettings())
        val presentation = mockk<DebridStreamPresentation>()
        every { presentation.apply(any(), any<DebridSettings>(), any(), any()) } answers {
            firstArg<List<AddonStreams>>()
        }
        val availability = mockk<LocalDebridAvailabilityService>()
        coEvery { availability.markChecking(any()) } coAnswers {
            firstArg<List<AddonStreams>>()
        }
        coEvery { availability.annotateCachedAvailability(any()) } coAnswers {
            firstArg<List<AddonStreams>>()
        }

        return Harness(
            repository = StreamRepositoryImpl(
                context = mockk<Context>(relaxed = true),
                api = api,
                addonRepository = addonRepository,
                pluginManager = pluginManager,
                profileManager = profileManager,
                debridSettingsDataStore = debridSettingsDataStore,
                tmdbService = tmdbService,
                debridStreamPresentation = presentation,
                localDebridAvailabilityService = availability,
                usenetSourceSettings = mockk<UsenetSourceSettings> {
                    every { read(any()) } answers { sources.value }
                },
                builtInUsenetService = mockk<BuiltInUsenetService> {
                    every { search(any(), any(), any(), any(), any(), any(), any()) } returns usenetResults
                },
                serverStreams = mockk {
                    every { isNativeRequest(any()) } returns false
                    every { revision } returns 0
                    every { sources(any(), any(), any(), any(), any(), any()) } returns serverSources
                }
            ),
            api = api,
            tmdbService = tmdbService,
            addonRepository = addonRepository,
            pluginManager = pluginManager
        )
    }

    private fun compatibleAddon(): Addon = Addon(
        id = "fast-addon",
        name = "Fast Addon",
        version = "1.0.0",
        description = null,
        logo = ADDON_LOGO,
        baseUrl = "https://addon.example",
        catalogs = emptyList(),
        types = emptyList(),
        resources = listOf(
            AddonResource(
                name = "stream",
                types = listOf("movie"),
                idPrefixes = listOf("tt")
            )
        )
    )

    private fun compatibleScraper(): ScraperInfo = ScraperInfo(
        id = "plugin",
        name = "Plugin",
        description = "",
        version = "1.0.0",
        filename = "plugin.js",
        supportedTypes = listOf("movie"),
        enabled = true,
        manifestEnabled = true,
        logo = null,
        contentLanguage = emptyList(),
        repositoryId = "repo",
        formats = null,
        type = RepositoryType.NUVIO_JS
    )

    private companion object {
        const val ADDON_LOGO = "https://addon.example/logo.png"
    }

    private data class Harness(
        val repository: StreamRepositoryImpl,
        val api: AddonApi,
        val tmdbService: TmdbService,
        val addonRepository: AddonRepository,
        val pluginManager: PluginManager
    )
}
