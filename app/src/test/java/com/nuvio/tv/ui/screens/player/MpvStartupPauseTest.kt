package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MpvStartupPauseTest {
    @Test
    fun `a surface attached in the background starts paused`() = runTest {
        val view = mockk<NuvioMpvSurfaceView>(relaxed = true)
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller.scope } returns backgroundScope
        every { controller._uiState } returns MutableStateFlow(PlayerUiState())
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.MVP_PLAYER
        every { controller.currentStreamUrl } returns "https://example.test/video"
        every { controller.mpvMediaLoadPrepared } returns true
        every { controller.isInBackground } returns true

        controller.attachMpvView(view)

        verify(exactly = 1) { view.setPaused(true) }
    }
}
