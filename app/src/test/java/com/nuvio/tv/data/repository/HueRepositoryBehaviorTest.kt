package com.nuvio.tv.data.repository

import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.remote.api.HueApiClient
import com.nuvio.tv.data.remote.api.HueApiException
import com.nuvio.tv.data.remote.api.HuePairAttempt
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HueRepositoryBehaviorTest {

    @Test
    fun `pairing timeout follows elapsed time and reports an accurate countdown`() = runTest {
        val api = mockk<HueApiClient>()
        coEvery { api.pair(any()) } returns HuePairAttempt.LinkButtonNotPressed
        val repository = repository(api = api, windowMs = 2_500L)
        val waiting = mutableListOf<Int>()

        val result = repository.pair("192.168.1.50") { waiting += it }

        assertIs<HuePairingTimeoutException>(result.exceptionOrNull())
        assertEquals(listOf(3, 2, 1), waiting)
        assertEquals(2_500L, testScheduler.currentTime)
        coVerify(exactly = 3) { api.pair("https://192.168.1.50") }
    }

    @Test
    fun `slow bridge responses consume the pairing window instead of extending it`() = runTest {
        val api = mockk<HueApiClient>()
        coEvery { api.pair(any()) } coAnswers {
            delay(1_500L)
            HuePairAttempt.LinkButtonNotPressed
        }
        val repository = repository(api = api, windowMs = 2_000L)
        val waiting = mutableListOf<Int>()

        val result = repository.pair("192.168.1.50") { waiting += it }

        assertIs<HuePairingTimeoutException>(result.exceptionOrNull())
        assertEquals(listOf(2), waiting)
        assertEquals(2_000L, testScheduler.currentTime)
        coVerify(exactly = 1) { api.pair("https://192.168.1.50") }
    }

    @Test
    fun `a pairing request still waiting at the deadline is cancelled`() = runTest {
        val api = mockk<HueApiClient>()
        coEvery { api.pair(any()) } coAnswers {
            delay(5_000L)
            HuePairAttempt.LinkButtonNotPressed
        }
        val repository = repository(api = api, windowMs = 2_000L)
        val waiting = mutableListOf<Int>()

        val result = repository.pair("192.168.1.50") { waiting += it }

        assertIs<HuePairingTimeoutException>(result.exceptionOrNull())
        assertEquals(listOf(2), waiting)
        assertEquals(2_000L, testScheduler.currentTime)
        coVerify(exactly = 1) { api.pair("https://192.168.1.50") }
    }

    @Test
    fun `pairing success saves the normalized bridge and loads scenes`() = runTest {
        val scene = HueScene(id = "scene-1", name = "Movie Night", areaName = "Living Room")
        val api = mockk<HueApiClient>()
        coEvery { api.pair("https://192.168.1.50") } returnsMany listOf(
            HuePairAttempt.LinkButtonNotPressed,
            HuePairAttempt.Paired("app-key")
        )
        coEvery {
            api.fetchSceneSnapshot("https://192.168.1.50", "app-key")
        } returns listOf(scene)
        val store = mockk<HueSettingsDataStore>(relaxed = true)
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)
        val waiting = mutableListOf<Int>()

        val result = repository.pair("  https://192.168.1.50/  ") { waiting += it }

        assertTrue(result.isSuccess)
        assertEquals(listOf(60, 59), waiting)
        assertEquals(1_000L, testScheduler.currentTime)
        coVerify(exactly = 1) { store.saveBridge("192.168.1.50", "app-key") }
        assertEquals(listOf(scene), repository.scenes.value)
        assertEquals(HueBridgeStatus.CONNECTED, repository.status.value)
    }

    @Test
    fun `invalid addresses fail before touching the bridge`() = runTest {
        val api = mockk<HueApiClient>()
        val repository = repository(api = api, windowMs = 2_000L)

        val result = repository.pair("not a host") {}

        assertIs<InvalidHueBridgeAddressException>(result.exceptionOrNull())
        coVerify(exactly = 0) { api.pair(any()) }
    }

    @Test
    fun `a refresh already in flight cannot restore scenes after unpair`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = mockk<HueApiClient>()
        coEvery { api.fetchSceneSnapshot(any(), any()) } coAnswers {
            gate.await()
            listOf(HueScene(id = "stale", name = "Stale scene", areaName = "Living Room"))
        }
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)

        val refreshJob = launch { repository.refreshScenes() }
        runCurrent()
        assertEquals(HueBridgeStatus.LOADING, repository.status.value)

        repository.clearBridge()
        gate.complete(Unit)
        refreshJob.join()

        assertTrue(repository.scenes.value.isEmpty())
        assertEquals(HueBridgeStatus.UNPAIRED, repository.status.value)
    }

    @Test
    fun `a deleted scene refreshes the scene list after a 404`() = runTest {
        val remaining = HueScene(id = "scene-2", name = "House Lights", areaName = "Living Room")
        val api = mockk<HueApiClient>()
        coEvery {
            api.recallScene(
                baseUrl = "https://192.168.1.50",
                appKey = "app-key",
                sceneId = "deleted-scene",
                durationMs = 1_000
            )
        } throws HueApiException(404, listOf("not found"))
        coEvery {
            api.fetchSceneSnapshot("https://192.168.1.50", "app-key")
        } returns listOf(remaining)
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)

        val result = repository.recallScene(
            bridgeIp = "192.168.1.50",
            appKey = "app-key",
            sceneId = "deleted-scene",
            transitionMs = 1_000
        )
        advanceUntilIdle()

        assertTrue(result.isFailure)
        assertEquals(listOf(remaining), repository.scenes.value)
        assertEquals(HueBridgeStatus.CONNECTED, repository.status.value)
    }

    @Test
    fun `sunset lookup is cached per local day and recent days are kept as history`() = runTest {
        val clock = AdjustableClock(Instant.parse("2026-12-25T12:00:00Z"))
        val today = LocalDate.of(2026, 12, 25).toEpochDay()
        val tomorrow = LocalDate.of(2026, 12, 26).toEpochDay()
        val api = mockk<HueApiClient>()
        coEvery {
            api.fetchSunsetMinutes("https://192.168.1.50", "app-key")
        } returnsMany listOf(18 * 60 + 30, 18 * 60 + 42)
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = HueRepository(
            api = api,
            dataStore = store,
            nowNanos = { 0L },
            pairingWindowMs = 60_000L,
            clock = clock
        )

        repository.ensureSunsetTime()
        repository.ensureSunsetTime()
        assertEquals(18 * 60 + 30, repository.sunsetMinutesForDay(today))
        coVerify(exactly = 1) { api.fetchSunsetMinutes("https://192.168.1.50", "app-key") }

        clock.instantMs = clock.instantMs.plusSeconds(24 * 60 * 60L)
        repository.ensureSunsetTime()
        assertEquals(18 * 60 + 42, repository.sunsetMinutesForDay(tomorrow))
        assertEquals(18 * 60 + 30, repository.sunsetMinutesForDay(today))
        coVerify(exactly = 2) { api.fetchSunsetMinutes("https://192.168.1.50", "app-key") }

        repository.clearBridge()
        assertNull(repository.sunsetMinutesForDay(today))
        assertNull(repository.sunsetMinutesForDay(tomorrow))
    }

    @Test
    fun `refresh refetches today sunset and a missing geolocation clears the stale value`() = runTest {
        val clock = AdjustableClock(Instant.parse("2026-12-25T12:00:00Z"))
        val today = LocalDate.of(2026, 12, 25).toEpochDay()
        val api = mockk<HueApiClient>()
        coEvery {
            api.fetchSunsetMinutes("https://192.168.1.50", "app-key")
        } returnsMany listOf(18 * 60 + 30, null)
        coEvery {
            api.fetchSceneSnapshot("https://192.168.1.50", "app-key")
        } returns emptyList()
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = HueRepository(
            api = api,
            dataStore = store,
            nowNanos = { 0L },
            pairingWindowMs = 60_000L,
            clock = clock
        )

        repository.ensureSunsetTime()
        assertEquals(18 * 60 + 30, repository.sunsetMinutesForDay(today))

        repository.refreshScenes()
        assertNull(repository.sunsetMinutesForDay(today))
        repository.ensureSunsetTime()

        assertNull(repository.sunsetMinutesForDay(today))
        coVerify(exactly = 2) { api.fetchSunsetMinutes("https://192.168.1.50", "app-key") }
    }

    @Test
    fun `an in-flight sunset lookup cannot restore a value after unpair`() = runTest {
        val clock = AdjustableClock(Instant.parse("2026-12-25T12:00:00Z"))
        val today = LocalDate.of(2026, 12, 25).toEpochDay()
        val gate = CompletableDeferred<Int?>()
        val api = mockk<HueApiClient>()
        coEvery { api.fetchSunsetMinutes(any(), any()) } coAnswers { gate.await() }
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = HueRepository(
            api = api,
            dataStore = store,
            nowNanos = { 0L },
            pairingWindowMs = 60_000L,
            clock = clock
        )

        val lookup = launch { repository.ensureSunsetTime() }
        runCurrent()
        repository.clearBridge()
        gate.complete(18 * 60 + 30)
        lookup.join()

        assertNull(repository.sunsetMinutesForDay(today))
    }

    private class AdjustableClock(
        var instantMs: Instant,
        private val zoneId: ZoneId = ZoneOffset.UTC
    ) : Clock() {
        override fun getZone(): ZoneId = zoneId
        override fun withZone(zone: ZoneId): Clock = AdjustableClock(instantMs, zone)
        override fun instant(): Instant = instantMs
    }

    private fun kotlinx.coroutines.test.TestScope.repository(
        api: HueApiClient,
        store: HueSettingsDataStore = mockk(relaxed = true),
        windowMs: Long
    ): HueRepository = HueRepository(
        api = api,
        dataStore = store,
        nowNanos = { testScheduler.currentTime * 1_000_000L },
        pairingWindowMs = windowMs
    )
}
