package com.nuvio.tv.data.repository

import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.remote.api.HueApiClient
import com.nuvio.tv.data.remote.api.HueApiException
import com.nuvio.tv.data.remote.api.HuePairAttempt
import com.nuvio.tv.domain.model.HueArea
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueSnapshot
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
        val area = HueArea(id = "room-1", name = "Living Room", groupedLightId = "gl-room-1", type = "room")
        val api = mockk<HueApiClient>()
        coEvery { api.pair("https://192.168.1.50") } returnsMany listOf(
            HuePairAttempt.LinkButtonNotPressed,
            HuePairAttempt.Paired("app-key")
        )
        coEvery {
            api.fetchSnapshot("https://192.168.1.50", "app-key")
        } returns HueSnapshot(scenes = listOf(scene), areas = listOf(area))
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
        assertEquals(listOf(area), repository.areas.value)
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
        coEvery { api.fetchSnapshot(any(), any()) } coAnswers {
            gate.await()
            HueSnapshot(
                scenes = listOf(HueScene(id = "stale", name = "Stale scene", areaName = "Living Room")),
                areas = listOf(HueArea(id = "room-1", name = "Living Room", groupedLightId = "gl-room-1"))
            )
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
        assertTrue(repository.areas.value.isEmpty())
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
            api.fetchSnapshot("https://192.168.1.50", "app-key")
        } returns HueSnapshot(listOf(remaining))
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
            api.fetchSnapshot("https://192.168.1.50", "app-key")
        } returns HueSnapshot(emptyList())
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

    @Test
    fun `a pairing network error is retried within the same window`() = runTest {
        val scene = HueScene(id = "scene-1", name = "Movie Night", areaName = "Living Room")
        var attempts = 0
        val api = mockk<HueApiClient>()
        coEvery { api.pair("https://192.168.1.50") } coAnswers {
            attempts++
            if (attempts == 1) {
                throw HueApiException(null, emptyList(), java.io.IOException("connection reset"))
            }
            HuePairAttempt.Paired("app-key")
        }
        coEvery {
            api.fetchSnapshot("https://192.168.1.50", "app-key")
        } returns HueSnapshot(listOf(scene))
        val store = mockk<HueSettingsDataStore>(relaxed = true)
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)

        val result = repository.pair("192.168.1.50") {}

        assertTrue(result.isSuccess)
        assertEquals(2, attempts)
        coVerify(exactly = 1) { store.saveBridge("192.168.1.50", "app-key") }
        assertEquals(listOf(scene), repository.scenes.value)
    }

    @Test
    fun `a 403 response marks the bridge as needing re-pairing`() = runTest {
        val api = mockk<HueApiClient>()
        coEvery {
            api.fetchSnapshot("https://192.168.1.50", "app-key")
        } throws HueApiException(403, listOf("forbidden"))
        coEvery {
            api.recallScene(
                baseUrl = "https://192.168.1.50",
                appKey = "app-key",
                sceneId = "scene-1",
                durationMs = 1_000
            )
        } throws HueApiException(403, listOf("forbidden"))
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)

        repository.refreshScenes()
        assertEquals(HueBridgeStatus.UNAUTHORIZED, repository.status.value)

        repository.clearBridge()
        repository.refreshScenes()
        assertTrue(repository.recallScene("192.168.1.50", "app-key", "scene-1", 1_000).isFailure)
        assertEquals(HueBridgeStatus.UNAUTHORIZED, repository.status.value)
    }

    @Test
    fun `light state helpers check scene targets and grouped lights`() = runTest {
        val scene = HueScene(
            id = "scene-1",
            name = "Movie Night",
            areaName = "Living Room",
            targetLightIds = listOf("light-1", "light-2")
        )
        val area = HueArea(
            id = "room-1",
            name = "Living Room",
            groupedLightId = "gl-room-1",
            type = "room"
        )
        val api = mockk<HueApiClient>()
        coEvery {
            api.fetchSnapshot("https://192.168.1.50", "app-key")
        } returns HueSnapshot(scenes = listOf(scene), areas = listOf(area))
        coEvery {
            api.fetchLightOnStates("https://192.168.1.50", "app-key")
        } returns mapOf("light-1" to false, "light-2" to true)
        coEvery {
            api.fetchGroupedLightOn("https://192.168.1.50", "app-key", "gl-room-1")
        } returns true
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)
        repository.refreshScenes()

        assertTrue(repository.isSceneLightOn("192.168.1.50", "app-key", "scene-1"))
        assertTrue(repository.isGroupOn("192.168.1.50", "app-key", "gl-room-1"))
        assertFalse(repository.isSceneLightOn("192.168.1.50", "app-key", "missing"))
    }

    @Test
    fun `turn off group clamps the fade and maps 403 to unauthorized`() = runTest {
        var calls = 0
        val api = mockk<HueApiClient>()
        coEvery {
            api.turnOffGroup("https://192.168.1.50", "app-key", "gl-living", 60_000)
        } coAnswers {
            calls++
            if (calls == 2) throw HueApiException(403, listOf("forbidden"))
        }
        val store = mockk<HueSettingsDataStore>()
        every { store.settings } returns flowOf(
            HueSettings(bridgeIp = "192.168.1.50", appKey = "app-key")
        )
        val repository = repository(api = api, store = store, windowMs = 60_000L)

        assertTrue(
            repository.turnOffGroup("192.168.1.50", "app-key", "gl-living", 99_000).isSuccess
        )
        assertTrue(
            repository.turnOffGroup("192.168.1.50", "app-key", "gl-living", 99_000).isFailure
        )
        assertEquals(HueBridgeStatus.UNAUTHORIZED, repository.status.value)
        coVerify(exactly = 2) {
            api.turnOffGroup("https://192.168.1.50", "app-key", "gl-living", 60_000)
        }
    }

    @Test
    fun `sunset network failures retry with backoff and keep previous days for fallback`() = runTest {
        val clock = AdjustableClock(Instant.parse("2026-12-24T12:00:00Z"))
        val firstDay = LocalDate.of(2026, 12, 24).toEpochDay()
        val secondDay = LocalDate.of(2026, 12, 25).toEpochDay()
        var calls = 0
        val api = mockk<HueApiClient>()
        coEvery {
            api.fetchSunsetMinutes("https://192.168.1.50", "app-key")
        } coAnswers {
            calls++
            when (calls) {
                1 -> 16 * 60 + 40
                2 -> throw HueApiException(null, emptyList(), java.io.IOException("timeout"))
                else -> 16 * 60 + 50
            }
        }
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
        assertEquals(16 * 60 + 40, repository.sunsetMinutesForDay(firstDay))

        clock.instantMs = Instant.parse("2026-12-25T16:30:00Z")
        repository.ensureSunsetTime()
        assertNull(repository.sunsetMinutesForDay(secondDay))
        assertEquals(16 * 60 + 40, repository.latestSunsetMinutes(secondDay))
        coVerify(exactly = 2) { api.fetchSunsetMinutes("https://192.168.1.50", "app-key") }

        // Before the backoff expires the failed lookup is not retried on every poll.
        repository.ensureSunsetTime()
        coVerify(exactly = 2) { api.fetchSunsetMinutes("https://192.168.1.50", "app-key") }

        clock.instantMs = clock.instantMs.plusSeconds(15)
        repository.ensureSunsetTime()
        assertEquals(16 * 60 + 50, repository.sunsetMinutesForDay(secondDay))
        coVerify(exactly = 3) { api.fetchSunsetMinutes("https://192.168.1.50", "app-key") }
    }

    @Test
    fun `bridge addresses normalize legacy http ports and IPv6 literals`() {
        assertEquals("192.168.1.2", normalizeHueBridgeAddress("http://192.168.1.2"))
        assertEquals("192.168.1.2", normalizeHueBridgeAddress("https://192.168.1.2:443/"))
        assertEquals("192.168.1.2:8080", normalizeHueBridgeAddress("http://192.168.1.2:8080/path"))
        assertEquals("192.168.1.2", normalizeHueBridgeAddress("  http://192.168.1.2:80/  "))
        assertEquals("[fe80::1]", normalizeHueBridgeAddress("https://[fe80::1]/"))
        assertEquals("[fe80::1]:8080", normalizeHueBridgeAddress("http://[fe80::1]:8080/x"))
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
        pairingWindowMs = windowMs,
        refreshDispatcher = StandardTestDispatcher(testScheduler)
    )
}
