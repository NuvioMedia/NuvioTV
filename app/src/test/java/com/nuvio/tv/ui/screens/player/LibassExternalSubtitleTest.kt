package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.LibassRenderMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibassExternalSubtitleTest {

    @Test
    fun canRenderLibassExternalTrack_requiresAssHandler() {
        assertFalse(
            canRenderLibassExternalTrack(
                hasAssHandler = false,
                libassRenderMode = LibassRenderMode.OVERLAY,
                hasActiveAssVideoEffect = true,
            )
        )
    }

    @Test
    fun canRenderLibassExternalTrack_allowsOverlayWithoutVideoEffect() {
        assertTrue(
            canRenderLibassExternalTrack(
                hasAssHandler = true,
                libassRenderMode = LibassRenderMode.OVERLAY,
                hasActiveAssVideoEffect = false,
            )
        )
    }

    @Test
    fun canRenderLibassExternalTrack_requiresActiveEffectInVideoEffectMode() {
        assertFalse(
            canRenderLibassExternalTrack(
                hasAssHandler = true,
                libassRenderMode = LibassRenderMode.VIDEO_EFFECT,
                hasActiveAssVideoEffect = false,
            )
        )
        assertTrue(
            canRenderLibassExternalTrack(
                hasAssHandler = true,
                libassRenderMode = LibassRenderMode.VIDEO_EFFECT,
                hasActiveAssVideoEffect = true,
            )
        )
    }

    @Test
    fun isAssOrSsaSelected_recognizesExternalLibassTrackWithoutMediaTracksOrSidecarKey() {
        assertFalse(
            PlayerSubtitleUtils.isAssOrSsaSelected(
                tracks = null,
                sidecarKey = null,
                hasExternalLibassTrack = false,
            )
        )
        assertTrue(
            PlayerSubtitleUtils.isAssOrSsaSelected(
                tracks = null,
                sidecarKey = null,
                hasExternalLibassTrack = true,
            )
        )
    }
}
