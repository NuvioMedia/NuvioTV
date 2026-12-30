package com.nuvio.tv.ui.components

import android.app.ApplicationExitInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchAnimationGpuTest {

    @Test
    fun `native aborts and segfaults count as a splash crash`() {
        assertTrue(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_CRASH_NATIVE, 6))
        assertTrue(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_SIGNALED, 6))
        assertTrue(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_SIGNALED, 11))
    }

    @Test
    fun `kills by the user or the system do not count as a splash crash`() {
        assertFalse(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_SIGNALED, 9))
        assertFalse(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_LOW_MEMORY, 0))
        assertFalse(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_USER_REQUESTED, 0))
        assertFalse(LaunchAnimationGpu.isNativeCrash(ApplicationExitInfo.REASON_CRASH, 0))
    }
}
