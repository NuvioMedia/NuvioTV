package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerParentalGuideTest {
    @Test
    fun `unpaused MPV waits until playback is ready to show warnings`() {
        val state = MutableStateFlow(
            PlayerUiState(
                isPlaying = true,
                isBuffering = true,
                parentalWarnings = listOf(ParentalWarning("Violence", "Moderate"))
            )
        )
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller._uiState } returns state
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.MVP_PLAYER
        every { controller.hasRenderedFirstFrame } returns false

        controller.tryShowParentalGuide()

        assertFalse(state.value.showParentalGuide)
        assertFalse(state.value.parentalGuideHasShown)

        every { controller.hasRenderedFirstFrame } returns true

        controller.tryShowParentalGuide()

        assertFalse(state.value.showParentalGuide)

        state.value = state.value.copy(isBuffering = false)
        controller.tryShowParentalGuide()

        assertTrue(state.value.showParentalGuide)
        assertTrue(state.value.parentalGuideHasShown)

        state.value = state.value.copy(showParentalGuide = false)
        controller.tryShowParentalGuide()

        assertFalse(state.value.showParentalGuide)
    }

    @Test
    fun `ExoPlayer can show warnings as soon as playback starts`() {
        val state = MutableStateFlow(
            PlayerUiState(
                isPlaying = true,
                parentalWarnings = listOf(ParentalWarning("Violence", "Moderate"))
            )
        )
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller._uiState } returns state
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller.hasRenderedFirstFrame } returns false

        controller.tryShowParentalGuide()

        assertTrue(state.value.showParentalGuide)
    }
}
