package com.nuvio.tv.core.plugin

import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.plugin.cloudstream.ExternalExtensionLoader
import com.nuvio.tv.core.plugin.cloudstream.ExternalExtensionRunner
import com.nuvio.tv.core.plugin.cloudstream.ExternalRepoParseResult
import com.nuvio.tv.core.plugin.cloudstream.ExternalRepoParser
import com.nuvio.tv.core.sync.PluginSyncService
import com.nuvio.tv.data.local.PluginDataStore
import com.nuvio.tv.domain.model.ExternalPluginEntry
import com.nuvio.tv.domain.model.PluginRepository
import com.nuvio.tv.domain.model.RemotePluginInfo
import com.nuvio.tv.domain.model.RepositoryType
import com.nuvio.tv.domain.model.ScraperInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PluginManagerRefreshTest {
    @Test
    fun `startup refresh re-downloads manifest and scraper code for every repository`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = { updated: true }"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"Updated repo","version":"2","scrapers":[{"id":"scraper","name":"Scraper","version":"2","filename":"scraper.js"}]}""",
                ),
        )
        server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
        server.enqueue(MockResponse().setBody(code))
        server.start()

        val repo = PluginRepository(
            id = "repo-1",
            name = "Cached repo",
            url = server.url("/manifest.json").toString(),
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(emptyList())

        val manager = newManager(dataStore)

        manager.refreshAllRepositories()

        coVerify {
            dataStore.updateRepository(
                match { it.name == "Updated repo" && it.scraperCount == 1 },
            )
        }
        coVerify { dataStore.saveScraperCode("repo-1:scraper", code) }
        assertEquals(3, server.requestCount)
        repeat(3) {
            assertEquals("no-cache", server.takeRequest().getHeader("Cache-Control"))
        }
        server.shutdown()
    }

    @Test
    fun `startup refresh with no repositories performs no network work`() = runBlocking {
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(emptyList())
        every { dataStore.scrapers } returns flowOf(emptyList())

        val manager = newManager(dataStore)

        manager.refreshAllRepositories()

        coVerify(exactly = 0) { dataStore.updateRepository(any()) }
    }

    @Test
    fun `startup refresh skips a recent repository with all scraper rows`() = runBlocking {
        val server = MockWebServer()
        server.start()
        val repo = PluginRepository(
            id = "repo-recent",
            name = "Recent repo",
            url = server.url("/manifest.json").toString(),
            lastUpdated = System.currentTimeMillis(),
            scraperCount = 1,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(listOf(scraper("repo-recent")))

        newManager(dataStore).refreshAllRepositories()

        assertEquals(0, server.requestCount)
        server.shutdown()
    }

    @Test
    fun `startup refresh retries a recent repository when scraper rows are missing`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = {}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"Recovered repo","version":"1","scrapers":[{"id":"scraper","name":"Scraper","version":"1","filename":"scraper.js"}]}""",
                ),
        )
        server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
        server.enqueue(MockResponse().setBody(code))
        server.start()
        val repo = PluginRepository(
            id = "repo-missing",
            name = "Cached repo",
            url = server.url("/manifest.json").toString(),
            lastUpdated = System.currentTimeMillis(),
            scraperCount = 2,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(listOf(scraper("repo-missing")))

        newManager(dataStore).refreshAllRepositories()

        assertEquals(3, server.requestCount)
        coVerify { dataStore.saveScraperCode("repo-missing:scraper", code) }
        server.shutdown()
    }

    @Test
    fun `scrapers and enabledScrapers exclude orphaned rows whose repository no longer exists`() = runBlocking {
        val activeRepo = PluginRepository(
            id = "repo-active",
            name = "Active repo",
            url = "https://active.example/manifest.json",
        )
        val disabledRepo = PluginRepository(
            id = "repo-disabled",
            name = "Disabled repo",
            url = "https://disabled.example/manifest.json",
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.pluginsEnabled } returns flowOf(true)
        every { dataStore.repositories } returns flowOf(listOf(activeRepo, disabledRepo))
        every { dataStore.scrapers } returns flowOf(
            listOf(
                scraper("repo-active", enabled = true),
                scraper("repo-disabled", enabled = false),
                scraper("repo-deleted-stale", enabled = true),
            ),
        )

        val manager = newManager(dataStore)

        assertEquals(
            listOf("repo-active:scraper", "repo-disabled:scraper"),
            manager.scrapers.first().map { it.id },
        )
        assertEquals(
            listOf("repo-active:scraper"),
            manager.enabledScrapers.first().map { it.id },
        )
    }

    @Test
    fun `startup refresh prunes orphaned JS and DEX scrapers even when repositories are fresh`() = runBlocking {
        val repo = PluginRepository(
            id = "repo-live",
            name = "Live repo",
            url = "https://live.example/manifest.json",
            lastUpdated = System.currentTimeMillis(),
            scraperCount = 1,
        )
        val liveScraper = scraper("repo-live", enabled = true)
        val orphanedJs = scraper("repo-orphan-js", enabled = true, type = RepositoryType.NUVIO_JS)
        val orphanedDex = scraper("repo-orphan-dex", enabled = true, type = RepositoryType.EXTERNAL_DEX)
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(listOf(liveScraper, orphanedJs, orphanedDex))
        val extensionLoader = mockk<ExternalExtensionLoader>(relaxed = true)

        newManager(dataStore, externalExtensionLoader = extensionLoader).refreshAllRepositories()

        coVerify(exactly = 1) { dataStore.deleteScraperCode("repo-orphan-js:scraper") }
        verify(exactly = 1) { extensionLoader.deleteExtension("repo-orphan-dex:scraper") }
        coVerify(exactly = 1) { dataStore.saveScrapers(listOf(liveScraper)) }
    }

    @Test
    fun `reconcileWithRemoteRepoUrls prunes scrapers belonging to dropped duplicate repositories`() = runBlocking {
        val duplicateOld = PluginRepository(
            id = "repo-dup-old",
            name = "Repo",
            url = "https://same.example/manifest.json",
        )
        val duplicateCurrent = PluginRepository(
            id = "repo-dup-current",
            name = "Repo",
            url = "https://same.example/manifest.json",
        )
        val keptScraper = scraper("repo-dup-current", enabled = false)
        val orphanScraper = scraper("repo-dup-old", enabled = true)
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(duplicateOld, duplicateCurrent))
        every { dataStore.scrapers } returns flowOf(listOf(orphanScraper, keptScraper))

        val manager = newManager(dataStore)
        manager.reconcileWithRemoteRepoUrls(
            remotePlugins = listOf(RemotePluginInfo(url = "https://same.example/manifest.json")),
            removeMissingLocal = true,
        )

        coVerify(exactly = 1) { dataStore.saveRepositories(listOf(duplicateCurrent)) }
        coVerify(exactly = 1) { dataStore.deleteScraperCode("repo-dup-old:scraper") }
        coVerify(exactly = 1) { dataStore.saveScrapers(listOf(keptScraper)) }
    }

    @Test
    fun `refreshing a JS repository removes scrapers deleted from the manifest`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = {}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"JS repo","version":"2","scrapers":[{"id":"kept","name":"Kept","version":"2","filename":"kept.js"},{"id":"added","name":"Added","version":"1","filename":"added.js"}]}""",
                ),
        )
        repeat(2) {
            server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
            server.enqueue(MockResponse().setBody(code))
        }
        server.start()

        val repo = PluginRepository(
            id = "repo-js",
            name = "JS repo",
            url = server.url("/manifest.json").toString(),
            scraperCount = 2,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(
            listOf(
                scraper("repo-js", idSuffix = "kept", enabled = false),
                scraper("repo-js", idSuffix = "removed", enabled = true),
                scraper("repo-other", idSuffix = "scraper", enabled = true),
            ),
        )
        val savedSlot = slot<List<ScraperInfo>>()
        coEvery { dataStore.saveScrapers(capture(savedSlot)) } returns Unit

        newManager(dataStore).refreshRepository("repo-js")

        assertEquals(
            setOf("repo-js:kept", "repo-js:added", "repo-other:scraper"),
            savedSlot.captured.map { it.id }.toSet(),
        )
        assertFalse(savedSlot.captured.single { it.id == "repo-js:kept" }.enabled)
        assertFalse(savedSlot.captured.single { it.id == "repo-js:added" }.enabled)
        coVerify(exactly = 1) { dataStore.deleteScraperCode("repo-js:removed") }
        coVerify(exactly = 0) { dataStore.deleteScraperCode("repo-js:kept") }
        coVerify(exactly = 0) { dataStore.deleteScraperCode("repo-other:scraper") }
        server.shutdown()
    }

    @Test
    fun `refreshing a JS repository keeps a manifest scraper whose code download fails`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = {}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"JS repo","version":"2","scrapers":[{"id":"kept","name":"Kept","version":"2","filename":"kept.js"}]}""",
                ),
        )
        server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()

        val repo = PluginRepository(
            id = "repo-js",
            name = "JS repo",
            url = server.url("/manifest.json").toString(),
            scraperCount = 2,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(
            listOf(
                scraper("repo-js", idSuffix = "kept", enabled = true),
                scraper("repo-js", idSuffix = "removed", enabled = true),
            ),
        )
        val savedSlot = slot<List<ScraperInfo>>()
        coEvery { dataStore.saveScrapers(capture(savedSlot)) } returns Unit

        newManager(dataStore).refreshRepository("repo-js")

        assertEquals(listOf("repo-js:kept"), savedSlot.captured.map { it.id })
        coVerify(exactly = 1) { dataStore.deleteScraperCode("repo-js:removed") }
        coVerify(exactly = 0) { dataStore.deleteScraperCode("repo-js:kept") }
        server.shutdown()
    }

    @Test
    fun `refreshing a disabled JS repository that replaces every scraper keeps new scrapers disabled`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = {}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"JS repo","version":"2","scrapers":[{"id":"added","name":"Added","version":"1","filename":"added.js"}]}""",
                ),
        )
        server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
        server.enqueue(MockResponse().setBody(code))
        server.start()

        val repo = PluginRepository(
            id = "repo-js",
            name = "JS repo",
            url = server.url("/manifest.json").toString(),
            scraperCount = 1,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(
            listOf(
                scraper("repo-js", idSuffix = "old-one", enabled = false),
                scraper("repo-js", idSuffix = "old-two", enabled = false),
            ),
        )
        val savedSlot = slot<List<ScraperInfo>>()
        coEvery { dataStore.saveScrapers(capture(savedSlot)) } returns Unit

        newManager(dataStore).refreshRepository("repo-js")

        assertEquals(listOf("repo-js:added"), savedSlot.captured.map { it.id })
        assertFalse(savedSlot.captured.single().enabled)
        coVerify(exactly = 1) { dataStore.deleteScraperCode("repo-js:old-one") }
        coVerify(exactly = 1) { dataStore.deleteScraperCode("repo-js:old-two") }
        server.shutdown()
    }

    @Test
    fun `refreshing a disabled JS repository keeps newly added scrapers disabled`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = {}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"Disabled JS repo","version":"2","scrapers":[{"id":"existing","name":"Existing","version":"2","filename":"existing.js"},{"id":"added","name":"Added","version":"1","filename":"added.js"}]}""",
                ),
        )
        repeat(2) {
            server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
            server.enqueue(MockResponse().setBody(code))
        }
        server.start()

        val repo = PluginRepository(
            id = "repo-js-off",
            name = "Disabled JS repo",
            url = server.url("/manifest.json").toString(),
            scraperCount = 1,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(
            listOf(scraper("repo-js-off", idSuffix = "existing", enabled = false)),
        )
        val savedSlot = slot<List<ScraperInfo>>()
        coEvery { dataStore.saveScrapers(capture(savedSlot)) } returns Unit

        newManager(dataStore).refreshRepository("repo-js-off")

        assertEquals(2, savedSlot.captured.size)
        assertTrue(savedSlot.captured.none { it.enabled })
        server.shutdown()
    }

    @Test
    fun `refreshing a JS repository with only manifest-disabled scrapers still enables newly recovered scrapers`() = runBlocking {
        val server = MockWebServer()
        val code = "module.exports = {}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"name":"Partial JS repo","version":"2","scrapers":[{"id":"disabled-in-manifest","name":"Manifest Off","version":"1","filename":"off.js","enabled":false},{"id":"recovered","name":"Recovered","version":"1","filename":"recovered.js","enabled":true}]}""",
                ),
        )
        repeat(2) {
            server.enqueue(MockResponse().setHeader("Content-Length", code.toByteArray().size))
            server.enqueue(MockResponse().setBody(code))
        }
        server.start()

        val repo = PluginRepository(
            id = "repo-partial",
            name = "Partial JS repo",
            url = server.url("/manifest.json").toString(),
            scraperCount = 2,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(
            listOf(
                scraper(
                    repositoryId = "repo-partial",
                    idSuffix = "disabled-in-manifest",
                    enabled = false,
                    manifestEnabled = false,
                ),
            ),
        )
        val savedSlot = slot<List<ScraperInfo>>()
        coEvery { dataStore.saveScrapers(capture(savedSlot)) } returns Unit

        newManager(dataStore).refreshRepository("repo-partial")

        val byId = savedSlot.captured.associateBy { it.id }
        assertFalse(byId.getValue("repo-partial:disabled-in-manifest").enabled)
        assertTrue(byId.getValue("repo-partial:recovered").enabled)
        server.shutdown()
    }

    @Test
    fun `refreshing a disabled DEX repository keeps newly added extensions disabled`() = runBlocking {
        val repo = PluginRepository(
            id = "repo-dex-off",
            name = "Disabled DEX repo",
            url = "https://dex.example/repo.json",
            scraperCount = 1,
            type = RepositoryType.EXTERNAL_DEX,
        )
        val dataStore = mockk<PluginDataStore>(relaxed = true)
        every { dataStore.repositories } returns flowOf(listOf(repo))
        every { dataStore.scrapers } returns flowOf(
            listOf(
                scraper(
                    repositoryId = "repo-dex-off",
                    idSuffix = "ExistingExt",
                    enabled = false,
                    type = RepositoryType.EXTERNAL_DEX,
                ),
            ),
        )
        val savedSlot = slot<List<ScraperInfo>>()
        coEvery { dataStore.saveScrapers(capture(savedSlot)) } returns Unit

        val repoParser = mockk<ExternalRepoParser>()
        coEvery { repoParser.tryParse(repo.url) } returns ExternalRepoParseResult(
            name = "Disabled DEX repo",
            description = null,
            plugins = listOf(
                ExternalPluginEntry(
                    name = "Existing Ext",
                    internalName = "ExistingExt",
                    url = "https://dex.example/existing.cs3",
                ),
                ExternalPluginEntry(
                    name = "New Ext",
                    internalName = "NewExt",
                    url = "https://dex.example/new.cs3",
                ),
            ),
        )
        val extensionLoader = mockk<ExternalExtensionLoader>(relaxed = true)
        val fakeFile = mockk<File>(relaxed = true)
        coEvery { extensionLoader.downloadExtension(any(), any()) } returns fakeFile

        newManager(
            dataStore = dataStore,
            externalRepoParser = repoParser,
            externalExtensionLoader = extensionLoader,
        ).refreshRepository("repo-dex-off")

        assertEquals(2, savedSlot.captured.size)
        assertFalse(savedSlot.captured.any { it.enabled })
    }

    private fun newManager(
        dataStore: PluginDataStore,
        externalRepoParser: ExternalRepoParser = mockk(relaxed = true),
        externalExtensionLoader: ExternalExtensionLoader = mockk(relaxed = true),
    ): PluginManager = PluginManager(
        dataStore = dataStore,
        runtime = mockk(relaxed = true),
        pluginSyncService = mockk(relaxed = true),
        authManager = mockk<AuthManager>(relaxed = true),
        externalRepoParser = externalRepoParser,
        externalExtensionLoader = externalExtensionLoader,
        externalExtensionRunner = mockk<ExternalExtensionRunner>(relaxed = true),
    )

    private fun scraper(
        repositoryId: String,
        idSuffix: String = "scraper",
        enabled: Boolean = true,
        manifestEnabled: Boolean = true,
        type: RepositoryType = RepositoryType.NUVIO_JS,
    ): ScraperInfo = ScraperInfo(
        id = "$repositoryId:$idSuffix",
        name = "Scraper",
        description = "",
        version = "1",
        filename = "scraper.js",
        supportedTypes = listOf("movie"),
        enabled = enabled,
        manifestEnabled = manifestEnabled,
        logo = null,
        contentLanguage = emptyList(),
        repositoryId = repositoryId,
        formats = null,
        type = type,
    )
}
