package com.nuvio.tv.core.player

import android.view.Window
import android.view.WindowManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameRateDisplayModeRestoreTest {
    private val original = 1
    private val film = 2
    private val params = WindowManager.LayoutParams()
    private val window = mockk<Window>(relaxUnitFun = true) {
        every { attributes } returns params
    }

    @Test
    fun `exit before HDMI switches overrides the pending film mode`() {
        params.preferredDisplayModeId = film
        FrameRateUtils.requestDisplayModeIfNeeded(window, activeModeId = original, targetModeId = original)
        assertEquals(original, params.preferredDisplayModeId)
        verify(exactly = 1) { window.attributes = params }
    }

    @Test
    fun `exit after the switch requests the original mode once even while restoration is pending`() {
        params.preferredDisplayModeId = film
        repeat(2) {
            FrameRateUtils.requestDisplayModeIfNeeded(window, activeModeId = film, targetModeId = original)
        }
        assertEquals(original, params.preferredDisplayModeId)
        verify(exactly = 1) { window.attributes = params }
    }

    @Test
    fun `no request when already restored with no preference or a matching preference`() {
        for (preferred in listOf(0, original)) {
            params.preferredDisplayModeId = preferred
            FrameRateUtils.requestDisplayModeIfNeeded(window, activeModeId = original, targetModeId = original)
            assertEquals(preferred, params.preferredDisplayModeId)
        }
        verify(exactly = 0) { window.attributes = any() }
    }
}
