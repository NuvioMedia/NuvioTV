package com.nuvio.tv.ui.screens.player.autosync

import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.PlayerUiState
import com.nuvio.tv.ui.screens.player.subtitleSyncMediaKey
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoSyncResumeTest {
    private val body = (0 until 60).joinToString("\n\n") { i ->
        val minute = i.toString().padStart(2, '0')
        "${i + 1}\n00:$minute:01,000 --> 00:$minute:03,000\nHello there $i"
    }

    @AfterTest
    fun clearCache() = AutomaticSubtitleSync.clearCachesForTests()

    @Test
    fun startupWithAlternativesReusesOnlyVerifiedTimingForTheSameFileOnResume() = runBlocking {
        val proposal = AutoSyncProgressiveTestFixtures.proposal("sub.srt", 1, body = body)
        val offered = mutableListOf<AutoSyncProgressiveProposal>()
        suspend fun search(resume: Boolean, media: String = "file", text: String = body, url: String = "sub.srt") =
            AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = "unavailable",
                mediaKey = media,
                resuming = resume,
                selectedSubtitleUrl = url,
                selectedSubtitleHeaders = emptyMap(),
                selectedSubtitleBodyDeferred = CompletableDeferred(text),
                preferredLanguage = "en",
                alternativeSubtitlesProvider = { emptyList() },
                allowLiveReference = false,
                onProposal = { offered.add(it) },
            )

        AutomaticSubtitleSync.recordAppliedTimeline("file", proposal.copy(partial = true))
        AutomaticSubtitleSync.recordAppliedTimeline("file", proposal.copy(sampledReference = true))
        assertNull(search(true))
        AutomaticSubtitleSync.recordAppliedTimeline("file", proposal)
        assertNull(search(false))
        assertNull(search(true, media = "other cut"))
        assertNull(search(true, text = body.replace("Hello", "Goodbye")))
        assertTrue(offered.isEmpty())
        val renewed = "sub.srt?renewed"
        assertEquals(true, search(true, url = renewed)?.reused)
        assertEquals(renewed, offered.single().subtitleUrl)
        assertEquals(AutoSyncSubtitleKey.of(renewed), offered.single().candidateKey)
        assertTrue(offered.single().reused)
        assertEquals(proposal.timeline, offered.single().timeline)
    }

    @Test
    fun renewedLinksRequireFileIdentityAndKeepEpisodesSeparate() {
        val runtime = mockk<PlayerRuntimeController>(relaxed = true)
        val state = MutableStateFlow(PlayerUiState())
        every { runtime._uiState } returns state
        every { runtime.currentStreamBluray } returns null
        every { runtime.discTitlePlaylists } returns emptyMap()
        every { runtime.currentVideoId } returns "series"
        every { runtime.currentSeason } returns 1
        every { runtime.currentEpisode } returns 1
        every { runtime.currentVideoHash } returns null
        every { runtime.currentStreamUrl } returns "a"
        val first = runtime.subtitleSyncMediaKey()
        every { runtime.currentStreamUrl } returns "b"
        assertNotEquals(first, runtime.subtitleSyncMediaKey())

        every { runtime.currentVideoHash } returns "abcdef0123456789"
        every { runtime.currentVideoSize } returns 1_000_000L
        val file = runtime.subtitleSyncMediaKey()
        every { runtime.currentStreamUrl } returns "c"
        assertEquals(file, runtime.subtitleSyncMediaKey())
        every { runtime.currentEpisode } returns 2
        assertNotEquals(file, runtime.subtitleSyncMediaKey())
        every { runtime.currentEpisode } returns 1
        every { runtime.currentVideoSize } returns 2_000_000L
        assertNotEquals(file, runtime.subtitleSyncMediaKey())

        every { runtime.currentVideoHash } returns null
        state.value = PlayerUiState(currentStreamInfoHash = "a".repeat(40), currentStreamUrl = "c", currentStreamFileIdx = 1)
        val torrentFile = runtime.subtitleSyncMediaKey()
        state.value = state.value.copy(currentStreamFileIdx = 2)
        assertNotEquals(torrentFile, runtime.subtitleSyncMediaKey())
    }
}
