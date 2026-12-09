package com.nuvio.tv.core.streams

import com.nuvio.tv.core.streams.StreamSourcePreloader.Media
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamSourcePreloadTest {

    @Test
    fun `normalize keeps movies and complete episodes only`() {
        assertEquals(Media("movie", "tt1", null, null), StreamSourcePreloader.normalize(Media("Movie", "tt1", 1, 2)))
        assertEquals(Media("series", "tt2:1:3", 1, 3), StreamSourcePreloader.normalize(Media("series", "tt2:1:3", 1, 3)))
        assertNull(StreamSourcePreloader.normalize(Media("series", "tt2", null, 3)))
        assertNull(StreamSourcePreloader.normalize(Media("series", "tt2:1:0", 1, 0)))
        assertNull(StreamSourcePreloader.normalize(Media("channel", "tv1", null, null)))
        assertNull(StreamSourcePreloader.normalize(Media("movie", " ", null, null)))
    }

    @Test
    fun `detail request runs before queued continue watching cards and repeats are cooled down`() = runTest {
        val searched = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        var clock = 0L
        val queue = StreamPreloadQueue(
            scope = backgroundScope,
            profileId = { 1 },
            enabled = { true },
            paused = { false },
            search = { target ->
                if (target.videoId == "busy-1" || target.videoId == "busy-2") gate.await()
                searched += target.videoId
                true
            },
            nowMs = { clock }
        )

        // Occupy both workers so later requests wait in the queue.
        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "busy-1"))
        runCurrent()
        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "busy-2"))
        runCurrent()
        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "cw"))
        queue.offer(target(StreamPreloadOrigin.DETAILS, "old-detail"))
        queue.offer(target(StreamPreloadOrigin.DETAILS, "detail"))
        gate.complete(Unit)
        runCurrent()

        // The newer detail target replaced the older one and ran ahead of the card.
        assertEquals(setOf("busy-1", "busy-2", "detail", "cw"), searched.toSet())
        assertEquals(4, searched.size)
        assert(searched.indexOf("detail") < searched.indexOf("cw"))

        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "cw"))
        runCurrent()
        assertEquals(4, searched.size)

        clock += StreamPreloadQueue.SUCCESS_COOLDOWN_MS
        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "cw"))
        runCurrent()
        assertEquals("cw", searched.last())
        assertEquals(5, searched.size)
    }

    @Test
    fun `a newer focused card replaces an older one that has not started`() = runTest {
        val searched = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val queue = StreamPreloadQueue(
            scope = backgroundScope,
            profileId = { 1 },
            enabled = { true },
            paused = { false },
            search = { target ->
                if (target.videoId.startsWith("busy")) gate.await()
                searched += target.videoId
                true
            },
            nowMs = { 0L }
        )

        queue.offer(target(StreamPreloadOrigin.DETAILS, "busy-1"))
        runCurrent()
        queue.offer(target(StreamPreloadOrigin.DETAILS, "busy-2"))
        runCurrent()
        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "first-card"))
        queue.offer(target(StreamPreloadOrigin.CONTINUE_WATCHING, "second-card"))
        gate.complete(Unit)
        runCurrent()

        assertEquals(setOf("busy-1", "busy-2", "second-card"), searched.toSet())
    }

    @Test
    fun `nothing is queued while playback owns the device or the setting is off`() = runTest {
        val searched = mutableListOf<String>()
        var paused = true
        var enabled = true
        val queue = StreamPreloadQueue(
            scope = backgroundScope,
            profileId = { 1 },
            enabled = { enabled },
            paused = { paused },
            search = { searched += it.videoId; true }
        )

        queue.offer(target(StreamPreloadOrigin.DETAILS, "paused"))
        paused = false
        enabled = false
        queue.offer(target(StreamPreloadOrigin.DETAILS, "disabled"))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), searched)
    }

    private fun target(origin: StreamPreloadOrigin, id: String) =
        StreamPreloadQueue.Target(origin, profileId = 1, type = "movie", videoId = id, season = null, episode = null)
}
