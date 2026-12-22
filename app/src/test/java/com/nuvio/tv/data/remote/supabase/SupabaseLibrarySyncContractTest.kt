package com.nuvio.tv.data.remote.supabase

import com.nuvio.tv.core.sync.SyncClientIdentity
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.domain.model.LibrarySyncKey
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.SavedLibraryItem
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.postgrest
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class SupabaseLibrarySyncContractTest {
    @Test
    fun statusesRoundTripThroughTheLibraryRpcs() = runBlocking {
        val url = System.getenv("LIBRARY_SYNC_POSTGREST_URL").orEmpty()
        val jwt = System.getenv("LIBRARY_SYNC_POSTGREST_JWT").orEmpty()
        assumeTrue(url.isNotBlank() && jwt.isNotBlank())
        val client = createSupabaseClient(supabaseUrl = url, supabaseKey = jwt) {
            install(Postgrest) { customUrl = url }
        }
        val identity = mockk<SyncClientIdentity> { every { currentClientId() } returns "contract-test" }
        val source = SupabaseLibrarySyncRemoteDataSource(mockk(relaxed = true), client.postgrest, identity)

        source.pushItems(
            1,
            listOf(
                item("tt1", TrackingListStatus.COMPLETED, 100L),
                item("tt2", null, 0L),
                item("tt3", TrackingListStatus.DROPPED, 50L)
            )
        )
        val cursor = source.getDeltaCursor(1)
        source.pushItems(
            1,
            listOf(
                item("tt1", TrackingListStatus.WATCHING, 90L),
                item("tt3", TrackingListStatus.WATCHING, 60L)
            )
        )
        source.deleteItems(1, listOf(LibrarySyncKey("tt2", "series")))

        val snapshot = source.pullSnapshot(1, 500).associateBy(SavedLibraryItem::id)
        assertEquals(setOf("tt1", "tt3"), snapshot.keys)
        assertEquals(TrackingListStatus.COMPLETED to 100L, snapshot.getValue("tt1").let { it.status to it.statusUpdatedAt })
        assertEquals(TrackingListStatus.WATCHING to 60L, snapshot.getValue("tt3").let { it.status to it.statusUpdatedAt })

        val delta = source.pullDelta(1, cursor, 100)
        assertEquals(
            listOf("upsert:tt3:WATCHING:60", "delete:tt2:PLAN_TO_WATCH:0"),
            delta.map { "${it.operation}:${it.item.id}:${it.item.status}:${it.item.statusUpdatedAt}" }
        )
    }

    private fun item(id: String, status: TrackingListStatus?, statusUpdatedAt: Long) = SavedLibraryItem(
        id = id,
        type = "series",
        name = id,
        poster = "https://image/$id",
        posterShape = PosterShape.POSTER,
        background = null,
        description = null,
        releaseInfo = "2024",
        imdbRating = 7.5f,
        genres = listOf("Drama"),
        addonBaseUrl = null,
        addedAt = 10L,
        status = status,
        statusUpdatedAt = statusUpdatedAt
    )
}
