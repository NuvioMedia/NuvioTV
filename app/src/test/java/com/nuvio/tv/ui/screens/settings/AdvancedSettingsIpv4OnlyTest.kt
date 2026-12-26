package com.nuvio.tv.ui.screens.settings

import android.content.Context
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.network.IPv4FirstDns
import com.nuvio.tv.core.runtime.AppRestarter
import com.nuvio.tv.core.usenet.UsenetConfiguration
import com.nuvio.tv.core.usenet.UsenetSettings
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.ImagePerformancePreferences
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.NetworkPreferences
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.SentrySettingsDataStore
import com.nuvio.tv.domain.repository.StreamRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class AdvancedSettingsIpv4OnlyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        IPv4FirstDns.ipv4Only = false
        Dispatchers.resetMain()
    }

    @Test
    fun `removeCachedStreamResponses drops only stream entries from the HTTP cache`() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .addHeader("Cache-Control", "public, max-age=300")
                    .setBody("ok:${request.path}")
        }
        server.start()
        val cache = Cache(tempFolder.newFolder("http_cache"), 2L * 1024 * 1024)
        val client = OkHttpClient.Builder().cache(cache).build()
        try {
            val catalogUrl = server.url("/catalog/movie/top.json")
            val metaUrl = server.url("/meta/movie/tt1.json")
            val streamUrl = server.url("/stream/movie/tt1.json")

            get(client, catalogUrl)
            get(client, metaUrl)
            get(client, streamUrl)
            assertEquals(3, server.requestCount)

            // Warm cache serves all three without hitting the server again.
            get(client, catalogUrl)
            get(client, metaUrl)
            get(client, streamUrl)
            assertEquals(3, server.requestCount)

            removeCachedStreamResponses(cache)

            get(client, catalogUrl)
            get(client, metaUrl)
            assertEquals(3, server.requestCount)

            get(client, streamUrl)
            assertEquals(4, server.requestCount)
        } finally {
            cache.close()
            server.shutdown()
        }
    }

    @Test
    fun `setIpv4Only evicts addon and direct debrid pools and clears caches even if caller cancels`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .addHeader("Cache-Control", "public, max-age=300")
                    .setBody("ok")
        }
        server.start()
        val addonCache = Cache(tempFolder.newFolder("addon_cache"), 2L * 1024 * 1024)
        val addonClient = OkHttpClient.Builder().cache(addonCache).build()
        val debridClient = OkHttpClient.Builder().build()

        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val storedValue = AtomicBoolean(false)
        val networkPreferences = mockk<NetworkPreferences>()
        every { networkPreferences.ipv4Only } answers { storedValue.get() }
        every { networkPreferences.setIpv4Only(any()) } answers {
            val next = firstArg<Boolean>()
            writeStarted.countDown()
            assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
            storedValue.set(next)
            true
        }

        val streamRepository = mockk<StreamRepository>(relaxed = true)
        val directDebridResolver = mockk<DirectDebridResolver>(relaxed = true)
        val cachesCleared = CompletableDeferred<Unit>()
        coEvery { directDebridResolver.clear() } coAnswers {
            cachesCleared.complete(Unit)
        }

        val viewModel = buildViewModel(
            networkPreferences = networkPreferences,
            streamRepository = streamRepository,
            directDebridResolver = directDebridResolver,
            addonHttpClient = addonClient,
            directDebridHttpClient = debridClient
        )

        try {
            val streamUrl = server.url("/stream/movie/tt42.json")
            get(addonClient, streamUrl)
            get(debridClient, server.url("/unrestrict/link"))
            assertEquals(1, addonClient.connectionPool.idleConnectionCount())
            assertEquals(1, debridClient.connectionPool.idleConnectionCount())

            val callerJob = launch(Dispatchers.Default) {
                viewModel.setIpv4Only(true)
            }
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

            // Simulate leaving the screen before the toggle finishes.
            callerJob.cancel()
            allowWriteFinish.countDown()

            withTimeout(5_000) {
                cachesCleared.await()
                callerJob.join()
            }

            assertTrue(storedValue.get())
            assertTrue(IPv4FirstDns.ipv4Only)
            assertTrue(viewModel.uiState.value.ipv4Only)
            assertEquals(0, addonClient.connectionPool.idleConnectionCount())
            assertEquals(0, debridClient.connectionPool.idleConnectionCount())
            coVerify(exactly = 1) { streamRepository.clearCachedStreams() }
            coVerify(exactly = 1) { directDebridResolver.clear() }

            // Cached /stream/ response must have been evicted too.
            val beforeFetch = server.requestCount
            get(addonClient, streamUrl)
            assertEquals(beforeFetch + 1, server.requestCount)
        } finally {
            addonCache.close()
            server.shutdown()
        }
    }

    @Test
    fun `rapid setIpv4Only calls serialize so preference, DNS flag and state stay in sync`() = runBlocking {
        val firstWriteStarted = CountDownLatch(1)
        val allowFirstWriteFinish = CountDownLatch(1)
        val storedValue = AtomicBoolean(false)
        val networkPreferences = mockk<NetworkPreferences>()
        every { networkPreferences.ipv4Only } answers { storedValue.get() }
        every { networkPreferences.setIpv4Only(any()) } answers {
            val next = firstArg<Boolean>()
            if (next) {
                firstWriteStarted.countDown()
                assertTrue(allowFirstWriteFinish.await(5, TimeUnit.SECONDS))
            }
            storedValue.set(next)
            true
        }

        val viewModel = buildViewModel(
            networkPreferences = networkPreferences,
            streamRepository = mockk(relaxed = true),
            directDebridResolver = mockk(relaxed = true),
            addonHttpClient = OkHttpClient(),
            directDebridHttpClient = OkHttpClient()
        )

        val first = launch(Dispatchers.Default) { viewModel.setIpv4Only(true) }
        assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS))
        val second = launch(Dispatchers.Default) { viewModel.setIpv4Only(false) }

        allowFirstWriteFinish.countDown()
        withTimeout(5_000) {
            first.join()
            second.join()
        }

        assertFalse(storedValue.get())
        assertFalse(IPv4FirstDns.ipv4Only)
        assertFalse(viewModel.uiState.value.ipv4Only)
    }

    private fun buildViewModel(
        networkPreferences: NetworkPreferences,
        streamRepository: StreamRepository,
        directDebridResolver: DirectDebridResolver,
        addonHttpClient: OkHttpClient,
        directDebridHttpClient: OkHttpClient
    ): AdvancedSettingsViewModel {
        val layoutPrefs = mockk<LayoutPreferenceDataStore>(relaxed = true)
        every { layoutPrefs.fastHorizontalNavigationEnabled } returns emptyFlow()
        every { layoutPrefs.smoothBringIntoViewEnabled } returns emptyFlow()
        every { layoutPrefs.composeHighlighterEnabled } returns emptyFlow()

        val playerPrefs = mockk<PlayerSettingsDataStore>(relaxed = true)
        every { playerPrefs.playerSettings } returns emptyFlow()

        val deviceLocalPrefs = mockk<DeviceLocalPlayerPreferences>(relaxed = true)
        every { deviceLocalPrefs.playerStatsHudEnabled } returns emptyFlow()

        val sentryPrefs = mockk<SentrySettingsDataStore>(relaxed = true)
        every { sentryPrefs.enabled } returns emptyFlow()

        val imagePrefs = mockk<ImagePerformancePreferences>(relaxed = true)
        val usenetSettings = mockk<UsenetSettings>(relaxed = true)
        every { usenetSettings.settings } returns MutableStateFlow(UsenetConfiguration())

        return AdvancedSettingsViewModel(
            layoutPreferenceDataStore = layoutPrefs,
            playerSettingsDataStore = playerPrefs,
            deviceLocalPlayerPreferences = deviceLocalPrefs,
            sentrySettingsDataStore = sentryPrefs,
            imagePerformancePreferences = imagePrefs,
            networkPreferences = networkPreferences,
            streamRepository = streamRepository,
            directDebridResolver = directDebridResolver,
            addonHttpClient = addonHttpClient,
            directDebridHttpClient = directDebridHttpClient,
            appRestarter = mockk<AppRestarter>(relaxed = true),
            usenetSettings = usenetSettings,
            appContext = mockk<Context>(relaxed = true)
        )
    }

    private fun get(client: OkHttpClient, url: okhttp3.HttpUrl) {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { it.body.string() }
    }
}
