package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.LibassRenderMode
import org.junit.Assert.assertEquals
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

    @Test
    fun resolveSubtitleTimingRefreshAction_skipsMedia3BounceForExternalLibassTrack() {
        assertEquals(
            SubtitleTimingRefreshAction.NONE,
            resolveSubtitleTimingRefreshAction(
                isMpvEngine = true,
                hasSelectedSubtitle = true,
                isSidecarAddonActive = false,
                isExternalLibassActive = true,
            ),
        )
        assertEquals(
            SubtitleTimingRefreshAction.NONE,
            resolveSubtitleTimingRefreshAction(
                isMpvEngine = false,
                hasSelectedSubtitle = false,
                isSidecarAddonActive = false,
                isExternalLibassActive = false,
            ),
        )
        assertEquals(
            SubtitleTimingRefreshAction.REPAINT_SIDECAR,
            resolveSubtitleTimingRefreshAction(
                isMpvEngine = false,
                hasSelectedSubtitle = true,
                isSidecarAddonActive = true,
                isExternalLibassActive = false,
            ),
        )
        assertEquals(
            SubtitleTimingRefreshAction.INVALIDATE_LIBASS_OVERLAY,
            resolveSubtitleTimingRefreshAction(
                isMpvEngine = false,
                hasSelectedSubtitle = true,
                isSidecarAddonActive = false,
                isExternalLibassActive = true,
            ),
        )
        assertEquals(
            SubtitleTimingRefreshAction.BOUNCE_MEDIA3_TEXT_TRACKS,
            resolveSubtitleTimingRefreshAction(
                isMpvEngine = false,
                hasSelectedSubtitle = true,
                isSidecarAddonActive = false,
                isExternalLibassActive = false,
            ),
        )
    }
}
