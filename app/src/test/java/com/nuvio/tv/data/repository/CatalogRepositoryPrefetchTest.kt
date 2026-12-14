package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.CatalogResponseDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogRepositoryPrefetchTest {

    private val api = FakeAddonApi()

    @Test
    fun `a prefetched catalog is served once and a bypassing refresh never uses it`() = runTest {
        val repository = newRepository()
        repository.prefetch("top")
        runCurrent()
        assertEquals(1, api.calls("top"))

        assertTrue(repository.fetch("top", bypassPrefetch = true) is NetworkResult.Success)
        assertEquals("A bypassing refresh must request fresh data", 2, api.calls("top"))
        assertTrue(repository.fetch("top") is NetworkResult.Success)
        assertEquals("The first read is served from the prefetch", 2, api.calls("top"))
        assertTrue(repository.fetch("top") is NetworkResult.Success)
        assertEquals("A prefetch is served only once", 3, api.calls("top"))
    }

    @Test
    fun `an in-flight prefetch error reaches the waiting caller without a second request`() = runTest {
        val gate = api.gateNext("top")
        api.failNext("top")
        val repository = newRepository()
        repository.prefetch("top")
        runCurrent()

        val result = async { repository.fetch("top") }
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertTrue(result.await() is NetworkResult.Error)
        assertEquals(1, api.calls("top"))
    }

    @Test
    fun `a prefetch that already failed is retried with a fresh request`() = runTest {
        api.failNext("top")
        val repository = newRepository()
        repository.prefetch("top")
        runCurrent()

        assertTrue(repository.fetch("top") is NetworkResult.Success)
        assertEquals(2, api.calls("top"))
    }

    @Test
    fun `a cancelled caller leaves the in-flight prefetch for the next caller`() = runTest {
        val gate = api.gateNext("top")
        val repository = newRepository()
        repository.prefetch("top")
        runCurrent()

        val cancelledCaller = async { repository.fetch("top") }
        runCurrent()
        cancelledCaller.cancelAndJoin()
        val nextCaller = async { repository.fetch("top") }
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertTrue(nextCaller.await() is NetworkResult.Success)
        assertEquals(1, api.calls("top"))
    }

    @Test
    fun `prefetches follow the active profile`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val repository = newRepository(activeProfile)
        repository.prefetch("top", profileId = 1)
        runCurrent()
        assertEquals(1, api.calls("top"))

        // Profile 2 reads before the switch has cleared anything: profile 1's prefetch is not served to it.
        activeProfile.value = 2
        assertTrue(repository.fetch("top") is NetworkResult.Success)
        assertEquals(2, api.calls("top"))

        // A prefetch captured for profile 1 after the switch never reaches the network.
        runCurrent()
        repository.prefetch("top", profileId = 1)
        runCurrent()
        assertEquals(2, api.calls("top"))

        // The switch also dropped profile 1's prefetch, so returning to it requests fresh data.
        activeProfile.value = 1
        runCurrent()
        assertTrue(repository.fetch("top") is NetworkResult.Success)
        assertEquals(3, api.calls("top"))
    }

    @Test
    fun `a profile switch while a caller awaits the prefetch ends that read without refetching`() = runTest {
        val activeProfile = MutableStateFlow(1)
        api.gateNext("top")
        val repository = newRepository(activeProfile)
        repository.prefetch("top")
        runCurrent()

        val emissions = mutableListOf<NetworkResult<*>>()
        val caller = async { repository.catalog("top").collect { emissions += it } }
        runCurrent()
        activeProfile.value = 2
        runCurrent()
        caller.await()

        assertEquals("The old profile's catalog must not be requested again", 1, api.calls("top"))
        assertEquals(listOf(NetworkResult.Loading), emissions)
    }

    @Test
    fun `prefetches expire 30s after completing and in flight only after 60s`() = runTest {
        var nowMs = 1_000L
        val repository = newRepository(nowMs = { nowMs })

        // cat1 is still in flight when its TTL passes; the eviction run by the next prefetch must not cancel it.
        val cat1Gate = api.gateNext("cat1")
        repository.prefetch("cat1")
        runCurrent()
        val caller = async { repository.fetch("cat1") }
        runCurrent()
        nowMs = 45_000L
        repository.prefetch("cat2")
        runCurrent()
        cat1Gate.complete(Unit)
        runCurrent()
        assertTrue(caller.await() is NetworkResult.Success)
        assertEquals(1, api.calls("cat1"))

        // cat2 completed at 45s, so 31s later it has expired.
        nowMs = 76_000L
        assertTrue(repository.fetch("cat2") is NetworkResult.Success)
        assertEquals(2, api.calls("cat2"))

        // A prefetch still in flight after 60s is evicted, so a stalled addon cannot pin its entry.
        nowMs = 100_000L
        api.gateNext("stalled")
        repository.prefetch("stalled")
        runCurrent()
        nowMs = 161_000L
        val read = async { repository.fetch("stalled") }
        runCurrent()
        assertTrue("A stalled prefetch must not block the read", read.isCompleted)
        assertTrue(read.await() is NetworkResult.Success)
        assertEquals(2, api.calls("stalled"))
    }

    private fun TestScope.newRepository(
        activeProfileIdFlow: MutableStateFlow<Int> = MutableStateFlow(1),
        nowMs: () -> Long = { 1_000L }
    ): CatalogRepositoryImpl {
        val preferences = mockk<LayoutPreferenceDataStore> {
            every { customPosterUrlPattern } returns flowOf("")
            every { customPosterEnabledScreens } returns flowOf(emptySet())
        }
        return CatalogRepositoryImpl(
            context = mockk<Context>(relaxed = true),
            api = api.api,
            layoutPreferenceDataStore = preferences,
            serverCatalog = mockk(relaxed = true),
            activeProfileIdFlow = activeProfileIdFlow,
            prefetchDispatcher = StandardTestDispatcher(testScheduler),
            elapsedRealtimeMs = nowMs
        )
    }

    private fun CatalogRepositoryImpl.prefetch(catalogId: String, profileId: Int = 1) = prefetchCatalog(
        addonBaseUrl = BASE_URL,
        addonId = "addon1",
        addonName = "Addon 1",
        catalogId = catalogId,
        catalogName = catalogId,
        type = "movie",
        profileId = profileId
    )

    private fun CatalogRepositoryImpl.catalog(catalogId: String, bypassPrefetch: Boolean = false) = getCatalog(
        addonBaseUrl = BASE_URL,
        addonId = "addon1",
        addonName = "Addon 1",
        catalogId = catalogId,
        catalogName = catalogId,
        type = "movie",
        bypassPrefetch = bypassPrefetch
    )

    private suspend fun CatalogRepositoryImpl.fetch(catalogId: String, bypassPrefetch: Boolean = false) =
        catalog(catalogId, bypassPrefetch).last()

    /** Counts catalog requests per catalog id; the next request can be held on a gate or made to fail. */
    private class FakeAddonApi {
        private val response: CatalogResponseDto = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
            .adapter(CatalogResponseDto::class.java)
            .fromJson("""{"metas":[{"id":"tt1","type":"movie","name":"Sample Movie"}]}""")!!
        private val counts = ConcurrentHashMap<String, AtomicInteger>()
        private val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        private val failures = ConcurrentHashMap.newKeySet<String>()

        val api: AddonApi = mockk {
            coEvery { getCatalog(any()) } coAnswers {
                val catalogId = firstArg<String>().substringAfterLast('/').removeSuffix(".json")
                counts.getOrPut(catalogId) { AtomicInteger() }.incrementAndGet()
                gates.remove(catalogId)?.await()
                if (failures.remove(catalogId)) throw IOException("offline")
                Response.success(response)
            }
        }

        fun gateNext(catalogId: String) = CompletableDeferred<Unit>().also { gates[catalogId] = it }

        fun failNext(catalogId: String) {
            failures += catalogId
        }

        fun calls(catalogId: String) = counts[catalogId]?.get() ?: 0
    }

    private companion object {
        const val BASE_URL = "https://addon.example"
    }
}
