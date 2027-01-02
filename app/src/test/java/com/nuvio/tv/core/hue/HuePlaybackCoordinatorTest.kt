package com.nuvio.tv.core.hue

import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.repository.HueRepository
import com.nuvio.tv.domain.model.HueArea
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HuePlaybackContext
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerAction
import com.nuvio.tv.domain.model.HueTriggerSettings
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HuePlaybackCoordinatorTest {

    private data class RecallCall(
        val bridgeIp: String,
        val appKey: String,
        val sceneId: String,
        val transitionMs: Int
    )

    private data class TurnOffCall(
        val bridgeIp: String,
        val appKey: String,
        val groupedLightId: String,
        val transitionMs: Int
    )

    @Test
    fun `play pause resume stop recall the scene configured for each trigger`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val dataStore = mockDataStore(settingsWithAllTriggers())
        val repository = mockRepository(calls)
        val coordinator = HuePlaybackCoordinator(
            repository = repository,
            dataStore = dataStore,
            dispatcher = StandardTestDispatcher(testScheduler)
        )

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        advanceUntilIdle()
        coordinator.onPlayerPause("movie\u0000tt1")
        advanceUntilIdle()
        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        advanceUntilIdle()
        coordinator.onPlayerStop("movie\u0000tt1")
        advanceUntilIdle()

        assertEquals(
            listOf(
                RecallCall("192.168.1.50", "app-key", "scene-play", 2_500),
                RecallCall("192.168.1.50", "app-key", "scene-pause", 2_000),
                RecallCall("192.168.1.50", "app-key", "scene-play", 2_500),
                RecallCall("192.168.1.50", "app-key", "scene-stop", 3_000)
            ),
            calls
        )
    }

    @Test
    fun `credits trigger recalls its scene only while playing the active title`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(settingsWithAllTriggers()),
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerCredits("movie\u0000tt1", context)
        advanceUntilIdle()
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        advanceUntilIdle()
        coordinator.onPlayerCredits("movie\u0000other", context)
        advanceUntilIdle()
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerCredits("movie\u0000tt1", context)
        advanceUntilIdle()
        assertEquals(
            listOf(
                RecallCall("192.168.1.50", "app-key", "scene-play", 2_500),
                RecallCall("192.168.1.50", "app-key", "scene-credits", 4_000)
            ),
            calls
        )

        coordinator.onPlayerPause("movie\u0000tt1", context)
        advanceUntilIdle()
        coordinator.onPlayerCredits("movie\u0000tt1", context)
        advanceUntilIdle()
        assertEquals(
            listOf("scene-play", "scene-credits", "scene-pause"),
            calls.map { it.sceneId }
        )

        coordinator.onPlayerStop("movie\u0000tt1")
        advanceUntilIdle()
        assertEquals(
            listOf("scene-play", "scene-credits", "scene-pause", "scene-stop"),
            calls.map { it.sceneId }
        )
    }

    @Test
    fun `a start before the first frame recalls nothing until the frame arrives`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(settingsWithAllTriggers()),
            dispatcher = StandardTestDispatcher(testScheduler)
        )

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = false)
        advanceUntilIdle()
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onPlayerFirstFrame("movie\u0000tt1")
        advanceUntilIdle()
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })
    }

    @Test
    fun `disabled triggers and unpaired bridges make no bridge calls`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val disabled = HueSettings(
            bridgeIp = "192.168.1.50",
            appKey = "app-key",
            triggers = HueTrigger.entries.associateWith {
                HueTriggerSettings(enabled = false, sceneId = "scene-$it", sceneName = "$it")
            }
        )
        val disabledCoordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(disabled),
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        disabledCoordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        advanceUntilIdle()
        assertEquals(emptyList<RecallCall>(), calls)

        val unpairedCoordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(settingsWithAllTriggers().copy(bridgeIp = "", appKey = "")),
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        unpairedCoordinator.onPlayerStart("movie\u0000tt2", firstFrameReady = true)
        advanceUntilIdle()
        assertEquals(emptyList<RecallCall>(), calls)
    }

    @Test
    fun `a throttled bridge still applies the latest playback state`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(settingsWithAllTriggers()),
            dispatcher = StandardTestDispatcher(testScheduler)
        )

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        coordinator.onPlayerPause("movie\u0000tt1")
        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        advanceUntilIdle()

        assertEquals(listOf("scene-play"), calls.map { it.sceneId })
    }

    @Test
    fun `a deleted scene is skipped once the connected bridge scene list no longer contains it`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(
                calls = calls,
                connectedScenes = listOf(HueScene("other-scene", "Other", "Living Room"))
            ),
            dataStore = mockDataStore(settingsWithAllTriggers()),
            dispatcher = StandardTestDispatcher(testScheduler)
        )

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        advanceUntilIdle()

        assertEquals(emptyList<RecallCall>(), calls)
    }

    @Test
    fun `a stop after pause recalls the stop scene once`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(settingsWithAllTriggers()),
            dispatcher = StandardTestDispatcher(testScheduler)
        )

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true)
        advanceUntilIdle()
        coordinator.onPlayerPause("movie\u0000tt1")
        advanceUntilIdle()
        coordinator.onPlayerStop("movie\u0000tt1")
        advanceUntilIdle()
        coordinator.onPlayerStop("movie\u0000tt1")
        advanceUntilIdle()

        assertEquals(
            listOf("scene-play", "scene-pause", "scene-stop"),
            calls.map { it.sceneId }
        )
    }

    @Test
    fun `fixed schedule gates recalls and activates current playback when the window opens`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 59))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.FIXED,
                        startMinutes = 18 * 60,
                        endMinutes = 22 * 60,
                        activateDuringPlayback = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        clock.instantMs = utcMillis(2026, 12, 25, 18, 0)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerPause("movie\u0000tt1", context)
        runCurrent()
        assertEquals(listOf("scene-play", "scene-pause"), calls.map { it.sceneId })

        clock.instantMs = utcMillis(2026, 12, 25, 22, 0)
        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(listOf("scene-play", "scene-pause"), calls.map { it.sceneId })

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
        // This playback already recalled a scene, so stopping restores the room even though
        // the active window has closed.
        assertEquals(
            listOf("scene-play", "scene-pause", "scene-stop"),
            calls.map { it.sceneId }
        )
    }

    @Test
    fun `sunset schedule uses the bridge sunset plus offset before activating`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 18, 29))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls, sunsetMinutes = 19 * 60),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.SUNSET,
                        morningMinutes = 8 * 60,
                        sunsetOffsetMinutes = -30,
                        activateDuringPlayback = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("series", durationMs = 50 * 60_000L)

        coordinator.onPlayerStart("series\u0000tt2", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        clock.instantMs = utcMillis(2026, 12, 25, 18, 30)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerStop("series\u0000tt2")
        runCurrent()
        assertEquals(listOf("scene-play", "scene-stop"), calls.map { it.sceneId })
    }

    @Test
    fun `sunset window after midnight uses yesterday's sunset for the active tail`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 26, 0, 20))
        val yesterday = LocalDate.of(2026, 12, 25).toEpochDay()
        val today = LocalDate.of(2026, 12, 26).toEpochDay()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(
                calls = calls,
                sunsetByDay = mapOf(
                    yesterday to 23 * 60 + 45,
                    today to 23 * 60 + 55
                )
            ),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.SUNSET,
                        morningMinutes = 8 * 60,
                        sunsetOffsetMinutes = 30,
                        activateDuringPlayback = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        // Yesterday's 23:45 sunset + 30 min opens at 00:15; today's 23:55 sunset would wrongly
        // place the opening at 00:25 and suppress this Start.
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
        assertEquals(listOf("scene-play", "scene-stop"), calls.map { it.sceneId })
    }

    @Test
    fun `paused playback activates the pause scene when the window opens`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 59))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.FIXED,
                        startMinutes = 18 * 60,
                        endMinutes = 22 * 60,
                        activateDuringPlayback = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        coordinator.onPlayerPause("movie\u0000tt1", context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        clock.instantMs = utcMillis(2026, 12, 25, 18, 0)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(listOf("scene-pause"), calls.map { it.sceneId })

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
        assertEquals(listOf("scene-pause", "scene-stop"), calls.map { it.sceneId })
    }

    @Test
    fun `activate during playback disabled only applies triggers after the window opens`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 59))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.FIXED,
                        startMinutes = 18 * 60,
                        endMinutes = 22 * 60,
                        activateDuringPlayback = false
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        clock.instantMs = utcMillis(2026, 12, 25, 18, 0)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onPlayerPause("movie\u0000tt1", context)
        runCurrent()
        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
        assertEquals(listOf("scene-pause", "scene-stop"), calls.map { it.sceneId })
    }

    @Test
    fun `unrelated Hue settings writes do not consume an opening window transition`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 59))
        val initial = settingsWithAllTriggers().copy(
            schedule = HueScheduleSettings(
                mode = HueScheduleMode.FIXED,
                startMinutes = 18 * 60,
                endMinutes = 22 * 60,
                activateDuringPlayback = true
            )
        )
        val settingsFlow = MutableStateFlow(initial)
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(settingsFlow),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        clock.instantMs = utcMillis(2026, 12, 25, 18, 0)
        // A trigger-only write emits new settings while the window is open but did not change
        // the schedule; the watcher must keep its inactive -> active edge.
        settingsFlow.value = initial.copy(
            triggers = initial.triggers + (
                HueTrigger.PLAY to initial.trigger(HueTrigger.PLAY).copy(transitionMs = 1_700)
            )
        )
        runCurrent()
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })
        assertEquals(1_700, calls.first().transitionMs)

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
    }

    @Test
    fun `media type switches and minimum length filter scene recalls`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    media = HueMediaSettings(
                        moviesEnabled = false,
                        showsEnabled = true,
                        otherEnabled = false,
                        minDurationMinutes = 20
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        val longMovie = HuePlaybackContext("movie", durationMs = 90 * 60_000L)
        val shortShow = HuePlaybackContext("series", durationMs = 10 * 60_000L)
        val longShow = HuePlaybackContext("series", durationMs = 45 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = longMovie)
        advanceUntilIdle()
        coordinator.onPlayerStop("movie\u0000tt1")
        advanceUntilIdle()
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onPlayerStart("series\u0000tt2", firstFrameReady = true, context = shortShow)
        advanceUntilIdle()
        coordinator.onPlayerStop("series\u0000tt2")
        advanceUntilIdle()
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onPlayerStart("series\u0000tt3", firstFrameReady = true, context = longShow)
        advanceUntilIdle()
        coordinator.onPlayerStop("series\u0000tt3")
        advanceUntilIdle()
        assertEquals(listOf("scene-play", "scene-stop"), calls.map { it.sceneId })
    }

    @Test
    fun `a stop is blocked outside the window when this playback never applied a scene`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 0))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.FIXED,
                        startMinutes = 18 * 60,
                        endMinutes = 22 * 60,
                        activateDuringPlayback = false
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        // Started before the window; no scene was applied for this playback.
        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        clock.instantMs = utcMillis(2026, 12, 25, 22, 0)
        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)
    }

    @Test
    fun `the schedule watcher is suspended while the app is in the background`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 59))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.FIXED,
                        startMinutes = 18 * 60,
                        endMinutes = 22 * 60,
                        activateDuringPlayback = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        coordinator.onPlayerPause("movie\u0000tt1", context)
        runCurrent()
        coordinator.onAppBackground()

        clock.instantMs = utcMillis(2026, 12, 25, 18, 0)
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onAppForeground()
        advanceTimeBy(60_000L)
        runCurrent()
        // Returning to the app must not recall a Pause/Start scene on its own.
        assertEquals(emptyList<RecallCall>(), calls)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
        assertEquals(listOf("scene-play", "scene-stop"), calls.map { it.sceneId })
    }

    @Test
    fun `a settings read failure stops the watcher without crashing playback`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val failingSettings = flow<HueSettings> { throw IOException("disk error") }
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls),
            dataStore = mockDataStore(failingSettings),
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        advanceUntilIdle()

        assertEquals(emptyList<RecallCall>(), calls)
    }

    @Test
    fun `sunset schedule falls back to the most recent cached day while today is unavailable`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 16, 40))
        val yesterday = LocalDate.of(2026, 12, 24).toEpochDay()
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(
                calls = calls,
                sunsetByDay = mapOf(yesterday to 16 * 60 + 40)
            ),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.SUNSET,
                        morningMinutes = 8 * 60,
                        sunsetOffsetMinutes = -30,
                        activateDuringPlayback = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()

        // Today's 16:40 sunset is missing, so yesterday's 16:40 is used (-30 -> 16:10).
        // Jumping to the 19:00 fallback would suppress this Start.
        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
    }

    @Test
    fun `skip window when a scene light is on allows recall outside the schedule`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 0))
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls, sceneLightOn = true),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = HueScheduleSettings(
                        mode = HueScheduleMode.FIXED,
                        startMinutes = 18 * 60,
                        endMinutes = 22 * 60,
                        skipWindowWhenLightOn = true
                    )
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()

        assertEquals(listOf("scene-play"), calls.map { it.sceneId })

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
    }

    @Test
    fun `skip window still respects media filters and requires a light to be on`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 0))
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.FIXED,
            startMinutes = 18 * 60,
            endMinutes = 22 * 60,
            skipWindowWhenLightOn = true
        )
        val filteredCoordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls, sceneLightOn = true),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(
                    schedule = schedule,
                    media = HueMediaSettings(moviesEnabled = false)
                )
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)
        filteredCoordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)
        filteredCoordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()

        val darkCoordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls, sceneLightOn = false),
            dataStore = mockDataStore(settingsWithAllTriggers().copy(schedule = schedule)),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        darkCoordinator.onPlayerStart("movie\u0000tt2", firstFrameReady = true, context = context)
        runCurrent()
        assertEquals(emptyList<RecallCall>(), calls)
        darkCoordinator.onPlayerStop("movie\u0000tt2")
        runCurrent()
    }

    @Test
    fun `turn off room action uses the grouped light with the trigger transition`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val turnOffCalls = mutableListOf<TurnOffCall>()
        val triggers = settingsWithAllTriggers().triggers + (
            HueTrigger.PLAY to HueTriggerSettings(
                enabled = true,
                action = HueTriggerAction.TURN_OFF,
                targetGroupId = "gl-living",
                targetGroupName = "Living room",
                transitionMs = 5_000
            )
        )
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(calls, turnOffCalls = turnOffCalls),
            dataStore = mockDataStore(settingsWithAllTriggers().copy(triggers = triggers)),
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()

        assertEquals(
            listOf(TurnOffCall("192.168.1.50", "app-key", "gl-living", 5_000)),
            turnOffCalls
        )
        assertEquals(emptyList<RecallCall>(), calls)
    }

    @Test
    fun `skip window for turn off checks the grouped light state`() = runTest {
        val calls = mutableListOf<RecallCall>()
        val turnOffCalls = mutableListOf<TurnOffCall>()
        val clock = MutableHueClock(utcMillis(2026, 12, 25, 17, 0))
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.FIXED,
            startMinutes = 18 * 60,
            endMinutes = 22 * 60,
            skipWindowWhenLightOn = true
        )
        val triggers = settingsWithAllTriggers().triggers + (
            HueTrigger.PLAY to HueTriggerSettings(
                enabled = true,
                action = HueTriggerAction.TURN_OFF,
                targetGroupId = "gl-living",
                targetGroupName = "Living room",
                transitionMs = 4_000
            )
        )
        val coordinator = HuePlaybackCoordinator(
            repository = mockRepository(
                calls,
                turnOffCalls = turnOffCalls,
                groupOn = true,
                areas = listOf(HueArea("room-1", "Living room", "gl-living", "room"))
            ),
            dataStore = mockDataStore(
                settingsWithAllTriggers().copy(triggers = triggers, schedule = schedule)
            ),
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
            schedulePollMs = 60_000L
        )
        val context = HuePlaybackContext("movie", durationMs = 90 * 60_000L)

        coordinator.onPlayerStart("movie\u0000tt1", firstFrameReady = true, context = context)
        runCurrent()

        assertEquals(
            listOf(TurnOffCall("192.168.1.50", "app-key", "gl-living", 4_000)),
            turnOffCalls
        )

        coordinator.onPlayerStop("movie\u0000tt1")
        runCurrent()
    }

    private class MutableHueClock(
        var instantMs: Long,
        private val zoneId: ZoneId = ZoneOffset.UTC
    ) : Clock() {
        override fun getZone(): ZoneId = zoneId
        override fun withZone(zone: ZoneId): Clock = MutableHueClock(instantMs, zone)
        override fun instant(): Instant = Instant.ofEpochMilli(instantMs)
        override fun millis(): Long = instantMs
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun settingsWithAllTriggers() = HueSettings(
        bridgeIp = "192.168.1.50",
        appKey = "app-key",
        triggers = mapOf(
            HueTrigger.PLAY to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-play",
                sceneName = "Movie Night",
                transitionMs = 2_500
            ),
            HueTrigger.PAUSE to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-pause",
                sceneName = "Lights Up",
                transitionMs = 2_000
            ),
            HueTrigger.CREDITS to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-credits",
                sceneName = "Credits",
                transitionMs = 4_000
            ),
            HueTrigger.STOP to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-stop",
                sceneName = "House Lights",
                transitionMs = 3_000
            )
        )
    )

    private fun mockDataStore(settings: HueSettings): HueSettingsDataStore =
        mockDataStore(flowOf(settings))

    private fun mockDataStore(settingsFlow: Flow<HueSettings>): HueSettingsDataStore =
        mockk<HueSettingsDataStore>().also { store ->
            every { store.settings } returns settingsFlow
        }

    private fun mockRepository(
        calls: MutableList<RecallCall>,
        connectedScenes: List<HueScene>? = null,
        areas: List<HueArea> = emptyList(),
        sunsetMinutes: Int? = null,
        sunsetByDay: Map<Long, Int> = emptyMap(),
        sceneLightOn: Boolean = false,
        groupOn: Boolean = false,
        turnOffCalls: MutableList<TurnOffCall> = mutableListOf()
    ): HueRepository =
        mockk<HueRepository>().also { repository ->
            every { repository.status } returns MutableStateFlow(
                if (connectedScenes != null) HueBridgeStatus.CONNECTED else HueBridgeStatus.UNPAIRED
            )
            every { repository.scenes } returns MutableStateFlow(connectedScenes.orEmpty())
            every { repository.areas } returns MutableStateFlow(areas)
            every { repository.sunsetMinutesForDay(any()) } answers {
                sunsetByDay[firstArg()] ?: sunsetMinutes
            }
            every { repository.latestSunsetMinutes(any()) } answers {
                val day = firstArg<Long>()
                sunsetByDay.filterKeys { it <= day }.maxByOrNull { it.key }?.value ?: sunsetMinutes
            }
            coEvery { repository.ensureSunsetTime() } returns Unit
            coEvery { repository.isSceneLightOn(any(), any(), any()) } returns sceneLightOn
            coEvery { repository.isGroupOn(any(), any(), any()) } returns groupOn
            coEvery {
                repository.recallScene(any(), any(), any(), any())
            } answers {
                calls += RecallCall(
                    bridgeIp = arg<String>(0),
                    appKey = arg<String>(1),
                    sceneId = arg<String>(2),
                    transitionMs = arg<Int>(3)
                )
                Result.success(Unit)
            }
            coEvery {
                repository.turnOffGroup(any(), any(), any(), any())
            } answers {
                turnOffCalls += TurnOffCall(
                    bridgeIp = arg<String>(0),
                    appKey = arg<String>(1),
                    groupedLightId = arg<String>(2),
                    transitionMs = arg<Int>(3)
                )
                Result.success(Unit)
            }
        }
}
