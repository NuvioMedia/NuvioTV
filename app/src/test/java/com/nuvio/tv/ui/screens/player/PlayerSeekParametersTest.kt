package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerSeekParametersTest {

    @Test
    fun `seek uses the requested parameters and then restores the default`() {
        for (requested in listOf(
            SeekParameters.NEXT_SYNC,
            SeekParameters.PREVIOUS_SYNC,
            SeekParameters.CLOSEST_SYNC,
            SeekParameters.EXACT,
        )) {
            val player = RecordingPlayer()
            val controller = controllerWith(player.mock)

            controller.seekPlaybackTo(42_000L, requested)

            assertEquals(listOf(42_000L to requested), player.seeks)
            assertEquals(SeekParameters.DEFAULT, player.current)
        }
    }

    @Test
    fun `audio track change after a forward seek does not inherit NEXT_SYNC`() {
        val player = RecordingPlayer()
        every { player.mock.currentTracks } returns Tracks(listOf(audioGroup("1", "en"), audioGroup("2", "pt")))
        every { player.mock.currentPosition } returns 60_000L
        val controller = controllerWith(player.mock)
        every { controller.hasRenderedFirstFrame } returns true

        controller.seekPlaybackTo(60_000L, SeekParameters.NEXT_SYNC)
        controller.selectAudioTrack(1)

        assertEquals(
            listOf(60_000L to SeekParameters.NEXT_SYNC, 59_999L to SeekParameters.DEFAULT),
            player.seeks,
        )
    }

    /** Tracks the player's seek parameters and records which ones each seek ran with. */
    private class RecordingPlayer {
        var current: SeekParameters = SeekParameters.DEFAULT
        val seeks = mutableListOf<Pair<Long, SeekParameters>>()
        val mock: ExoPlayer = mockk(relaxed = true)

        init {
            val params = slot<SeekParameters>()
            every { mock.setSeekParameters(capture(params)) } answers { current = params.captured }
            val position = slot<Long>()
            every { mock.seekTo(capture(position)) } answers { seeks += position.captured to current }
        }
    }

    private fun audioGroup(id: String, language: String): Tracks.Group {
        val format = Format.Builder()
            .setId(id)
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setLanguage(language)
            .build()
        return Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(id == "1"))
    }

    private fun controllerWith(player: ExoPlayer): PlayerRuntimeController {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        every { controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { controller._exoPlayer } returns player
        every { controller._uiState } returns MutableStateFlow(PlayerUiState())
        return controller
    }
}
