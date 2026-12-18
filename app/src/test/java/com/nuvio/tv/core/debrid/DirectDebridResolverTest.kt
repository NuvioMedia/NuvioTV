package com.nuvio.tv.core.debrid

import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectDebridResolverTest {

    @Test
    fun `clear drops cached resolved links and cancels in-flight resolves`() = runTest {
        val dataStore = mockk<DebridSettingsDataStore>()
        every { dataStore.settings } returns flowOf(
            DebridSettings(
                enabled = true,
                torboxApiKey = "tb_token"
            )
        )
        val torboxResolver = mockk<TorboxDirectDebridResolver>()
        val cachedStream = debridStream(infoHash = "aaaa1111")
        val inFlightStream = debridStream(infoHash = "bbbb2222")
        val inFlightStarted = CompletableDeferred<Unit>()
        val inFlightCancelled = CompletableDeferred<Unit>()

        coEvery { torboxResolver.resolve(cachedStream, null, null) } returnsMany listOf(
            DirectDebridResolveResult.Success(
                url = "https://cdn.example/first.mkv",
                filename = "video.mkv",
                videoSize = 100L
            ),
            DirectDebridResolveResult.Success(
                url = "https://cdn.example/second.mkv",
                filename = "video.mkv",
                videoSize = 100L
            )
        )
        coEvery { torboxResolver.resolve(inFlightStream, null, null) } coAnswers {
            inFlightStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                inFlightCancelled.complete(Unit)
            }
        }

        val resolver = DirectDebridResolver(
            dataStore = dataStore,
            torboxResolver = torboxResolver,
            realDebridResolver = mockk(),
            premiumizeResolver = mockk(),
            localDebridService = mockk()
        )

        val first = resolver.resolve(cachedStream, null, null)
        assertEquals(
            "https://cdn.example/first.mkv",
            (first as DirectDebridResolveResult.Success).url
        )
        assertEquals(
            "https://cdn.example/first.mkv",
            resolver.cachedPlayableStream(cachedStream, null, null)?.url
        )

        val running = launch(Dispatchers.IO) {
            runCatching { resolver.resolve(inFlightStream, null, null) }
        }
        withContext(Dispatchers.IO) {
            withTimeout(2_000) { inFlightStarted.await() }
        }

        resolver.clear()

        assertNull(resolver.cachedPlayableStream(cachedStream, null, null))
        withContext(Dispatchers.IO) {
            withTimeout(2_000) {
                inFlightCancelled.await()
                running.join()
            }
        }

        val afterClear = resolver.resolve(cachedStream, null, null)
        assertTrue(afterClear is DirectDebridResolveResult.Success)
        assertEquals(
            "https://cdn.example/second.mkv",
            (afterClear as DirectDebridResolveResult.Success).url
        )
        coVerify(exactly = 2) { torboxResolver.resolve(cachedStream, null, null) }
    }

    private fun debridStream(infoHash: String): Stream = Stream(
        name = "Direct Debrid",
        title = "Title",
        description = "Description",
        url = null,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = DebridProviders.instantName(DebridProviders.TORBOX_ID),
        addonLogo = null,
        clientResolve = StreamClientResolve(
            type = "debrid",
            infoHash = infoHash,
            fileIdx = 0,
            magnetUri = "magnet:?xt=urn:btih:$infoHash",
            sources = null,
            torrentName = "Torrent",
            filename = "video.mkv",
            mediaType = "movie",
            mediaId = "tt1",
            mediaOnlyId = "tt1",
            title = "Title",
            season = null,
            episode = null,
            service = DebridProviders.TORBOX_ID,
            serviceIndex = 0,
            serviceExtension = null,
            isCached = true
        )
    )
}
