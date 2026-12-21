package com.nuvio.tv.ui.screens.player.autosync

import com.nuvio.tv.core.torrent.TorrentState
import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.PlayerUiState
import com.nuvio.tv.ui.screens.player.subtitleSyncMediaKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    fun resumeStartsIndexingBeforeTheSubtitleArrivesAndCancelsOnlyOnAHit() = runBlocking {
        val proposal = AutoSyncProgressiveTestFixtures.proposal("sub.srt", 1, body = body)
        AutomaticSubtitleSync.recordAppliedTimeline("file", proposal)
        mockkObject(EmbeddedSubtitleTimelineLoader)
        try {
            for (hit in listOf(false, true)) {
                val subtitle = CompletableDeferred<String?>()
                val started = CompletableDeferred<Unit>()
                val index = CompletableDeferred<IndexedEmbeddedTimeline?>()
                var cancelled = false
                coEvery { EmbeddedSubtitleTimelineLoader.load("stream", any()) } coAnswers {
                    started.complete(Unit)
                    try {
                        index.await()
                    } finally {
                        cancelled = !index.isCompleted
                    }
                }
                withTimeout(5_000L) {
                    val search = async {
                        AutomaticSubtitleSync.findTimelineRetime(
                            sourceKey = "stream",
                            mediaKey = "file",
                            resuming = true,
                            selectedSubtitleUrl = "other.srt",
                            selectedSubtitleHeaders = emptyMap(),
                            selectedSubtitleBodyDeferred = subtitle,
                            preferredLanguage = "en",
                            alternativeSubtitlesProvider = { emptyList() },
                            allowLiveReference = false,
                        )
                    }
                    started.await()
                    subtitle.complete(if (hit) body else body.replace("Hello", "Goodbye"))
                    if (hit) {
                        assertEquals(true, search.await()?.reused)
                    } else {
                        index.complete(null)
                        assertNull(search.await())
                    }
                    assertEquals(hit, cancelled)
                }
            }
        } finally {
            unmockkObject(EmbeddedSubtitleTimelineLoader)
        }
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
        every { runtime.currentFilenameHint } returns null
        every { runtime.currentFilename } returns "index.m3u8"
        val first = runtime.subtitleSyncMediaKey()
        every { runtime.currentStreamUrl } returns "b"
        assertNotEquals(first, runtime.subtitleSyncMediaKey())

        every { runtime.currentFilenameHint } returns "episode.cut1.mkv"
        val hinted = runtime.subtitleSyncMediaKey()
        every { runtime.currentStreamUrl } returns "renewed"
        assertEquals(hinted, runtime.subtitleSyncMediaKey())
        every { runtime.currentFilenameHint } returns "episode.cut2.mkv"
        assertNotEquals(hinted, runtime.subtitleSyncMediaKey())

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

    @Test
    fun internalTorrentUsesTheFileOpenedByTheEngineAcrossLocalPortChanges() {
        val runtime = mockk<PlayerRuntimeController>(relaxed = true)
        val hash = "a".repeat(40)
        val ui = MutableStateFlow(PlayerUiState(currentStreamUrl = "torrent://$hash", currentStreamFileIdx = 1))
        val selected = TorrentState.Streaming(
            localUrl = "http://127.0.0.1:32123/play/123",
            infoHash = hash,
            fileIndex = 2,
            downloadSpeed = 0L,
            uploadSpeed = 0L,
            peers = 0,
            seeds = 0,
            bufferProgress = 0f,
            totalProgress = 0f,
        )
        val engine = MutableStateFlow<TorrentState>(selected)
        every { runtime._uiState } returns ui
        every { runtime.isTorrentStream } returns true
        every { runtime.torrentService.state } returns engine
        every { runtime.currentStreamBluray } returns null
        every { runtime.discTitlePlaylists } returns emptyMap()
        every { runtime.currentVideoHash } returns null
        every { runtime.currentStreamUrl } returns selected.localUrl
        val first = runtime.subtitleSyncMediaKey()
        assertTrue(first.endsWith(":torrent:$hash:2"))

        // Source switches can leave the UI without a URL or an index.
        ui.value = PlayerUiState(currentStreamUrl = "")
        val renewed = selected.copy(localUrl = "http://127.0.0.1:33333/play/456")
        every { runtime.currentStreamUrl } returns renewed.localUrl
        assertTrue(runtime.subtitleSyncMediaKey().endsWith(":url:${renewed.localUrl}"))
        engine.value = renewed
        assertEquals(first, runtime.subtitleSyncMediaKey())
        engine.value = renewed.copy(fileIndex = 3)
        assertNotEquals(first, runtime.subtitleSyncMediaKey())
        engine.value = renewed.copy(infoHash = "b".repeat(40))
        assertNotEquals(first, runtime.subtitleSyncMediaKey())
        engine.value = renewed.copy(fileIndex = -1)
        assertTrue(runtime.subtitleSyncMediaKey().endsWith(":url:${renewed.localUrl}"))
        engine.value = TorrentState.Idle
        assertTrue(runtime.subtitleSyncMediaKey().endsWith(":url:${renewed.localUrl}"))
    }
}
