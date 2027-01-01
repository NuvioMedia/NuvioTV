package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.ui.util.StableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModernHeroSceneStateTest {

    @Test
    fun `vertical scroll freeze preserves stable art and preview while taking live media and fullscreen`() {
        val stable = scene(
            backdrop = "https://img/stable.jpg",
            title = "Previous Movie",
            enrichmentActive = false,
            shouldPlayTrailer = true,
            trailerFirstFrameRendered = true,
            trailerUrl = "https://video/stale-trailer.mp4",
            trailerAudioUrl = "https://video/stale-audio.mp4",
            trailerPlaybackKey = "stale-key",
            trailerMuted = false,
            fullScreenBackdrop = false
        )
        val live = scene(
            backdrop = "https://img/live.jpg",
            title = "Next Movie",
            enrichmentActive = true,
            shouldPlayTrailer = false,
            trailerFirstFrameRendered = false,
            trailerUrl = null,
            trailerAudioUrl = null,
            trailerPlaybackKey = null,
            trailerMuted = true,
            fullScreenBackdrop = true
        )

        val resolved = resolveHeroSceneState(
            currentLive = live,
            stable = stable,
            isScrolling = true,
            isRapidNav = false
        )

        assertEquals("https://img/stable.jpg", resolved.heroBackdrop)
        assertEquals(stable.preview, resolved.preview)
        assertFalse(resolved.enrichmentActive)
        assertFalse(resolved.shouldPlayTrailer)
        assertFalse(resolved.trailerFirstFrameRendered)
        assertNull(resolved.trailerUrl)
        assertNull(resolved.trailerAudioUrl)
        assertNull(resolved.trailerPlaybackKey)
        assertTrue(resolved.trailerMuted)
        assertTrue(resolved.fullScreenBackdrop)
    }

    @Test
    fun `rapid horizontal nav freeze does not replay stale collection video or trailer`() {
        val stable = scene(
            backdrop = "https://img/collection.jpg",
            title = "",
            enrichmentActive = false,
            shouldPlayTrailer = true,
            trailerFirstFrameRendered = true,
            trailerUrl = "https://video/collection-loop.mp4",
            trailerAudioUrl = "https://video/collection-audio.mp4",
            trailerPlaybackKey = "collection:1",
            trailerMuted = true,
            fullScreenBackdrop = true
        )
        val live = scene(
            backdrop = "https://img/next.jpg",
            title = "Next Item",
            enrichmentActive = true,
            shouldPlayTrailer = false,
            trailerFirstFrameRendered = false,
            trailerUrl = "https://video/next-trailer.mp4",
            trailerAudioUrl = null,
            trailerPlaybackKey = "next-key",
            trailerMuted = false,
            fullScreenBackdrop = false
        )

        val resolved = resolveHeroSceneState(
            currentLive = live,
            stable = stable,
            isScrolling = false,
            isRapidNav = true
        )

        assertEquals("https://img/collection.jpg", resolved.heroBackdrop)
        assertEquals(stable.preview, resolved.preview)
        assertFalse(resolved.enrichmentActive)
        assertFalse(resolved.shouldPlayTrailer)
        assertFalse(resolved.trailerFirstFrameRendered)
        assertEquals("https://video/next-trailer.mp4", resolved.trailerUrl)
        assertNull(resolved.trailerAudioUrl)
        assertEquals("next-key", resolved.trailerPlaybackKey)
        assertFalse(resolved.trailerMuted)
        assertFalse(resolved.fullScreenBackdrop)
    }

    @Test
    fun `normal mode returns live scene untouched`() {
        val stable = scene(backdrop = "https://img/stable.jpg", title = "Stable")
        val live = scene(backdrop = "https://img/live.jpg", title = "Live", shouldPlayTrailer = true)

        val resolved = resolveHeroSceneState(
            currentLive = live,
            stable = stable,
            isScrolling = false,
            isRapidNav = false
        )

        assertEquals(live, resolved)
    }

    @Test
    fun `scrolling with blank stable preview or rapid nav with null stable falls back to live`() {
        val live = scene(backdrop = "https://img/live.jpg", title = "Live")
        val blankStable = scene(backdrop = "https://img/stable.jpg", title = "   ")

        assertEquals(
            live,
            resolveHeroSceneState(
                currentLive = live,
                stable = blankStable,
                isScrolling = true,
                isRapidNav = false
            )
        )
        assertEquals(
            live,
            resolveHeroSceneState(
                currentLive = live,
                stable = null,
                isScrolling = false,
                isRapidNav = true
            )
        )
    }

    @Test
    fun `final collection preview with hidden title becomes stable before scrolling`() {
        val stable = scene(backdrop = "https://img/movie.jpg", title = "Movie")
        val collection = scene(backdrop = "https://img/collection.png", title = "", previewFinal = true)

        val nextStable = nextStableHeroSceneState(
            currentLive = collection,
            stable = stable,
            isScrolling = false,
            isRapidNav = false
        )

        assertEquals(collection, nextStable)
        assertEquals(
            "https://img/collection.png",
            resolveHeroSceneState(
                currentLive = collection,
                stable = nextStable,
                isScrolling = true,
                isRapidNav = false
            ).heroBackdrop
        )
    }

    @Test
    fun `blank catalog preview does not replace stable scene`() {
        val stable = scene(backdrop = "https://img/movie.jpg", title = "Movie")
        val live = scene(backdrop = "https://img/next.jpg", title = "")

        assertEquals(
            stable,
            nextStableHeroSceneState(
                currentLive = live,
                stable = stable,
                isScrolling = false,
                isRapidNav = false
            )
        )
    }

    @Test
    fun `stable scene stays during scroll and enrichment`() {
        val stable = scene(backdrop = "https://img/movie.jpg", title = "Movie")
        val live = scene(backdrop = "https://img/next.jpg", title = "Next")

        assertEquals(stable, nextStableHeroSceneState(live, stable, isScrolling = true, isRapidNav = false))
        assertEquals(
            stable,
            nextStableHeroSceneState(live.copy(enrichmentActive = true), stable, isScrolling = false, isRapidNav = false)
        )
        assertEquals(live, nextStableHeroSceneState(live, stable, isScrolling = false, isRapidNav = false))
    }

    private fun scene(
        backdrop: String? = null,
        title: String? = "Title",
        enrichmentActive: Boolean = false,
        shouldPlayTrailer: Boolean = false,
        trailerFirstFrameRendered: Boolean = false,
        trailerUrl: String? = null,
        trailerAudioUrl: String? = null,
        trailerPlaybackKey: String? = null,
        trailerMuted: Boolean = false,
        fullScreenBackdrop: Boolean = false,
        previewFinal: Boolean = false
    ) = ModernHeroSceneState(
        heroBackdrop = backdrop,
        preview = title?.let {
            HeroPreview(
                title = it,
                logo = null,
                description = null,
                contentTypeText = null,
                yearText = null,
                imdbText = null,
                genres = StableList(),
                poster = null,
                backdrop = backdrop,
                imageUrl = backdrop
            )
        },
        enrichmentActive = enrichmentActive,
        shouldPlayTrailer = shouldPlayTrailer,
        trailerFirstFrameRendered = trailerFirstFrameRendered,
        trailerUrl = trailerUrl,
        trailerAudioUrl = trailerAudioUrl,
        trailerPlaybackKey = trailerPlaybackKey,
        trailerMuted = trailerMuted,
        fullScreenBackdrop = fullScreenBackdrop,
        previewFinal = previewFinal
    )
}
