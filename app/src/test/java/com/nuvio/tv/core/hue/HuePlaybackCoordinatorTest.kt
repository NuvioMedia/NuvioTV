package com.nuvio.tv.core.hue

import com.nuvio.tv.data.local.HueSettingsDataStore
import com.nuvio.tv.data.repository.HueRepository
import com.nuvio.tv.domain.model.HueBridgeStatus
import com.nuvio.tv.domain.model.HueScene
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerSettings
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

    @Test
    fun `start pause play stop recall the scene configured for each trigger`() = runTest {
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
                RecallCall("192.168.1.50", "app-key", "scene-start", 1_500),
                RecallCall("192.168.1.50", "app-key", "scene-pause", 2_000),
                RecallCall("192.168.1.50", "app-key", "scene-play", 2_500),
                RecallCall("192.168.1.50", "app-key", "scene-stop", 3_000)
            ),
            calls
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
        assertEquals(listOf("scene-start"), calls.map { it.sceneId })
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
            listOf("scene-start", "scene-pause", "scene-stop"),
            calls.map { it.sceneId }
        )
    }

    private fun settingsWithAllTriggers() = HueSettings(
        bridgeIp = "192.168.1.50",
        appKey = "app-key",
        triggers = mapOf(
            HueTrigger.START to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-start",
                sceneName = "Movie Night",
                transitionMs = 1_500
            ),
            HueTrigger.PAUSE to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-pause",
                sceneName = "Lights Up",
                transitionMs = 2_000
            ),
            HueTrigger.PLAY to HueTriggerSettings(
                enabled = true,
                sceneId = "scene-play",
                sceneName = "Movie Night",
                transitionMs = 2_500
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
        mockk<HueSettingsDataStore>().also { store ->
            every { store.settings } returns flowOf(settings)
        }

    private fun mockRepository(
        calls: MutableList<RecallCall>,
        connectedScenes: List<HueScene>? = null
    ): HueRepository =
        mockk<HueRepository>().also { repository ->
            every { repository.status } returns MutableStateFlow(
                if (connectedScenes != null) HueBridgeStatus.CONNECTED else HueBridgeStatus.UNPAIRED
            )
            every { repository.scenes } returns MutableStateFlow(connectedScenes.orEmpty())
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
        }
}
