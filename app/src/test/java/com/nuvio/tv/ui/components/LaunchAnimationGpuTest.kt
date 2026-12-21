package com.nuvio.tv.ui.components

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LaunchAnimationGpuTest {

    private class FakeEnv(
        val values: MutableMap<String, Any> = mutableMapOf(),
        isLowRamDevice: Boolean = false,
        totalMemBytes: Long = 3L * 1024 * 1024 * 1024,
        hasActivityManager: Boolean = true
    ) {
        val context: Context = mockk()
        val preferences: SharedPreferences = mockk()
        val editor: SharedPreferences.Editor = mockk()

        init {
            every { context.applicationContext } returns context
            every { context.getSharedPreferences("launch_animation", Context.MODE_PRIVATE) } returns preferences
            every { preferences.getBoolean(any(), any()) } answers {
                values[firstArg()] as? Boolean ?: secondArg()
            }
            every { preferences.edit() } returns editor
            every { editor.putBoolean(any(), any()) } answers {
                values[firstArg()] = secondArg<Boolean>()
                editor
            }
            every { editor.commit() } returns true
            every { editor.apply() } returns Unit

            if (hasActivityManager) {
                val manager = mockk<ActivityManager>()
                every { manager.isLowRamDevice } returns isLowRamDevice
                every { manager.getMemoryInfo(any()) } answers {
                    firstArg<ActivityManager.MemoryInfo>().totalMem = totalMemBytes
                }
                every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns manager
            } else {
                every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns null
            }
        }
    }

    @Before
    fun setUp() {
        LaunchAnimationGpu.resetForTest()
    }

    @After
    fun tearDown() {
        LaunchAnimationGpu.resetForTest()
    }

    @Test
    fun `low ram device disables surface splash without querying renderer`() {
        val env = FakeEnv(isLowRamDevice = true, totalMemBytes = 4L * 1024 * 1024 * 1024)
        var rendererQueried = false

        val supported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = env.context,
            sdkInt = Build.VERSION_CODES.R,
            rendererQuery = {
                rendererQueried = true
                "Mali-G52"
            }
        )

        assertFalse(supported)
        assertFalse(rendererQueried)
    }

    @Test
    fun `device below 2_5 GiB disables surface splash without querying renderer`() {
        val env = FakeEnv(isLowRamDevice = false, totalMemBytes = 1_750L * 1024 * 1024)
        var rendererQueried = false

        val supported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = env.context,
            sdkInt = Build.VERSION_CODES.R,
            rendererQuery = {
                rendererQueried = true
                "Mali-G52"
            }
        )

        assertFalse(supported)
        assertFalse(rendererQueried)
    }

    @Test
    fun `3 GiB Mali-G52 device on API 30 enables surface splash`() {
        val env = FakeEnv(isLowRamDevice = false, totalMemBytes = 3L * 1024 * 1024 * 1024)

        val supported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = env.context,
            sdkInt = Build.VERSION_CODES.R,
            rendererQuery = { "Mali-G52" }
        )

        assertTrue(supported)
    }

    @Test
    fun `missing ActivityManager fails safe and disables surface splash`() {
        val env = FakeEnv(hasActivityManager = false)
        var rendererQueried = false

        val supported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = env.context,
            sdkInt = Build.VERSION_CODES.R,
            rendererQuery = {
                rendererQueried = true
                "Mali-G52"
            }
        )

        assertFalse(supported)
        assertFalse(rendererQueried)
    }

    @Test
    fun `API 28 and Utgard Mali GPUs disable surface splash`() {
        val env = FakeEnv(isLowRamDevice = false, totalMemBytes = 4L * 1024 * 1024 * 1024)
        var rendererQueried = false

        val api28Supported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = env.context,
            sdkInt = Build.VERSION_CODES.P,
            rendererQuery = {
                rendererQueried = true
                "Mali-G52"
            }
        )
        assertFalse(api28Supported)
        assertFalse(rendererQueried)

        val utgardSupported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = env.context,
            sdkInt = Build.VERSION_CODES.R,
            rendererQuery = { "Mali-450 MP" }
        )
        assertFalse(utgardSupported)
    }

    @Test
    fun `unfinished surface splash commits disabled flag synchronously on next launch`() {
        val values = mutableMapOf<String, Any>()
        val firstLaunch = FakeEnv(values = values)
        val sessionId = LaunchAnimationGpu.nextSessionId()

        assertTrue(LaunchAnimationGpu.markSurfaceStarted(firstLaunch.context, sessionId))
        assertEquals(true, values["surface_started"])
        verify(exactly = 1) { firstLaunch.editor.commit() }
        verify(exactly = 0) { firstLaunch.editor.apply() }

        // Simulate process abort and fresh launch with the same persisted preferences map.
        LaunchAnimationGpu.resetForTest()
        val nextLaunch = FakeEnv(values = values)
        var rendererQueried = false

        val supported = LaunchAnimationGpu.evaluateSurfaceSupported(
            context = nextLaunch.context,
            sdkInt = Build.VERSION_CODES.R,
            rendererQuery = {
                rendererQueried = true
                "Mali-G52"
            }
        )

        assertFalse(supported)
        assertFalse(rendererQueried)
        assertEquals(true, values["surface_disabled"])
        assertEquals(false, values["surface_started"])
        verify(exactly = 1) { nextLaunch.editor.commit() }
        verify(exactly = 0) { nextLaunch.editor.apply() }
    }

    @Test
    fun `delayed finish keeps sentinel armed until teardown settle runnable executes`() {
        val values = mutableMapOf<String, Any>()
        val env = FakeEnv(values = values)
        val scheduled = mutableListOf<Pair<Runnable, Long>>()
        LaunchAnimationGpu.scheduleFinish = { runnable, delayMs -> scheduled.add(runnable to delayMs) }
        LaunchAnimationGpu.runFinishIo = { runnable -> runnable.run() }

        val sessionId = LaunchAnimationGpu.nextSessionId()
        assertTrue(LaunchAnimationGpu.markSurfaceStarted(env.context, sessionId))
        assertEquals(true, values["surface_started"])

        LaunchAnimationGpu.scheduleSurfaceFinished(env.context, sessionId)

        assertEquals(1, scheduled.size)
        assertEquals(LaunchAnimationGpu.FINISH_SETTLE_DELAY_MS, scheduled.single().second)
        assertEquals(true, values["surface_started"])

        scheduled.single().first.run()

        assertEquals(false, values["surface_started"])
        verify(exactly = 2) { env.editor.commit() }
        verify(exactly = 0) { env.editor.apply() }

        LaunchAnimationGpu.resetForTest()
        val nextLaunch = FakeEnv(values = values)
        assertTrue(
            LaunchAnimationGpu.evaluateSurfaceSupported(
                context = nextLaunch.context,
                sdkInt = Build.VERSION_CODES.R,
                rendererQuery = { "Mali-G52" }
            )
        )
    }

    @Test
    fun `early dispose before arming prevents writing surface started flag`() {
        val values = mutableMapOf<String, Any>()
        val env = FakeEnv(values = values)
        val sessionId = LaunchAnimationGpu.nextSessionId()

        LaunchAnimationGpu.scheduleSurfaceFinished(env.context, sessionId)
        val armed = LaunchAnimationGpu.markSurfaceStarted(env.context, sessionId)

        assertFalse(armed)
        assertFalse(values.containsKey("surface_started"))
        verify(exactly = 0) { env.editor.commit() }
        verify(exactly = 0) { env.editor.apply() }
    }

    @Test
    fun `newer session cancels and ignores older delayed finish runnable`() {
        val values = mutableMapOf<String, Any>()
        val env = FakeEnv(values = values)
        val scheduled = mutableListOf<Runnable>()
        val cancelled = mutableListOf<Runnable>()
        LaunchAnimationGpu.scheduleFinish = { runnable, _ -> scheduled.add(runnable) }
        LaunchAnimationGpu.cancelFinish = { runnable -> cancelled.add(runnable) }
        LaunchAnimationGpu.runFinishIo = { runnable -> runnable.run() }

        val session1 = LaunchAnimationGpu.nextSessionId()
        assertTrue(LaunchAnimationGpu.markSurfaceStarted(env.context, session1))
        LaunchAnimationGpu.scheduleSurfaceFinished(env.context, session1)
        assertEquals(1, scheduled.size)
        val staleRunnable = scheduled.single()

        val session2 = LaunchAnimationGpu.nextSessionId()
        assertTrue(LaunchAnimationGpu.markSurfaceStarted(env.context, session2))
        assertEquals(listOf(staleRunnable), cancelled)

        // Even if the stale runnable still fires after being cancelled, it must not disarm session 2.
        staleRunnable.run()
        assertEquals(true, values["surface_started"])
    }

    @Test
    fun `dispose during arming commit rolls back sentinel and cancels pending finish`() {
        val values = mutableMapOf<String, Any>()
        val env = FakeEnv(values = values)
        val scheduled = mutableListOf<Runnable>()
        val cancelled = mutableListOf<Runnable>()
        LaunchAnimationGpu.scheduleFinish = { runnable, _ -> scheduled.add(runnable) }
        LaunchAnimationGpu.cancelFinish = { runnable -> cancelled.add(runnable) }

        val sessionId = LaunchAnimationGpu.nextSessionId()
        var disposedDuringFirstCommit = false
        every { env.editor.commit() } answers {
            if (!disposedDuringFirstCommit) {
                disposedDuringFirstCommit = true
                LaunchAnimationGpu.scheduleSurfaceFinished(env.context, sessionId)
            }
            true
        }

        val armed = LaunchAnimationGpu.markSurfaceStarted(env.context, sessionId)

        assertFalse(armed)
        assertEquals(false, values["surface_started"])
        assertEquals(1, scheduled.size)
        assertEquals(scheduled, cancelled)
        verify(exactly = 2) { env.editor.commit() }
        verify(exactly = 0) { env.editor.apply() }
    }
}
