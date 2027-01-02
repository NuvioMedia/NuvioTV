package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.floppy.FloppyCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FloppyProgressSyncRepositoryTest {
    private val movie = mapOf("imdb" to "tt0133093")
    private val other = mapOf("imdb" to "tt0944947")

    private fun row(
        ids: Map<String, String> = movie, sequence: Long, position: Long = 600, kind: String? = null,
        type: String = "movie", season: Int? = null, episode: Int? = null
    ) = FloppySyncRow(
        sequence = sequence, kind = kind, mediaType = type, seasonNumber = season, episodeNumber = episode,
        positionSeconds = position, durationSeconds = 7200, ids = ids
    )

    private fun watchedRow(ids: Map<String, String> = movie, sequence: Long, watched: Boolean = true) = FloppySyncRow(
        sequence = sequence, revision = sequence, mediaType = "movie", watched = watched, ids = ids,
        watchedAt = "2026-11-01T10:00:00Z"
    )

    private class FakeSession(initial: FloppyConnection) : FloppyProgressSession {
        val state = MutableStateFlow(initial)
        override val connection = state
        override fun currentConnection() = state.value
        override fun credentials() = state.value.baseUrl?.let { FloppyCredentials(it, "tok") }
    }

    private class MemoryStorage : FloppyProgressStorage {
        val data = mutableMapOf<Int, String>()
        override suspend fun load(profileId: Int) = data[profileId]
        override suspend fun save(profileId: Int, payload: String) { data[profileId] = payload }
        override suspend fun remove(profileId: Int) { data.remove(profileId) }
    }

    private class FakeRemote : FloppySyncRemote {
        var progressSnapshot = emptyList<FloppySyncRow>()
        var watchedSnapshot = emptyList<FloppySyncRow>()
        val progressFeed = mutableListOf<List<FloppySyncRow>>()
        val watchedFeed = mutableListOf<List<FloppySyncRow>>()
        var bootstraps = 0
        var failNextFeedWith: FloppySyncException? = null
        var snapshotPageSize = 100
        val cleared = mutableListOf<JsonObject>()
        val requestedCursors = mutableListOf<Long?>()

        override suspend fun bootstrap(credentials: FloppyCredentials): FloppyBootstrap {
            bootstraps++
            return FloppyBootstrap(
                contract = 2, context = "ctx$bootstraps", generation = "g",
                cursors = mapOf("progress" to 10L, "watched" to 20L),
                feeds = mapOf("progress" to "/api/v1/sync/progress-changes/?contract=2", "watched" to "/api/v1/sync/changes/?contract=2"),
                snapshots = mapOf("progress" to "/api/v1/sync/snapshot/?resource=progress", "watched" to "/api/v1/sync/snapshot/?resource=watched")
            )
        }

        override suspend fun page(credentials: FloppyCredentials, url: String, cursor: Long?, after: String?): FloppyPage {
            if ("snapshot" in url) {
                val rows = if ("progress" in url) progressSnapshot else watchedSnapshot
                val offset = after?.toInt() ?: 0
                val slice = rows.drop(offset).take(snapshotPageSize)
                val more = offset + slice.size < rows.size
                return FloppyPage(slice, hasMore = more, after = if (more) (offset + slice.size).toString() else null)
            }
            requestedCursors += cursor
            failNextFeedWith?.let { failNextFeedWith = null; throw it }
            val feed = if ("progress" in url) progressFeed else watchedFeed
            if (feed.isEmpty()) return FloppyPage(emptyList(), false, null, cursor)
            val rows = feed.removeAt(0)
            return FloppyPage(rows, hasMore = feed.isNotEmpty(), nextCursor = (rows.lastOrNull()?.sequence ?: cursor))
        }

        override suspend fun clearProgress(credentials: FloppyCredentials, body: JsonObject) { cleared += body }
    }

    private class Env(scope: CoroutineScope) {
        val remote = FakeRemote()
        val storage = MemoryStorage()
        val session = FakeSession(FloppyConnection(1, "https://floppy.example"))
        var clock = 1_000_000L
        val repo = FloppyProgressSyncRepository(storage, session, remote, scope, now = { clock }, dispatcher = UnconfinedTestDispatcher())
    }

    @Test
    fun `bootstrap reconciles snapshots then replays feeds from the bootstrap cursors`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(sequence = 5, position = 100))
        env.remote.watchedSnapshot = listOf(watchedRow(other, sequence = 6))
        env.remote.progressFeed += listOf(row(sequence = 11, position = 900))

        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        val projection = env.repo.state.value.projection
        assertEquals(900_000L, projection.progress.single().position)
        assertEquals(setOf("tt0944947"), projection.watchedMovieIds)
        assertTrue(env.repo.state.value.hasLoaded)
        assertEquals(10L, env.remote.requestedCursors.first())
        assertTrue(env.storage.data.getValue(1).contains("ctx1"))
    }

    @Test
    fun `snapshot pagination is followed and rows apply as one baseline`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.snapshotPageSize = 2
        env.remote.progressSnapshot = (1L..5L).map { row(mapOf("imdb" to "tt00$it"), sequence = it) }

        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(5, env.repo.state.value.projection.progress.size)
        // Most recently changed position leads.
        assertEquals("tt005", env.repo.state.value.projection.progress.first().contentId)
    }

    @Test
    fun `a restart resumes from the saved cursor without bootstrapping again`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(sequence = 5))
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(1, env.remote.bootstraps)

        val restarted = FloppyProgressSyncRepository(
            env.storage, env.session, env.remote, backgroundScope, now = { env.clock }, dispatcher = UnconfinedTestDispatcher()
        )
        env.remote.progressFeed += listOf(row(sequence = 12, position = 1200))
        restarted.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(1, env.remote.bootstraps)
        assertEquals(1_200_000L, restarted.state.value.projection.progress.single().position)
    }

    @Test
    fun `cursor_expired discards the mirror and bootstraps again, dropping stale entries`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(sequence = 5), row(other, sequence = 6, type = "episode", season = 1, episode = 1))
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(2, env.repo.state.value.projection.progress.size)

        env.remote.progressSnapshot = listOf(row(sequence = 30, position = 300))
        env.remote.failNextFeedWith = FloppySyncException(409, "cursor_expired")
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(2, env.remote.bootstraps)
        assertEquals(listOf("tt0133093"), env.repo.state.value.projection.progress.map { it.contentId })
        assertNull(env.repo.state.value.error)
    }

    @Test
    fun `a sync_initializing answer is reported and keeps the existing mirror`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(sequence = 5))
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        env.remote.failNextFeedWith = FloppySyncException(409, "sync_initializing")
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        assertEquals(FloppySyncError.INITIALIZING, env.repo.state.value.error)
        assertEquals(1, env.repo.state.value.projection.progress.size)
    }

    @Test
    fun `disconnect removes the saved mirror and reconnect starts from a fresh bootstrap`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(sequence = 5))
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertTrue(1 in env.storage.data)

        env.session.state.value = FloppyConnection(1, null)

        assertTrue(env.storage.data.isEmpty())
        assertTrue(env.repo.state.value.projection.progress.isEmpty())
        assertFalse(env.repo.state.value.hasLoaded)

        env.session.state.value = FloppyConnection(1, "https://floppy.example")
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)
        assertEquals(2, env.remote.bootstraps)
    }

    @Test
    fun `switching to a profile without Floppy keeps the first profile's mirror`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(sequence = 5))
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        env.session.state.value = FloppyConnection(2, null)

        assertTrue(1 in env.storage.data)
        assertTrue(env.repo.state.value.projection.progress.isEmpty())
    }

    @Test
    fun `removing progress forgets it locally and asks Floppy to clear that episode`() = runTest(UnconfinedTestDispatcher()) {
        val env = Env(backgroundScope)
        env.remote.progressSnapshot = listOf(row(other, sequence = 5, type = "episode", season = 2, episode = 4))
        env.repo.refresh(TrackingRefreshIntent.USER_INITIATED)

        env.repo.forgetProgress("tt0944947", 2, 4)
        env.repo.clearRemoteProgress("tt0944947", 2, 4)

        assertTrue(env.repo.state.value.projection.progress.isEmpty())
        val body = env.remote.cleared.single().toString()
        assertTrue(body.contains("\"media_type\":\"episode\"") && body.contains("\"season_number\":2") && body.contains("tt0944947"))
    }
}
